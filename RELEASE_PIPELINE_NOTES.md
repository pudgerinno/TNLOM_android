# Release pipeline notes

## Android APK

- Workflow: `.github/workflows/android.yml`
- Horizon pin: `horizon-ref.txt`
- Android patch set: `patches/`
- Build target: `arm64-v8a`
- APK runtime: bundled Java 25 ARM64 runtime

The workflow resolves an exact Horizon commit, applies the patch set, verifies the pinned winit version, builds the native library with cargo-ndk, bundles the Java runtime and native Java launcher helper, then verifies and publishes the APK artifact. A commit is considered supported only after the actual build succeeds.

## On-device resource preparation

- Script: `phone/prepare_on_phone.py`
- Android entry point: `BuildProbeActivity.prepareResourcesLocally()`
- Packaged toolchain: release asset `toolchain-aarch64.tar.gz`
- Minecraft version: the exact `minecraft.version` in the selected Horizon commit's `research-lock.json`

The APK build embeds `phone/prepare_on_phone.py` and the exact Horizon commit in its assets. The launcher passes the user into the resource preparation screen. On first run the app installs the toolchain package, then runs the preparer in app-private storage. It uses a matching local Minecraft installation when available; otherwise it obtains the exact client/server JAR, version metadata, libraries and asset objects from Mojang's official download endpoints and verifies hashes and advertised sizes.

The resulting `horizon-resources.json` folder is installed under `/sdcard/Horizon/<minecraft-version>` only after successful preparation. The script does not upload game files or publish them as GitHub release assets. No private repository, personal access token, Actions secret or repository variable is part of this flow.

## Toolchain package

Workflow: `.github/workflows/toolchain.yml`

The package contains the Termux ARM64 runtime needed by the local preparer: Rust/Cargo, clang/linker, Git, Python, termux-exec and a full Java 25 JDK (both `java` and `javac`). The package workflow validates the required executables, creates a SHA-256 sidecar and updates the GitHub release named `toolchain`. The app verifies the sidecar before extracting the package.

The package is triggered by changes to its workflow or the resource preparer on `main`, and can also be run manually.

## Important boundaries

- Resource generation takes place on the owner's device; official Minecraft data is not redistributed by this repository.
- The in-app Rust/Cargo Builder remains a generic Cargo shared-library builder. It does not claim that arbitrary `.so` files are valid Horizon mods or package them as `.hmod`.
- A green GitHub APK build proves compilation and APK packaging, not runtime compatibility on every Android device. Validate graphics, touch/gamepad input and resource preparation on a real ARM64 phone.

## Android 26.4.1 validation

The Android adapter is pinned to Horizon commit c79112827764d3f24d0cad6f8c599ddd94981b5c, whose research lock pins Minecraft Java 26.4.1 and Java 25. The adapter patch is applied with Git three-way merge because the upstream touch-control files changed after the original Android patch base.
