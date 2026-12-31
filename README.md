# Horizon для Android — TNLOM

Android-лаунчер для неофициальной сборки Horizon (Rust + wgpu/Vulkan). Проект включает Java-приложение, Android-патчи к исходникам Horizon и GitHub Actions workflow для сборки APK.

## Текущее состояние (по исходникам этого архива)

- APK Horizon собирается в GitHub Actions на Linux: workflow скачивает исходники `horizon-rust/horizon`, выбирает commit/tag, применяет Android-патчи, собирает `horizon-android` для `arm64-v8a` и упаковывает APK через Gradle.
- В приложении есть отдельный выбор только версии Horizon: список релизов загружается из TNLOM-horizon-mirror, выбранный тег сохраняется, копируется в буфер и используется при запуске workflow сборки APK. Версия Minecraft этим экраном не меняется.
- На устройстве есть только экспериментальный Rust toolchain probe: он скачивает Termux toolchain, запускает `rustc`, компилирует тестовую `cdylib` и загружает её. Это **не** сборка Horizon и пока **не** полноценная сборка модов.
- `phone/prepare_on_phone.py` подготавливает ресурсы для выбранной версии из официального Mojang manifest (по умолчанию — последняя release-версия). Команда `--zip` дополнительно создаёт `Horizon-<version>.zip` в `/sdcard/Horizon`.
- Отдельный workflow `publish-game-resources` принимает прямую HTTPS-ссылку на такой архив, проверяет ZIP и публикует его вместе с SHA-256 и `manifest.json` в GitHub Release `resources-<версия-Minecraft>`.
- Android Launcher показывает кнопку «Скачать ресурсы»: он скачивает manifest и ZIP, сверяет размер и SHA-256, безопасно распаковывает архив во временную папку и только затем заменяет установленные ресурсы.
- Совместимость Android-патча с выбранным commit Horizon проверяется отдельно при сборке APK. Это не ограничивает список версий Minecraft: ресурсы для каждой Minecraft-версии готовятся и проверяются собственным workflow.

## Сборка APK через GitHub Actions

1. Отправь проект в свой GitHub-репозиторий и включи Actions в настройках репозитория.
2. Открой Actions → `android-release` → Run workflow.
3. В `horizon_version` укажи тег из TNLOM-horizon-mirror или полный/короткий commit Horizon. Пустое значение использует закреплённый commit.
4. При необходимости измени `ndk_version` (по умолчанию `26.3.11579264`).
5. Дождись зелёного статуса job `Build and verify Android APK`.
6. Скачай `horizon-android-release-<номер запуска>` из Artifacts. При ручном запуске тот же набор файлов публикуется в GitHub Releases.

При push в `main` workflow собирает и проверяет APK, затем сохраняет артефакт на 30 дней. Ручной `workflow_dispatch` дополнительно публикует GitHub Release. Перед публикацией проверяются целостность APK, подпись debug-сборки, наличие нативной библиотеки Horizon и `jre.zip`; `SHA256SUMS` проверяется повторно.

Workflow намеренно не пытается автоматически «подогнать» патч к произвольному исходному коду: успешное применение патча — только первый шаг, после него компилятор ещё должен подтвердить совместимость.

## Подготовка ресурсов через GitHub Actions

Ресурсы готовятся в GitHub Actions из **владельческого набора игровых файлов в отдельном приватном репозитории**. Список версий берётся при каждом запуске из официального Mojang version manifest. Для `all` выбираются все официальные release-версии, JAR которых присутствует в приватном наборе; также можно передать версии списком через запятую. Для каждой версии проверяются SHA-1 исходного client JAR, метаданных, server JAR и библиотек, затем собирается и запускается закреплённый `horizon-prepare`. Совместимость подтверждается фактической сборкой/подготовкой, а не статическим allowlist или проверкой `research-lock.json`. Успешная версия публикуется отдельным Release `resources-<version>` с `manifest.json` и `Horizon-<version>.zip`.

### Однократная настройка

1. Создай приватный GitHub-репозиторий с собственной копией игровых файлов. В корне должны быть `versions/<version>/<version>.jar` и `assets/indexes/`, `assets/objects/`.
2. В TNLOM Android добавь Repository variable `VANILLA_DATA_REPO` со значением `OWNER/PRIVATE_REPO`.
3. Добавь Repository secret `VANILLA_DATA_TOKEN` — fine-grained PAT с read-only доступом к этому приватному репозиторию.
4. Не добавляй игровые файлы в публичный репозиторий TNLOM Android.

### Запуск

1. Открой **Actions → prepare-and-publish-all-resources → Run workflow**.
2. В `versions` оставь `all` (или укажи версии через запятую).
3. Оставь `publish=true`.
4. В `versions` оставь `all`, чтобы обработать все release-версии из приватного набора, или укажи нужные версии через запятую. Workflow создаст отдельный ZIP и Release для каждой версии, прошедшей реальную проверку preparer.
5. Установи APK и нажми в лаунчере **«Скачать ресурсы»**.

**Проверка совместимости:** закреплённый commit Horizon проверяется отдельно для каждой выбранной версии. Сам commit не сужает список версий из Mojang manifest; неподдерживаемая версия завершится ошибкой на фактической сборке или запуске `horizon-prepare`.

**Лицензия и приватность:** Actions получает игровые файлы из приватного репозитория владельца. Не публикуй подготовленные игровые ZIP публично, если лицензия не разрешает распространение. Для приватных Releases потребуется также изменить способ загрузки в Android Launcher: текущий `Resources.java` скачивает публичные GitHub Releases без авторизации.

## План локальной сборки

См. [`docs/ON_DEVICE_BUILD_AUDIT.md`](docs/ON_DEVICE_BUILD_AUDIT.md). Полная локальная сборка Horizon требует не только Rust: нужны исходники, Cargo registry/cache, Rust target и `rust-src`, Android NDK/linker, packaging/signing tools, обработка build scripts и устойчивое фоновое выполнение. `BuildProbeActivity` содержит Cargo Builder MVP. Полная локальная сборка Horizon APK и интеграция с форматом модов ещё не реализованы.
