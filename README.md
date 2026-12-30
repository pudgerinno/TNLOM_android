# Horizon для Android — TNLOM

Android-лаунчер для неофициальной сборки Horizon (Rust + wgpu/Vulkan). Проект включает Java-приложение, Android-патчи к исходникам Horizon и GitHub Actions workflow для сборки APK.

## Текущее состояние (по исходникам этого архива)

- APK Horizon собирается в GitHub Actions на Linux: workflow скачивает исходники `horizon-rust/horizon`, выбирает commit/tag, применяет Android-патчи, собирает `horizon-android` для `arm64-v8a` и упаковывает APK через Gradle.
- В приложении есть список релизов зеркала и открытие workflow GitHub Actions.
- На устройстве есть только экспериментальный Rust toolchain probe: он скачивает Termux toolchain, запускает `rustc`, компилирует тестовую `cdylib` и загружает её. Это **не** сборка Horizon и пока **не** полноценная сборка модов.
- `phone/prepare_on_phone.py` подготавливает игровые ресурсы для закреплённой версии Minecraft 26.3 через Termux. Это отдельный процесс от сборки APK.
- Патчи Android подготовлены для ограниченного набора коммитов. Для остальных workflow проверяет `git apply --check` и останавливается, если патч несовместим.

## Сборка APK через GitHub Actions

1. Отправь проект в свой GitHub-репозиторий.
2. Открой Actions → `android-apk` → Run workflow.
3. В `horizon_version` укажи тег из TNLOM-horizon-mirror или полный/короткий commit Horizon. Пустое значение использует закреплённый commit.
4. Скачай артефакт `horizon-debug-apk`.

Workflow намеренно не пытается автоматически «подогнать» патч к произвольному исходному коду: успешное применение патча — только первый шаг, после него компилятор ещё должен подтвердить совместимость.

## Ресурсы игры

Horizon не содержит игровые файлы Mojang. Для запуска используй собственную легальную копию игры и подготовленные ресурсы. Текущий код приложения и скрипт подготовки в этом архиве ориентированы на Minecraft 26.3; поддержка всех версий Horizon не означает автоматическую поддержку всех форматов игровых ресурсов.

## План локальной сборки

См. [`docs/ON_DEVICE_BUILD_AUDIT.md`](docs/ON_DEVICE_BUILD_AUDIT.md). Полная локальная сборка Horizon требует не только Rust: нужны исходники, Cargo registry/cache, Rust target и `rust-src`, Android NDK/linker, packaging/signing tools, обработка build scripts и устойчивое фоновое выполнение. `BuildProbeActivity` содержит Cargo Builder MVP. Полная локальная сборка Horizon APK и интеграция с форматом модов ещё не реализованы.
