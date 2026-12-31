package dev.tnlom.horizon;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.database.Cursor;
import android.provider.DocumentsContract;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.text.SimpleDateFormat;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * On-device Rust/Cargo builder MVP. It checks the bundled Termux toolchain, builds a selected
 * Cargo project in app-private storage, and lets the user export a resulting shared library.
 * Horizon-specific mod packaging is intentionally not claimed until the mod SDK/ABI is confirmed.
 */
public class BuildProbeActivity extends Activity {
    private static final String PACKAGE_URL =
            "https://github.com/pudgerinno/TNLOM_android/releases/download/toolchain/toolchain-aarch64.tar.gz";

    private TextView out;
    private Button run;
    private Button buildProject;
    private Button prepareResources;
    private ScrollView logScroll;
    private Uri projectTree;
    private File lastArtifact;
    private boolean working;
    private static final AtomicBoolean RESOURCE_PREPARATION_RUNNING = new AtomicBoolean(false);
    private static final int PICK_PROJECT = 4107;
    private static final int EXPORT_ARTIFACT = 4108;
    private static final int SAVE_LOG = 4110;
    private static final int MAX_PROJECT_FILES = 10000;
    private static final long MAX_PROJECT_BYTES = 1L << 30;
    private static final int MAX_LOG_CHARS = 1_500_000;
    private static final long MAX_LOG_FILE = 16L << 20;
    private int copiedProjectFiles;
    private long copiedProjectBytes;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        int pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 16, getResources().getDisplayMetrics());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0f1117"));
        root.setPadding(pad, pad * 2, pad, pad);
        TextView title = new TextView(this);
        title.setText("Rust / Cargo Builder");
        title.setTextColor(Color.WHITE);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        TextView note = new TextView(this);
        note.setText("Проверяет локальный Rust/Cargo toolchain и позволяет собрать выбранный Cargo-проект "
                + "в Android arm64. Это пока сборка Rust-библиотеки: упаковка в формат модов Horizon требует SDK/ABI модов.");
        note.setTextColor(Color.parseColor("#9aa3b2"));
        note.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(note);
        run = new Button(this);
        run.setText("Проверить Rust и Cargo");
        run.setOnClickListener(v -> start());
        root.addView(run);
        prepareResources = new Button(this);
        prepareResources.setText("Подготовить ресурсы для этого APK");
        prepareResources.setOnClickListener(v -> confirmPrepareResources());
        root.addView(prepareResources);
        TextView resourcesNote = new TextView(this);
        resourcesNote.setText("Ресурсы готовятся на телефоне для точного commit Horizon из APK. "
                + "Будут использованы локальные файлы Minecraft, а при их отсутствии — официальные загрузки Mojang. "
                + "Нужны интернет и несколько гигабайт свободного места.");
        resourcesNote.setTextColor(Color.parseColor("#9aa3b2"));
        resourcesNote.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(resourcesNote);
        Button choose = new Button(this);
        choose.setText("Выбрать папку Cargo-проекта");
        choose.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, PICK_PROJECT);
        });
        root.addView(choose);
        buildProject = new Button(this);
        buildProject.setText("Собрать выбранный Cargo-проект");
        buildProject.setEnabled(false);
        buildProject.setOnClickListener(v -> buildSelected());
        root.addView(buildProject);
        Button export = new Button(this);
        export.setText("Сохранить собранную .so");
        export.setOnClickListener(v -> exportArtifact());
        root.addView(export);
        out = new TextView(this);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextSize(12);
        out.setTextColor(Color.parseColor("#d6dbe5"));
        out.setTextIsSelectable(true);
        TextView logTitle = new TextView(this);
        logTitle.setText("Журнал выполнения");
        logTitle.setTextColor(Color.WHITE);
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        logTitle.setPadding(0, pad / 2, 0, 0);
        root.addView(logTitle);
        LinearLayout logActions = new LinearLayout(this);
        logActions.setOrientation(LinearLayout.HORIZONTAL);
        Button copyLog = new Button(this);
        copyLog.setText("Копировать весь лог");
        copyLog.setTextSize(12f);
        copyLog.setOnClickListener(v -> copyFullLog());
        Button saveLog = new Button(this);
        saveLog.setText("Сохранить TXT");
        saveLog.setTextSize(12f);
        saveLog.setOnClickListener(v -> saveFullLog());
        logActions.addView(copyLog, new LinearLayout.LayoutParams(0, -2, 1f));
        logActions.addView(saveLog, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(logActions, new LinearLayout.LayoutParams(-1, -2));
        logScroll = new ScrollView(this);
        logScroll.setFillViewport(false);
        logScroll.addView(out);
        root.addView(logScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        String savedTree = getPreferences(MODE_PRIVATE).getString("cargo_project_tree", null);
        if (savedTree != null) {
            projectTree = Uri.parse(savedTree);
            buildProject.setEnabled(true);
        }
        File old = new File(getFilesDir(), "build-probe.log");
        if (old.isFile()) {
            try {
                byte[] saved = Files.readAllBytes(old.toPath());
                String restored = new String(saved, StandardCharsets.UTF_8);
                if (restored.length() > MAX_LOG_CHARS) {
                    restored = "[Показан последний фрагмент; кнопка копирования включает весь журнал.]\\n"
                            + restored.substring(restored.length() - MAX_LOG_CHARS);
                }
                out.setText(restored);
                logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
            } catch (IOException ignored) {
            }
        }
        if (getIntent().getBooleanExtra("tnlom_prepare_resources", false)) {
            getIntent().removeExtra("tnlom_prepare_resources");
            root.post(this::confirmPrepareResources);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == EXPORT_ARTIFACT && resultCode == RESULT_OK && data != null
                && data.getData() != null && lastArtifact != null) {
            try (InputStream in = new java.io.FileInputStream(lastArtifact);
                 java.io.OutputStream outStream = getContentResolver().openOutputStream(data.getData())) {
                if (outStream == null) throw new IOException("Не удалось открыть файл назначения");
                byte[] buffer = new byte[65536]; int n;
                while ((n = in.read(buffer)) != -1) outStream.write(buffer, 0, n);
                log("Экспортировано: " + data.getData());
            } catch (Exception e) {
                log("Ошибка экспорта: " + e);
            }
        }
        if (requestCode == SAVE_LOG && resultCode == RESULT_OK && data != null
                && data.getData() != null) {
            Uri destinationUri = data.getData();
            File logFile = new File(getFilesDir(), "build-probe.log");
            new Thread(() -> {
                try (InputStream in = new java.io.FileInputStream(logFile);
                     java.io.OutputStream destination = getContentResolver().openOutputStream(destinationUri)) {
                    if (destination == null) throw new IOException("Не удалось открыть файл журнала");
                    byte[] buffer = new byte[65536];
                    for (int n; (n = in.read(buffer)) != -1; ) destination.write(buffer, 0, n);
                    runOnUiThread(() -> Toast.makeText(
                            this, "Полный лог сохранён в выбранное место", Toast.LENGTH_LONG).show());
                } catch (Exception e) {
                    runOnUiThread(() -> Toast.makeText(
                            this, "Не удалось сохранить лог: " + e.getMessage(),
                            Toast.LENGTH_LONG).show());
                }
            }, "save-full-build-log").start();
        }
        if (requestCode == PICK_PROJECT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            projectTree = data.getData();
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try { getContentResolver().takePersistableUriPermission(projectTree, flags); } catch (Exception ignored) {}
            getPreferences(MODE_PRIVATE).edit().putString("cargo_project_tree", projectTree.toString()).apply();
            buildProject.setEnabled(true);
            log("Выбрана папка проекта: " + projectTree);
        }
    }

    private void confirmPrepareResources() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Подготовить ресурсы Horizon")
                .setMessage("Подготовка выполняется на устройстве с помощью встроенного ARM64-подготовщика. "
                        + "При отсутствии готовых файлов Minecraft будут загружены официальные данные Mojang. "
                        + "Операция может скачать сотни мегабайт и занять несколько гигабайт. "
                        + "Ничего не публикуется в GitHub. Оставь приложение открытым до завершения.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Продолжить", (dialog, which) -> startResourcePreparation())
                .show();
    }

    private void startResourcePreparation() {
        if (working) return;
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            log("Нужен доступ ко всем файлам, чтобы сохранить ресурсы в /sdcard/Horizon. Разреши доступ и повтори.");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (RuntimeException e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (RuntimeException fallback) {
                    log("Не удалось открыть настройки доступа: " + fallback.getMessage());
                }
            }
            return;
        }
        if (Build.VERSION.SDK_INT < 30
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        != PackageManager.PERMISSION_GRANTED) {
            log("Нужен доступ к общему хранилищу. Разреши его и повтори подготовку.");
            requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE}, 4109);
            return;
        }
        if (!RESOURCE_PREPARATION_RUNNING.compareAndSet(false, true)) {
            log("Подготовка ресурсов уже выполняется в другом окне приложения. Дождись её завершения.");
            return;
        }
        working = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        run.setEnabled(false);
        prepareResources.setEnabled(false);
        buildProject.setEnabled(false);
        out.setText("");
        new File(getFilesDir(), "build-probe.log").delete();
        new Thread(() -> {
            try {
                prepareResourcesLocally();
            } catch (Throwable e) {
                log("ОШИБКА ПОДГОТОВКИ РЕСУРСОВ: " + e);
                runOnUiThread(() -> android.widget.Toast.makeText(this,
                        "Подготовка ресурсов не удалась. Открой журнал Rust/Cargo.",
                        android.widget.Toast.LENGTH_LONG).show());
            } finally {
                RESOURCE_PREPARATION_RUNNING.set(false);
                runOnUiThread(() -> {
                    working = false;
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    run.setEnabled(true);
                    prepareResources.setEnabled(true);
                    buildProject.setEnabled(projectTree != null);
                });
            }
        }, "horizon-resource-preparation").start();
    }

    private void prepareResourcesLocally() throws Exception {
        if (!Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a")) {
            throw new IOException("Сборка ресурсов сейчас поддерживается только на arm64-v8a.");
        }
        File files = getFilesDir();
        if (files.getUsableSpace() < (4L << 30)) {
            throw new IOException("Нужно не менее 4 ГБ свободного места во внутренней памяти. Сейчас: "
                    + files.getUsableSpace() / (1L << 30) + " ГБ.");
        }
        File usr = ensureResourceToolchain(files);
        File javaHome = new File(usr, "lib/jvm/java-25-openjdk");
        if (!new File(javaHome, "bin/javac").isFile() || !new File(javaHome, "bin/java").isFile()) {
            throw new IOException("В пакете toolchain нет полного JDK 25. Обнови workflow Build toolchain package.");
        }

        String[] build = bundledHorizonBuild();
        String commit = build[1];
        File script = new File(files, "prepare_on_phone.py");
        try (InputStream in = getAssets().open("prepare_on_phone.py");
             FileOutputStream outFile = new FileOutputStream(script)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) != -1; ) outFile.write(buffer, 0, n);
        } catch (IOException e) {
            throw new IOException("В этой версии APK нет локального подготовщика ресурсов. Пересобери APK из актуального main.", e);
        }

        // The resource preparer is cross-compiled in CI for this device's ARM64 ABI.
        // Keep a private copy because Android APK assets cannot be executed in place.
        File preparer = new File(files, "horizon-prepare");
        try (InputStream in = getAssets().open("horizon-prepare");
             FileOutputStream outFile = new FileOutputStream(preparer)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) != -1; ) outFile.write(buffer, 0, n);
        } catch (IOException e) {
            throw new IOException("В APK отсутствует заранее собранный ARM64 horizon-prepare. Обнови приложение.", e);
        }
        if (!preparer.setExecutable(true, true) || !preparer.canRead()) {
            throw new IOException("Не удалось подготовить ARM64 horizon-prepare для запуска.");
        }

        File home = new File(files, "home");
        File tmp = new File(files, "tmp");
        File cargoHome = new File(files, "cargo-home");
        File cargoTarget = new File(files, "cargo-target-horizon");
        home.mkdirs(); tmp.mkdirs(); cargoHome.mkdirs(); cargoTarget.mkdirs();
        File preload = termuxExecPreload(usr);
        Map<String, String> environment = env(files, usr, preload);
        environment.put("TNLOM_IN_APP", "1");
        environment.put("PYTHONUNBUFFERED", "1");
        environment.put("TNLOM_HORIZON_PREPARE", preparer.getAbsolutePath());
        environment.put("PYTHONHOME", usr.getAbsolutePath());
        environment.put("PYTHONNOUSERSITE", "1");
        File caBundle = new File(usr, "etc/tls/cert.pem");
        if (caBundle.isFile()) {
            environment.put("SSL_CERT_FILE", caBundle.getAbsolutePath());
            environment.put("GIT_SSL_CAINFO", caBundle.getAbsolutePath());
            environment.put("CARGO_HTTP_CAINFO", caBundle.getAbsolutePath());
        }
        environment.put("JAVA_HOME", javaHome.getAbsolutePath());
        environment.put("PATH", new File(usr, "bin").getAbsolutePath() + ":"
                + new File(javaHome, "bin").getAbsolutePath() + ":/system/bin");
        environment.put("GIT_EXEC_PATH", new File(usr, "libexec/git-core").getAbsolutePath());
        environment.put("LD_LIBRARY_PATH", new File(usr, "lib").getAbsolutePath() + ":"
                + new File(javaHome, "lib").getAbsolutePath() + ":"
                + new File(javaHome, "lib/jli").getAbsolutePath() + ":"
                + new File(javaHome, "lib/server").getAbsolutePath());
        environment.put("CARGO_HOME", cargoHome.getAbsolutePath());
        environment.put("CARGO_TARGET_DIR", cargoTarget.getAbsolutePath());
        environment.put("CARGO_BUILD_JOBS", "1");
        environment.put("HORIZON_PREPARE_JOBS", "1");
        environment.put("RUSTFLAGS", "");
        String linker = "/system/bin/linker64";
        File python = new File(usr, "bin/python3");
        if (!python.isFile()) throw new IOException("В toolchain нет Python 3. Обнови workflow Build toolchain package.");
        log("Готовлю ресурсы для Horizon commit " + commit + ".");
        log("Использую JDK: " + javaHome);
        log("Свободно во внутренней памяти: " + files.getUsableSpace() / (1L << 30) + " ГБ");
        log("Проверяю запуск Cargo через Android system-linker preload: " + preload.getName());
        int execProbe = exec(prefixed(linker, python.getAbsolutePath(), "-c",
                "import subprocess; subprocess.run(['cargo', '--version'], check=True)"),
                environment, 2);
        if (execProbe != 0) {
            throw new IOException("Android не смог запустить дочерний Cargo через "
                    + preload.getName() + " (код " + execProbe + "). Подготовка остановлена до загрузки ресурсов.");
        }
        log("Запуск дочерних бинарников через termux-exec подтверждён.");
        int code = exec(prefixed(linker, python.getAbsolutePath(), script.getAbsolutePath(),
                "--horizon-ref", commit), environment, 360);
        if (code != 0) throw new IOException("Подготовка завершилась с кодом " + code + ". См. журнал выше.");
        log("ГОТОВО: ресурсы для Horizon " + commit + " установлены в /sdcard/Horizon.");
    }

    private String[] bundledHorizonBuild() throws IOException {
        try (InputStream in = getAssets().open("horizon_version.txt");
             java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[512];
            for (int n; (n = in.read(buffer)) != -1; ) bytes.write(buffer, 0, n);
            String[] lines = bytes.toString("UTF-8").trim().split("\\r?\\n");
            if (lines.length < 2 || !lines[1].matches("[0-9a-fA-F]{40}")) {
                throw new IOException("В APK отсутствует точный 40-значный commit Horizon.");
            }
            return lines;
        }
    }

    private File ensureResourceToolchain(File files) throws Exception {
        File usr = new File(files, "usr");
        String[] required = {"bin/rustc", "bin/cargo", "bin/git", "bin/python3",
                "lib/jvm/java-25-openjdk/bin/java", "lib/jvm/java-25-openjdk/bin/javac"};
        boolean complete = true;
        for (String item : required) if (!new File(usr, item).isFile()) complete = false;
        if (complete) return usr;

        log("Устанавливаю обновлённый Rust/Python/Git/JDK toolchain...");
        File archive = new File(files, "toolchain.tar.gz");
        download(archive);
        File stage = new File(files, "toolchain-stage");
        File stagedUsr = new File(stage, "usr");
        File backup = new File(files, "usr.previous");
        // Clear leftovers from interrupted installs. Delete symlinks themselves rather than
        // following their (possibly dangling or external) targets.
        if (!deleteTree(stage)) {
            throw new IOException("Не удалось очистить временную папку прошлой установки: "
                    + stage.getAbsolutePath());
        }
        if (!deleteTree(backup)) {
            throw new IOException("Не удалось очистить резервную копию toolchain: "
                    + backup.getAbsolutePath());
        }
        if (!stage.mkdir()) {
            throw new IOException("Не удалось создать временную папку toolchain: "
                    + stage.getAbsolutePath()
                    + "; папка приложения=" + files.getAbsolutePath()
                    + "; родитель существует=" + files.isDirectory()
                    + "; доступна запись=" + files.canWrite()
                    + "; свободно МБ=" + files.getUsableSpace() / (1L << 20)
                    + "; путь уже существует=" + stage.exists());
        }
        int code = exec(Arrays.asList("/system/bin/tar", "-xzf", archive.getAbsolutePath(),
                "-C", stage.getAbsolutePath()), null, 30);
        archive.delete();
        if (code != 0) {
            deleteTree(stage);
            throw new IOException("Не удалось распаковать toolchain (код " + code + ").");
        }
        for (String item : required) {
            if (!new File(stagedUsr, item).isFile()) {
                deleteTree(stage);
                throw new IOException("В опубликованном toolchain отсутствует " + item
                        + ". Перезапусти workflow Build toolchain package.");
            }
        }
        boolean hadOld = usr.exists();
        if (hadOld && !usr.renameTo(backup)) {
            deleteTree(stage);
            throw new IOException("Не удалось сохранить установленный toolchain.");
        }
        if (!stagedUsr.renameTo(usr)) {
            if (hadOld && backup.exists()) backup.renameTo(usr);
            deleteTree(stage);
            throw new IOException("Не удалось установить новый toolchain.");
        }
        deleteTree(backup);
        deleteTree(stage);
        return usr;
    }

    private void buildSelected() {
        if (working || projectTree == null) return;
        working = true;
        run.setEnabled(false);
        prepareResources.setEnabled(false);
        buildProject.setEnabled(false);
        out.setText("");
        new Thread(() -> {
            try {
                File files = getFilesDir();
                File usr = new File(files, "usr");
                if (!new File(usr, "bin/cargo").isFile()) {
                    log("Сначала нажми «Проверить Rust и Cargo», чтобы установить toolchain.");
                    return;
                }
                File project = new File(files, "cargo-project");
                deleteTree(project);
                project.mkdirs();
                log("Копирую исходники проекта в приватное хранилище приложения...");
                copiedProjectFiles = 0;
                copiedProjectBytes = 0;
                String rootId = DocumentsContract.getTreeDocumentId(projectTree);
                copyDocumentTree(projectTree, rootId, project, 0);
                File manifest = findCargoManifest(project, 0);
                if (manifest == null) {
                    log("ОШИБКА: Cargo.toml не найден в выбранной папке.");
                    return;
                }
                log("Cargo manifest: " + manifest.getAbsolutePath());
                File home = new File(files, "home");
                File cargoHome = new File(files, "cargo-home");
                File target = new File(files, "cargo-target");
                home.mkdirs(); cargoHome.mkdirs(); target.mkdirs();
                File preload = termuxExecPreload(usr);
                Map<String, String> env = env(files, usr, preload);
                env.put("CARGO_HOME", cargoHome.getAbsolutePath());
                env.put("CARGO_TARGET_DIR", target.getAbsolutePath());
                env.put("CARGO_BUILD_JOBS", "2");
                env.put("RUSTUP_HOME", new File(files, "rustup").getAbsolutePath());
                log("Запускаю cargo build --release. При первом запуске Cargo может скачивать зависимости.");
                int code = exec(prefixed("/system/bin/linker64", new File(usr, "bin/cargo").getPath(),
                        "build", "--release", "--manifest-path", manifest.getAbsolutePath()), env);
                if (code != 0) {
                    log("СБОРКА НЕ УДАЛАСЬ (cargo exit " + code + "). См. ошибки выше.");
                    return;
                }
                log("Cargo build завершился успешно.");
                log("Артефакты: " + target.getAbsolutePath() + "/release/");
                lastArtifact = findSharedLibrary(new File(target, "release"));
                if (lastArtifact != null) log("Найдена библиотека для экспорта: " + lastArtifact.getName());
                else log("В release не найдена .so. Проверь crate-type = [\"cdylib\"] в Cargo.toml.");
                log("ПРИМЕЧАНИЕ: .so пока не упаковывается в .hmod и не загружается в Horizon.");
            } catch (Throwable e) {
                log("ОШИБКА: " + e);
            } finally {
                runOnUiThread(() -> {
                    working = false;
                    run.setEnabled(true);
                    prepareResources.setEnabled(true);
                    buildProject.setEnabled(projectTree != null);
                });
            }
        }, "cargo-project-build").start();
    }

    private void exportArtifact() {
        if (lastArtifact == null || !lastArtifact.isFile()) {
            log("Сначала собери Cargo-проект с crate-type = cdylib.");
            return;
        }
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, lastArtifact.getName());
        startActivityForResult(i, EXPORT_ARTIFACT);
    }

    private File findSharedLibrary(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return null;
        for (File f : files) {
            if (f.isFile() && f.getName().startsWith("lib") && f.getName().endsWith(".so")) return f;
        }
        return null;
    }

    private void copyDocumentTree(Uri tree, String documentId, File destination, int depth) throws Exception {
        if (depth > 32) throw new IOException("Структура проекта глубже 32 уровней.");
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId);
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor cursor = getContentResolver().query(children, columns, null, null, null)) {
            if (cursor == null) throw new IOException("Не удалось прочитать выбранную папку");
            while (cursor.moveToNext()) {
                String id = cursor.getString(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")
                        || name.length() > 255 || name.contains("/") || name.contains("\\")
                        || name.indexOf('\0') >= 0) continue;
                File child = new File(destination, name);
                String canonicalRoot = destination.getCanonicalPath() + File.separator;
                if (!child.getCanonicalPath().startsWith(canonicalRoot)) {
                    throw new IOException("Недопустимый путь в Cargo-проекте: " + name);
                }
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (name.equals(".git") || name.equals("target") || name.equals(".gradle") || name.equals(".idea"))
                        continue;
                    if (!child.mkdirs() && !child.isDirectory()) {
                        throw new IOException("Не удалось создать папку проекта: " + name);
                    }
                    copyDocumentTree(tree, id, child, depth + 1);
                } else {
                    if (++copiedProjectFiles > MAX_PROJECT_FILES) {
                        throw new IOException("В Cargo-проекте больше 10 000 файлов.");
                    }
                    Uri fileUri = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                    InputStream source = getContentResolver().openInputStream(fileUri);
                    if (source == null) throw new IOException("Не удалось открыть " + name);
                    try (InputStream in = source; FileOutputStream outFile = new FileOutputStream(child)) {
                        byte[] buffer = new byte[65536];
                        for (int n; (n = in.read(buffer)) != -1; ) {
                            copiedProjectBytes += n;
                            if (copiedProjectBytes > MAX_PROJECT_BYTES) {
                                throw new IOException("Cargo-проект больше 1 ГБ.");
                            }
                            outFile.write(buffer, 0, n);
                        }
                    }
                }
            }
        }
    }

    private File findCargoManifest(File dir, int depth) {
        if (depth > 8) return null;
        File direct = new File(dir, "Cargo.toml");
        if (direct.isFile()) return direct;
        File[] children = dir.listFiles();
        if (children != null) for (File child : children) {
            if (child.isDirectory() && !child.getName().equals(".git") && !child.getName().equals("target")) {
                File found = findCargoManifest(child, depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private boolean deleteTree(File file) {
        if (file == null) return true;
        Path path = file.toPath();
        try {
            // NOFOLLOW_LINKS is essential for Termux packages: symlinks may point outside
            // the staging directory or may be dangling until the toolchain is installed.
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                try (DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
                    for (Path child : children) {
                        if (!deleteTree(child.toFile())) return false;
                    }
                }
            }
            Files.deleteIfExists(path);
            return !Files.exists(path, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            log("Не удалось удалить временный путь " + file.getAbsolutePath() + ": " + e.getMessage());
            return false;
        }
    }

    private void start() {
        if (working) return;
        working = true;
        run.setEnabled(false);
        prepareResources.setEnabled(false);
        buildProject.setEnabled(false);
        out.setText("");
        new Thread(() -> {
            try {
                probe();
            } catch (Throwable e) {
                log("ОШИБКА: " + e);
            }
            runOnUiThread(() -> {
                working = false;
                run.setEnabled(true);
                prepareResources.setEnabled(true);
                buildProject.setEnabled(projectTree != null);
            });
        }, "build-probe").start();
    }

    private String timestamp() {
        return new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(new Date());
    }

    private void copyFullLog() {
        File logFile = new File(getFilesDir(), "build-probe.log");
        if (!logFile.isFile()) {
            Toast.makeText(this, "Журнал пока пуст", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            try {
                if (logFile.length() > MAX_LOG_FILE) {
                    throw new IOException("Журнал превышает безопасный лимит копирования.");
                }
                byte[] bytes = Files.readAllBytes(logFile.toPath());
                String fullLog = new String(bytes, StandardCharsets.UTF_8);
                runOnUiThread(() -> {
                    ClipboardManager clipboard =
                            (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (clipboard == null) {
                        Toast.makeText(this, "Буфер обмена недоступен", Toast.LENGTH_LONG).show();
                        return;
                    }
                    try {
                        clipboard.setPrimaryClip(ClipData.newPlainText("TNLOM Horizon — полный лог", fullLog));
                        Toast.makeText(this,
                                "Скопирован весь лог (" + bytes.length / 1024 + " КБ)",
                                Toast.LENGTH_LONG).show();
                    } catch (RuntimeException clipboardError) {
                        Toast.makeText(this,
                                "Лог слишком большой для буфера обмена. Используй «Сохранить TXT».",
                                Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(
                        this, "Не удалось скопировать лог: " + e.getMessage(),
                        Toast.LENGTH_LONG).show());
            }
        }, "copy-full-build-log").start();
    }

    private void saveFullLog() {
        File logFile = new File(getFilesDir(), "build-probe.log");
        if (!logFile.isFile()) {
            Toast.makeText(this, "Журнал пока пуст", Toast.LENGTH_SHORT).show();
            return;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE, "TNLOM-Horizon-log-" + stamp + ".txt");
        startActivityForResult(intent, SAVE_LOG);
    }

    private synchronized void log(String line) {
        String message = timestamp() + " | " + line + "\n";
        runOnUiThread(() -> {
            if (out == null) return;
            String current = out.getText().toString();
            if (current.length() + message.length() > MAX_LOG_CHARS) {
                int trimTo = Math.max(0, current.length() - MAX_LOG_CHARS / 2);
                int nextLine = current.indexOf('\n', trimTo);
                current = nextLine >= 0 ? current.substring(nextLine + 1) : current.substring(trimTo);
                out.setText("[ранние строки скрыты в окне; полный журнал доступен через копирование]\n"
                        + current + message);
            } else {
                out.append(message);
            }
            if (logScroll != null) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
        File logFile = new File(getFilesDir(), "build-probe.log");
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        boolean append = logFile.isFile() && logFile.length() + bytes.length <= MAX_LOG_FILE;
        try (FileOutputStream f = new FileOutputStream(logFile, append)) {
            if (!append) f.write(("[старые строки удалены: лимит журнала "
                    + (MAX_LOG_FILE / (1 << 20)) + " МБ]\n").getBytes(StandardCharsets.UTF_8));
            f.write(bytes);
        } catch (IOException ignored) {
        }
    }

    private void probe() throws Exception {
        new File(getFilesDir(), "build-probe.log").delete();
        File files = getFilesDir();
        log("Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), "
                + Arrays.toString(Build.SUPPORTED_ABIS));
        log("Свободно: " + files.getUsableSpace() / (1 << 20) + " МБ");
        File usr = ensureResourceToolchain(files);
        log("Полный toolchain готов: Rust, Cargo, Git, Python и Java 25 — " + usr);
        String linker = Build.SUPPORTED_64_BIT_ABIS.length > 0 ? "/system/bin/linker64" : "/system/bin/linker";
        new File(files, "home").mkdirs();
        new File(files, "tmp").mkdirs();
        File preload = termuxExecPreload(usr);
        log("termux-exec: " + (preload == null ? "не найден" : preload.getName()));

        log("--- rustc --version");
        int code = exec(prefixed(linker, new File(usr, "bin/rustc").getPath(), "--version"), env(files, usr, preload));
        if (code != 0) {
            log("rustc не запустился (код " + code + ")");
            return;
        }
        log("--- cargo --version");
        code = exec(prefixed(linker, new File(usr, "bin/cargo").getPath(), "--version"), env(files, usr, preload));
        if (code != 0) {
            log("cargo не запустился (код " + code + ")");
            return;
        }

        File dir = new File(files, "probe");
        dir.mkdirs();
        File src = new File(dir, "probe.rs");
        try (FileOutputStream f = new FileOutputStream(src)) {
            f.write("#[unsafe(no_mangle)] pub extern \"C\" fn probe_value() -> i32 { 42 }\n"
                    .getBytes(StandardCharsets.UTF_8));
        }
        File lib = new File(dir, "libprobe.so");
        lib.delete();
        log("--- сборка библиотеки");
        code = exec(prefixed(linker, new File(usr, "bin/rustc").getPath(), src.getPath(),
                "--edition", "2024", "--crate-type", "cdylib", "--sysroot", usr.getPath(),
                "-C", "linker=" + new File(usr, "bin/clang").getPath(), "-o", lib.getPath()),
                env(files, usr, preload));
        if (code != 0 || !lib.isFile()) {
            log("Сборка не удалась (код " + code + ")");
            return;
        }
        log("Собрано: " + lib.length() + " байт");
        log("--- загрузка");
        System.load(lib.getPath());
        log("ГОТОВО: библиотека собрана на телефоне и загружена");
        log("Cargo доступен. Теперь можно выбрать папку с Cargo.toml и собрать проект.");
    }

    private static File firstExisting(File root, String... names) {
        for (String n : names) {
            File f = new File(root, n);
            if (f.isFile()) return f;
        }
        return null;
    }

    private static File termuxExecPreload(File usr) throws IOException {
        // Android 10+ blocks direct exec of writable app-private binaries (W^X).
        // The generic Termux preload is the direct-exec variant; app processes need
        // the system-linker variant so child processes are launched via linker64.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            File linkerPreload = new File(usr, "lib/libtermux-exec-linker-ld-preload.so");
            if (!linkerPreload.isFile()) {
                throw new IOException("Для Android 10+ отсутствует "
                        + linkerPreload.getAbsolutePath()
                        + ". Нужен актуальный ARM64 toolchain с system-linker preload.");
            }
            return linkerPreload;
        }
        File directPreload = firstExisting(usr,
                "lib/libtermux-exec-direct-ld-preload.so",
                "lib/libtermux-exec-ld-preload.so",
                "lib/libtermux-exec.so");
        if (directPreload == null) {
            throw new IOException("В toolchain отсутствует библиотека termux-exec для запуска дочерних процессов.");
        }
        return directPreload;
    }

    private static List<String> prefixed(String linker, String... args) {
        List<String> list = new ArrayList<>();
        list.add(linker);
        list.addAll(Arrays.asList(args));
        return list;
    }

    private static Map<String, String> envOverrides(File files, File usr, File preload) {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        File home = new File(files, "home");
        m.put("PREFIX", usr.getPath());
        // Newer Termux runtime components read the namespaced variables; keep the
        // legacy PREFIX/HOME aliases as well for Rust/Python packages.
        m.put("TERMUX__PREFIX", usr.getPath());
        m.put("TERMUX__ROOTFS", files.getPath());
        m.put("TERMUX__HOME", home.getPath());
        if (files.getParentFile() != null) {
            m.put("TERMUX_APP__DATA_DIR", files.getParentFile().getPath());
        }
        m.put("HOME", home.getPath());
        m.put("TMPDIR", new File(files, "tmp").getPath());
        m.put("PATH", new File(usr, "bin").getPath() + ":/system/bin");
        m.put("LD_LIBRARY_PATH", new File(usr, "lib").getPath());
        if (preload != null) m.put("LD_PRELOAD", preload.getPath());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            m.put("TERMUX_EXEC__SYSTEM_LINKER_EXEC__MODE", "force");
        }
        m.put("RUST_BACKTRACE", "1");
        return m;
    }

    private Map<String, String> env(File files, File usr, File preload) {
        return envOverrides(files, usr, preload);
    }

    private int exec(List<String> command, Map<String, String> env) throws Exception {
        return exec(command, env, 30);
    }

    private int exec(List<String> command, Map<String, String> env, long timeoutMinutes) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
        if (env != null) pb.environment().putAll(env);
        Process p = pb.start();
        Thread reader = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    p.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) log(line);
            } catch (IOException e) {
                log("Не удалось прочитать вывод процесса: " + e.getMessage());
            }
        }, "native-process-output");
        reader.start();
        boolean completed = p.waitFor(timeoutMinutes, TimeUnit.MINUTES);
        if (!completed) {
            p.destroy();
            if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly();
            try { p.getInputStream().close(); } catch (IOException ignored) {}
            log("Превышено время ожидания (" + timeoutMinutes + " мин.), процесс остановлен.");
            reader.join(2000);
            return -1;
        }
        reader.join(10000);
        return p.exitValue();
    }

    private void download(File target) throws Exception {
        log("Скачиваю Rust/Python/Git/JDK toolchain...");
        File part = new File(target.getParentFile(), target.getName() + ".part");
        HttpURLConnection c = (HttpURLConnection) new URL(PACKAGE_URL).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", "TNLOM-android");
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IOException("HTTP " + code
                        + (code == 404 ? ": пакет не опубликован. Перезапусти workflow Build toolchain package в Actions." : ""));
            }
            long total = c.getContentLengthLong(), got = 0, next = 0;
            final long max = 2L << 30;
            if (total > max) throw new IOException("Toolchain больше допустимых 2 ГБ.");
            if (total > 0 && target.getParentFile().getUsableSpace() < total + (256L << 20)) {
                throw new IOException("Не хватает свободного места для загрузки и распаковки toolchain.");
            }
            try (InputStream in = c.getInputStream(); FileOutputStream f = new FileOutputStream(part)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) != -1) {
                    got += n;
                    if (got > max || (total > 0 && got > total)) throw new IOException("Размер toolchain превышает ожидаемый.");
                    f.write(buf, 0, n);
                    if (total > 0 && got * 100 / total >= next) {
                        log("  " + next + "% (" + got / (1 << 20) + " МБ)");
                        next += 10;
                    }
                }
            }
            if (total > 0 && got != total) throw new IOException("Toolchain скачан не полностью.");
        } catch (Exception e) {
            part.delete();
            throw e;
        } finally {
            c.disconnect();
        }
        verifyToolchainDigest(part);
        if (target.exists() && !target.delete()) {
            part.delete();
            throw new IOException("Не удалось заменить старый архив toolchain.");
        }
        if (!part.renameTo(target)) {
            part.delete();
            throw new IOException("Не удалось сохранить архив toolchain.");
        }
    }

    private void verifyToolchainDigest(File archive) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(PACKAGE_URL + ".sha256").openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "TNLOM-android");
        String expected;
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                archive.delete();
                throw new IOException("SHA-256 файл не опубликован. Перезапусти workflow Build toolchain package.");
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                expected = reader.readLine();
            }
        } finally {
            c.disconnect();
        }
        if (expected == null) {
            archive.delete();
            throw new IOException("Пустой SHA-256 файл toolchain");
        }
        expected = expected.trim().split("\\s+")[0].toLowerCase(java.util.Locale.ROOT);
        if (!expected.matches("[0-9a-f]{64}")) {
            archive.delete();
            throw new IOException("Некорректный SHA-256 манифест toolchain.");
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new java.io.FileInputStream(archive)) {
            byte[] buffer = new byte[65536]; int n;
            while ((n = in.read(buffer)) != -1) md.update(buffer, 0, n);
        }
        StringBuilder actual = new StringBuilder();
        for (byte b : md.digest()) actual.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
        if (!actual.toString().equals(expected)) {
            archive.delete();
            throw new IOException("SHA-256 toolchain не совпадает: архив удалён");
        }
        log("SHA-256 toolchain подтверждён: " + actual);
    }
}
