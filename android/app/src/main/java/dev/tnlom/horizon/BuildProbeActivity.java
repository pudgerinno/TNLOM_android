package dev.tnlom.horizon;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.database.Cursor;
import android.provider.DocumentsContract;
import android.graphics.Color;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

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
import java.util.List;
import java.util.Map;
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

    private static final int BG = Color.rgb(7, 11, 20);
    private static final int SURFACE = Color.rgb(17, 28, 45);
    private static final int SURFACE_ALT = Color.rgb(12, 19, 33);
    private static final int BORDER = Color.rgb(38, 55, 80);
    private static final int TEXT = Color.rgb(244, 247, 255);
    private static final int MUTED = Color.rgb(155, 170, 194);
    private static final int MINT = Color.rgb(85, 229, 207);
    private static final int LILAC = Color.rgb(141, 130, 255);
    private static final int AMBER = Color.rgb(255, 196, 107);
    private static final int RED = Color.rgb(255, 113, 133);

    private TextView out;
    private TextView stateLabel;
    private TextView projectLabel;
    private ProgressBar busyIndicator;
    private TextView copyProgressLabel;
    private ScrollView logScroll;
    private TextView logToggle;
    private Button run;
    private Button buildProject;
    private Button prepareResources;
    private Button chooseProject;
    private Button exportProject;
    private boolean logsExpanded = true;
    private Uri projectTree;
    private File lastArtifact;
    private boolean working;
    private static final AtomicBoolean RESOURCE_PREPARATION_RUNNING = new AtomicBoolean(false);
    private static final int PICK_PROJECT = 4107;
    private static final int EXPORT_ARTIFACT = 4108;
    private static final int MAX_PROJECT_FILES = 10000;
    private static final long MAX_PROJECT_BYTES = 1L << 30;
    private static final int MAX_LOG_CHARS = 1_000_000;
    private static final long MAX_LOG_FILE = 4L << 20;
    private int copiedProjectFiles;
    private long copiedProjectBytes;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(0);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(18), dp(10), dp(18), dp(8));
        TextView back = text("‹", 31, TEXT, false);
        back.setGravity(Gravity.CENTER);
        back.setBackground(ripple(surface(0xFF111E2C, BORDER, 14), 14));
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(46), dp(42)));
        back.setOnClickListener(v -> finish());
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.setPadding(dp(12), 0, 0, 0);
        brand.addView(text("TNLOM  /  DEVELOPER", 10, MINT, true));
        brand.addView(text("Workspace", 15, TEXT, true));
        toolbar.addView(brand, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView arm = text("ARM64", 10, MINT, true);
        arm.setPadding(dp(10), dp(7), dp(10), dp(7));
        arm.setBackground(surface(0x1F55E6C1, 0x6655E6C1, 30));
        toolbar.addView(arm);
        root.addView(toolbar);

        ScrollView page = new ScrollView(this);
        page.setFillViewport(false);
        page.setClipToPadding(false);
        page.setVerticalScrollBarEnabled(false);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(14), dp(18), dp(30));
        page.addView(content);
        root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1f));

        content.addView(text("BUILD  /  TOOLCHAIN", 10, MINT, true));
        add(content, text("Rust / Cargo Builder", 29, TEXT, true), -2, 8);
        TextView intro = text("Проверь среду, подготовь ресурсы Horizon или собери собственный Cargo-проект прямо на устройстве.",
                14, MUTED, false);
        intro.setLineSpacing(dp(3), 1.08f);
        add(content, intro, -2, 8);

        LinearLayout statusCard = panel();
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        View statusDot = new View(this);
        statusDot.setBackground(surface(MINT, 0, 20));
        statusRow.addView(statusDot, new LinearLayout.LayoutParams(dp(9), dp(9)));
        stateLabel = text("Ожидает запуска", 14, TEXT, true);
        LinearLayout statusWords = new LinearLayout(this);
        statusWords.setOrientation(LinearLayout.VERTICAL);
        statusWords.setPadding(dp(11), 0, 0, 0);
        statusWords.addView(text("СОСТОЯНИЕ СРЕДЫ", 9, MUTED, true));
        statusWords.addView(stateLabel);
        statusRow.addView(statusWords, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        statusCard.addView(statusRow);
        busyIndicator = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        busyIndicator.setIndeterminate(true);
        busyIndicator.setIndeterminateTintList(ColorStateList.valueOf(MINT));
        busyIndicator.setVisibility(View.GONE);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(-1, dp(3));
        progressParams.topMargin = dp(14);
        statusCard.addView(busyIndicator, progressParams);
        copyProgressLabel = text("Копирование файлов Horizon…", 11, MUTED, false);
        copyProgressLabel.setVisibility(View.GONE);
        LinearLayout.LayoutParams copyLabelParams = new LinearLayout.LayoutParams(-1,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        copyLabelParams.topMargin = dp(8);
        statusCard.addView(copyProgressLabel, copyLabelParams);
        addPanel(content, statusCard);

        LinearLayout verifyCard = panel();
        add(verifyCard, text("01  /  СИСТЕМА", 10, LILAC, true), -2, 0);
        add(verifyCard, text("Проверить Rust и Cargo", 18, TEXT, true), -2, 7);
        TextView verifyNote = text("Установит встроенный ARM64 toolchain при первом запуске, затем проверит Rust, Cargo и пробную сборку .so.",
                12, MUTED, false);
        verifyNote.setLineSpacing(dp(2), 1.06f);
        add(verifyCard, verifyNote, -2, 5);
        run = primaryButton("Проверить среду");
        run.setOnClickListener(v -> start());
        add(verifyCard, run, dp(52), 13);
        addPanel(content, verifyCard);

        LinearLayout resourceCard = panel();
        add(resourceCard, text("02  /  HORIZON", 10, MINT, true), -2, 0);
        add(resourceCard, text("Подготовить игровые ресурсы", 18, TEXT, true), -2, 7);
        TextView resourceNote = text("Подготовщик использует точный commit Horizon из этого APK. Сначала ищет локальные файлы Minecraft, а при их отсутствии загружает оригинальные данные Mojang.",
                12, MUTED, false);
        resourceNote.setLineSpacing(dp(2), 1.06f);
        add(resourceCard, resourceNote, -2, 5);
        prepareResources = primaryButton("Подготовить ресурсы");
        prepareResources.setOnClickListener(v -> confirmPrepareResources());
        add(resourceCard, prepareResources, dp(52), 13);
        add(resourceCard, text("Нужны интернет и около 4 ГБ свободного места. Игровые файлы останутся на телефоне.",
                11, MUTED, false), -2, 9);
        addPanel(content, resourceCard);

        LinearLayout projectCard = panel();
        add(projectCard, text("03  /  ТВОЙ ПРОЕКТ", 10, LILAC, true), -2, 0);
        add(projectCard, text("Сборка Cargo-проекта", 18, TEXT, true), -2, 7);
        TextView projectNote = text("Выбери папку с Cargo.toml. Исходники будут скопированы в защищённое хранилище приложения, а release-сборка выполнится для Android arm64.",
                12, MUTED, false);
        projectNote.setLineSpacing(dp(2), 1.06f);
        add(projectCard, projectNote, -2, 5);

        LinearLayout projectInfo = new LinearLayout(this);
        projectInfo.setOrientation(LinearLayout.VERTICAL);
        projectInfo.setPadding(dp(12), dp(11), dp(12), dp(11));
        projectInfo.setBackground(surface(SURFACE_ALT, BORDER, 12));
        projectInfo.addView(text("ВЫБРАННАЯ ПАПКА", 9, MUTED, true));
        projectLabel = text("Папка Cargo-проекта не выбрана", 12, TEXT, true);
        add(projectInfo, projectLabel, -2, 4);
        add(projectCard, projectInfo, -2, 12);

        chooseProject = secondaryButton("Выбрать папку проекта");
        chooseProject.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, PICK_PROJECT);
        });
        add(projectCard, chooseProject, dp(50), 10);

        buildProject = primaryButton("Собрать release .so");
        buildProject.setEnabled(false);
        buildProject.setAlpha(0.42f);
        buildProject.setOnClickListener(v -> buildSelected());
        add(projectCard, buildProject, dp(52), 9);

        exportProject = secondaryButton("Экспортировать собранную .so");
        exportProject.setEnabled(false);
        exportProject.setAlpha(0.42f);
        exportProject.setOnClickListener(v -> exportArtifact());
        add(projectCard, exportProject, dp(50), 9);
        TextView limitation = text("Важно: .so — это нативная библиотека, не готовый мод .hmod. Для загрузки модов нужен подтверждённый SDK/ABI Horizon.",
                11, MUTED, false);
        limitation.setLineSpacing(dp(2), 1.05f);
        add(projectCard, limitation, -2, 10);
        addPanel(content, projectCard);

        LinearLayout logsCard = panel();
        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout logTitles = new LinearLayout(this);
        logTitles.setOrientation(LinearLayout.VERTICAL);
        logTitles.addView(text("OUTPUT", 9, MINT, true));
        logTitles.addView(text("Журнал операций", 16, TEXT, true));
        logHeader.addView(logTitles, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        logToggle = text("Скрыть", 11, MINT, true);
        logToggle.setPadding(dp(10), dp(7), dp(10), dp(7));
        logToggle.setBackground(surface(0x1F55E6C1, 0x5555E6C1, 20));
        logToggle.setOnClickListener(v -> setLogsExpanded(!logsExpanded));
        logHeader.addView(logToggle);
        logsCard.addView(logHeader);

        logScroll = new ScrollView(this);
        logScroll.setFillViewport(false);
        logScroll.setVerticalScrollBarEnabled(true);
        logScroll.setBackground(surface(0xFF070C13, 0xFF1F3040, 14));
        out = text("Журнал пуст. Запусти проверку или подготовку ресурсов.", 11, 0xFFD4E1EE, false);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextIsSelectable(true);
        out.setPadding(dp(12), dp(12), dp(12), dp(12));
        out.setLineSpacing(dp(2), 1.0f);
        logScroll.addView(out);
        LinearLayout.LayoutParams logParams = new LinearLayout.LayoutParams(-1, dp(248));
        logParams.topMargin = dp(13);
        logsCard.addView(logScroll, logParams);
        addPanel(content, logsCard);

        setContentView(root);

        String savedTree = getPreferences(MODE_PRIVATE).getString("cargo_project_tree", null);
        if (savedTree != null) {
            projectTree = Uri.parse(savedTree);
            buildProject.setEnabled(true);
            buildProject.setAlpha(1f);
            projectLabel.setText("Папка проекта сохранена");
        }
        if (lastArtifact != null && lastArtifact.isFile()) {
            exportProject.setEnabled(true);
            exportProject.setAlpha(1f);
        }

        File old = new File(getFilesDir(), "build-probe.log");
        if (old.isFile()) {
            try (InputStream in = new java.io.FileInputStream(old)) {
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) bytes.write(buf, 0, n);
                String savedLog = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                out.setText(savedLog);
                setStateFromLog(savedLog);
            } catch (IOException ignored) {
            }
        }
        if (getIntent().getBooleanExtra("tnlom_prepare_resources", false)) {
            getIntent().removeExtra("tnlom_prepare_resources");
            root.post(this::confirmPrepareResources);
        }
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private TextView text(String value, int sizeSp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private GradientDrawable surface(int fill, int stroke, int radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radiusDp));
        if (stroke != 0) shape.setStroke(dp(1), stroke);
        return shape;
    }

    private android.graphics.drawable.Drawable ripple(GradientDrawable fill, int radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(0x35FFFFFF), fill,
                surface(0xFFFFFFFF, 0, radiusDp));
    }

    private LinearLayout panel() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(surface(SURFACE, BORDER, 20));
        return card;
    }

    private void addPanel(LinearLayout parent, LinearLayout card) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(14);
        parent.addView(card, params);
    }

    private void add(LinearLayout parent, View child, int height, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, height);
        params.topMargin = dp(topMargin);
        parent.addView(child, params);
    }

    private Button primaryButton(String value) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(14);
        button.setTextColor(Color.rgb(5, 23, 24));
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {MINT, LILAC});
        fill.setCornerRadius(dp(15));
        button.setBackground(ripple(fill, 15));
        return button;
    }

    private Button secondaryButton(String value) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(14);
        button.setTextColor(TEXT);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        button.setBackground(ripple(surface(SURFACE_ALT, BORDER, 15), 15));
        return button;
    }

    private void setLogsExpanded(boolean expanded) {
        logsExpanded = expanded;
        logScroll.setVisibility(expanded ? View.VISIBLE : View.GONE);
        logToggle.setText(expanded ? "Скрыть" : "Показать");
    }

    private void setState(String value, int color) {
        if (stateLabel == null) return;
        stateLabel.setText(value);
        stateLabel.setTextColor(color);
    }

    private void setStateFromLog(String value) {
        String lower = value.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("ошибка") || lower.contains("error:") || lower.contains("failed")
                || lower.contains("permission denied") || lower.contains("не запустился")
                || lower.contains("не удалась")) {
            setState("Найдена ошибка — смотри журнал", RED);
        } else if (lower.contains("готово:") || lower.contains("готово") || lower.contains("экспортировано")) {
            setState("Операция завершена", MINT);
        }
    }

    private void setBusy(boolean busy, String label) {
        working = busy;
        if (busyIndicator != null) {
            busyIndicator.setVisibility(busy ? View.VISIBLE : View.GONE);
            if (!busy) {
                busyIndicator.setIndeterminate(true);
                busyIndicator.setProgress(0);
            }
        }
        if (!busy && copyProgressLabel != null) copyProgressLabel.setVisibility(View.GONE);
        setState(label, busy ? MINT : TEXT);
        if (run != null) run.setEnabled(!busy);
        if (prepareResources != null) prepareResources.setEnabled(!busy);
        if (chooseProject != null) chooseProject.setEnabled(!busy);
        if (buildProject != null) buildProject.setEnabled(!busy && projectTree != null);
        if (exportProject != null) exportProject.setEnabled(!busy && lastArtifact != null && lastArtifact.isFile());
    }

    private void updateProjectUi() {
        if (projectLabel != null) {
            projectLabel.setText(projectTree == null ? "Папка Cargo-проекта не выбрана"
                    : "Папка проекта подключена и сохранена");
        }
        if (buildProject != null) {
            boolean enabled = projectTree != null && !working;
            buildProject.setEnabled(enabled);
            buildProject.setAlpha(enabled ? 1f : 0.42f);
        }
        if (exportProject != null) {
            boolean enabled = lastArtifact != null && lastArtifact.isFile() && !working;
            exportProject.setEnabled(enabled);
            exportProject.setAlpha(enabled ? 1f : 0.42f);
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
        if (requestCode == PICK_PROJECT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            projectTree = data.getData();
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try { getContentResolver().takePersistableUriPermission(projectTree, flags); } catch (Exception ignored) {}
            getPreferences(MODE_PRIVATE).edit().putString("cargo_project_tree", projectTree.toString()).apply();
            updateProjectUi();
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
        setBusy(true, "Подготавливаю ресурсы Horizon…");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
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
                    setBusy(false, "Подготовка завершена");
                    setStateFromLog(out.getText().toString());
                    updateProjectUi();
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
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
        try (InputStream schemaInput = getAssets().open("horizon_resource_schema.txt");
             java.io.ByteArrayOutputStream schemaBytes = new java.io.ByteArrayOutputStream()) {
            byte[] schemaBuffer = new byte[128];
            for (int n; (n = schemaInput.read(schemaBuffer)) != -1; ) schemaBytes.write(schemaBuffer, 0, n);
            String schema = schemaBytes.toString("UTF-8").trim();
            if (!schema.matches("[1-9][0-9]*")) {
                throw new IOException("В APK отсутствует корректная Horizon resource schema.");
            }
            environment.put("TNLOM_HORIZON_RESOURCE_SCHEMA", schema);
        }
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
        environment.put("TERMUX_EXEC__PROC_SELF_EXE", python.getAbsolutePath());
        log("Готовлю ресурсы для Horizon commit " + commit + ".");
        log("Использую JDK: " + javaHome);
        log("Свободно во внутренней памяти: " + files.getUsableSpace() / (1L << 30) + " ГБ");
        log("Проверяю запуск Cargo через Android system-linker preload: " + preload.getName());
        File procSelfExeShim = new File(usr, "lib/libtermux-proc-self-exe.so");
        if (!procSelfExeShim.isFile()) {
            throw new IOException("Не установлен Android proc-self-exe shim: " + procSelfExeShim);
        }
        Map<String, String> javaEnvironment = new java.util.LinkedHashMap<>(environment);
        // Keep BOTH preload libraries from envOverrides:
        // 1) proc-self-exe shim makes OpenJDK resolve /proc/self/exe to java/javac.
        // 2) termux-exec system-linker preload intercepts OpenJDK's own execve()
        //    calls, which Android 10+ otherwise blocks for app-private binaries.
        // Do not clear TERMUX_EXEC__SYSTEM_LINKER_EXEC__MODE=force: it is required
        // for nested launches (java -> java/javac helper) inside the JDK runtime.
        javaEnvironment.put("LD_PRELOAD",
                procSelfExeShim.getAbsolutePath() + ":" + preload.getAbsolutePath());
        for (String tool : new String[] {"java", "javac"}) {
            File executable = new File(javaHome, "bin/" + tool);
            javaEnvironment.put("TERMUX_EXEC__PROC_SELF_EXE", executable.getAbsolutePath());
            log("Проверяю " + tool + " через linker64 + proc-self-exe + termux-exec preload...");
            int javaCode = exec(prefixed(linker, executable.getAbsolutePath(), "-version"),
                    javaEnvironment, 2);
            if (javaCode != 0) {
                throw new IOException("Не удалось запустить " + tool
                        + " из JDK 25 через Android linker (код " + javaCode
                        + "). Проверь установку toolchain и разрешения исполнения.");
            }
        }
        log("JDK 25: java и javac запускаются корректно.");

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
        if (complete) {
            // Android's tar implementation may extract archived ELF permissions
            // without the execute bit. Repair modes on every launch, including
            // already-installed toolchains, before any direct linker invocation.
            ensureJavaRuntimePermissions(usr);
            installProcSelfExeShim(usr);
            return usr;
        }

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
        // Normalize JDK ELF modes inside the staging tree, before replacing the
        // previous working toolchain. This preserves the old install on failure.
        ensureJavaRuntimePermissions(stagedUsr);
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
        installProcSelfExeShim(usr);
        return usr;
    }

    /**
     * Restore executable/search bits that may be dropped by Android's toybox tar.
     * The toolchain archive is SHA-256 verified, but archive mode bits are not
     * guaranteed to survive extraction on every Android build.
     */
    private void ensureJavaRuntimePermissions(File usr) throws IOException {
        File javaHome = new File(usr, "lib/jvm/java-25-openjdk");
        File bin = new File(javaHome, "bin");
        if (!bin.isDirectory()) {
            throw new IOException("В JDK 25 отсутствует каталог bin: " + bin);
        }

        // Every regular file in JDK/bin is a launcher/tool (java, javac, jar,
        // jlink, jmod, jshell, etc.). Repair all of them, not only java.
        ensureDirectorySearchable(usr);
        ensureDirectorySearchable(new File(usr, "lib"));
        ensureDirectorySearchable(new File(usr, "lib/jvm"));
        ensureDirectorySearchable(javaHome);
        ensureDirectorySearchable(bin);

        File[] launchers = bin.listFiles();
        if (launchers == null || launchers.length == 0) {
            throw new IOException("Не удалось прочитать JDK bin: " + bin);
        }
        for (File launcher : launchers) {
            if (launcher.isFile()) ensureFileExecutable(launcher, "JDK launcher");
        }

        // OpenJDK starts this helper when Java creates child processes.
        File spawnHelper = new File(javaHome, "lib/jspawnhelper");
        if (spawnHelper.exists()) ensureFileExecutable(spawnHelper, "JDK jspawnhelper");
        File jexec = new File(javaHome, "lib/jexec");
        if (jexec.exists()) ensureFileExecutable(jexec, "JDK jexec");

        File java = new File(bin, "java");
        File javac = new File(bin, "javac");
        ensureFileExecutable(java, "java");
        ensureFileExecutable(javac, "javac");
        log("JDK permissions fixed: java=0" + fileMode(java)
                + ", javac=0" + fileMode(javac)
                + "; canExecute(java)=" + java.canExecute()
                + ", canExecute(javac)=" + javac.canExecute());
    }

    private void ensureDirectorySearchable(File directory) throws IOException {
        if (!directory.isDirectory()) {
            throw new IOException("Каталог JDK отсутствует: " + directory);
        }
        try {
            StructStat stat = Os.stat(directory.getAbsolutePath());
            int repairedMode = stat.st_mode | 0555;
            if (repairedMode != stat.st_mode) {
                Os.chmod(directory.getAbsolutePath(), repairedMode);
            }
            if (!directory.canExecute()) {
                throw new IOException("Нет права прохода (execute/search) к каталогу: "
                        + directory + "; mode=0" + Integer.toOctalString(Os.stat(
                                directory.getAbsolutePath()).st_mode & 0777));
            }
        } catch (ErrnoException e) {
            throw new IOException("Не удалось восстановить права каталога " + directory
                    + ": errno=" + e.errno, e);
        }
    }

    private void ensureFileExecutable(File file, String label) throws IOException {
        if (!file.isFile()) {
            throw new IOException("Файл " + label + " отсутствует: " + file);
        }
        try {
            StructStat stat = Os.stat(file.getAbsolutePath());
            int repairedMode = stat.st_mode | 0555;
            if (repairedMode != stat.st_mode) {
                Os.chmod(file.getAbsolutePath(), repairedMode);
            }
            if (!file.canRead() || !file.canExecute()) {
                StructStat after = Os.stat(file.getAbsolutePath());
                throw new IOException("Нет прав на запуск " + label + ": " + file
                        + "; mode=0" + Integer.toOctalString(after.st_mode & 0777)
                        + "; readable=" + file.canRead()
                        + "; executable=" + file.canExecute());
            }
        } catch (ErrnoException e) {
            throw new IOException("Не удалось изменить права " + label + ": " + file
                    + "; errno=" + e.errno, e);
        }
    }

    private String fileMode(File file) throws IOException {
        try {
            return Integer.toOctalString(Os.stat(file.getAbsolutePath()).st_mode & 0777);
        } catch (ErrnoException e) {
            throw new IOException("Не удалось прочитать режим файла: " + file, e);
        }
    }

    private void installProcSelfExeShim(File usr) throws IOException {
        File lib = new File(usr, "lib");
        if (!lib.isDirectory() && !lib.mkdirs()) {
            throw new IOException("Не удалось создать каталог библиотек toolchain: " + lib);
        }
        File target = new File(lib, "libtermux-proc-self-exe.so");
        File temporary = new File(lib, "libtermux-proc-self-exe.so.part");
        try (InputStream in = getAssets().open("libtermux-proc-self-exe.so");
             FileOutputStream outFile = new FileOutputStream(temporary)) {
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) != -1; ) outFile.write(buffer, 0, n);
        } catch (IOException e) {
            temporary.delete();
            throw new IOException("В APK отсутствует Android proc-self-exe shim. Пересобери актуальный APK.", e);
        }
        if (target.exists() && !target.delete()) {
            temporary.delete();
            throw new IOException("Не удалось заменить proc-self-exe shim: " + target);
        }
        if (!temporary.renameTo(target)) {
            temporary.delete();
            throw new IOException("Не удалось установить proc-self-exe shim: " + target);
        }
        if (!target.setReadable(true, true) || !target.isFile()) {
            throw new IOException("Не удалось подготовить proc-self-exe shim для загрузки: " + target);
        }
    }

    private void buildSelected() {
        if (working || projectTree == null) return;
        setBusy(true, "Собираю Cargo-проект…");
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
                if (lastArtifact != null) {
                    log("Найдена библиотека для экспорта: " + lastArtifact.getName());
                    runOnUiThread(this::updateProjectUi);
                } else {
                    log("В release не найдена .so. Проверь crate-type = [\"cdylib\"] в Cargo.toml.");
                }
                log("ПРИМЕЧАНИЕ: .so пока не упаковывается в .hmod и не загружается в Horizon.");
            } catch (Throwable e) {
                log("ОШИБКА: " + e);
            } finally {
                runOnUiThread(() -> {
                    setBusy(false, "Сборка завершена");
                    setStateFromLog(out.getText().toString());
                    updateProjectUi();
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
        setBusy(true, "Проверяю Rust и Cargo…");
        out.setText("");
        new File(getFilesDir(), "build-probe.log").delete();
        new Thread(() -> {
            try {
                probe();
            } catch (Throwable e) {
                log("ОШИБКА: " + e);
            } finally {
                runOnUiThread(() -> {
                    setBusy(false, "Проверка завершена");
                    setStateFromLog(out.getText().toString());
                    updateProjectUi();
                });
            }
        }, "build-probe").start();
    }

    private void updateCopyProgress(String line) {
        final String prefix = "TNLOM_COPY_PROGRESS|";
        if (!line.startsWith(prefix)) return;
        String[] parts = line.substring(prefix.length()).split("\\|", -1);
        if (parts.length != 4) return;
        try {
            long filesDone = Long.parseLong(parts[0]);
            long totalFiles = Long.parseLong(parts[1]);
            long bytesDone = Long.parseLong(parts[2]);
            long totalBytes = Long.parseLong(parts[3]);
            int percent = totalBytes > 0
                    ? (int) Math.max(0, Math.min(100, bytesDone * 100 / totalBytes))
                    : totalFiles > 0 ? (int) Math.max(0, Math.min(100, filesDone * 100 / totalFiles)) : 100;
            runOnUiThread(() -> {
                if (busyIndicator != null) {
                    busyIndicator.setIndeterminate(false);
                    busyIndicator.setMax(1000);
                    busyIndicator.setProgress(percent * 10);
                    busyIndicator.setProgressTintList(ColorStateList.valueOf(MINT));
                    busyIndicator.setProgressBackgroundTintList(ColorStateList.valueOf(BORDER));
                }
                if (copyProgressLabel != null) {
                    String fileCount = String.format(java.util.Locale.ROOT, "%,d / %,d файлов",
                            filesDone, totalFiles);
                    String byteCount = android.text.format.Formatter.formatShortFileSize(this, bytesDone)
                            + " / " + android.text.format.Formatter.formatShortFileSize(this, totalBytes);
                    copyProgressLabel.setText("Копирование Horizon: " + percent + "%  ·  "
                            + fileCount + "  ·  " + byteCount);
                    copyProgressLabel.setVisibility(View.VISIBLE);
                }
                if (stateLabel != null) stateLabel.setText("Копирую файлы Horizon…");
            });
        } catch (NumberFormatException ignored) {
        }
    }

    private synchronized void log(String line) {
        if (line.startsWith("TNLOM_COPY_PROGRESS|")) {
            updateCopyProgress(line);
            return;
        }
        String message = line + "\n";
        runOnUiThread(() -> {
            if (out == null) return;
            String current = out.getText().toString();
            if (current.startsWith("Журнал пуст.")) current = "";
            if (current.length() + message.length() > MAX_LOG_CHARS) {
                current = current.substring(Math.max(0, current.length() - MAX_LOG_CHARS / 2));
            }
            out.setText(current + message);
            if (logScroll != null) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
            setStateFromLog(message);
        });
        File logFile = new File(getFilesDir(), "build-probe.log");
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        boolean append = logFile.isFile() && logFile.length() + bytes.length <= MAX_LOG_FILE;
        try (FileOutputStream f = new FileOutputStream(logFile, append)) {
            if (!append) f.write("[старые строки журнала удалены из-за ограничения размера]\n"
                    .getBytes(StandardCharsets.UTF_8));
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
        if (preload != null) {
            File procSelfExeShim = new File(usr, "lib/libtermux-proc-self-exe.so");
            String preloadValue = procSelfExeShim.isFile()
                    ? procSelfExeShim.getAbsolutePath() + ":" + preload.getPath()
                    : preload.getPath();
            m.put("LD_PRELOAD", preloadValue);
        }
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
