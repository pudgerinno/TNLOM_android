# Release pipeline notes

## Resource preparation in GitHub Actions

- Workflow: `.github/workflows/prepare-resources.yml`
- CI entry point: `ci/prepare_resources.py`
- Minecraft version catalog: official Mojang `version_manifest_v2.json` (fetched on each run)
- Required repository variable: `VANILLA_DATA_REPO` (`OWNER/PRIVATE_REPO`)
- Required repository secret: `VANILLA_DATA_TOKEN` (read-only access to that private repository)
- Private dataset layout: `.minecraft` root with `versions/<version>/<version>.jar`, `assets/indexes/`, and `assets/objects/`.

The workflow resolves versions from Mojang's official manifest. `all` selects every official release version for which the private dataset contains a client JAR; an explicit comma-separated list may select any version present in the manifest and dataset. There is no project-side Minecraft version allowlist and no `research-lock.json` version gate.

For each selected version, the CI script fetches that version's metadata using the manifest URL and SHA-1, verifies the private client JAR against Mojang's `downloads.client.sha1`, then verifies the server JAR and each downloaded library against their Mojang SHA-1 values. It builds the pinned Horizon checkout and runs `horizon-prepare` for the selected version. The pinned Horizon commit is tested separately: a version is considered compatible only if the actual build and prepare invocation succeeds. The Horizon commit does not restrict which Minecraft versions are discovered or selected in advance.

Each successful version produces `Horizon-<version>.zip`, a SHA-256 manifest and checksum file, then publishes a separate GitHub Release tagged `resources-<version>`. The release asset layout remains compatible with `android/.../Resources.java`.

## Required setup

1. Create a private repository containing the owner's own Minecraft files. Include `versions/<version>/<version>.jar` and `assets/indexes/`, `assets/objects/`.
2. Add repository variable `VANILLA_DATA_REPO` with `OWNER/PRIVATE_REPO`.
3. Add repository secret `VANILLA_DATA_TOKEN`, a fine-grained PAT with read-only access to that private repository.
4. Do not add game files to the public TNLOM repository.

## Notes

The `all` selection is limited to official release versions actually present in the private dataset, not every historical version in Mojang's catalog. Versions that fail the pinned preparer's real build/prepare compatibility check fail their own matrix job. ZIPs contain prepared resources, so publish them only where the applicable game-data license permits distribution. If Releases are private, Android download authentication must also be added; the current launcher downloader expects public GitHub Release assets.
