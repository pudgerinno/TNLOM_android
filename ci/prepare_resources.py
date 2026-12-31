#!/usr/bin/env python3
"""Prepare Horizon resources in GitHub Actions from a private, owner-supplied .minecraft dataset."""
import argparse, hashlib, json, os, shutil, subprocess, sys, zipfile
from pathlib import Path

REPO = "https://github.com/horizon-rust/horizon"
MOJANG_MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"

def run(*cmd, cwd=None, env=None):
    print("+", " ".join(map(str, cmd)), flush=True)
    subprocess.run([str(x) for x in cmd], cwd=cwd, env=env, check=True)

def sha1(path):
    h = hashlib.sha1()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1024 * 1024), b""):
            h.update(b)
    return h.hexdigest()

def fetch(url, path, digest):
    path = Path(path)
    if path.is_file() and sha1(path) == digest:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".part")
    import urllib.request
    with urllib.request.urlopen(url, timeout=120) as r, tmp.open("wb") as f:
        shutil.copyfileobj(r, f)
    if sha1(tmp) != digest:
        tmp.unlink(missing_ok=True)
        raise SystemExit(f"SHA-1 mismatch while downloading {url}")
    tmp.replace(path)

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", required=True, help="Minecraft version selected automatically by compatibility probe")
    ap.add_argument("--horizon-commit", required=True, help="Full Horizon source commit")
    ap.add_argument("--minecraft-dir", required=True)
    ap.add_argument("--horizon-dir", default="work/horizon")
    ap.add_argument("--output-dir", default="dist")
    args = ap.parse_args()

    horizon = Path(args.horizon_dir).resolve()
    mc_dir = Path(args.minecraft_dir).resolve()
    version = args.version
    # Resolve metadata from Mojang's current official manifest. Horizon's own
    # pinned commit is deliberately not used as a Minecraft-version allowlist:
    # actual compatibility is tested by building and running horizon-prepare.
    import urllib.request
    with urllib.request.urlopen(MOJANG_MANIFEST, timeout=60) as response:
        manifest = json.load(response)
    entry = next((item for item in manifest.get("versions", [])
                  if item.get("id") == version), None)
    if entry is None:
        raise SystemExit(f"Minecraft version {version!r} is absent from the official Mojang manifest")

    client = mc_dir / "versions" / version / f"{version}.jar"
    assets = mc_dir / "assets"
    if not client.is_file():
        raise SystemExit(f"Private dataset is missing the client jar: {client}")
    if not (assets / "indexes").is_dir() or not (assets / "objects").is_dir():
        raise SystemExit(f"Private dataset must contain assets/indexes and assets/objects: {assets}")

    work = Path("work").resolve()
    work.mkdir(exist_ok=True)
    version_json = work / f"{version}.json"
    fetch(entry["url"], version_json, entry["sha1"])
    meta = json.loads(version_json.read_text(encoding="utf-8"))
    client_meta = meta.get("downloads", {}).get("client")
    if not client_meta or sha1(client) != client_meta["sha1"]:
        raise SystemExit(f"Client JAR SHA-1 mismatch or missing Mojang client metadata: {client}")
    server_meta = meta.get("downloads", {}).get("server")
    if not server_meta:
        raise SystemExit(f"Mojang metadata for {version} has no server jar")
    server = work / "server.jar"
    fetch(server_meta["url"], server, server_meta["sha1"])

    libraries = work / "libraries"
    wanted = []
    for item in meta.get("libraries", []):
        rules = item.get("rules")
        allowed = not rules
        for rule in rules or []:
            os_rule = rule.get("os", {}).get("name")
            if os_rule in (None, "linux"):
                allowed = rule["action"] == "allow"
        artifact = item.get("downloads", {}).get("artifact")
        if allowed and artifact:
            wanted.append(artifact)
    for i, artifact in enumerate(wanted, 1):
        print(f"Libraries {i}/{len(wanted)}", flush=True)
        fetch(artifact["url"], libraries / artifact["path"], artifact["sha1"])

    env = dict(os.environ)
    env["HORIZON_PREPARE_JOBS"] = os.environ.get("HORIZON_PREPARE_JOBS", "2")
    run("cargo", "build", "--release", "-p", "horizon-prepare", cwd=horizon, env=env)

    output = Path(args.output_dir).resolve() / version
    shutil.rmtree(output, ignore_errors=True)
    run(horizon / "target/release/horizon-prepare", "--prepare", "--root", horizon,
        "--minecraft-dir", mc_dir, "--version-json", version_json,
        "--client-jar", client, "--libraries-dir", libraries,
        "--assets-dir", assets, "--server-jar", server, "--output", output,
        cwd=horizon, env=env)

    resource_meta_path = output / "horizon-resources.json"
    if not resource_meta_path.is_file():
        raise SystemExit(f"Horizon did not create required resource metadata: {resource_meta_path}")
    resource_meta = json.loads(resource_meta_path.read_text(encoding="utf-8"))
    resource_schema = resource_meta.get("schema")
    if not isinstance(resource_schema, int) or resource_schema <= 0:
        raise SystemExit("Generated horizon-resources.json has no valid resource schema")

    # Keep version folder at ZIP root, matching the Android launcher's resource layout.
    # The archive identity is Horizon's full commit, never the detected game version.
    archive = Path(args.output_dir).resolve() / f"Horizon-{args.horizon_commit}.zip"
    archive.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for file in sorted(output.rglob("*")):
            if file.is_file() and file.name != ".horizon-prepare.lock":
                z.write(file, (Path(version) / file.relative_to(output)).as_posix())
    hasher = hashlib.sha256()
    with archive.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            hasher.update(block)
    digest = hasher.hexdigest()
    manifest = {
        "schema": 2, "horizon_commit": args.horizon_commit,
        "minecraft_version": version, "file": archive.name,
        "size": archive.stat().st_size, "sha256": digest,
        "resource_schema": resource_schema,
        "prepared_by": "GitHub Actions from repository owner's private Minecraft dataset"
    }
    (archive.parent / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (archive.parent / "SHA256SUMS").write_text(
        f"{digest}  {archive.name}\n", encoding="utf-8")
    print(f"Created {archive} ({archive.stat().st_size} bytes), SHA-256 {digest}")

if __name__ == "__main__":
    main()
