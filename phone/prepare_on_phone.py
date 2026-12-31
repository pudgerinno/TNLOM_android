#!/usr/bin/env python3
"""Prepare resources for the exact Horizon commit on Android/Termux or inside TNLOM.

Uses a matching local Minecraft installation when present; otherwise it downloads the
locked client and assets from Mojang. Nothing is published or redistributed by this script.
"""
import argparse
import hashlib
import http.client
import json
import os
import shutil
import ssl
import subprocess
import tarfile
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import zipfile
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from pathlib import Path
from urllib.parse import urlparse

MOJANG_MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
MIRROR_API = "https://api.github.com/repos/pudgerinno/TNLOM-horizon-mirror/releases?per_page=40"
REPO = "https://github.com/horizon-rust/horizon"
WORK = Path.home() / "horizon-phone"
SRC = WORK / "horizon"
SHARED = Path("/sdcard/Horizon")
PREPARE_BIN = None


def run(*cmd, **kw):
    print("$", " ".join(map(str, cmd)), flush=True)
    subprocess.run([str(c) for c in cmd], check=True, **kw)


def sha1(path):
    h = hashlib.sha1()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch(url, path, digest, expected_size=None, max_bytes=3 << 30):
    """Download, stream-hash and atomically install one file using a unique temp file.

    Unique temporary paths are essential: more than one app activity/process can request
    the same asset at once. A shared '<target>.part' file lets one request delete another's
    in-progress download.
    """
    path = Path(path)
    if not isinstance(url, str) or urlparse(url).scheme != "https":
        raise RuntimeError("Разрешены только HTTPS-загрузки официальных файлов.")
    if not isinstance(digest, str) or len(digest) != 40 or any(
            c not in "0123456789abcdef" for c in digest.lower()):
        raise RuntimeError("Некорректная SHA-1 контрольная сумма в метаданных.")
    digest = digest.lower()
    if expected_size is not None and (int(expected_size) < 0 or int(expected_size) > max_bytes):
        raise RuntimeError(f"Некорректный или слишком большой размер файла: {expected_size}")
    expected_size = None if expected_size is None else int(expected_size)
    if path.is_file() and (expected_size is None or path.stat().st_size == expected_size):
        try:
            if sha1(path) == digest:
                return
        except OSError:
            # Another verified download may atomically replace the file; just fetch again.
            pass

    path.parent.mkdir(parents=True, exist_ok=True)
    max_attempts = 5
    for attempt in range(1, max_attempts + 1):
        fd, temp_name = tempfile.mkstemp(
            prefix=f".{path.name}.", suffix=".part", dir=str(path.parent)
        )
        part = Path(temp_name)
        got = 0
        hasher = hashlib.sha1()
        try:
            # Hash while writing: no second open of a shared '.part' path after download.
            with os.fdopen(fd, "wb") as output, urllib.request.urlopen(url, timeout=120) as response:
                length = response.headers.get("Content-Length")
                if length and int(length) > max_bytes:
                    raise RuntimeError(f"Сервер объявил слишком большой файл: {length} байт")
                while True:
                    block = response.read(1 << 20)
                    if not block:
                        break
                    got += len(block)
                    if got > max_bytes or (expected_size is not None and got > expected_size):
                        raise RuntimeError("Загрузка превысила ожидаемый размер.")
                    output.write(block)
                    hasher.update(block)
            if expected_size is not None and got != expected_size:
                raise RuntimeError(f"Размер файла {got} не совпал с ожидаемым {expected_size}.")
            actual_digest = hasher.hexdigest()
            if actual_digest != digest:
                raise RuntimeError(
                    f"SHA-1 загруженного файла не совпал: ожидался {digest}, получен {actual_digest}"
                )
            os.replace(part, path)
            return
        except Exception as error:
            part.unlink(missing_ok=True)
            if isinstance(error, urllib.error.HTTPError):
                retryable = error.code in (408, 425, 429, 500, 502, 503, 504)
            else:
                retryable = isinstance(error, (
                    urllib.error.URLError, TimeoutError, ConnectionError,
                    ssl.SSLError, http.client.HTTPException,
                ))
            if not retryable or attempt == max_attempts:
                raise
            delay = min(2 ** (attempt - 1), 16)
            print(
                f"Временный сбой HTTPS ({type(error).__name__}); "
                f"повтор загрузки {attempt + 1}/{max_attempts} через {delay} с.",
                flush=True,
            )
            time.sleep(delay)

class AssetDownloader:
    """Reuse one verified HTTPS connection per worker for Mojang's small asset files."""

    HOST = "resources.download.minecraft.net"
    RETRYABLE_STATUS = (408, 425, 429, 500, 502, 503, 504)

    def __init__(self, on_bytes=None):
        self._local = threading.local()
        self._on_bytes = on_bytes

    def _connection(self):
        connection = getattr(self._local, "connection", None)
        if connection is None:
            connection = http.client.HTTPSConnection(
                self.HOST,
                timeout=120,
                context=ssl.create_default_context(),
            )
            self._local.connection = connection
        return connection

    def fetch(self, digest, expected_size, path, max_bytes=3 << 30):
        """Fetch one content-addressed asset; keep TLS alive between requests on this worker."""
        path = Path(path)
        if not isinstance(digest, str) or len(digest) != 40 or any(
                c not in "0123456789abcdef" for c in digest.lower()):
            raise RuntimeError("Некорректная SHA-1 контрольная сумма asset.")
        digest = digest.lower()
        expected_size = int(expected_size)
        if expected_size < 0 or expected_size > max_bytes:
            raise RuntimeError(f"Некорректный или слишком большой размер asset: {expected_size}")

        if path.is_file() and path.stat().st_size == expected_size:
            try:
                if sha1(path) == digest:
                    return
            except OSError:
                # A concurrent verified replace may have changed the path during the check.
                pass

        path.parent.mkdir(parents=True, exist_ok=True)
        url_path = f"/{digest[:2]}/{digest}"
        url = f"https://{self.HOST}{url_path}"
        for attempt in range(1, 6):
            connection = self._connection()
            fd, temp_name = tempfile.mkstemp(
                prefix=f".{path.name}.", suffix=".part", dir=str(path.parent)
            )
            part = Path(temp_name)
            got = 0
            hasher = hashlib.sha1()
            try:
                with os.fdopen(fd, "wb") as output:
                    connection.request(
                        "GET",
                        url_path,
                        headers={
                            "User-Agent": "TNLOM-Android",
                            "Accept-Encoding": "identity",
                            "Connection": "keep-alive",
                        },
                    )
                    response = connection.getresponse()
                    if response.status != 200:
                        status = response.status
                        reason = response.reason
                        headers = response.headers
                        response.read(4096)
                        response.close()
                        raise urllib.error.HTTPError(url, status, reason, headers, None)

                    length = response.getheader("Content-Length")
                    if length and int(length) > max_bytes:
                        response.close()
                        raise RuntimeError(f"Сервер объявил слишком большой asset: {length} байт")
                    while True:
                        block = response.read(1 << 16)
                        if not block:
                            break
                        got += len(block)
                        if got > max_bytes or got > expected_size:
                            response.close()
                            raise RuntimeError("Загрузка asset превысила ожидаемый размер.")
                        output.write(block)
                        hasher.update(block)
                        if self._on_bytes is not None:
                            self._on_bytes(len(block))
                    response.close()

                if got != expected_size:
                    raise RuntimeError(
                        f"Размер asset {got} не совпал с ожидаемым {expected_size}."
                    )
                actual_digest = hasher.hexdigest()
                if actual_digest != digest:
                    raise RuntimeError(
                        f"SHA-1 asset не совпал: ожидался {digest}, получен {actual_digest}"
                    )
                os.replace(part, path)
                return
            except Exception as error:
                part.unlink(missing_ok=True)
                try:
                    connection.close()
                finally:
                    self._local.connection = None
                if isinstance(error, urllib.error.HTTPError):
                    retryable = error.code in self.RETRYABLE_STATUS
                else:
                    retryable = isinstance(error, (
                        urllib.error.URLError, TimeoutError, ConnectionError,
                        ssl.SSLError, http.client.HTTPException,
                    ))
                if not retryable or attempt == 5:
                    raise
                delay = min(2 ** (attempt - 1), 16)
                print(
                    f"Временный сбой Mojang CDN ({type(error).__name__}); "
                    f"повтор {attempt + 1}/5 через {delay} с.",
                    flush=True,
                )
                time.sleep(delay)


def minecraft_dirs(supplied_path=None):
    if supplied_path:
        return [Path(supplied_path)]
    return [Path(p) for p in (
        "/sdcard/FCL/.minecraft",
        "/sdcard/games/PojavLauncher/.minecraft",
        "/sdcard/Android/data/net.kdt.pojavlaunch/files/.minecraft",
        "/sdcard/Android/data/com.movtery.zalithlauncher/files/.minecraft",
        "/sdcard/Download/.minecraft",
        "/sdcard/Horizon/.minecraft",
    )]


def find_minecraft(version, client_sha1, candidates):
    """Return a local .minecraft directory with the exact Mojang client JAR, or None."""
    for mc in candidates:
        jar = mc / "versions" / version / f"{version}.jar"
        try:
            if jar.is_file() and sha1(jar) == client_sha1 \
                    and (mc / "assets" / "indexes").is_dir() \
                    and (mc / "assets" / "objects").is_dir():
                return mc
        except OSError:
            pass
    return None


def download_official_game(entry, mc_dir):
    """Download the pinned Minecraft client and its assets directly from Mojang."""
    version = entry["id"]
    version_json = WORK / f"{version}.json"
    fetch(entry["url"], version_json, entry["sha1"], entry.get("size"))
    meta = json.loads(version_json.read_text(encoding="utf-8"))

    client = meta.get("downloads", {}).get("client")
    if not client:
        raise RuntimeError(f"В метаданных Mojang нет client JAR для Minecraft {version}")
    client_path = mc_dir / "versions" / version / f"{version}.jar"
    fetch(client["url"], client_path, client["sha1"], client.get("size"))
    print(f"Официальный client JAR Minecraft {version}: {client_path.stat().st_size // (1 << 20)} МБ")

    index_meta = meta.get("assetIndex")
    if not index_meta:
        raise RuntimeError(f"В метаданных Mojang нет asset index для Minecraft {version}")
    index_path = mc_dir / "assets" / "indexes" / f"{index_meta['id']}.json"
    fetch(index_meta["url"], index_path, index_meta["sha1"], index_meta.get("size"))
    index = json.loads(index_path.read_text(encoding="utf-8"))
    objects = index.get("objects", {})
    if not objects:
        raise RuntimeError("Официальный asset index пуст или повреждён")

    needed_by_hash = {}
    total = 0
    for item in objects.values():
        digest = item.get("hash", "")
        size = int(item.get("size", 0))
        if not (len(digest) == 40 and all(c in "0123456789abcdef" for c in digest)) or size < 0:
            raise RuntimeError("Некорректный объект в официальном asset index")
        target = mc_dir / "assets" / "objects" / digest[:2] / digest
        previous = needed_by_hash.get(digest)
        if previous is not None and previous[1] != size:
            raise RuntimeError(f"Один SHA-1 в asset index имеет разные размеры: {digest}")
        if not target.is_file() or target.stat().st_size != size or sha1(target) != digest:
            needed_by_hash[digest] = (digest, size, target)
    needed = list(needed_by_hash.values())
    total = sum(size for _, size, _ in needed)

    # Keep room for the compiler, downloaded crates and generated resource tree.
    free = shutil.disk_usage(mc_dir if mc_dir.exists() else mc_dir.parent).free
    reserve = 2 * (1 << 30)
    if free < total + reserve:
        raise RuntimeError(
            f"Не хватает места: для игровых assets нужно ещё около {total // (1 << 20)} МБ "
            f"и минимум {reserve // (1 << 20)} МБ запаса; свободно {free // (1 << 20)} МБ"
        )

    print(f"Загружаю официальные игровые assets Mojang: {len(needed)} файлов, около {total // (1 << 20)} МБ")
    done = 0
    done_bytes = 0
    network_bytes = 0
    last_report_network_bytes = 0
    started = time.monotonic()
    last_report = started
    progress_lock = threading.Lock()

    def report_network_bytes(amount):
        nonlocal network_bytes
        with progress_lock:
            network_bytes += amount

    def emit_progress(force=False):
        nonlocal last_report, last_report_network_bytes
        with progress_lock:
            now = time.monotonic()
            if not force and now - last_report < 2.0:
                return
            elapsed = max(now - started, 0.001)
            interval = max(now - last_report, 0.001)
            interval_bytes = network_bytes - last_report_network_bytes
            average_speed = network_bytes / elapsed
            current_speed = interval_bytes / interval
            remaining = max(total - done_bytes, 0) / average_speed if average_speed > 0 else 0
            eta = int(remaining)
            phase = "идёт передача" if interval_bytes else "ожидание ответа CDN"
            print(
                f"Assets: {done}/{len(needed)}; "
                f"{done_bytes / (1 << 20):.0f}/{total / (1 << 20):.0f} МБ проверено; "
                f"скорость сейчас {current_speed / (1 << 20):.1f} МБ/с "
                f"(средняя {average_speed / (1 << 20):.1f}); "
                f"осталось ~{eta // 60}м {eta % 60}с; {phase}",
                flush=True,
            )
            last_report = now
            last_report_network_bytes = network_bytes

    downloader = AssetDownloader(on_bytes=report_network_bytes)

    def get_object(item):
        digest, size, target = item
        downloader.fetch(digest, size, target)
        return size

    # Persistent TLS connections avoid a full HTTPS handshake for every small object.
    # Eight workers usually saturate mobile/Wi-Fi links without opening thousands of sockets.
    workers = min(8, max(4, os.cpu_count() or 4))
    print(
        f"Скачивание через {workers} параллельных HTTPS-каналов "
        "с повторным использованием TLS-соединений.",
        flush=True,
    )
    with ThreadPoolExecutor(max_workers=workers) as pool:
        pending = {pool.submit(get_object, item) for item in needed}
        while pending:
            completed, pending = wait(
                pending, timeout=2.0, return_when=FIRST_COMPLETED
            )
            for future in completed:
                completed_bytes = future.result()
                with progress_lock:
                    done += 1
                    done_bytes += completed_bytes
                    checkpoint = done % 25 == 0 or done == len(needed)
                emit_progress(force=checkpoint)
            if not completed:
                emit_progress(force=True)

    print(f"Официальные игровые данные Minecraft {version} готовы: {mc_dir}")


def resolve_horizon_ref(horizon_ref):
    if not horizon_ref:
        request = urllib.request.Request(MIRROR_API, headers={"User-Agent": "TNLOM-Android"})
        with urllib.request.urlopen(request, timeout=30) as response:
            releases = json.load(response)
        if not releases:
            raise RuntimeError("В TNLOM-horizon-mirror пока нет релизов Horizon.")
        horizon_ref = releases[0].get("tag_name", "")
    if not horizon_ref or not all(c.isalnum() or c in "._+-" for c in horizon_ref):
        raise RuntimeError("Некорректный --horizon-ref")
    if 7 <= len(horizon_ref) <= 40 and all(c in "0123456789abcdefABCDEF" for c in horizon_ref):
        return horizon_ref
    base = horizon_ref.rsplit("-mirror.", 1)[0]
    commit_ref = base.rsplit("-", 1)[-1]
    if not (7 <= len(commit_ref) <= 40 and all(c in "0123456789abcdefABCDEF" for c in commit_ref)):
        raise RuntimeError(f"В теге {horizon_ref} не найден hash коммита Horizon")
    return commit_ref

def download_horizon_source(commit_ref):
    """Fetch an immutable GitHub source archive; do not execute Git on Android."""
    if not (7 <= len(commit_ref) <= 40 and all(c in "0123456789abcdefABCDEF" for c in commit_ref)):
        raise RuntimeError("Для загрузки Horizon нужен hash коммита.")
    api_url = f"https://api.github.com/repos/horizon-rust/horizon/commits/{commit_ref}"
    request = urllib.request.Request(api_url, headers={"User-Agent": "TNLOM-Android"})
    with urllib.request.urlopen(request, timeout=45) as response:
        commit_data = json.load(response)
    full_commit = commit_data.get("sha", "")
    if len(full_commit) != 40 or not full_commit.startswith(commit_ref.lower()):
        raise RuntimeError("GitHub вернул неожиданный commit Horizon.")
    archive_url = f"https://codeload.github.com/horizon-rust/horizon/tar.gz/{full_commit}"
    archive_path = WORK / "horizon-source.tar.gz.part"
    extract_root = WORK / "horizon-source-extract"
    shutil.rmtree(extract_root, ignore_errors=True)
    archive_path.unlink(missing_ok=True)
    request = urllib.request.Request(archive_url, headers={"User-Agent": "TNLOM-Android"})
    total = 0
    with urllib.request.urlopen(request, timeout=90) as response:
        final_url = urlparse(response.geturl())
        if final_url.scheme != "https" or final_url.hostname != "codeload.github.com":
            raise RuntimeError("Источник архива Horizon не прошёл проверку HTTPS-хоста.")
        with archive_path.open("wb") as out:
            while True:
                block = response.read(1 << 20)
                if not block:
                    break
                total += len(block)
                if total > (1 << 30):
                    raise RuntimeError("Архив исходников Horizon превышает лимит 1 ГБ.")
                out.write(block)
    print(f"Исходники Horizon скачаны: {total // (1 << 20)} МБ; commit={full_commit}")
    extract_root.mkdir(parents=True, exist_ok=True)
    try:
        with tarfile.open(archive_path, "r:gz") as archive:
            members = archive.getmembers()
            roots = {m.name.split("/", 1)[0] for m in members if m.name and m.name != "."}
            if len(roots) != 1:
                raise RuntimeError("Архив Horizon имеет неожиданную структуру.")
            archive.extractall(extract_root, members=members, filter="data")
        extracted = extract_root / next(iter(roots))
        if (not (extracted / "crates/horizon-prepare/src/lib.rs").is_file()
                or not (extracted / "research-lock.json").is_file()):
            raise RuntimeError("В архиве отсутствуют обязательные файлы Horizon.")
        shutil.rmtree(SRC, ignore_errors=True)
        extracted.rename(SRC)
    finally:
        archive_path.unlink(missing_ok=True)
        shutil.rmtree(extract_root, ignore_errors=True)
    return full_commit


def prepare_candidate(version_entry, mc_dirs, libraries, env):
    version_id = version_entry["id"]
    version_json = WORK / f"{version_id}.json"
    fetch(version_entry["url"], version_json, version_entry["sha1"])
    meta = json.loads(version_json.read_text(encoding="utf-8"))
    client_meta = meta.get("downloads", {}).get("client")
    server_meta = meta.get("downloads", {}).get("server")
    if not client_meta or not server_meta:
        print(f"Пропуск Minecraft {version_id}: нет client/server JAR в метаданных Mojang.")
        return None

    mc_dir = find_minecraft(version_id, client_meta["sha1"], mc_dirs)
    if mc_dir is None:
        print(f"Пропуск Minecraft {version_id}: подходящий локальный client JAR не найден.")
        return None

    server = WORK / f"server-{version_id}.jar"
    fetch(server_meta["url"], server, server_meta["sha1"], server_meta.get("size"))

    wanted = []
    for item in meta.get("libraries", []):
        rules = item.get("rules")
        allowed = not rules
        for rule in rules or []:
            if rule.get("os", {}).get("name") in (None, "linux"):
                allowed = rule["action"] == "allow"
        artifact = item.get("downloads", {}).get("artifact")
        if allowed and artifact:
            wanted.append(artifact)
    for i, artifact in enumerate(wanted, 1):
        print(f"\rБиблиотеки {version_id}: {i}/{len(wanted)}", end="", flush=True)
        fetch(artifact["url"], libraries / artifact["path"], artifact["sha1"], artifact.get("size"))
    print()

    out = WORK / "prepared" / version_id
    shutil.rmtree(out, ignore_errors=True)
    executable = PREPARE_BIN or (SRC / "target/release/horizon-prepare")
    run(executable, "--prepare", "--root", SRC,
        "--minecraft-dir", mc_dir, "--version-json", version_json,
        "--client-jar", mc_dir / "versions" / version_id / f"{version_id}.jar",
        "--libraries-dir", libraries, "--assets-dir", mc_dir / "assets",
        "--server-jar", server, "--output", out, cwd=SRC, env=env)
    metadata_path = out / "horizon-resources.json"
    if not metadata_path.is_file():
        raise RuntimeError(f"Horizon не создал horizon-resources.json для Minecraft {version_id}")
    resource_meta = json.loads(metadata_path.read_text(encoding="utf-8"))
    schema = resource_meta.get("schema")
    if not isinstance(schema, int) or schema != expected_schema:
        raise RuntimeError(
            f"У ресурсов Minecraft {version_id} schema={schema!r}, "
            f"ожидалась schema={expected_schema} для Horizon {actual_commit}"
        )
    return version_id, out, schema


def main():
    in_app = os.environ.get("TNLOM_IN_APP") == "1"
    prefix = Path(os.environ.get("PREFIX", "/data/data/com.termux/files/usr"))
    if "com.termux" not in os.environ.get("PREFIX", "") and not in_app:
        sys.exit("Этот скрипт запускается в Termux или из встроенного сборщика TNLOM.")
    parser = argparse.ArgumentParser(description="Подготовить самый новый совместимый набор ресурсов для Horizon")
    parser.add_argument("--horizon-ref", help="Horizon mirror release tag or full source commit (latest mirror release when omitted)")
    parser.add_argument("--zip", action="store_true", help="also create Horizon-<full-commit>.zip")
    parser.add_argument("minecraft_dir", nargs="?", help="path to the .minecraft directory")
    args = parser.parse_args()

    WORK.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(MOJANG_MANIFEST, timeout=60) as response:
        manifest = json.load(response)
    releases = [item for item in manifest.get("versions", []) if item.get("type") == "release"]
    if not releases:
        sys.exit("Официальный Mojang manifest не содержит release-версий.")

    commit_ref = resolve_horizon_ref(args.horizon_ref)
    # Android denies direct execve() of some app-private Termux binaries on certain
    # devices. The source archive is pinned to the exact Git commit, so no Git process
    # is needed to fetch or verify the source tree.
    actual_commit = download_horizon_source(commit_ref)
    print("Horizon:", args.horizon_ref or "latest", actual_commit)

    # На Android блокировка файлов в std может быть не реализована: тогда работаем без неё.
    lib = SRC / "crates/horizon-prepare/src/lib.rs"
    source = lib.read_text()
    import re
    schema_match = re.search(r"pub const SCHEMA: i64 = ([0-9]+);", source)
    if not schema_match:
        raise RuntimeError("Не удалось определить schema ресурсов для этого commit Horizon")
    expected_schema = int(schema_match.group(1))
    print(f"Ожидаемая schema Horizon: {expected_schema}")
    old = "Err(fs::TryLockError::Error(e)) => return Err(error(e)),"
    if old not in source:
        sys.exit("Исходники Horizon не те, что ожидались.")
    lib.write_text(source.replace(
        old,
        "Err(fs::TryLockError::Error(e)) if e.kind() == std::io::ErrorKind::Unsupported => {}\n        " + old,
    ))

    lock_data = json.loads((SRC / "research-lock.json").read_text(encoding="utf-8"))
    locked_version = lock_data.get("minecraft", {}).get("version")
    entry = next((item for item in releases if item.get("id") == locked_version), None)
    if not entry:
        raise RuntimeError(f"Minecraft {locked_version!r}, закреплённый в Horizon, отсутствует в официальном Mojang manifest")

    mc_dirs = minecraft_dirs(args.minecraft_dir)
    print(f"Для Horizon {actual_commit} закреплена Minecraft {locked_version}; проверяю только эту версию.")
    if in_app:
        required = [prefix / "bin/rustc", prefix / "bin/cargo", prefix / "bin/git",
                    prefix / "bin/python3"]
        missing = [str(path) for path in required if not path.is_file()]
        if missing:
            raise RuntimeError("Встроенный toolchain неполный: " + ", ".join(missing) +
                               ". Обнови пакет toolchain в GitHub Actions.")
    else:
        run("pkg", "install", "-y", "git", "rust", "openjdk-25")
    wake_locked = False
    if not in_app and shutil.which("termux-wake-lock"):
        run("termux-wake-lock")
        wake_locked = True
    java_home = os.environ.get("JAVA_HOME") or str(prefix / "lib/jvm/java-25-openjdk")
    if not (Path(java_home) / "bin/javac").is_file() or not (Path(java_home) / "bin/java").is_file():
        raise RuntimeError(f"Для подготовки ресурсов нужен полный JDK 25 с javac и java: {java_home}")
    env = dict(os.environ, RUSTFLAGS="", HORIZON_PREPARE_JOBS="1", JAVA_HOME=java_home)
    ca_bundle = prefix / "etc/tls/cert.pem"
    if ca_bundle.is_file():
        env["SSL_CERT_FILE"] = str(ca_bundle)
        env["GIT_SSL_CAINFO"] = str(ca_bundle)
        env["CARGO_HTTP_CAINFO"] = str(ca_bundle)
    ca_bundle = prefix / "etc/tls/cert.pem"
    if ca_bundle.is_file():
        env["SSL_CERT_FILE"] = str(ca_bundle)
        env["GIT_SSL_CAINFO"] = str(ca_bundle)
        env["CARGO_HTTP_CAINFO"] = str(ca_bundle)
    try:
        global PREPARE_BIN
        bundled_preparer = os.environ.get("TNLOM_HORIZON_PREPARE", "").strip()
        if bundled_preparer and Path(bundled_preparer).is_file():
            PREPARE_BIN = Path(bundled_preparer)
            print(f"Использую заранее собранный horizon-prepare: {PREPARE_BIN}")
        else:
            print("Собираю horizon-prepare из исходников; это может занять время и место на диске.")
            run("cargo", "build", "--release", "-p", "horizon-prepare", cwd=SRC, env=env)
            PREPARE_BIN = SRC / "target/release/horizon-prepare"
        libraries = WORK / "libraries"
        selected = None
        version_json = WORK / f"{locked_version}.json"
        fetch(entry["url"], version_json, entry["sha1"], entry.get("size"))
        client_sha1 = json.loads(version_json.read_text(encoding="utf-8")) \
            .get("downloads", {}).get("client", {}).get("sha1", "")
        local = find_minecraft(locked_version, client_sha1, mc_dirs) if client_sha1 else None
        if local:
            print(f"Использую локальные файлы Minecraft: {local}")
            try:
                selected = prepare_candidate(entry, [local], libraries, env)
            except (subprocess.CalledProcessError, RuntimeError, OSError, ValueError, KeyError) as error:
                print(f"Локальные данные Minecraft неполные; загружаю официальные файлы Mojang: {error}")
        if not selected:
            official = WORK / "minecraft"
            download_official_game(entry, official)
            selected = prepare_candidate(entry, [official], libraries, env)

        version_id, out, schema = selected
        print(f"Выбрана совместимая версия Minecraft {version_id}; resource schema={schema}.")
        print("Копирую в /sdcard/Horizon ...")
        SHARED.mkdir(parents=True, exist_ok=True)
        target = SHARED / version_id
        staging = SHARED / (version_id + ".new")
        backup = SHARED / (version_id + ".previous")
        marker_dir = SHARED / ".tnlom-commits"
        marker_dir.mkdir(parents=True, exist_ok=True)
        marker = marker_dir / f"{version_id}.txt"
        marker_tmp = marker_dir / f"{version_id}.part"
        marker_backup = marker_dir / f"{version_id}.previous"

        # Recover an interrupted install. Keep a backup until both the resource tree
        # and its commit marker describe this exact Horizon commit.
        marker_is_current = False
        if marker.is_file() and marker.stat().st_size <= 128:
            marker_is_current = marker.read_text(encoding="utf-8").strip() == actual_commit
        if backup.exists():
            if target.exists() and marker_is_current:
                shutil.rmtree(backup, ignore_errors=True)
                marker_backup.unlink(missing_ok=True)
            else:
                if target.exists():
                    shutil.rmtree(target, ignore_errors=True)
                backup.rename(target)
                if marker_backup.exists():
                    marker.unlink(missing_ok=True)
                    marker_backup.replace(marker)
        elif target.exists() and not marker.exists() and marker_tmp.is_file() \
                and not staging.exists() \
                and marker_tmp.read_text(encoding="utf-8").strip() == actual_commit:
            # First install had no previous folder: finish its commit marker.
            marker_tmp.replace(marker)
            marker_backup.unlink(missing_ok=True)
        elif marker_backup.exists():
            if marker.exists():
                marker_backup.unlink(missing_ok=True)
            else:
                marker_backup.replace(marker)
        shutil.rmtree(staging, ignore_errors=True)
        shutil.copytree(out, staging, copy_function=shutil.copyfile,
                        ignore=shutil.ignore_patterns(".horizon-prepare.lock"))
        if not (staging / "horizon-resources.json").is_file():
            raise RuntimeError("В подготовленных ресурсах отсутствует horizon-resources.json")
        current = SHARED / "current-version.txt"
        current_tmp = SHARED / "current-version.txt.part"
        marker_tmp.write_text(actual_commit + "\\n", encoding="utf-8")
        old_moved = False
        old_marker_moved = False
        try:
            if target.exists():
                target.rename(backup)
                old_moved = True
            if marker.exists():
                marker.rename(marker_backup)
                old_marker_moved = True
            staging.rename(target)
            marker_tmp.replace(marker)
            current_tmp.write_text(version_id + "\\n", encoding="utf-8")
            current_tmp.replace(current)
        except Exception:
            if target.exists():
                shutil.rmtree(target, ignore_errors=True)
            if marker.exists():
                marker.unlink(missing_ok=True)
            if old_moved and backup.exists():
                backup.rename(target)
            if old_marker_moved and marker_backup.exists():
                marker_backup.replace(marker)
            raise
        shutil.rmtree(backup, ignore_errors=True)
        marker_backup.unlink(missing_ok=True)
        marker_tmp.unlink(missing_ok=True)
        if args.zip:
            archive = SHARED / f"Horizon-{actual_commit}.zip"
            print(f"Создаю архив {archive} ...")
            with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as z:
                for file in sorted(target.rglob("*")):
                    if file.is_file() and file.name != ".horizon-prepare.lock":
                        z.write(file, (Path(version_id) / file.relative_to(target)).as_posix())
                z.writestr((Path(version_id) / "tnlom-horizon-commit.txt").as_posix(),
                           actual_commit + "\\n")
            print(f"Архив готов: {archive} ({archive.stat().st_size} байт)")
        print("Готово. Открой Horizon и нажми «Играть».")
    finally:
        if wake_locked and shutil.which("termux-wake-unlock"):
            try:
                run("termux-wake-unlock")
            except Exception:
                pass


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as e:
        sys.exit(f"\nОшибка на шаге: {e.cmd[0]} (код {e.returncode}). Пришли вывод выше.")
