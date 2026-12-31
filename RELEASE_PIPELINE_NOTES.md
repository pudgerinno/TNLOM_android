# Release pipeline notes

## Horizon-specific resource preparation

- Workflow: `.github/workflows/prepare-resources.yml`
- Horizon version catalog: GitHub Releases in `pudgerinno/TNLOM-horizon-mirror`
- Resource preparation: `ci/prepare_resources.py`
- Private Minecraft data: `VANILLA_DATA_REPO` + `VANILLA_DATA_TOKEN`

The default Horizon commit is stored in the repository-root `horizon-ref.txt` and is shared by the APK and resource workflows. Leave `horizon_version` blank to use that exact pinned commit, or provide a mirror release tag / commit hash to override it. CI checks out the exact upstream Horizon commit and probes available official Minecraft release versions from newest to oldest.
 It attempts to build `horizon-prepare` and prepare resources against each Minecraft version present in the private dataset. The first successful preparation is the automatically selected compatible resource set. No Minecraft version or resource schema is hard-coded.

The published release is tagged `resources-horizon-<full Horizon commit>`. Its `manifest.json` binds the archive name, SHA-256, byte size, exact Horizon commit, automatically detected Minecraft version, and resource schema. Android derives the Horizon commit from the APK's bundled `horizon_version.txt`, downloads only the matching resource release, validates the manifest and SHA-256, then installs the detected Minecraft resource folder. The Minecraft version remains internal metadata; users do not choose it.

## Required setup

1. Private repository containing owner-provided Minecraft files with `versions/<version>/<version>.jar`, `assets/indexes/`, and `assets/objects/`.
2. Repository variable `VANILLA_DATA_REPO` (`OWNER/PRIVATE_REPO`).
3. Repository secret `VANILLA_DATA_TOKEN`, a fine-grained token with **Contents: Read-only** access to that repository. The workflow fails early with a clear message if either setting is missing.

Only publish game resources where the applicable game-data license permits redistribution. Android downloads public GitHub Release assets.

## Android builds

`.github/workflows/android.yml` accepts a Horizon mirror release tag or commit hash, checks out the matching upstream source, applies the Android patch, and bundles the Java 25 ARM64 runtime. Patch compatibility remains enforced by `git apply --check` and the winit lockfile check. The Android JRE/runtime pipeline is unchanged.
