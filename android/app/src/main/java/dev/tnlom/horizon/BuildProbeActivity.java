package dev.tnlom.horizon;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.database.Cursor;
import android.provider.DocumentsContract;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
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
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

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
    private Uri projectTree;
    private File lastArtifact;
    private boolean working;
    private static final int PICK_PROJECT = 4107;
    private static final int EXPORT_ARTIFACT = 4108;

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
        ScrollView scroll = new ScrollView(this);
        scroll.addView(out);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        String savedTree = getPreferences(MODE_PRIVATE).getString("cargo_project_tree", null);
        if (savedTree != null) {
            projectTree = Uri.parse(savedTree);
            buildProject.setEnabled(true);
        }
        File old = new File(getFilesDir(), "build-probe.log");
        if (old.isFile()) {
            try (InputStream in = new java.io.FileInputStream(old)) {
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) bytes.write(buf, 0, n);
                out.setText(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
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
            buildProject.setEnabled(true);
            log("Выбрана папка проекта: " + projectTree);
        }
    }

    private void buildSelected() {
        if (working || projectTree == null) return;
        working = true;
        run.setEnabled(false);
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
                String rootId = DocumentsContract.getTreeDocumentId(projectTree);
                copyDocumentTree(projectTree, rootId, project);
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
                File preload = firstExisting(usr, "lib/libtermux-exec-ld-preload.so", "lib/libtermux-exec.so");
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

    private void copyDocumentTree(Uri tree, String documentId, File destination) throws Exception {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId);
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor cursor = getContentResolver().query(children, columns, null, null, null)) {
            if (cursor == null) throw new IOException("Не удалось прочитать выбранную папку");
            while (cursor.moveToNext()) {
                String id = cursor.getString(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                if (name == null || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\"))
                    continue;
                File child = new File(destination, name);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (name.equals(".git") || name.equals("target") || name.equals(".gradle") || name.equals(".idea"))
                        continue;
                    if (child.mkdirs() || child.isDirectory()) copyDocumentTree(tree, id, child);
                } else {
                    Uri fileUri = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                    try (InputStream in = getContentResolver().openInputStream(fileUri);
                         FileOutputStream outFile = new FileOutputStream(child)) {
                        if (in == null) throw new IOException("Не удалось открыть " + name);
                        byte[] buffer = new byte[65536]; int n;
                        while ((n = in.read(buffer)) != -1) outFile.write(buffer, 0, n);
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

    private void deleteTree(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        if (file.exists()) file.delete();
    }

    private void start() {
        if (working) return;
        working = true;
        run.setEnabled(false);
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
            });
        }, "build-probe").start();
    }

    private void log(String line) {
        runOnUiThread(() -> out.append(line + "\n"));
        try (FileOutputStream f = new FileOutputStream(new File(getFilesDir(), "build-probe.log"), true)) {
            f.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private void probe() throws Exception {
        new File(getFilesDir(), "build-probe.log").delete();
        File files = getFilesDir();
        File usr = new File(files, "usr");
        log("Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), "
                + Arrays.toString(Build.SUPPORTED_ABIS));
        log("Свободно: " + files.getUsableSpace() / (1 << 20) + " МБ");
        if (!new File(usr, "bin/rustc").exists() || !new File(usr, "bin/cargo").exists()) {
            File tgz = new File(files, "toolchain.tar.gz");
            download(tgz);
            log("Распаковываю...");
            List<String> tar = Arrays.asList("/system/bin/tar", "-xzf", tgz.getPath(), "-C", files.getPath());
            int code = exec(tar, null);
            if (code != 0 || !new File(usr, "bin/rustc").exists()) {
                log("Распаковка не удалась (код " + code + ")");
                return;
            }
            tgz.delete();
        }
        log("Компилятор на месте: " + usr);
        String linker = Build.SUPPORTED_64_BIT_ABIS.length > 0 ? "/system/bin/linker64" : "/system/bin/linker";
        new File(files, "home").mkdirs();
        new File(files, "tmp").mkdirs();
        File preload = firstExisting(usr, "lib/libtermux-exec-ld-preload.so", "lib/libtermux-exec.so");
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

    private static List<String> prefixed(String linker, String... args) {
        List<String> list = new ArrayList<>();
        list.add(linker);
        list.addAll(Arrays.asList(args));
        return list;
    }

    private static Map<String, String> envOverrides(File files, File usr, File preload) {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("PREFIX", usr.getPath());
        m.put("HOME", new File(files, "home").getPath());
        m.put("TMPDIR", new File(files, "tmp").getPath());
        m.put("PATH", new File(usr, "bin").getPath() + ":/system/bin");
        m.put("LD_LIBRARY_PATH", new File(usr, "lib").getPath());
        if (preload != null) m.put("LD_PRELOAD", preload.getPath());
        m.put("RUST_BACKTRACE", "1");
        return m;
    }

    private Map<String, String> env(File files, File usr, File preload) {
        return envOverrides(files, usr, preload);
    }

    private int exec(List<String> command, Map<String, String> env) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
        if (env != null) pb.environment().putAll(env);
        Process p = pb.start();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) log(line);
        }
        if (!p.waitFor(30, TimeUnit.MINUTES)) {
            p.destroyForcibly();
            log("Слишком долго, остановил");
            return -1;
        }
        return p.exitValue();
    }

    private void download(File target) throws Exception {
        log("Скачиваю компилятор...");
        HttpURLConnection c = (HttpURLConnection) new URL(PACKAGE_URL).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", "TNLOM-android");
        if (c.getResponseCode() != 200) {
            throw new IOException("HTTP " + c.getResponseCode()
                    + (c.getResponseCode() == 404 ? ": пакет не опубликован, запусти Build toolchain package в Actions" : ""));
        }
        long total = c.getContentLengthLong(), got = 0, next = 0;
        try (InputStream in = c.getInputStream(); FileOutputStream f = new FileOutputStream(target)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                f.write(buf, 0, n);
                got += n;
                if (total > 0 && got * 100 / total >= next) {
                    log("  " + next + "% (" + got / (1 << 20) + " МБ)");
                    next += 10;
                }
            }
        }
        verifyToolchainDigest(target);
    }

    private void verifyToolchainDigest(File archive) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(PACKAGE_URL + ".sha256").openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "TNLOM-android");
        if (c.getResponseCode() != 200) {
            archive.delete();
            throw new IOException("SHA-256 файл не опубликован. Перезапусти workflow Build toolchain package.");
        }
        String expected;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            expected = reader.readLine();
        }
        if (expected == null) {
            archive.delete();
            throw new IOException("Пустой SHA-256 файл toolchain");
        }
        expected = expected.trim().split("\\s+")[0].toLowerCase(java.util.Locale.ROOT);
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
