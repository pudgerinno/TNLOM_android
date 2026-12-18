package dev.tnlom.horizon;

import android.app.Activity;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Probe for building native mods inside the app: downloads the Rust toolchain package, runs rustc
 * through the system linker (Android refuses to execute files from the app's data directory
 * directly), compiles a tiny library with it and loads that library. Reports every step on screen
 * and in files/build-probe.log.
 */
public class BuildProbeActivity extends Activity {
    private static final String PACKAGE_URL =
            "https://github.com/pudgerinno/TNLOM_android/releases/download/toolchain/toolchain-aarch64.tar.gz";

    private TextView out;
    private Button run;
    private boolean working;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        int pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 16, getResources().getDisplayMetrics());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0f1117"));
        root.setPadding(pad, pad * 2, pad, pad);
        TextView title = new TextView(this);
        title.setText("Проверка сборки модов");
        title.setTextColor(Color.WHITE);
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        TextView note = new TextView(this);
        note.setText("Скачивает компилятор (несколько сотен МБ, нужен Wi-Fi), собирает крошечную библиотеку и "
                + "пробует её загрузить. Ничего в игре не меняет.");
        note.setTextColor(Color.parseColor("#9aa3b2"));
        note.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(note);
        run = new Button(this);
        run.setText("Запустить проверку");
        run.setOnClickListener(v -> start());
        root.addView(run);
        out = new TextView(this);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextSize(12);
        out.setTextColor(Color.parseColor("#d6dbe5"));
        out.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(out);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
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
        if (!new File(usr, "bin/rustc").exists()) {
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

    private void download(File target) throws IOException {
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
    }
}
