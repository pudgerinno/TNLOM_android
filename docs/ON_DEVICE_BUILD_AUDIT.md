# Аудит локальной сборки Horizon и Rust-модов на Android

Аудит выполнен по двум предоставленным архивам: `TNLOM_android-main.zip` и `TNLOM-horizon-mirror-main.zip`. Внешние репозитории и документация использованы только для проверки технических предпосылок; выводы о текущем коде относятся к содержимому архивов.

## 1. Что уже реализовано

### Horizon APK

`.github/workflows/android.yml` выполняет полноценную сборку на GitHub-hosted Ubuntu runner:

1. выбирает закреплённый commit, commit из пользовательского ввода или извлекает commit из тега зеркала;
2. клонирует `horizon-rust/horizon`;
3. выбирает `patches/by-commit/<short>.patch`, если файл существует, иначе `patches/horizon-android.patch`;
4. проверяет `git apply --check`, применяет патч;
5. проверяет закреплённую версию `winit` и применяет три дополнительных патча;
6. устанавливает Android NDK и Rust target `aarch64-linux-android`;
7. собирает `horizon-android` через `cargo ndk`;
8. добавляет JRE 25 и native launcher helper;
9. собирает debug APK через Gradle и публикует artifact.

Это полноценная host-side pipeline, но не on-device pipeline.

### Версии

`Versions.java` загружает GitHub Releases из `pudgerinno/TNLOM-horizon-mirror`, извлекает commit из имени тега и использует кэш. Совместимость Android-патча определяется реальной проверкой `git apply --check` в Android workflow, без статического списка разрешённых коммитов.

Ранее UI вообще не давал открыть workflow для версий вне этого списка. В этой рабочей копии UI изменён: для любого тега, содержащего commit hash, можно запустить проверку совместимости в Actions. Предупреждение честно сообщает, что неподдерживаемый патч остановит сборку. Это расширяет проверяемость версий, но **не** объявляет все версии совместимыми.

### Сборка на телефоне

`BuildProbeActivity.java`:

- скачивает `toolchain-aarch64.tar.gz` из GitHub Release;
- распаковывает Termux toolchain;
- запускает `rustc --version` через Android linker;
- компилирует крошечную тестовую `cdylib`;
- загружает её через `System.load`.

Это тест работоспособности компилятора, а не сборщик Horizon и не сборщик модов. Он не загружает Cargo-проект, не разрешает crate dependencies и не собирает `.hmod`.

`.github/workflows/toolchain.yml` упаковывает Rust/Termux toolchain и `termux-exec`, но в архиве нет отдельного проверенного комплекта для полноценной сборки Horizon: Android NDK, `cargo-ndk`, нужные Rust standard libraries для целевой конфигурации, `rust-src`, `aapt2`, `zipalign`, `apksigner` и orchestrator для сборки и подписи APK.

### Игровые ресурсы

`phone/prepare_on_phone.py` получает версии из официального Mojang manifest (по умолчанию выбирает последнюю release-версию, либо принимает `--version`) и проверяет client JAR по Mojang SHA-1. Commit Horizon остаётся закреплённым отдельно; фактическая совместимость выбранной версии проверяется сборкой и запуском `horizon-prepare`. Это не APK build и не универсальный менеджер версий.

### Horizon Mirror

`mirror.py` проверяет Ed25519-подпись списка релизов и SHA-256 скачиваемых файлов. Фильтр `wanted()` зеркалирует готовые desktop-бинарники Linux/Windows/macOS и исключает launcher/server/SDK/source-файлы. Android APK из этого скрипта не получается; Android build workflow — отдельный путь.

### Изменение в рабочей копии: Cargo project builder MVP

В `BuildProbeActivity` добавлены:
- проверка `cargo --version` после установки toolchain;
- выбор папки проекта через Android Storage Access Framework;
- копирование исходников в приватную папку приложения (без прямого исполнения из внешнего storage);
- поиск `Cargo.toml` и запуск `cargo build --release` через Android linker;
- экспорт найденной `lib*.so` через системный диалог сохранения файла.

Ограничения MVP:
- поддерживается один найденный `Cargo.toml` (первый по обходу до глубины 8);
- сборка запускается с двумя Cargo jobs;
- ожидается crate, который сам корректно настраивает `cdylib` и toolchain;
- зависимости Cargo могут скачиваться при первом билде;
- экспортируется `.so`, но она **не** упаковывается в `.hmod` и **не** подключается к Horizon;
- toolchain package workflow теперь проверяет наличие `rustc`, `cargo` и `clang` и публикует SHA-256 sidecar; приложение проверяет digest после загрузки архива. Старый release asset без sidecar будет отклонён до повторной публикации toolchain.

## 2. Главные технические ограничения

### «Все версии Horizon»

Нельзя гарантировать совместимость Android-порта только по номеру релиза или короткому commit hash. Между upstream-коммитами могут меняться:

- Cargo workspace и набор crates;
- API `winit`, `wgpu`, Android activity integration;
- Android entry point и crate `horizon-android`;
- версии Rust, NDK и минимальный Android API;
- формат ресурсов и параметры `horizon-prepare`;
- структура патчей и исходные участки, к которым они применяются.

Надёжная схема — матрица проверенных commit-ов + CI smoke-build. Для неизвестного commit сначала запускается patch check, затем компиляция. Только зелёная сборка должна переводить commit в `verified`.

### Сборка Rust-модов на устройстве

Нужен формат/SDK модов, соответствующий конкретному ABI и API Horizon. Нельзя считать, что произвольный `.hmod` или desktop Rust crate автоматически совместим с Android. Требуются:

- точный контракт загрузчика модов Horizon;
- целевая архитектура устройства (сейчас APK ограничен `arm64-v8a`);
- Cargo + registry cache + Rust target/sysroot;
- linker и C/C++ toolchain для crates с native build scripts;
- manifest с ID/версией/совместимостью Horizon;
- проверка бинарника и безопасное включение пользователем.

До проверки ABI нельзя выдавать тестовую `cdylib` за реально загружаемый игровой мод.

### Полная сборка Horizon APK на устройстве

Это существенно сложнее, чем компиляция одной Rust-библиотеки. Локальный builder должен иметь возможность скачать конкретный исходный commit, получить все зависимости, применить только подходящий patch set, собрать Rust native library, собрать/подписать APK и сохранить диагностические логи. На слабых устройствах возможны OOM, thermal throttling, нехватка диска и остановка фонового процесса Android.

## 3. Предлагаемая архитектура

### A. Version Resolver

Единая модель версии:

- `tag`, `commit`, `publishedAt`, `channel`;
- `patchStatus`: `known-good`, `check-required`, `incompatible`;
- `resourceProfile`: версия формата ресурсов;
- `toolchainProfile`: Rust, NDK, Android API;
- `verifiedBuild`: URL/ID последней успешной сборки.

Источники: mirror Releases API для каталога и upstream Git refs для исходников. Все загружаемые архивы проверять по digest, где он опубликован.

### B. Patch Registry

Заменить ручное расширение `PATCHED` на реестр совместимости. Каждая запись должна указывать точный commit или диапазон, patch set, версии зависимостей и результат CI. Автоматический `git apply --check` — необходимая, но недостаточная проверка.

### C. On-device Build Engine

Отдельный Android service/worker с:

- resumable downloads и проверкой SHA-256;
- workspace в app-private storage;
- ограничением числа Cargo jobs по доступной памяти;
- отменой, паузой и сохранением логов;
- отдельными этапами `resolve → fetch → patch → compile → package → sign → verify`;
- foreground notification и корректной обработкой ограничений Android;
- очисткой старых target/cache по запросу пользователя.

Не запускать произвольные shell-команды из удалённых metadata. Все команды должны собираться из фиксированных аргументов и проверенных путей.

### D. Mod Builder

Отдельный модуль поверх официального/совместимого Horizon mod SDK:

- шаблон Rust crate;
- редактирование manifest;
- Cargo dependency resolver;
- Android target build;
- упаковка в `.hmod`;
- проверка ABI/API и подписи/хеша;
- список собранных модов и журнал.

### E. GitHub Actions fallback

Оставить текущий workflow как воспроизводимый fallback и как CI-источник статуса совместимости. Рекомендуется добавить отдельный workflow smoke-build для каждого нового upstream commit и сохранять machine-readable build manifest.

## 4. Приоритетный план реализации

1. **Стабилизировать каталог версий:** отделить «есть patch» от «patch применился» и «полная сборка прошла».
2. **Сделать CI compatibility matrix:** проверить известные commit-ы и формировать JSON-реестр.
3. **Довести toolchain probe:** публиковать версии Rust/Cargo/clang, проверить linker, Cargo target, C build scripts и загрузку реальной ABI-библиотеки.
4. **Сделать Mod Builder MVP:** начать с одного официального примерного мода и фиксированного SDK.
5. **Сделать локальную Horizon pipeline:** начать с одного уже проверенного commit и точного toolchain profile.
6. **Расширять версионную поддержку:** добавлять commit в verified matrix только после успешных patch, compile, package и runtime checks.
7. **Сохранить GitHub Actions fallback** для устройств, где не хватает RAM/диска или Android запрещает нужную операцию.

## 5. Проверки, которые пока не выполнены

В текущей среде нет Gradle, Android SDK/NDK и Rust toolchain. Поэтому APK не собирался, Java/Gradle проект не проходил compile check, Cargo Builder не запускался на устройстве. Изменения требуют Android build/CI и проверки на реальном arm64 устройстве.

## 6. Внешние технические ориентиры

- Horizon Android build guide описывает NativeActivity, `cargo-ndk`, NDK и упаковку APK: https://github.com/RamixSU/horizon/blob/main/ANDROID.md
- Horizon roadmap указывает на экспериментальный/долгосрочный статус Android-поддержки upstream: https://github.com/horizon-rust/horizon/blob/main/ROADMAP.md
- Android mods guide показывает, что мобильная загрузка модов зависит от отдельного Android ABI и готовой `.so`, а не только от наличия desktop source: https://github.com/Rayan-XOO/horizon/blob/android-port/docs/android-mods.md

