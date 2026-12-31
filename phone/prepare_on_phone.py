#!/usr/bin/env python3
"""Prepare the newest Minecraft resource set compatible with a selected Horizon build on Android/Termux.

The user selects Horizon only. Minecraft candidates are probed newest-first against
locally installed, Mojang-checksummed client JARs. The first successful preparation
is installed and optionally archived as Horizon-<full-commit>.zip.
"""
import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from pathlib import Path

MOJANG_MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
MIRROR_API = "https://api.github.com/repos/pudgerinno/TNLOM-horizon-mirror/releases?per_page=40"
REPO = "https://github.com/horizon-rust/horizon"
WORK = Path.home() / "horizon-phone"
SRC = WORK / "horizon"
SHARED = Path("/sdcard/Horizon")


def run(*cmd, **kw):
    print("$", " ".join(map(str, cmd)), flush=True)
    subprocess.run([str(c) for c in cmd], check=True, **kw)


def sha1(path):
    h = hashlib.sha1()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch(url, path, digest):
    path = Path(path)
    if path.is_file() and sha1(path) == digest:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    part = path.with_name(path.name + ".part")
    with urllib.request.urlopen(url, timeout=120) as r, open(part, "wb") as f:
        shutil.copyfileobj(r, f)
    if sha1(part) != digest:
        part.unlink(missing_ok=True)
        raise RuntimeError(f"Не сошлась контрольная сумма: {url}")
    part.replace(path)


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
    fetch(server_meta["url"], server, server_meta["sha1"])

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
        fetch(artifact["url"], libraries / artifact["path"], artifact["sha1"])
    print()

    out = WORK / "prepared" / version_id
    shutil.rmtree(out, ignore_errors=True)
    run(SRC / "target/release/horizon-prepare", "--prepare", "--root", SRC,
        "--minecraft-dir", mc_dir, "--version-json", version_json,
        "--client-jar", mc_dir / "versions" / version_id / f"{version_id}.jar",
        "--libraries-dir", libraries, "--assets-dir", mc_dir / "assets",
        "--server-jar", server, "--output", out, cwd=SRC, env=env)
    metadata_path = out / "horizon-resources.json"
    if not metadata_path.is_file():
        raise RuntimeError(f"Horizon не создал horizon-resources.json для Minecraft {version_id}")
    resource_meta = json.loads(metadata_path.read_text(encoding="utf-8"))
    schema = resource_meta.get("schema")
    if not isinstance(schema, int) or schema <= 0:
        raise RuntimeError(f"У ресурсов Minecraft {version_id} отсутствует корректная schema")
    return version_id, out, schema


def main():
    if "com.termux" not in os.environ.get("PREFIX", ""):
        sys.exit("Этот скрипт запускается только в Termux на телефоне.")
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
    if not (SRC / ".git").is_dir():
        run("git", "clone", "--filter=blob:none", REPO, SRC)
    run("git", "-C", SRC, "checkout", "-f", commit_ref)
    actual_commit = subprocess.check_output(["git", "-C", str(SRC), "rev-parse", "HEAD"], text=True).strip()
    print("Horizon:", args.horizon_ref or "latest", actual_commit)

    # На Android блокировка файлов в std может быть не реализована: тогда работаем без неё.
    lib = SRC / "crates/horizon-prepare/src/lib.rs"
    source = lib.read_text()
    old = "Err(fs::TryLockError::Error(e)) => return Err(error(e)),"
    if old not in source:
        sys.exit("Исходники Horizon не те, что ожидались.")
    lib.write_text(source.replace(
        old,
        "Err(fs::TryLockError::Error(e)) if e.kind() == std::io::ErrorKind::Unsupported => {}\n        " + old,
    ))

    mc_dirs = minecraft_dirs(args.minecraft_dir)
    print("Проверяю Minecraft release-версии от новых к старым; выбор версии вручную не требуется.")
    run("pkg", "install", "-y", "git", "rust", "openjdk-25")
    run("termux-wake-lock")
    env = dict(os.environ, RUSTFLAGS="", HORIZON_PREPARE_JOBS="1",
               JAVA_HOME=f"{os.environ['PREFIX']}/lib/jvm/java-25-openjdk")
    if not Path(env["JAVA_HOME"]).is_dir():
        del env["JAVA_HOME"]
    try:
        run("cargo", "build", "--release", "-p", "horizon-prepare", cwd=SRC, env=env)
        libraries = WORK / "libraries"
        selected = None
        for entry in releases:
            version_id = entry.get("id", "")
            if not version_id:
                continue
            print(f"\nПроверяю совместимость Minecraft {version_id} + Horizon {actual_commit}")
            try:
                selected = prepare_candidate(entry, mc_dirs, libraries, env)
            except (subprocess.CalledProcessError, RuntimeError, OSError, ValueError, KeyError) as error:
                print(f"Minecraft {version_id} не подошёл: {error}")
                selected = None
            if selected:
                break
        if not selected:
            sys.exit("Не удалось подготовить ресурсы: нет локальной версии Minecraft, совместимой с выбранным Horizon.")

        version_id, out, schema = selected
        print(f"Выбрана совместимая версия Minecraft {version_id}; resource schema={schema}.")
        print("Копирую в /sdcard/Horizon ...")
        SHARED.mkdir(parents=True, exist_ok=True)
        target = SHARED / version_id
        shutil.rmtree(target, ignore_errors=True)
        shutil.copytree(out, target, copy_function=shutil.copyfile,
                        ignore=shutil.ignore_patterns(".horizon-prepare.lock"))
        with open(SHARED / "current-version.txt", "w", encoding="utf-8") as f:
            f.write(version_id)
        if args.zip:
            archive = SHARED / f"Horizon-{actual_commit}.zip"
            print(f"Создаю архив {archive} ...")
            with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as z:
                for file in sorted(target.rglob("*")):
                    if file.is_file() and file.name != ".horizon-prepare.lock":
                        z.write(file, (Path(version_id) / file.relative_to(target)).as_posix())
            print(f"Архив готов: {archive} ({archive.stat().st_size} байт)")
        print("Готово. Открой Horizon и нажми «Играть».")
    finally:
        try:
            run("termux-wake-unlock")
        except Exception:
            pass


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as e:
        sys.exit(f"\nОшибка на шаге: {e.cmd[0]} (код {e.returncode}). Пришли вывод выше.")
