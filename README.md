# Horizon для Android (dev, Poco X6 Pro 5G)

Нативный Horizon (Rust + wgpu/Vulkan) в виде NativeActivity-приложения. Это **ранний каркас**: ни разу не собирался под Android и не запускался на устройстве.

## Как собрать
1. Залей эту папку в свой GitHub-репозиторий (ветка `main`).
2. Actions → `android-apk` → Run workflow (или просто push). Первый билд долгий (Rust, ~30–60 мин).
3. Скачай артефакт `horizon-debug-apk`, установи APK (debug-подпись).
4. Если сборка упала — пришли лог шага, поправим.

## Ресурсы игры (Mojang-файлы Horizon не содержит)
На телефоне Java-подготовка невозможна. Подготовь на ПК (через TNLOM / horizon-prepare со своим купленным 26.3) и скопируй папку `.local/horizon-client/26.3` на телефон в `/sdcard/Horizon/26.3`.
Доп. аргументы запуска — первая строка `/sdcard/Horizon/args.txt`.

## Подготовка на самом телефоне (без ПК, не проверено)
Установи Termux (из F-Droid), положи `phone/prepare_on_phone.py` в `Download`, затем в Termux:
`termux-setup-storage`, `pkg install -y python`, `python /sdcard/Download/prepare_on_phone.py`.
Нужна своя копия 26.3, уже скачанная лаунчером на телефоне.

## Первый запуск
На стартовом экране дай доступ к файлам, импортируй `Horizon-26.3.zip` и нажми «Играть». Там же можно посмотреть и скопировать лог. Логи: `adb logcat | grep -i -E "horizon|rust|panic|wgpu"`.

## Что сделано (patches/horizon-android.patch, база d9d51e87)
- `platform_loop`: EventLoop с `AndroidApp`, аргументы из `HORIZON_ARGS` (на Android нет argv);
- касание → мышь (один палец = ЛКМ) в основном окне: меню нажимаются;
- крейт `horizon-android` (cdylib, `android_main`).

## Не сделано / не проверено
- Игровые экранные контролы (`horizon-client-render::touch` есть в Horizon, но не подключён): в мире пока не поиграть.
- Loading/no-resources окна используют общий EventLoop, но касания там не переведены.
- Жизненный цикл (сворачивание/surface), звук (`--no-default-features`), сборка зависимостей под `aarch64-linux-android` — не проверялись. На хосте проверен только `cargo check` Linux.
- Pojav здесь не используется: он гонит Java-версию через JVM+GL4ES, Horizon нативный.
