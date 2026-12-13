#!/usr/bin/env python3
"""Готовит ресурсы Horizon прямо на телефоне, в Termux. ПК не нужен.

Нужна твоя копия Minecraft 26.3: установи и один раз запусти эту версию в лаунчере
на телефоне (FCL, Pojav, Zalith) со своим аккаунтом Microsoft.

  termux-setup-storage
  pkg install -y python
  python /sdcard/Download/prepare_on_phone.py [путь к папке .minecraft]
"""
import hashlib
import json
import os
import shutil
import subprocess
import sys
import urllib.request
from pathlib import Path

MC = "26.3"
COMMIT = "d9d51e873915f3897c870f2ef2ea2e9e025f2ce1"  # тот же, что у APK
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


def find_minecraft(client_sha1):
    """Папка .minecraft с настоящим client.jar нужной версии."""
    if len(sys.argv) > 1:
        candidates = [Path(sys.argv[1])]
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
        jar = mc / "versions" / MC / f"{MC}.jar"
        try:
            if jar.is_file() and sha1(jar) == client_sha1 and (mc / "assets" / "indexes").is_dir():
                return mc
        except OSError:
            pass
    sys.exit(
        f"Не нашёл .minecraft с версией {MC}. Если лаунчер хранит игру в Android/data, "
        "Termux туда не пустят: скопируй папку .minecraft файловым менеджером в /sdcard/Download/ "
        "и запусти скрипт снова (или передай путь аргументом)."
    )


def main():
    if "com.termux" not in os.environ.get("PREFIX", ""):
        sys.exit("Этот скрипт запускается только в Termux на телефоне.")
    run("pkg", "install", "-y", "git", "rust", "openjdk-25")

    WORK.mkdir(exist_ok=True)
    if not (SRC / ".git").is_dir():
        run("git", "clone", "--filter=blob:none", REPO, SRC)
    run("git", "-C", SRC, "checkout", "-f", COMMIT)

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

    lock = json.loads((SRC / "research-lock.json").read_text())["minecraft"]
    mc_dir = find_minecraft(lock["client_sha1"])
    print("Minecraft:", mc_dir)

    # Официальный JSON версии, server.jar и библиотеки берутся с серверов Mojang.
    version = WORK / f"{MC}.json"
    manifest_sha = lock["manifest_sha1"]
    fetch(f"https://piston-meta.mojang.com/v1/packages/{manifest_sha}/{MC}.json", version, manifest_sha)
    meta = json.loads(version.read_text())
    server = WORK / "server.jar"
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

    out = WORK / MC
    run(SRC / "target/release/horizon-prepare", "--prepare", "--root", SRC,
        "--minecraft-dir", mc_dir, "--version-json", version,
        "--client-jar", mc_dir / "versions" / MC / f"{MC}.jar",
        "--libraries-dir", libraries, "--assets-dir", mc_dir / "assets",
        "--server-jar", server, "--output", out, cwd=SRC, env=env)

    print("Копирую в /sdcard/Horizon ...")
    target = SHARED / MC
    shutil.rmtree(target, ignore_errors=True)
    # copyfile: на общей памяти Android нельзя менять права файлов
    shutil.copytree(out, target, copy_function=shutil.copyfile,
                    ignore=shutil.ignore_patterns(".horizon-prepare.lock"))
    run("termux-wake-unlock")
    print("Готово. Открой Horizon и нажми «Играть».")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as e:
        sys.exit(f"\nОшибка на шаге: {e.cmd[0]} (код {e.returncode}). Пришли вывод выше.")
