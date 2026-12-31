#!/usr/bin/env python3
"""Готовит ресурсы Horizon прямо на телефоне, в Termux. ПК не нужен.

Нужна твоя копия выбранной версии Minecraft: установи и один раз запусти её
в лаунчере на телефоне (FCL, Pojav, Zalith) со своим аккаунтом Microsoft.
Без --version используется последняя release-версия из официального Mojang manifest.

  termux-setup-storage
  pkg install -y python
  python /sdcard/Download/prepare_on_phone.py [--version VERSION] [путь к .minecraft] [--zip]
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
    if path.is_file() and sha1(path) == digest:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    part = path.with_name(path.name + ".part")
    with urllib.request.urlopen(url, timeout=60) as r, open(part, "wb") as f:
        shutil.copyfileobj(r, f)
    if sha1(part) != digest:
        sys.exit(f"Не сошлась контрольная сумма: {url}")
    part.replace(path)


def find_minecraft(version, client_sha1, supplied_path=None):
    """Папка .minecraft с настоящим client.jar выбранной версии."""
    if supplied_path:
        candidates = [Path(supplied_path)]
    else:
        candidates = [Path(p) for p in (
            "/sdcard/FCL/.minecraft",
            "/sdcard/games/PojavLauncher/.minecraft",
            "/sdcard/Android/data/net.kdt.pojavlaunch/files/.minecraft",
            "/sdcard/Android/data/com.movtery.zalithlauncher/files/.minecraft",
            "/sdcard/Download/.minecraft",
            "/sdcard/Horizon/.minecraft",
        )]
    for mc in candidates:
        jar = mc / "versions" / version / f"{version}.jar"
        try:
            if jar.is_file() and sha1(jar) == client_sha1 and (mc / "assets" / "indexes").is_dir():
                return mc
        except OSError:
            pass
    sys.exit(
        f"Не нашёл .minecraft с версией {version}. Если лаунчер хранит игру в Android/data, "
        "Termux туда не пустят: скопируй папку .minecraft файловым менеджером в /sdcard/Download/ "
        "и запусти скрипт снова (или передай путь аргументом)."
    )


def main():
    if "com.termux" not in os.environ.get("PREFIX", ""):
        sys.exit("Этот скрипт запускается только в Termux на телефоне.")
    run("pkg", "install", "-y", "git", "rust", "openjdk-25")

    parser = argparse.ArgumentParser()
    parser.add_argument("--version", help="Minecraft version ID from Mojang manifest (auto-detected when omitted)")
    parser.add_argument("--horizon-ref", help="Horizon mirror release tag or full source commit (latest mirror release when omitted)")
    parser.add_argument("--zip", action="store_true", help="also create Horizon-VERSION.zip")
    parser.add_argument("minecraft_dir", nargs="?", help="path to the .minecraft directory")
    args = parser.parse_args()

    with urllib.request.urlopen(MOJANG_MANIFEST, timeout=60) as response:
        manifest = json.load(response)
    releases = [item for item in manifest.get("versions", []) if item.get("type") == "release"]
    if not releases:
        sys.exit("Официальный Mojang manifest не содержит release-версий.")
    version_entry = next((item for item in releases if item["id"] == args.version), None) if args.version else releases[0]
    if args.version and version_entry is None:
        sys.exit(f"Версия {args.version} отсутствует в официальном Mojang manifest.")
    version_id = version_entry["id"]
    version_json = WORK / f"{version_id}.json"
    fetch(version_entry["url"], version_json, version_entry["sha1"])
    meta = json.loads(version_json.read_text(encoding="utf-8"))
    client_meta = meta.get("downloads", {}).get("client")
    if not client_meta:
        sys.exit(f"В метаданных Mojang нет client JAR для {version_id}.")

    WORK.mkdir(exist_ok=True)
    horizon_ref = args.horizon_ref
    if not horizon_ref:
        request = urllib.request.Request(MIRROR_API, headers={"User-Agent": "TNLOM-Android"})
        with urllib.request.urlopen(request, timeout=30) as response:
            releases = json.load(response)
        if not releases:
            sys.exit("В TNLOM-horizon-mirror пока нет релизов Horizon.")
        horizon_ref = releases[0].get("tag_name", "")
    if not horizon_ref or not all(c.isalnum() or c in "._+-" for c in horizon_ref):
        sys.exit("Некорректный --horizon-ref")
    if len(horizon_ref) in range(7, 41) and all(c in "0123456789abcdefABCDEF" for c in horizon_ref):
        commit_ref = horizon_ref
    else:
        base = horizon_ref.rsplit("-mirror.", 1)[0]
        commit_ref = base.rsplit("-", 1)[-1]
        if not (7 <= len(commit_ref) <= 40 and all(c in "0123456789abcdefABCDEF" for c in commit_ref)):
            sys.exit(f"В теге {horizon_ref} не найден hash коммита Horizon")
    if not (SRC / ".git").is_dir():
        run("git", "clone", "--filter=blob:none", REPO, SRC)
    run("git", "-C", SRC, "checkout", "-f", commit_ref)
    actual_commit = subprocess.check_output(["git", "-C", str(SRC), "rev-parse", "HEAD"], text=True).strip()
    print("Horizon:", horizon_ref, actual_commit)

    # На Android блокировка файлов в std может быть не реализована: тогда работаем без неё.
    lib = SRC / "crates/horizon-prepare/src/lib.rs"
    text = lib.read_text()
    old = "Err(fs::TryLockError::Error(e)) => return Err(error(e)),"
    if old not in text:
        sys.exit("Исходники Horizon не те, что ожидались.")
    lib.write_text(text.replace(
        old,
        "Err(fs::TryLockError::Error(e)) if e.kind() == std::io::ErrorKind::Unsupported => {}\n        " + old,
    ))

    mc_dir = find_minecraft(version_id, client_meta["sha1"], args.minecraft_dir)
    print("Minecraft:", version_id, mc_dir)

    # Server JAR and libraries are fetched and SHA-1 checked against Mojang metadata.
    server = WORK / f"server-{version_id}.jar"
    fetch(meta["downloads"]["server"]["url"], server, meta["downloads"]["server"]["sha1"])

    libraries = WORK / "libraries"
    wanted = []
    for item in meta["libraries"]:
        rules = item.get("rules")
        allowed = not rules
        for rule in rules or []:
            if rule.get("os", {}).get("name") in (None, "linux"):
                allowed = rule["action"] == "allow"
        artifact = item.get("downloads", {}).get("artifact")
        if allowed and artifact:
            wanted.append(artifact)
    for i, artifact in enumerate(wanted, 1):
        print(f"\rБиблиотеки {i}/{len(wanted)}", end="", flush=True)
        fetch(artifact["url"], libraries / artifact["path"], artifact["sha1"])
    print()

    run("termux-wake-lock")
    env = dict(os.environ, RUSTFLAGS="", HORIZON_PREPARE_JOBS="1",
               JAVA_HOME=f"{os.environ['PREFIX']}/lib/jvm/java-25-openjdk")
    if not Path(env["JAVA_HOME"]).is_dir():
        del env["JAVA_HOME"]  # тогда horizon-prepare найдёт java в PATH
    run("cargo", "build", "--release", "-p", "horizon-prepare", cwd=SRC, env=env)

    out = WORK / version_id
    run(SRC / "target/release/horizon-prepare", "--prepare", "--root", SRC,
        "--minecraft-dir", mc_dir, "--version-json", version_json,
        "--client-jar", mc_dir / "versions" / version_id / f"{version_id}.jar",
        "--libraries-dir", libraries, "--assets-dir", mc_dir / "assets",
        "--server-jar", server, "--output", out, cwd=SRC, env=env)

    print("Копирую в /sdcard/Horizon ...")
    target = SHARED / version_id
    shutil.rmtree(target, ignore_errors=True)
    # copyfile: на общей памяти Android нельзя менять права файлов
    shutil.copytree(out, target, copy_function=shutil.copyfile,
                    ignore=shutil.ignore_patterns(".horizon-prepare.lock"))
    if args.zip:
        archive = SHARED / f"Horizon-{actual_commit}.zip"
        print(f"Создаю архив {archive} ...")
        with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as z:
            for file in sorted(target.rglob("*")):
                if file.is_file() and file.name != ".horizon-prepare.lock":
                    z.write(file, (Path(version_id) / file.relative_to(target)).as_posix())
        print(f"Архив готов: {archive} ({archive.stat().st_size} байт)")
    run("termux-wake-unlock")
    print("Готово. Открой Horizon и нажми «Играть».")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as e:
        sys.exit(f"\nОшибка на шаге: {e.cmd[0]} (код {e.returncode}). Пришли вывод выше.")
