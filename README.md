# Horizon для Android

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
