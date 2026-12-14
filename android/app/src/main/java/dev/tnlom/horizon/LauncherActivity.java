package dev.tnlom.horizon;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Start screen: storage access, importing the prepared resources, the log, and starting the game. */
public class LauncherActivity extends Activity {
    private static final String VERSION = "26.3";
    private static final int PICK_ZIP = 1;
    private static final int PICK_MOD = 2;
    private static final int BACKGROUND = 0xFF0E0F14, CARD = 0xFF191A22, TEXT = 0xFFEDEDF2;
    private static final int MUTED = 0xFF8B8C96, ACCENT = 0xFF9B87FF, READY = 0xFF59D98E;

    private final File shared = new File(Environment.getExternalStorageDirectory(), "Horizon");
    private TextView status;
    private TextView log;
    private Button access, pick, play;
    private volatile boolean importing;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(24), dp(24), dp(24), dp(24));
        column.addView(text("MINECRAFT " + VERSION, 12, MUTED));
        column.addView(text("Horizon", 40, TEXT));

        status = text("", 15, MUTED);
        status.setPadding(0, dp(4), 0, dp(12));
        column.addView(status);
        play = button(column, "Играть", v -> startActivity(new Intent(this, MainActivity.class)));
        paint(play, ACCENT, BACKGROUND);
        access = button(column, "Дать доступ к файлам", v -> requestAccess());
        pick = button(column, "Импортировать Horizon-" + VERSION + ".zip", v -> pickZip());
        button(column, "Добавить мод (.hmod)", v -> pickMod());
        button(column, "Проверить Java", v -> checkJava());
        button(column, "Показать лог", v -> log.setText(tail()));
        button(column, "Скопировать лог", v -> getSystemService(ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText("log", tail())));
        log = text("", 12, MUTED);
        log.setTextIsSelectable(true);
        column.addView(log);

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(column);
        scroll.setBackgroundColor(BACKGROUND);
        getWindow().setStatusBarColor(BACKGROUND);
        getWindow().setNavigationBarColor(BACKGROUND);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        refresh();
    }

    private Button button(LinearLayout parent, String text, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(action);
        paint(b, CARD, TEXT);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        params.topMargin = dp(8);
        parent.addView(b, params);
        return b;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private void paint(Button button, int fill, int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(26));
        button.setBackground(shape);
        button.setTextColor(color);
    }

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } else {
            requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE}, 0);
        }
    }

    private void refresh() {
        boolean allowed = hasAccess();
        boolean ready = allowed && new File(shared, VERSION + "/horizon-resources.json").isFile();
        access.setVisibility(allowed ? View.GONE : View.VISIBLE);
        pick.setEnabled(allowed && !importing);
        status.setTextColor(ready ? READY : MUTED);
        play.setAlpha(ready && !importing ? 1f : 0.4f);
        pick.setAlpha(allowed && !importing ? 1f : 0.4f);
        play.setEnabled(ready && !importing);
        if (importing) return;
        status.setText(!allowed ? "Нужен доступ ко всем файлам."
                : ready ? "Ресурсы " + VERSION + " на месте."
                : "Ресурсов нет. Запусти prepare_on_phone.py в Termux или импортируй Horizon-" + VERSION + ".zip.");
    }

    private void pickZip() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        startActivityForResult(intent, PICK_ZIP);
    }

    private void pickMod() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, PICK_MOD);
    }

    /** Copies a package into the game's mods folder; the game's Mods screen turns it on. */
    private void addMod(Uri uri) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(
                uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        }
        if (name == null || !name.endsWith(".hmod") || name.contains("/")) {
            status.setText("Нужен файл с расширением .hmod");
            return;
        }
        File mods = new File(getFilesDir(), "horizon-mods");
        if (!mods.isDirectory() && !mods.mkdirs()) {
            status.setText("Не удалось создать папку модов");
            return;
        }
        byte[] buffer = new byte[1 << 16];
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(new File(mods, name))) {
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            status.setText("Мод " + name + " добавлен. Включи его в игре в меню модов.");
        } catch (IOException e) {
            status.setText("Не удалось добавить мод: " + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == PICK_MOD && result == RESULT_OK && data != null) {
            addMod(data.getData());
            return;
        }
        if (request != PICK_ZIP || result != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        importing = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        refresh();
        status.setText("Распаковываю...");
        new Thread(() -> {
            String error = null;
            try {
                unpack(uri);
            } catch (IOException | RuntimeException e) {
                error = String.valueOf(e.getMessage());
            }
            String failed = error;
            runOnUiThread(() -> {
                importing = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                refresh();
                if (failed != null) status.setText("Импорт не удался: " + failed);
            });
        }).start();
    }

    /** Unpacks into a temporary folder first, so a broken archive leaves the old resources alone. */
    private void unpack(Uri uri) throws IOException {
        File temp = new File(shared, "import.tmp");
        delete(temp);
        String root = temp.getCanonicalPath() + File.separator;
        byte[] buffer = new byte[1 << 16];
        int count = 0;
        try (InputStream in = getContentResolver().openInputStream(uri);
             ZipInputStream zip = new ZipInputStream(in)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                if (entry.isDirectory()) continue;
                File out = new File(temp, entry.getName());
                if (!out.getCanonicalPath().startsWith(root)) throw new IOException("плохой путь в архиве");
                File dir = out.getParentFile();
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("не создать " + dir);
                try (OutputStream stream = new FileOutputStream(out)) {
                    for (int n; (n = zip.read(buffer)) > 0; ) stream.write(buffer, 0, n);
                }
                if (++count % 250 == 0) {
                    int done = count;
                    runOnUiThread(() -> status.setText("Распаковываю: " + done + " файлов"));
                }
            }
        }
        File fresh = new File(temp, VERSION);
        if (!new File(fresh, "horizon-resources.json").isFile()) {
            delete(temp);
            throw new IOException("в архиве нет " + VERSION + "/horizon-resources.json");
        }
        File target = new File(shared, VERSION);
        delete(target);
        if (!fresh.renameTo(target)) throw new IOException("не переименовать " + fresh);
        delete(temp);
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }

    /** Unpacks the bundled JRE once per install and runs `java -version` with it. */
    private void checkJava() {
        log.setText("Проверяю Java, первый раз это может занять минуту...");
        new Thread(() -> {
            String result;
            try {
                result = runJava(unpackJre(), "-Xmx256m", "-version");
            } catch (IOException | InterruptedException e) {
                result = "Ошибка: " + e;
            }
            String text = result;
            runOnUiThread(() -> log.setText(text));
        }).start();
    }

    private synchronized File unpackJre() throws IOException {
        File jre = new File(getFilesDir(), "jre");
        long installed = new File(getApplicationInfo().sourceDir).lastModified();
        File mark = new File(jre, ".installed-" + installed);
        if (mark.isFile()) return jre;
        delete(jre);
        String root = jre.getCanonicalPath() + File.separator;
        byte[] buffer = new byte[1 << 16];
        try (ZipInputStream zip = new ZipInputStream(getAssets().open("jre.zip"))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                File out = new File(jre, entry.getName());
                if (entry.isDirectory()) continue;
                if (!out.getCanonicalPath().startsWith(root)) throw new IOException("плохой путь");
                File dir = out.getParentFile();
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("не создать " + dir);
                try (OutputStream stream = new FileOutputStream(out)) {
                    for (int n; (n = zip.read(buffer)) > 0; ) stream.write(buffer, 0, n);
                }
            }
        }
        if (!mark.createNewFile()) throw new IOException("не создать " + mark);
        return jre;
    }

    private String runJava(File jre, String... args) throws IOException, InterruptedException {
        String libs = getApplicationInfo().nativeLibraryDir;
        String[] command = new String[args.length + 1];
        command[0] = libs + "/libjavarun.so";
        System.arraycopy(args, 0, command, 1, args.length);
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        String lib = new File(jre, "lib").getPath();
        builder.environment().put("JAVA_HOME", jre.getPath());
        builder.environment().put("LD_LIBRARY_PATH", lib + ":" + lib + "/jli:" + lib + "/server:" + libs);
        builder.environment().put("HOME", getFilesDir().getPath());
        builder.environment().put("TMPDIR", getCacheDir().getPath());
        Process process = builder.start();
        StringBuilder output = new StringBuilder();
        byte[] buffer = new byte[4096];
        try (InputStream in = process.getInputStream()) {
            for (int n; (n = in.read(buffer)) > 0; ) {
                output.append(new String(buffer, 0, n, StandardCharsets.UTF_8));
            }
        }
        return output + "\nКод выхода: " + process.waitFor();
    }

    /** The last 16 KB of the game's log. */
    private String tail() {
        File file = new File(shared, "log.txt");
        if (!file.isFile()) file = new File(getFilesDir(), "log.txt");
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            byte[] bytes = new byte[(int) Math.min(in.length(), 16384)];
            in.seek(in.length() - bytes.length);
            in.readFully(bytes);
            return bytes.length == 0 ? "Лог пуст." : new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "Лога пока нет.";
        }
    }
}
