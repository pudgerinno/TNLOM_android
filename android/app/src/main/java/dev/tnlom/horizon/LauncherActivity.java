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

import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import java.util.Calendar;
import java.util.Random;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Display;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.view.inputmethod.EditorInfo;
import android.widget.CompoundButton;
import android.widget.ProgressBar;
import android.widget.Switch;
import java.util.zip.ZipFile;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Start screen in the look of the desktop TNLOM: pages for the game, mods, profile, settings, log. */
public class LauncherActivity extends Activity {
    private static final int PICK_ZIP = 1;
    private static final int PICK_MOD = 2;
    private static final int PICK_PACK = 3;
    private static final int HOME = 0, MODS = 1, PROFILE = 2, SETTINGS = 3, LOG = 4, CATALOG = 5, PACKS = 6, VERSIONS = 7;
    private static final String[] PAGES = {"Horizon", "Мои моды", "Профиль", "Настройки", "Журнал", "Каталог", "Ресурспаки", "Версии"};
    private static final long MAX_RESOURCE_ARCHIVE = 3L << 30;
    private static final long MAX_RESOURCE_EXPANDED = 6L << 30;
    private static final int MAX_RESOURCE_FILES = 100000;
    private static final long MAX_IMPORTED_PACKAGE = 512L << 20;

    /* Two themes: background, sidebar, card, card border, button border, accent, second accent,
       banner top, banner bottom. */
    private static final String[] THEMES = {"Aurora", "Новогодняя"};
    private static final int[][] COLORS = {
        // Aurora: deep graphite, cool navy surfaces, mint + electric-lilac accents.
        {0xFF080D14, 0xFF0D1520, 0xFF111E2C, 0xFF213447, 0xFF2B4358, 0xFF55E6C1, 0xFF8A8CFF, 0xFF103C47, 0xFF171B39},
        // Winter theme remains available as an optional palette.
        {0xFF0B1410, 0xFF101C16, 0xFF15251D, 0xFF234233, 0xFF2C5240, 0xFFE5484D, 0xFFF5C451, 0xFF9B1C24, 0xFF0B2A1B},
    };
    private static final int TEXT = 0xFFF1F6FC, MUTED = 0xFF91A4B8, OK = 0xFF55E6C1;
    private static final int WARN = 0xFFFBBF24, BAD = 0xFFF87171;

    private final File shared = new File(Environment.getExternalStorageDirectory(), "Horizon");

    /** Resource format expected by the native library bundled into this APK. */
    private int expectedResourceSchema() {
        try (InputStream in = getAssets().open("horizon_resource_schema.txt");
             java.io.BufferedReader reader = new java.io.BufferedReader(
                     new java.io.InputStreamReader(in, StandardCharsets.UTF_8))) {
            int value = Integer.parseInt(reader.readLine().trim());
            return value > 0 ? value : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    /** Resources are valid only for the exact Horizon commit, Minecraft version and schema in this APK. */
    private boolean resourcesMatchInstalledBuild(File folder) {
        String expected = installedBuild()[1];
        if (!expected.matches("[0-9a-fA-F]{40}")) return false;
        File metadata = new File(folder, "horizon-resources.json");
        if (!metadata.isFile() || metadata.length() <= 0 || metadata.length() > (1 << 20)) return false;
        int schema = expectedResourceSchema();
        if (schema <= 0) return false;
        try (InputStream in = new FileInputStream(metadata)) {
            JSONObject info = new JSONObject(new String(readAll(in, 1 << 20), StandardCharsets.UTF_8));
            if (info.optInt("schema", -1) != schema
                    || !folder.getName().equals(info.optString("minecraft", ""))) return false;
        } catch (IOException | JSONException | RuntimeException e) {
            return false;
        }
        File marker = new File(new File(shared, ".tnlom-commits"), folder.getName() + ".txt");
        if (!marker.isFile() || marker.length() > 128) return false;
        try (InputStream in = new FileInputStream(marker)) {
            byte[] bytes = new byte[128];
            int n = in.read(bytes);
            return n > 0 && markerText(new String(bytes, 0, n, StandardCharsets.UTF_8))
                    .equalsIgnoreCase(expected);
        } catch (IOException e) {
            return false;
        }
    }

    /** Accept legacy marker files that ended in the two literal characters "\\n". */
    private String markerText(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.endsWith("\\n")) {
            normalized = normalized.substring(0, normalized.length() - 2).trim();
        }
        return normalized;
    }

    /** Active Minecraft resource version, filtered by the current APK's exact Horizon commit. */
    private String minecraftVersion() {
        File currentFile = new File(shared, "current-version.txt");
        if (currentFile.isFile() && currentFile.length() <= 128) {
            try (InputStream in = new FileInputStream(currentFile)) {
                byte[] bytes = new byte[128];
                int n = in.read(bytes);
                String current = n > 0 ? markerText(new String(bytes, 0, n, StandardCharsets.UTF_8)) : "";
                if (current.matches("[A-Za-z0-9._-]+")
                        && resourcesMatchInstalledBuild(new File(shared, current))) {
                    if (prefs != null) prefs.edit().putString("minecraftVersion", current).apply();
                    return current;
                }
            } catch (IOException ignored) {
            }
        }
        String saved = prefs == null ? null : prefs.getString("minecraftVersion", null);
        if (saved != null && saved.matches("[A-Za-z0-9._-]+")
                && resourcesMatchInstalledBuild(new File(shared, saved))
                && rememberCurrentVersion(saved)) return saved;
        File[] entries = shared.listFiles();
        if (entries != null) {
            for (File entry : entries) {
                if (entry.isDirectory() && entry.getName().matches("[A-Za-z0-9._-]+")
                        && resourcesMatchInstalledBuild(entry)
                        && rememberCurrentVersion(entry.getName())) {
                    return entry.getName();
                }
            }
        }
        return null;
    }

    /** Repairs current-version.txt after a process died in the middle of a resource install. */
    private boolean rememberCurrentVersion(String version) {
        File current = new File(shared, "current-version.txt");
        File temp = new File(shared, "current-version.txt.part");
        File backup = new File(shared, "current-version.txt.previous");
        if (backup.exists()) {
            if (current.exists()) delete(backup);
            else if (!backup.renameTo(current)) return false;
        }
        if (current.isFile() && current.length() <= 128) {
            try (InputStream in = new FileInputStream(current)) {
                byte[] bytes = new byte[128];
                int n = in.read(bytes);
                if (n > 0 && version.equals(markerText(new String(bytes, 0, n, StandardCharsets.UTF_8)))) {
                    if (prefs != null) prefs.edit().putString("minecraftVersion", version).apply();
                    return true;
                }
            } catch (IOException ignored) {
            }
        }
        delete(temp);
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write((version + "\n").getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            delete(temp);
            return false;
        }
        if (current.exists() && !current.renameTo(backup)) {
            delete(temp);
            return false;
        }
        if (!temp.renameTo(current)) {
            if (backup.exists()) backup.renameTo(current);
            delete(temp);
            return false;
        }
        delete(backup);
        if (prefs != null) prefs.edit().putString("minecraftVersion", version).apply();
        return true;
    }

    private SharedPreferences prefs;
    private int[] c;
    private int page;
    private LinearLayout nav, content;
    private ScrollView scroll;
    private TextView status, log;
    private volatile boolean importing;
    private boolean errorsOnly;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        c = COLORS[themeIndex()];
        page = state == null ? HOME : state.getInt("page", HOME);
        // Arguments written by hand before this screen existed are kept as the extra ones.
        if (!prefs.contains("extra") && hasAccess()) {
            String old = readArgs();
            if (!old.isEmpty()) prefs.edit().putString("extra", old).apply();
        }

        boolean wide = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(c[0]);

        nav = new LinearLayout(this);
        nav.setOrientation(wide ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(c[1]);
        nav.setGravity(wide ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER);
        nav.setPadding(dp(6), dp(8), dp(6), dp(8));

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(18), dp(18), dp(28));
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content);
        LinearLayout.LayoutParams body = wide
                ? new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1)
                : new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        if (wide) {
            ScrollView rail = new ScrollView(this);
            rail.setBackgroundColor(c[1]);
            rail.addView(nav);
            root.addView(rail, new LinearLayout.LayoutParams(dp(88), LinearLayout.LayoutParams.MATCH_PARENT));
            root.addView(scroll, body);
        } else {
            root.addView(scroll, body);
            root.addView(nav, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        getWindow().setStatusBarColor(c[0]);
        getWindow().setNavigationBarColor(c[1]);
        setContentView(root);
        // The game keeps its process alive with a notification; Android 13 asks for it once.
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("askedNotifications", false)
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("askedNotifications", true).apply();
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("page", page);
    }

    @Override
    protected void onResume() {
        super.onResume();
        show(page);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        show(page);
    }

    private void show(int next) {
        if (page != next) scroll.scrollTo(0, 0);
        page = next;
        nav.removeAllViews();
        boolean wide = nav.getOrientation() == LinearLayout.VERTICAL;
        // Profile and log live under Settings.
        int lit = page == PROFILE || page == LOG || page == VERSIONS ? SETTINGS : page;
        int[][] tabs = {{HOME, 0}, {CATALOG, 1}, {MODS, 2}, {PACKS, 3}, {SETTINGS, 4}};
        String[] names = {"Игра", "Каталог", "Моды", "Паки", "Настройки"};
        for (int[] tab : tabs) {
            int target = tab[0];
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(0, dp(4), 0, dp(4));
            item.setBackground(ripple(null, 14));
            NavIcon icon = new NavIcon(this, tab[1], target == lit, c[5]);
            item.addView(icon, new LinearLayout.LayoutParams(dp(56), dp(30)));
            TextView label = text(names[tab[1]], 11, target == lit ? TEXT : MUTED, target == lit);
            label.setGravity(Gravity.CENTER);
            label.setSingleLine(true);
            item.addView(label);
            item.setOnClickListener(v -> show(target));
            LinearLayout.LayoutParams params = wide
                    ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT)
                    : new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            if (wide) params.bottomMargin = dp(6);
            nav.addView(item, params);
        }
        content.removeAllViews();
        status = null;
        log = null;
        switch (page) {
            case MODS: modsPage(); break;
            case PACKS: packsPage(); break;
            case PROFILE:
            case SETTINGS: settingsPage(); break;
            case LOG: logPage(); break;
            case CATALOG: catalogPage(); break;
            case VERSIONS: versionsPage(); break;
            default: homePage();
        }
    }

    private void homePage() {
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(20), dp(22), dp(20), dp(22));
        hero.setBackground(banner());
        hero.addView(new LogoView(this, newYear()), new LinearLayout.LayoutParams(dp(82), dp(82)));

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(16), 0, 0, 0);
        words.addView(text("TNLOM  /  ANDROID EDITION", 10, 0xCCFFFFFF, true));
        words.addView(text("Horizon", 36, 0xFFFFFFFF, true));
        words.addView(text("Minecraft  ·  Vulkan  ·  ARM64", 12, 0xDDEBFFF9, false));
        TextView nativeTag = text("NATIVE CLIENT", 9, 0xFFFFFFFF, true);
        nativeTag.setLetterSpacing(0.12f);
        nativeTag.setPadding(dp(9), dp(5), dp(9), dp(5));
        nativeTag.setBackground(shape(0x26FFFFFF, 0x55FFFFFF, 20));
        LinearLayout.LayoutParams tagParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tagParams.topMargin = dp(9);
        words.addView(nativeTag, tagParams);
        hero.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        add(content, hero, LinearLayout.LayoutParams.WRAP_CONTENT, 0);

        boolean allowed = hasAccess();
        String version = minecraftVersion();
        boolean ready = allowed && version != null;

        LinearLayout who = card();
        who.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        String shownName = nick().isEmpty() ? "Player" : nick();
        TextView avatar = text(shownName.substring(0, 1).toUpperCase(Locale.ROOT), 21, 0xFFFFFFFF, true);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(shape(c[5], 0, 20));
        line.addView(avatar, new LinearLayout.LayoutParams(dp(54), dp(54)));

        LinearLayout who2 = new LinearLayout(this);
        who2.setOrientation(LinearLayout.VERTICAL);
        who2.setPadding(dp(14), 0, dp(4), 0);
        who2.addView(text("ТВОЙ ПРОФИЛЬ", 10, MUTED, true));
        who2.addView(text(shownName, 18, TEXT, true));
        String server = prefs.getString("server", "");
        who2.addView(text("Версия " + (version == null ? "не выбрана" : version)
                + (server.isEmpty() ? "" : "  ·  " + server), 12, MUTED, false));
        line.addView(who2, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        who.addView(line);

        String stateText = importing ? "Распаковываю ресурсы..."
                : !allowed ? "Нужен доступ к файлам"
                : ready ? "Всё готово к запуску"
                : "Подготовь ресурсы Horizon или импортируй архив";
        status = text(stateText, 12, ready && !importing ? OK : WARN, true);
        status.setPadding(dp(11), dp(9), dp(11), dp(9));
        status.setBackground(shape(ready && !importing ? 0x1F55E6C1 : 0x22FBBF24, 0, 12));
        add(who, status, LinearLayout.LayoutParams.WRAP_CONTENT, 16);

        Button play = primary(content, "▶   ЗАПУСТИТЬ HORIZON", v -> play(), 62);
        enable(play, ready && !importing);

        if (!allowed) button(content, "Разрешить доступ к файлам", v -> requestAccess());
        LinearLayout pair = new LinearLayout(this);
        Button buttons = half(pair, "Кнопки на экране",
                v -> startActivity(new Intent(this, EditorActivity.class)));
        Button resources = half(pair, "Импорт ресурсов", v -> pickZip());
        enable(resources, allowed && !importing);
        add(content, pair, LinearLayout.LayoutParams.WRAP_CONTENT, 4);

        Button downloadResources = primary(content, "✦   Подготовить ресурсы на телефоне", v -> downloadResources(), 54);
        enable(downloadResources, allowed && !importing);
    }
    private void downloadResources() {
        if (!hasAccess()) {
            requestAccess();
            return;
        }
        if (importing) return;
        startActivity(new Intent(this, BuildProbeActivity.class)
                .putExtra("tnlom_prepare_resources", true));
    }

    private static final class ModPackageInfo {
        String id, name, version, api, error;
        boolean nativeMod;
    }

    /** Reads the root horizon-mod.toml from a .hmod or a folder mod. */
    private ModPackageInfo inspectModPackage(File packageFile) {
        ModPackageInfo info = new ModPackageInfo();
        try {
            byte[] manifestBytes;
            boolean hasWasm;
            String toml;
            if (packageFile.isDirectory()) {
                File manifest = new File(packageFile, "horizon-mod.toml");
                if (!manifest.isFile() || manifest.length() <= 0 || manifest.length() > (1 << 20)) {
                    info.error = "нет horizon-mod.toml в корне";
                    return info;
                }
                try (InputStream in = new FileInputStream(manifest)) {
                    manifestBytes = readAll(in, 1 << 20);
                }
                hasWasm = new File(packageFile, "mod.wasm").isFile();
            } else {
                try (ZipFile zip = new ZipFile(packageFile)) {
                    ZipEntry entry = zip.getEntry("horizon-mod.toml");
                    if (entry == null || entry.getSize() > (1 << 20)) {
                        info.error = "нет horizon-mod.toml в корне архива";
                        return info;
                    }
                    try (InputStream in = zip.getInputStream(entry)) {
                        manifestBytes = readAll(in, 1 << 20);
                    }
                    hasWasm = zip.getEntry("mod.wasm") != null;
                }
            }
            toml = new String(manifestBytes, StandardCharsets.UTF_8);
            int section = toml.indexOf("\n[");
            String root = section < 0 ? toml : toml.substring(0, section);
            info.id = topLevelTomlString(root, "id");
            info.name = topLevelTomlString(root, "name");
            info.version = topLevelTomlString(root, "version");
            info.api = topLevelTomlString(root, "api");
            info.nativeMod = hasTomlSection(toml, "native");
            boolean declaresWasm = hasTomlSection(toml, "wasm");
            if (info.id == null || !info.id.matches("[a-z0-9_]{1,64}")) {
                info.error = "некорректный id в horizon-mod.toml";
            } else if (info.name == null || info.name.isEmpty() || info.version == null || info.version.isEmpty()) {
                info.error = "в манифесте не хватает name/version";
            } else if (!"0.2".equals(info.api)) {
                info.error = "Content API " + (info.api == null ? "не указан" : info.api)
                        + "; эта сборка поддерживает 0.2";
            } else if (info.nativeMod) {
                info.error = "это Native Mod: его нужно собрать под точный commit Horizon, обычный импорт не запускает native-код";
            } else if (hasWasm != declaresWasm) {
                info.error = "mod.wasm и секция [wasm] в манифесте не совпадают";
            } else {
                info.error = null;
            }
        } catch (IOException | RuntimeException e) {
            info.error = "не удалось прочитать .hmod: " + e.getMessage();
        }
        return info;
    }

    private static String topLevelTomlString(String root, String key) {
        for (String line : root.split("\\r?\\n")) {
            String value = line.trim();
            String prefix = key + " =";
            if (!value.startsWith(prefix)) continue;
            int first = value.indexOf('"');
            int last = value.lastIndexOf('"');
            if (first >= 0 && last > first) return value.substring(first + 1, last);
        }
        return null;
    }

    private static boolean hasTomlSection(String toml, String name) {
        String expected = "[" + name + "]";
        for (String line : toml.split("\\r?\\n")) {
            if (line.trim().equals(expected)) return true;
        }
        return false;
    }

    private boolean modEnabled(String id) {
        File enabledFile = new File(getFilesDir(), "game/horizon-mods.txt");
        if (!enabledFile.isFile() || id == null) return false;
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(
                new FileInputStream(enabledFile), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                if (line.trim().equals("mod." + id + ":true")) return true;
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    /** Older app builds kept the user-picked filename; Horizon expects <manifest id>.hmod. */
    private void normalizeImportedModNames() {
        File[] files = modsDir().listFiles();
        if (files == null) return;
        for (File file : files) {
            if (!file.isFile() || !file.getName().toLowerCase(Locale.ROOT).endsWith(".hmod")) continue;
            ModPackageInfo info = inspectModPackage(file);
            if (info.error != null || info.id == null) continue;
            File canonical = new File(modsDir(), info.id + ".hmod");
            if (!canonical.equals(file) && !canonical.exists()) file.renameTo(canonical);
        }
    }

    private void modsPage() {
        title("Моды", "Поддерживаются Horizon content/WASM .hmod с Content API 0.2. Fabric/Forge .jar здесь не запускаются; Native Mods требуют отдельной сборки.");
        button(content, "＋  Добавить мод (.hmod)", v -> pickMod());
        normalizeImportedModNames();
        File[] files = modsDir().listFiles();
        int shown = 0;
        if (files != null) {
            java.util.Arrays.sort(files);
            for (File mod : files) {
                if (!mod.isDirectory() && !mod.getName().toLowerCase(Locale.ROOT).endsWith(".hmod")) continue;
                shown++;
                ModPackageInfo info = inspectModPackage(mod);
                boolean valid = info.error == null && info.id != null;
                boolean enabled = valid && modEnabled(info.id);
                LinearLayout row = card();
                LinearLayout head = new LinearLayout(this);
                head.setGravity(Gravity.CENTER_VERTICAL);
                String displayName = valid ? info.name : mod.getName();
                TextView name = text(displayName, 16, TEXT, true);
                head.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                head.addView(label(mod.isDirectory() ? "папка" : sizeText(mod.length()), MUTED));
                row.addView(head);
                if (valid) {
                    add(row, text(info.id + " · v" + info.version + " · API " + info.api, 12, MUTED, false), -2, 4);
                    add(row, text(enabled ? "Включён · применится после перезапуска игры"
                            : "Выключен", 12, enabled ? OK : WARN, true), -2, 4);
                } else {
                    add(row, text(info.error == null ? "Пакет не распознан" : info.error, 12, BAD, false), -2, 5);
                }
                LinearLayout actions = new LinearLayout(this);
                if (valid) {
                    half(actions, enabled ? "Выключить" : "Включить", v -> {
                        try {
                            Catalog.setEnabled(new File(getFilesDir(), "game"), info.id, !enabled);
                            show(MODS);
                        } catch (IOException e) {
                            toast("Не удалось изменить список модов: " + e.getMessage());
                        }
                    });
                }
                half(actions, "Удалить", v -> new android.app.AlertDialog.Builder(this)
                        .setMessage("Удалить " + displayName + "?")
                        .setPositiveButton("Удалить", (d, w) -> {
                            delete(mod);
                            try {
                                if (valid) Catalog.setEnabled(new File(getFilesDir(), "game"), info.id, null);
                            } catch (IOException e) {
                                toast("Не удалось обновить список модов: " + e.getMessage());
                            }
                            show(MODS);
                        })
                        .setNegativeButton("Отмена", null)
                        .show());
                add(row, actions, LinearLayout.LayoutParams.WRAP_CONTENT, 8);
            }
        }
        if (shown == 0) empty("Пока ни одного мода", "Добавь .hmod с подходящим Content API или поставь совместимый мод из каталога.");
    }

    /** What the launcher shows of one resource pack. */
    private static final class PackInfo {
        String name, desc;
        Bitmap icon;
        long size;
        boolean valid;
    }

    private final Map<String, PackInfo> packInfo = new java.util.concurrent.ConcurrentHashMap<>();

    private static String packKey(File pack) {
        return pack.getAbsolutePath() + "|" + pack.lastModified() + "|" + pack.length();
    }

    private static byte[] readAll(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1 << 14];
        for (int n; (n = in.read(buffer)) > 0; ) {
            if (out.size() + n > limit) throw new IOException("слишком большой файл");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    /** Text of a pack.mcmeta description: a string, or a text component with parts. */
    private static String plain(Object value) {
        if (value == null) return "";
        if (value instanceof JSONObject) {
            JSONObject o = (JSONObject) value;
            return o.optString("text") + plain(o.opt("extra"));
        }
        if (value instanceof JSONArray) {
            StringBuilder sb = new StringBuilder();
            JSONArray a = (JSONArray) value;
            for (int i = 0; i < a.length(); i++) sb.append(plain(a.opt(i)));
            return sb.toString();
        }
        return String.valueOf(value);
    }

    /** Reads the name, description and icon of a pack; slow for big zips, so not on the UI thread. */
    private PackInfo inspect(File pack) {
        PackInfo info = new PackInfo();
        info.name = pack.getName().replaceAll("(?i)\\.zip$", "");
        info.size = pack.isDirectory() ? 0 : pack.length();
        byte[] meta = null, png = null;
        try {
            if (pack.isDirectory()) {
                File m = new File(pack, "pack.mcmeta"), p = new File(pack, "pack.png");
                if (m.isFile()) try (InputStream in = new java.io.FileInputStream(m)) { meta = readAll(in, 1 << 16); }
                if (p.isFile()) try (InputStream in = new java.io.FileInputStream(p)) { png = readAll(in, 4 << 20); }
            } else {
                try (ZipFile zip = new ZipFile(pack)) {
                    ZipEntry m = zip.getEntry("pack.mcmeta"), p = zip.getEntry("pack.png");
                    if (m != null) try (InputStream in = zip.getInputStream(m)) { meta = readAll(in, 1 << 16); }
                    if (p != null) try (InputStream in = zip.getInputStream(p)) { png = readAll(in, 4 << 20); }
                }
            }
        } catch (IOException | RuntimeException e) {
            // A broken archive shows up as not a pack.
        }
        if (meta != null) {
            try {
                String json = new String(meta, StandardCharsets.UTF_8).replace("\uFEFF", "");
                JSONObject root = new JSONObject(json).getJSONObject("pack");
                info.desc = plain(root.opt("description")).replaceAll("§.", "").trim();
                info.valid = true;
            } catch (JSONException e) {
                info.valid = false;
            }
        }
        if (png != null) info.icon = BitmapFactory.decodeByteArray(png, 0, png.length);
        return info;
    }

    private File optionsFile() {
        return new File(getFilesDir(), "game/options.txt");
    }

    /** The game's enabled packs, lowest priority first, as in options.txt (`file/NAME`, `vanilla`). */
    private List<String> enabledPacks() {
        List<String> list = new ArrayList<>();
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(optionsFile()), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                if (!line.startsWith("resourcePacks:")) continue;
                JSONArray array = new JSONArray(line.substring("resourcePacks:".length()));
                for (int i = 0; i < array.length(); i++) list.add(array.getString(i));
            }
        } catch (IOException | JSONException e) {
            // No options yet: only the built-in pack.
        }
        if (!list.contains("vanilla")) list.add(0, "vanilla");
        return list;
    }

    private void saveEnabledPacks(List<String> list) {
        // org.json writes "/" as "\/", which is valid but not what the game writes itself.
        String json = new JSONArray(list).toString().replace("\\/", "/");
        new File(getFilesDir(), "game").mkdirs();
        mergeKeys(optionsFile(), true, "resourcePacks", json);
    }

    private void movePack(String id, int direction) {
        List<String> list = enabledPacks();
        int at = list.indexOf(id);
        int to = at + direction;
        while (to > 0 && to < list.size() && !list.get(to).startsWith("file/")) to += direction;
        if (at < 1 || to < 1 || to >= list.size()) return;
        java.util.Collections.swap(list, at, to);
        saveEnabledPacks(list);
    }

    private void packsPage() {
        title("Ресурспаки", "Включай, расставляй по приоритету и удаляй. Изменения применятся при следующем запуске игры.");
        LinearLayout pair = new LinearLayout(this);
        half(pair, "＋  Добавить .zip", v -> pickPack());
        int inCatalog = 0;
        if (catalog != null) for (Catalog.Project p : catalog) if (p.kind.equals("resourcepack")) inCatalog++;
        half(pair, catalog == null ? "Каталог" : "Каталог (" + inCatalog + ")", v -> {
            kind = "resourcepack";
            shown = 20;
            show(CATALOG);
        });
        add(content, pair, LinearLayout.LayoutParams.WRAP_CONTENT, 4);

        File[] files = packsDir().listFiles();
        List<File> packs = new ArrayList<>();
        if (files != null) {
            java.util.Arrays.sort(files, (x, y) -> x.getName().compareToIgnoreCase(y.getName()));
            for (File f : files) {
                if (f.isDirectory() || f.getName().toLowerCase(Locale.ROOT).endsWith(".zip")) packs.add(f);
            }
        }
        List<String> enabled = enabledPacks();
        int on = 0;
        for (File f : packs) if (enabled.contains("file/" + f.getName())) on++;
        section("Установлено: " + packs.size() + " · включено: " + on);

        boolean pending = false;
        for (File pack : packs) {
            PackInfo info = packInfo.get(packKey(pack));
            if (info == null) pending = true;
            packCard(pack, info, enabled);
        }
        if (packs.isEmpty()) {
            empty("Пока ни одного ресурспака", "Добавь .zip с телефона или скачай из каталога.");
        }
        if (pending) {
            network.execute(() -> {
                for (File pack : packs) {
                    if (!packInfo.containsKey(packKey(pack))) packInfo.put(packKey(pack), inspect(pack));
                }
                runOnUiThread(() -> {
                    if (page == PACKS) show(PACKS);
                });
            });
        }
    }

    private void packCard(File pack, PackInfo info, List<String> enabled) {
        String id = "file/" + pack.getName();
        boolean on = enabled.contains(id);
        LinearLayout card = card();
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setBackground(shape(c[0], c[3], 12));
        icon.setPadding(dp(3), dp(3), dp(3), dp(3));
        if (info != null && info.icon != null) icon.setImageBitmap(info.icon);
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(60), dp(60));
        iconSize.rightMargin = dp(14);
        head.addView(icon, iconSize);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        String name = info != null ? info.name : pack.getName();
        words.addView(text(name, 16, TEXT, true));
        if (info == null) {
            words.addView(text("Читаю пакет...", 12, MUTED, false));
        } else if (!info.valid) {
            words.addView(text("Нет pack.mcmeta в корне: игра такой пакет не подхватит", 12, WARN, false));
        } else if (!info.desc.isEmpty()) {
            TextView desc = text(info.desc, 12, MUTED, false);
            desc.setMaxLines(2);
            desc.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(desc);
        }
        head.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        card.addView(head);

        LinearLayout meta = new LinearLayout(this);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        meta.setPadding(0, dp(10), 0, 0);
        TextView size = label(pack.isDirectory() ? "папка" : sizeText(pack.length()), MUTED);
        meta.addView(size);
        if (on) {
            TextView rank = label("приоритет " + enabled.indexOf(id), c[5]);
            LinearLayout.LayoutParams rankParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rankParams.leftMargin = dp(8);
            meta.addView(rank, rankParams);
        }
        View gap = new View(this);
        meta.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));
        if (on) {
            meta.addView(small("▲", v -> {
                movePack(id, 1);
                show(PACKS);
            }));
            meta.addView(small("▼", v -> {
                movePack(id, -1);
                show(PACKS);
            }));
        }
        card.addView(meta);

        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(0, dp(10), 0, 0);
        Button toggle = half(actions, on ? "Включён" : "Выключен", v -> {
            List<String> list = enabledPacks();
            if (list.contains(id)) list.remove(id); else list.add(id);
            saveEnabledPacks(list);
            show(PACKS);
        });
        toggle.setTextColor(on ? 0xFFFFFFFF : TEXT);
        toggle.setBackground(ripple(on ? gradient(14) : shape(c[0], c[4], 14), 14));
        Button remove = half(actions, "Удалить", v -> new android.app.AlertDialog.Builder(this)
                .setMessage("Удалить " + pack.getName() + "?")
                .setPositiveButton("Удалить", (d, w) -> {
                    delete(pack);
                    List<String> list = enabledPacks();
                    if (list.remove(id)) saveEnabledPacks(list);
                    packInfo.remove(packKey(pack));
                    show(PACKS);
                })
                .setNegativeButton("Отмена", null)
                .show());
        remove.setTextColor(BAD);
        card.addView(actions);
    }

    private List<Catalog.Project> catalog;
    private String query = "", kind = "mod";
    private boolean byName;
    private int shown = 20;
    private boolean loading, downloading;
    private LinearLayout results;
    private final Map<String, Bitmap> icons = new HashMap<>();
    private final ExecutorService network = Executors.newFixedThreadPool(3);

    private String loadError;
    private int modrinthSearchGeneration;
    private boolean modrinthSearching;

    private void catalogPage() {
        title("Каталог", "Ресурспаки — Horizon Registry + Modrinth для выбранной версии Minecraft. Моды — только совместимые .hmod; Fabric/Forge .jar здесь не запускаются.");
        EditText search = field("Поиск: название или автор", query, InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setSingleLine(true);
        search.setOnEditorActionListener((v, action, event) -> {
            query = search.getText().toString().trim();
            shown = 20;
            if (kind.isEmpty() || kind.equals("resourcepack")) searchModrinthResourcePacks(query);
            android.view.inputmethod.InputMethodManager keyboard =
                    getSystemService(android.view.inputmethod.InputMethodManager.class);
            keyboard.hideSoftInputFromWindow(search.getWindowToken(), 0);
            fill();
            return true;
        });
        String[][] kinds = {{"mod", "Моды"}, {"resourcepack", "Паки"}, {"shader", "Шейдеры"}, {"", "Всё"}};
        LinearLayout chips = new LinearLayout(this);
        for (String[] k : kinds) {
            int count = 0;
            if (catalog != null) {
                for (Catalog.Project p : catalog) if (k[0].isEmpty() || p.kind.equals(k[0])) count++;
            }
            boolean chosen = k[0].equals(kind);
            Button chip = new Button(this);
            chip.setText(k[1] + (catalog == null ? "" : " " + count));
            chip.setAllCaps(false);
            chip.setTextSize(13);
            chip.setStateListAnimator(null);
            chip.setSingleLine(true);
            chip.setTextColor(chosen ? 0xFFFFFFFF : MUTED);
            chip.setBackground(ripple(chosen ? gradient(20) : shape(c[2], c[3], 20), 20));
            chip.setOnClickListener(v -> {
                kind = k[0];
                shown = 20;
                show(CATALOG);
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(40), 1);
            params.rightMargin = dp(6);
            chips.addView(chip, params);
        }
        add(content, chips, LinearLayout.LayoutParams.WRAP_CONTENT, 10);
        button(content, byName ? "Порядок: по названию" : "Порядок: популярные", v -> {
            byName = !byName;
            show(CATALOG);
        });
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        add(content, results, LinearLayout.LayoutParams.WRAP_CONTENT, 0);
        if (catalog == null && !loading && loadError == null) load();
        fill();
    }

    private void load() {
        if (loading) return;
        loading = true;
        loadError = null;
        final String gameVersion = minecraftVersion();
        network.execute(() -> {
            List<Catalog.Project> found = null;
            String error = null;
            try {
                found = Catalog.fetch(new File(getCacheDir(), "hmod-index.json"), gameVersion);
                if (gameVersion != null) {
                    try {
                        found.addAll(Catalog.fetchModrinthResourcePacks(gameVersion, ""));
                    } catch (IOException | org.json.JSONException ignored) {
                        // The reviewed Horizon registry remains usable when Modrinth is offline.
                    }
                }
            } catch (IOException | org.json.JSONException e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            List<Catalog.Project> list = found;
            String failed = error;
            runOnUiThread(() -> {
                loading = false;
                catalog = list;
                loadError = failed;
                if (page == CATALOG) show(CATALOG);
                else if (page == PACKS) show(PACKS);
            });
        });
    }

    /** Updates only the Modrinth resource-pack slice; the Horizon mod index stays cached. */
    private void searchModrinthResourcePacks(String text) {
        String gameVersion = minecraftVersion();
        if (gameVersion == null || catalog == null) return;
        final int generation = ++modrinthSearchGeneration;
        modrinthSearching = true;
        network.execute(() -> {
            List<Catalog.Project> found = new ArrayList<>();
            String error = null;
            try {
                found = Catalog.fetchModrinthResourcePacks(gameVersion, text);
            } catch (IOException | org.json.JSONException e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            List<Catalog.Project> results = found;
            String failed = error;
            runOnUiThread(() -> {
                if (generation != modrinthSearchGeneration) return;
                modrinthSearching = false;
                if (catalog == null) return;
                catalog.removeIf(p -> "Modrinth".equals(p.source));
                catalog.addAll(results);
                if (failed != null && !failed.isEmpty()) toast("Modrinth недоступен: " + failed);
                if (page == CATALOG || page == PACKS) show(page);
            });
        });
    }

    private void fill() {
        results.removeAllViews();
        if (catalog == null) {
            if (loading) {
                ProgressBar spin = new ProgressBar(this);
                spin.setIndeterminateTintList(ColorStateList.valueOf(c[5]));
                results.addView(spin, new LinearLayout.LayoutParams(dp(40), dp(40)));
                results.addView(text("Загружаю каталог...", 14, MUTED, false));
            } else {
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(dp(16), dp(14), dp(16), dp(14));
                box.setBackground(shape(c[2], c[3], 18));
                box.addView(text("Каталог недоступен", 16, TEXT, true));
                box.addView(text(loadError == null ? "Проверь интернет и попробуй ещё раз." : loadError,
                        13, WARN, false));
                button(box, "Повторить", v -> {
                    loadError = null;
                    load();
                    show(CATALOG);
                });
                add(results, box, LinearLayout.LayoutParams.WRAP_CONTENT, 12);
            }
            return;
        }
        List<Catalog.Project> items = new ArrayList<>();
        String needle = query.toLowerCase(Locale.ROOT);
        for (Catalog.Project p : catalog) {
            boolean right = kind.isEmpty() || p.kind.equals(kind);
            String hay = (p.id + " " + p.name + " " + p.summary + " " + p.authors).toLowerCase(Locale.ROOT);
            if (right && hay.contains(needle)) items.add(p);
        }
        items.sort(byName ? (a, b) -> a.name.compareToIgnoreCase(b.name)
                : (a, b) -> Long.compare(b.downloads, a.downloads));
        TextView found = text("Найдено: " + items.size() + " из " + catalog.size() + " в реестре", 12, MUTED, false);
        add(results, found, LinearLayout.LayoutParams.WRAP_CONTENT, 12);
        if (items.isEmpty()) {
            results.addView(text(kind.equals("resourcepack") && query.isEmpty()
                    ? "В реестре сейчас нет ресурспаков с файлом для установки." : "Ничего не найдено.",
                    14, MUTED, false));
        }
        for (Catalog.Project p : items.subList(0, Math.min(shown, items.size()))) project(p);
        if (items.size() > shown) {
            button(results, "Показать ещё " + Math.min(20, items.size() - shown), v -> {
                shown += 20;
                fill();
            });
        }
    }

    private void project(Catalog.Project p) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        box.setBackground(shape(c[2], c[3], 18));
        add(results, box, LinearLayout.LayoutParams.WRAP_CONTENT, 12);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setBackground(shape(c[0], c[3], 12));
        icon.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(56), dp(56));
        size.rightMargin = dp(14);
        head.addView(icon, size);
        icon(p, icon);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(text(p.name, 16, TEXT, true));
        words.addView(label(p.kindName() + (p.version == null ? "" : " · v" + p.version), c[5]));
        head.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        box.addView(head);
        if (!p.summary.isEmpty()) {
            TextView summary = text(p.summary, 13, MUTED, false);
            summary.setMaxLines(3);
            summary.setEllipsize(android.text.TextUtils.TruncateAt.END);
            summary.setPadding(0, dp(10), 0, 0);
            box.addView(summary);
        }
        String info = (p.authors.isEmpty() ? "" : p.authors + " · ") + "скачиваний " + p.downloads
                + (p.size > 0 ? " · " + sizeText(p.size) : "")
                + (p.game == null || p.game.isEmpty() ? "" : " · для " + p.game)
                + (p.source == null || p.source.isEmpty() ? "" : " · " + p.source);
        TextView meta = text(info, 12, MUTED, false);
        meta.setPadding(0, dp(8), 0, 0);
        box.addView(meta);
        if (!p.installable()) {
            TextView why = text(p.bad != null ? p.bad : "На Android не устанавливается", 12, WARN, true);
            why.setPadding(0, dp(8), 0, 0);
            box.addView(why);
            return;
        }
        File game = new File(getFilesDir(), "game");
        File file = new File(new File(game, p.folder()), p.file);
        boolean installed = file.exists();
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(ColorStateList.valueOf(c[5]));
        bar.setMax(1000);
        bar.setVisibility(View.GONE);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6));
        barParams.topMargin = dp(10);
        box.addView(bar, barParams);
        Button action = installed ? danger(box, "Удалить", null) : primary(box, "Установить", null, 48);
        action.setOnClickListener(v -> {
            if (installed) {
                delete(file);
                try {
                    if (p.kind.equals("mod")) Catalog.setEnabled(game, p.id, null);
                    if (p.kind.equals("resourcepack")) {
                        List<String> list = enabledPacks();
                        if (list.remove("file/" + p.file)) saveEnabledPacks(list);
                    }
                } catch (IOException e) {
                    toast("Не удалось обновить список: " + e.getMessage());
                }
                fill();
                return;
            }
            if (downloading) {
                toast("Дождись окончания текущей загрузки");
                return;
            }
            downloading = true;
            action.setText("Скачивание...");
            enable(action, false);
            bar.setVisibility(View.VISIBLE);
            long[] last = {0};
            network.execute(() -> {
                String error = null;
                try {
                    Catalog.install(p, game, done -> {
                        long now = System.currentTimeMillis();
                        if (now - last[0] < 80 && done < p.size) return;
                        last[0] = now;
                        runOnUiThread(() -> bar.setProgress((int) (done * 1000 / Math.max(p.size, 1))));
                    });
                    if (p.kind.equals("resourcepack")) {
                        List<String> enabled = enabledPacks();
                        String packId = "file/" + p.file;
                        enabled.remove(packId);
                        enabled.add(packId);
                        saveEnabledPacks(enabled);
                    }
                } catch (IOException e) {
                    error = e.getMessage();
                }
                String failed = error;
                runOnUiThread(() -> {
                    downloading = false;
                    toast(failed == null ? p.name + " установлен" : "Не удалось: " + failed);
                    if (page == CATALOG) fill();
                });
            });
        });
    }

    private void icon(Catalog.Project p, ImageView view) {
        if (icons.containsKey(p.id)) {
            view.setImageBitmap(icons.get(p.id));
            return;
        }
        if (!p.icon.startsWith("https://")) return;
        network.execute(() -> {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Catalog.get(p.icon, out, 2L << 20);
                byte[] bytes = out.toByteArray();
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                options.inSampleSize = Math.max(1, Math.max(options.outWidth, options.outHeight) / 128);
                options.inJustDecodeBounds = false;
                Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                runOnUiThread(() -> {
                    icons.put(p.id, bitmap);
                    view.setImageBitmap(bitmap);
                });
            } catch (IOException e) {
                // A missing icon only leaves the place empty.
            }
        });
    }

    private void profilePage() {
        title("Профиль");
        note("Офлайн-ник: латиница, цифры и _, до 16 символов.");
        EditText name = field("Player", nick(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        name.setFilters(new InputFilter[] {new InputFilter.LengthFilter(16)});
        button(content, "Сохранить", v -> {
            String value = name.getText().toString().trim();
            if (!value.matches("[A-Za-z0-9_]{0,16}")) {
                toast("Только латиница, цифры и _");
                return;
            }
            prefs.edit().putString("nick", value).apply();
            toast("Ник сохранён");
        });
    }

    private void settingsPage() {
        title("Настройки", "Профиль, запуск, задержка ввода и тема.");

        section("Профиль");
        note("Офлайн-ник: латиница, цифры и _, до 16 символов.");
        EditText name = field("Player", nick(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        name.setFilters(new InputFilter[] {new InputFilter.LengthFilter(16)});

        section("Управление");
        note("Через сколько миллисекунд палец на кнопке удара начинает зажимать удар. Короткое касание бьёт один раз. "
                + "Меньше 17 мс (один кадр) нет смысла: касание не отличить от зажатия.");
        EditText hold = field("120", prefs.getString("attack_hold", "120"), InputType.TYPE_CLASS_NUMBER);
        primary(content, "Сохранить задержку", v -> {
            String value = hold.getText().toString().trim();
            if (!value.matches("[0-9]{1,4}") || Integer.parseInt(value) > 1000) {
                toast("Задержка: от 0 до 1000 мс");
                return;
            }
            prefs.edit().putString("attack_hold", value).apply();
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(getFilesDir(), "touch_hold_ms.txt"))) {
                out.write(value.getBytes(StandardCharsets.UTF_8));
                toast("Сохранено");
            } catch (IOException e) {
                toast("Не удалось сохранить: " + e.getMessage());
            }
        }, 48);

        section("Запуск");
        note("Дальность прорисовки, 2–128 чанков. Пусто — как в настройках игры (в режиме малой задержки 8).");
        EditText distance = field("12", prefs.getString("distance", ""), InputType.TYPE_CLASS_NUMBER);
        note("Сервер для быстрого входа. Пусто — главное меню.");
        EditText server = field("example.com:25565", prefs.getString("server", ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        note("Дополнительные аргументы запуска.");
        EditText extra = field("--no-pause", prefs.getString("extra", ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        primary(content, "Сохранить", v -> {
            String value = name.getText().toString().trim();
            if (!value.matches("[A-Za-z0-9_]{0,16}")) {
                toast("Ник: только латиница, цифры и _");
                return;
            }
            String chunks = distance.getText().toString().trim();
            if (!chunks.isEmpty() && (!chunks.matches("[0-9]{1,3}")
                    || Integer.parseInt(chunks) < 2 || Integer.parseInt(chunks) > 128)) {
                toast("Дальность: от 2 до 128");
                return;
            }
            String serverAddress = server.getText().toString().trim().replaceAll("\\s", "");
            if (!serverAddress.isEmpty()
                    && !serverAddress.matches("(?i)(?:[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?|\\[[0-9a-f:]+\\])(?::[0-9]{1,5})?")) {
                toast("Адрес сервера: домен/IP и необязательный порт.");
                return;
            }
            int ipv6Port = serverAddress.indexOf("]:");
            int portSep = serverAddress.startsWith("[") ? (ipv6Port < 0 ? -1 : ipv6Port + 1)
                    : (serverAddress.indexOf(':') == serverAddress.lastIndexOf(':')
                            ? serverAddress.lastIndexOf(':') : -1);
            if (portSep >= 0 && portSep < serverAddress.length() - 1) {
                try {
                    int port = Integer.parseInt(serverAddress.substring(portSep + 1));
                    if (port < 1 || port > 65535) throw new NumberFormatException();
                } catch (NumberFormatException e) {
                    toast("Порт должен быть от 1 до 65535.");
                    return;
                }
            }
            String extraArgs = extra.getText().toString().replaceAll("\\s+", " ").trim();
            if (extraArgs.length() > 2048) {
                toast("Дополнительные аргументы не должны превышать 2048 символов.");
                return;
            }
            prefs.edit().putString("nick", value).putString("distance", chunks)
                    .putString("server", serverAddress)
                    .putString("extra", extraArgs)
                    .apply();
            toast("Сохранено");
        }, 52);

        section("Клавиатура");
        LinearLayout keyboard = card();
        switchRow(keyboard, "Кнопка клавиатуры в игре",
                "Значок ⌨ поверх меню и игры. Касание открывает клавиатуру, долгое нажатие закрывает, "
                        + "перетаскивание двигает значок.",
                KeyboardButton.visible(this),
                (button, on) -> KeyboardButton.setVisible(this, on));

        section("Задержка ввода");
        LinearLayout lat = card();
        switchRow(lat, "Режим малой задержки",
                "Без VSync, показ кадров Mailbox, точный темп кадров, без лимита батарейного режима, FPS по частоте экрана.",
                prefs.getBoolean("lowlat", true),
                (button, on) -> prefs.edit().putBoolean("lowlat", on).apply());

        section("Тема");
        LinearLayout themes = new LinearLayout(this);
        int theme = themeIndex();
        for (int i = 0; i < THEMES.length; i++) {
            int chosen = i;
            LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setPadding(dp(14), dp(14), dp(14), dp(14));
            tile.setBackground(ripple(shape(COLORS[i][2], i == theme ? COLORS[i][5] : COLORS[i][3], 16), 16));
            LinearLayout swatches = new LinearLayout(this);
            for (int s : new int[] {COLORS[i][5], COLORS[i][6], COLORS[i][7]}) {
                View dot = new View(this);
                dot.setBackground(shape(s, 0, 10));
                LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(20), dp(20));
                dotParams.rightMargin = dp(6);
                swatches.addView(dot, dotParams);
            }
            tile.addView(swatches);
            TextView label = text((i == theme ? "● " : "") + THEMES[i], 14, TEXT, true);
            label.setPadding(0, dp(10), 0, 0);
            tile.addView(label);
            tile.setOnClickListener(v -> {
                prefs.edit().putInt("theme2", chosen).apply();
                recreate();
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            params.rightMargin = i == 0 ? dp(8) : 0;
            themes.addView(tile, params);
        }
        add(content, themes, LinearLayout.LayoutParams.WRAP_CONTENT, 4);

        section("Для разработчика");
        LinearLayout pair = new LinearLayout(this);
        half(pair, "Проверить Java", v -> checkJava());
        half(pair, "Журнал", v -> show(LOG));
        add(content, pair, LinearLayout.LayoutParams.WRAP_CONTENT, 4);
        button(content, "Версии Horizon", v -> show(VERSIONS));
        button(content, "Rust / Cargo Builder", v -> startActivity(new Intent(this, BuildProbeActivity.class)));
        log = text("", 12, MUTED, false);
        log.setTextIsSelectable(true);
        content.addView(log);
    }

    private List<Versions.Build> builds;
    private String buildsError;
    private boolean buildsLoading;
    private String selectedHorizonTag() {
        return prefs == null ? null : prefs.getString("selectedHorizonTag", null);
    }

    /** The Horizon this APK was built from, as the workflow wrote it: label, then commit. */
    private String[] installedBuild() {
        try (InputStream in = getAssets().open("horizon_version.txt")) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[512];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            String[] lines = out.toString("UTF-8").trim().split("\\n");
            return new String[] {lines[0].trim(), lines.length > 1 ? lines[1].trim() : ""};
        } catch (IOException | RuntimeException e) {
            return new String[] {"неизвестно", ""};
        }
    }

    private void versionsPage() {
        title("Версии Horizon", "Выбери сборку Horizon из " + Versions.MIRROR
                + ". Выбранная версия сохранится и будет передана в GitHub Actions для сборки APK.");
        String[] now = installedBuild();
        String selectedTag = prefs.getString("selectedHorizonTag", "");

        LinearLayout installed = card();
        installed.addView(text("Установленная версия Horizon", 12, MUTED, false));
        installed.addView(text(now[0], 16, TEXT, true));
        if (!now[1].isEmpty()) installed.addView(text("коммит "
                + now[1].substring(0, Math.min(10, now[1].length())), 12, MUTED, false));

        LinearLayout selected = card();
        selected.addView(text("Выбрано для сборки", 12, MUTED, false));
        selected.addView(text(selectedTag.isEmpty() ? "Версия не выбрана" : selectedTag,
                16, selectedTag.isEmpty() ? WARN : OK, true));
        if (!selectedTag.isEmpty()) {
            button(selected, "Собрать выбранную версию", v -> {
                Versions.Build chosen = null;
                if (builds != null) for (Versions.Build item : builds)
                    if (selectedTag.equals(item.tag)) { chosen = item; break; }
                if (chosen == null || chosen.commit == null) {
                    toast("Выбранный релиз больше недоступен или не содержит commit hash. Обнови список.");
                    return;
                }
                getSystemService(ClipboardManager.class).setPrimaryClip(
                        ClipData.newPlainText("horizon_version", chosen.tag));
                toast("Версия скопирована. В GitHub Actions нажми Run workflow и вставь её в horizon_version.");
                startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(
                        "https://github.com/pudgerinno/TNLOM_android/actions/workflows/android.yml")));
            });
            selected.addView(text("После сборки и установки выбранной версии ресурсы подготавливаются локально на телефоне. "
                    + "Отдельный приватный репозиторий, токен или публикация игровых файлов не нужны.",
                    12, MUTED, false));
            button(selected, "Открыть готовые APK", v -> startActivity(new Intent(Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://github.com/pudgerinno/TNLOM_android/releases"))));
        }

        button(content, "Обновить список версий", v -> {
            builds = null;
            buildsError = null;
            show(VERSIONS);
        });
        if (builds == null && !buildsLoading && buildsError == null) {
            buildsLoading = true;
            network.execute(() -> {
                List<Versions.Build> found = null;
                String error = null;
                try {
                    found = Versions.fetch(new File(getCacheDir(), "mirror-releases.json"));
                } catch (IOException | org.json.JSONException e) {
                    error = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                List<Versions.Build> list = found;
                String failed = error;
                runOnUiThread(() -> {
                    buildsLoading = false;
                    builds = list;
                    buildsError = failed;
                    if (page == VERSIONS) show(VERSIONS);
                });
            });
        }
        if (builds == null) {
            content.addView(text(buildsLoading ? "Загружаю список..." : "Список недоступен: " + buildsError,
                    14, buildsLoading ? MUTED : WARN, false));
            return;
        }
        if (builds.isEmpty()) content.addView(text("В зеркале пока нет релизов.", 14, MUTED, false));
        content.addView(text("Доступные версии Horizon", 14, TEXT, true));
        for (Versions.Build b : builds) {
            boolean installedBuild = b.tag.equals(now[0]) || (b.commit != null && now[1].startsWith(b.commit));
            boolean isSelected = b.tag.equals(selectedTag);
            LinearLayout box = card();
            box.addView(text(b.tag, 15, TEXT, true));
            String meta = b.date + (b.nightly ? " · nightly" : "")
                    + (b.commit == null ? " · без коммита в имени" : " · коммит " + b.commit);
            box.addView(text(meta, 12, MUTED, false));
            if (installedBuild) box.addView(text("Эта версия установлена", 13, OK, true));
            if (isSelected) box.addView(text("Выбрана для сборки", 13, OK, true));
            if (b.commit == null) {
                box.addView(text("В теге нет хеша исходного коммита — выбрать для сборки нельзя.", 13, WARN, false));
            } else {
                button(box, isSelected ? "Выбрано" : "Выбрать эту версию", v -> {
                    prefs.edit().putString("selectedHorizonTag", b.tag).apply();
                    show(VERSIONS);
                });
            }
        }
        content.addView(text("После выбора нажми «Собрать выбранную версию». GitHub Actions проверит применимость Android-патча и опубликует APK. После установки APK ресурсы готовятся локально для точного commit Horizon, без отдельного workflow и без отправки игровых файлов в GitHub. Если патч несовместим, сборка остановится; установленная версия приложения не изменится.",
                12, MUTED, false));
    }

    private void logPage() {
        title("Журнал");
        button(content, "Обновить", v -> show(LOG));
        button(content, errorsOnly ? "Показать всё" : "Только ошибки и предупреждения", v -> {
            errorsOnly = !errorsOnly;
            show(LOG);
        });
        button(content, "Скопировать", v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("log", tail()));
            toast("Лог скопирован");
        });
        String text = tail();
        if (errorsOnly) {
            StringBuilder kept = new StringBuilder();
            for (String line : text.split("\n")) {
                String low = line.toLowerCase(java.util.Locale.ROOT);
                if (low.contains("error") || low.contains("warn") || low.contains("panic")
                        || low.contains("fatal")) kept.append(line).append('\n');
            }
            text = kept.length() == 0 ? "Ошибок в конце лога нет." : kept.toString();
        }
        TextView view = text(text, 11, MUTED, false);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextIsSelectable(true);
        LinearLayout box = card();
        box.addView(view);
    }

    /** Writes the settings where the game reads them, then starts it. */
    private void play() {
        StringBuilder args = new StringBuilder();
        if (!nick().isEmpty()) args.append("--name ").append(nick()).append(' ');
        String distance = prefs.getString("distance", "");
        boolean lowLatency = prefs.getBoolean("lowlat", true);
        if (distance.isEmpty() && lowLatency) distance = "8";
        if (!distance.isEmpty()) args.append("--render-distance ").append(distance).append(' ');
        String server = prefs.getString("server", "");
        if (!server.isEmpty()) args.append("--server ").append(server).append(' ');
        args.append(prefs.getString("extra", ""));
        shared.mkdirs();
        try (OutputStream out = new FileOutputStream(new File(shared, "args.txt"))) {
            out.write((args.toString().trim() + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            toast("Не удалось сохранить настройки: " + e.getMessage());
            return;
        }
        EditorActivity.ensureDefaults(this);
        applyLatencyProfile(lowLatency);
        startActivity(new Intent(this, MainActivity.class));
    }

    /** The display's highest refresh rate, at least 60. */
    private int maxRefresh() {
        float best = 60;
        for (Display.Mode mode : getWindowManager().getDefaultDisplay().getSupportedModes()) {
            best = Math.max(best, mode.getRefreshRate());
        }
        return Math.round(best);
    }

    /**
     * The game's own settings for low input lag: no VSync (a queue of frames waiting for the
     * display), Mailbox presentation (newest frame wins), precise frame pacing (the limiter spins
     * through the last millisecond instead of sleeping past it), no battery cap, and no more frames
     * than the screen shows. The game reads these files from its game dir. Other keys are kept.
     */
    private void applyLatencyProfile(boolean on) {
        File game = new File(getFilesDir(), "game");
        game.mkdirs();
        mergeKeys(new File(game, "options.txt"), on,
                "enableVsync", on ? "false" : "true",
                "maxFps", String.valueOf(on ? maxRefresh() : 120));
        mergeKeys(new File(game, "horizon-graphics.txt"), on,
                "presentMode", on ? "mailbox" : "auto",
                "framePacing", on ? "precise" : "efficient",
                "batteryMode", "false");
    }

    /** Sets `key:value` lines in an options file; creates it only when `create` is set. */
    private void mergeKeys(File file, boolean create, String... pairs) {
        if (!file.isFile() && !create) return;
        List<String> lines = new ArrayList<>();
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(file), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) lines.add(line);
        } catch (IOException e) {
            // A missing file starts empty.
        }
        for (int i = 0; i < pairs.length; i += 2) {
            String entry = pairs[i] + ":" + pairs[i + 1];
            boolean found = false;
            for (int n = 0; n < lines.size(); n++) {
                if (lines.get(n).startsWith(pairs[i] + ":")) {
                    lines.set(n, entry);
                    found = true;
                }
            }
            if (!found) lines.add(entry);
        }
        StringBuilder text = new StringBuilder();
        for (String line : lines) text.append(line).append('\n');
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            toast("Не удалось записать " + file.getName() + ": " + e.getMessage());
        }
    }

    private String readArgs() {
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(new File(shared, "args.txt")), StandardCharsets.UTF_8))) {
            String line = in.readLine();
            return line == null ? "" : line.trim();
        } catch (IOException e) {
            return "";
        }
    }

    private String nick() {
        return prefs.getString("nick", "");
    }

    /** Where the game looks for packages: its game dir, not the app's files dir itself. */
    private File modsDir() {
        return new File(getFilesDir(), "game/horizon-mods");
    }

    private EditText field(String hint, String value, int type) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setInputType(type);
        field.setText(value);
        field.setTextColor(TEXT);
        field.setHintTextColor(MUTED);
        field.setTextSize(15);
        field.setPadding(dp(16), dp(13), dp(16), dp(13));
        field.setBackground(shape(c[2], c[4], 14));
        add(content, field, LinearLayout.LayoutParams.WRAP_CONTENT, 6);
        return field;
    }

    private void toast(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private void title(String value, String subtitle) {
        add(content, text(value, 28, TEXT, true), LinearLayout.LayoutParams.WRAP_CONTENT, 2);
        if (!subtitle.isEmpty()) {
            TextView sub = text(subtitle, 13, MUTED, false);
            sub.setLineSpacing(0, 1.15f);
            add(content, sub, LinearLayout.LayoutParams.WRAP_CONTENT, 4);
        }
        View space = new View(this);
        content.addView(space, new LinearLayout.LayoutParams(1, dp(10)));
    }

    private void title(String value) {
        title(value, "");
    }

    /** A small muted heading above a group. */
    private void section(String value) {
        TextView view = text(value.toUpperCase(Locale.ROOT), 11, MUTED, true);
        view.setLetterSpacing(0.1f);
        add(content, view, LinearLayout.LayoutParams.WRAP_CONTENT, 22);
    }

    /** A page with nothing on it yet. */
    private void empty(String head, String body) {
        LinearLayout box = card();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(20), dp(28), dp(20), dp(28));
        TextView h = text(head, 16, TEXT, true);
        h.setGravity(Gravity.CENTER);
        box.addView(h);
        TextView b = text(body, 13, MUTED, false);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, dp(6), 0, 0);
        box.addView(b);
    }

    private String sizeText(long bytes) {
        if (bytes >= 1L << 20) return String.format(Locale.ROOT, "%.1f МБ", bytes / 1048576.0);
        return Math.max(1, bytes / 1024) + " КБ";
    }

    /** A small tinted tag. */
    private TextView label(String value, int color) {
        TextView view = text(value, 11, color, true);
        return view;
    }

    private Drawable ripple(Drawable fill, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), fill, shape(0xFFFFFFFF, 0, radius));
    }

    private GradientDrawable gradient(int radius) {
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {c[5], c[6]});
        fill.setCornerRadius(dp(radius));
        return fill;
    }

    private Button flat(String value, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(value);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setStateListAnimator(null);
        b.setOnClickListener(action);
        return b;
    }

    /** The main action of a page: the theme's gradient. */
    private Button primary(LinearLayout parent, String value, View.OnClickListener action, int height) {
        Button b = flat(value, action);
        b.setTextColor(0xFFFFFFFF);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextSize(height > 56 ? 18 : 15);
        b.setBackground(ripple(gradient(20), 20));
        add(parent, b, dp(height), 12);
        return b;
    }

    private Button danger(LinearLayout parent, String value, View.OnClickListener action) {
        Button b = flat(value, action);
        b.setTextColor(BAD);
        b.setBackground(ripple(shape(0, (BAD & 0x00FFFFFF) | 0x66000000, 14), 14));
        add(parent, b, dp(48), 10);
        return b;
    }

    /** Half-width button in a row. */
    private Button half(LinearLayout row, String value, View.OnClickListener action) {
        Button b = flat(value, action);
        b.setTextColor(TEXT);
        b.setBackground(ripple(shape(c[2], c[4], 14), 14));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(50), 1);
        params.setMargins(dp(3), dp(8), dp(3), 0);
        row.addView(b, params);
        return b;
    }

    /** A little square button, for arrows. */
    private Button small(String value, View.OnClickListener action) {
        Button b = flat(value, action);
        b.setTextColor(TEXT);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(0, 0, 0, 0);
        b.setBackground(ripple(shape(c[0], c[4], 10), 10));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(40), dp(34));
        params.leftMargin = dp(6);
        b.setLayoutParams(params);
        return b;
    }

    private void switchRow(LinearLayout parent, String head, String body, boolean on,
                           CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(text(head, 15, TEXT, true));
        TextView sub = text(body, 12, MUTED, false);
        sub.setLineSpacing(0, 1.1f);
        words.addView(sub);
        row.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Switch toggle = new Switch(this);
        toggle.setChecked(on);
        toggle.setThumbTintList(new ColorStateList(
                new int[][] {{android.R.attr.state_checked}, {}}, new int[] {c[5], 0xFF9A9AB0}));
        toggle.setTrackTintList(new ColorStateList(
                new int[][] {{android.R.attr.state_checked}, {}}, new int[] {(c[5] & 0x00FFFFFF) | 0x66000000, 0xFF2F3947}));
        toggle.setOnCheckedChangeListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(12);
        row.addView(toggle, params);
        parent.addView(row);
    }

    private void note(String value) {
        TextView view = text(value, 13, MUTED, false);
        view.setLineSpacing(0, 1.1f);
        add(content, view, LinearLayout.LayoutParams.WRAP_CONTENT, 12);
    }

    private void add(LinearLayout parent, View view, int height, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, height);
        params.topMargin = dp(top);
        parent.addView(view, params);
    }

    private GradientDrawable shape(int fill, int border, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (border != 0) shape.setStroke(dp(1), border);
        return shape;
    }

    /** The banner: the theme's gradient, with snow on the New Year one. */
    private Drawable banner() {
        GradientDrawable base = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {c[7], c[8]});
        base.setCornerRadius(dp(20));
        if (!newYear()) return base;
        return new LayerDrawable(new Drawable[] {base,
                new SnowDrawable(getResources().getDisplayMetrics().density)});
    }

    /** The saved theme; until one is chosen, New Year in December and January, else the plain one. */
    private int themeIndex() {
        // Aurora is the stable first-run default; winter remains an explicit choice.
        if (prefs.contains("theme2")) return Math.min(Math.max(0, prefs.getInt("theme2", 0)), COLORS.length - 1);
        return 0;
    }

    private boolean newYear() {
        return themeIndex() == 1;
    }

    /** A navigation icon drawn with lines: home, catalog, mods, packs, settings. */
    private static final class NavIcon extends View {
        private final int kind, accent;
        private final boolean lit;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        NavIcon(Context context, int kind, boolean lit, int accent) {
            super(context);
            this.kind = kind;
            this.lit = lit;
            this.accent = accent;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (lit) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor((accent & 0x00FFFFFF) | 0x33000000);
                canvas.drawRoundRect(0, 0, w, h, h / 2, h / 2, paint);
            }
            float s = h * 0.72f / 24f;
            canvas.save();
            canvas.translate((w - 24 * s) / 2, (h - 24 * s) / 2);
            canvas.scale(s, s);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(lit ? accent : 0xFF7B7B92);
            path.reset();
            switch (kind) {
                case 0:
                    path.moveTo(3, 11); path.lineTo(12, 3); path.lineTo(21, 11);
                    path.moveTo(5.5f, 9.5f); path.lineTo(5.5f, 20); path.lineTo(18.5f, 20); path.lineTo(18.5f, 9.5f);
                    path.moveTo(10, 20); path.lineTo(10, 14); path.lineTo(14, 14); path.lineTo(14, 20);
                    break;
                case 1:
                    path.addRoundRect(4, 4, 10.5f, 10.5f, 1.5f, 1.5f, Path.Direction.CW);
                    path.addRoundRect(13.5f, 4, 20, 10.5f, 1.5f, 1.5f, Path.Direction.CW);
                    path.addRoundRect(4, 13.5f, 10.5f, 20, 1.5f, 1.5f, Path.Direction.CW);
                    path.addRoundRect(13.5f, 13.5f, 20, 20, 1.5f, 1.5f, Path.Direction.CW);
                    break;
                case 2:
                    path.moveTo(12, 3); path.lineTo(20, 7.5f); path.lineTo(20, 16.5f); path.lineTo(12, 21);
                    path.lineTo(4, 16.5f); path.lineTo(4, 7.5f); path.close();
                    path.moveTo(4, 7.5f); path.lineTo(12, 12); path.lineTo(20, 7.5f);
                    path.moveTo(12, 12); path.lineTo(12, 21);
                    break;
                case 3:
                    path.addRoundRect(3, 4, 21, 20, 3, 3, Path.Direction.CW);
                    path.moveTo(3, 17); path.lineTo(9, 12); path.lineTo(13, 16); path.lineTo(16, 13); path.lineTo(21, 18);
                    path.addCircle(8.5f, 9, 1.7f, Path.Direction.CW);
                    break;
                default:
                    path.moveTo(4, 6); path.lineTo(20, 6);
                    path.moveTo(4, 12); path.lineTo(20, 12);
                    path.moveTo(4, 18); path.lineTo(20, 18);
                    path.addCircle(15, 6, 2.2f, Path.Direction.CW);
                    path.addCircle(8, 12, 2.2f, Path.Direction.CW);
                    path.addCircle(16, 18, 2.2f, Path.Direction.CW);
            }
            canvas.drawPath(path, paint);
            canvas.restore();
        }
    }

    /** The app's logo: a cube standing on the horizon; with a Santa hat in the New Year theme. */
    private static final class LogoView extends View {
        private final boolean hat;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        LogoView(Context context, boolean hat) {
            super(context);
            this.hat = hat;
        }

        private void poly(Canvas canvas, int color, float... xy) {
            path.reset();
            path.moveTo(xy[0], xy[1]);
            for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
            path.close();
            paint.setColor(color);
            canvas.drawPath(path, paint);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float scale = Math.min(getWidth(), getHeight()) / 108f;
            canvas.save();
            canvas.scale(scale, scale);
            paint.setStyle(Paint.Style.FILL);

            // Three crisp facets form a horizon prism: mint top, teal left, lilac right.
            poly(canvas, hat ? 0xFF3DBE85 : 0xFF55E6C1,
                    54, 18, 84, 36, 54, 54, 24, 36);
            poly(canvas, hat ? 0xFF22915F : 0xFF168F8B,
                    24, 36, 54, 54, 54, 84, 24, 66);
            poly(canvas, hat ? 0xFF176B46 : 0xFF5961C9,
                    54, 54, 84, 36, 84, 66, 54, 84);

            // A thin orbit line makes the mark read as "Horizon", not a generic cube.
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3.2f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(hat ? 0xFFF5C451 : 0xFFE9FFF9);
            path.reset();
            path.moveTo(14, 77);
            path.cubicTo(33, 62, 75, 62, 94, 77);
            canvas.drawPath(path, paint);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(hat ? 0xFFF5C451 : 0xFF55E6C1);
            canvas.drawRoundRect(34, 91, 74, 95, 2, 2, paint);
            if (hat) {
                poly(canvas, 0xFFE5484D, 40, 28, 54, 7, 68, 28);
                paint.setColor(0xFFFFFFFF);
                canvas.drawRoundRect(37, 25, 71, 31, 3, 3, paint);
                canvas.drawCircle(54, 6, 4.5f, paint);
            }
            canvas.restore();
        }
    }

    /** Fixed snowfall for the New Year banner. */
    private static final class SnowDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private final float[] flakes = new float[60 * 3];

        SnowDrawable(float density) {
            this.density = density;
            Random random = new Random(14);
            for (int i = 0; i < flakes.length; i++) flakes[i] = random.nextFloat();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            for (int i = 0; i < flakes.length; i += 3) {
                paint.setColor(0xFFFFFFFF);
                paint.setAlpha(70 + (int) (flakes[i + 2] * 150));
                canvas.drawCircle(b.left + flakes[i] * b.width(), b.top + flakes[i + 1] * b.height(),
                        (0.8f + flakes[i + 2] * 2.2f) * density, paint);
            }
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(ColorFilter filter) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        card.setBackground(shape(c[2], c[3], 22));
        add(content, card, LinearLayout.LayoutParams.WRAP_CONTENT, 12);
        return card;
    }

    private Button button(LinearLayout parent, String text, View.OnClickListener action) {
        Button b = flat(text, action);
        b.setTextColor(TEXT);
        b.setBackground(ripple(shape(c[2], c[4], 14), 14));
        add(parent, b, dp(52), 10);
        return b;
    }

    private static void enable(View view, boolean on) {
        view.setEnabled(on);
        view.setAlpha(on ? 1f : 0.4f);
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

    private void pickPack() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, PICK_PACK);
    }

    private File packsDir() {
        return new File(getFilesDir(), "game/resourcepacks");
    }

    /** Copies a package into one of the game's folders; the game's own screens turn it on. */
    private void addPackage(Uri uri, File dir, String ext, int after, String done) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(
                uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        } catch (RuntimeException e) {
            toast("Не удалось прочитать имя файла: " + e.getMessage());
            return;
        }
        if (name == null || !name.matches("[A-Za-z0-9][A-Za-z0-9._ -]{0,119}")
                || name.contains("..") || !name.toLowerCase(Locale.ROOT).endsWith(ext)) {
            toast("Нужен безопасно названный файл с расширением " + ext);
            return;
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            toast("Не удалось создать папку " + dir.getName());
            return;
        }
        File target = new File(dir, name);
        File part = new File(dir, name + ".part");
        File backup = new File(dir, name + ".previous");
        if (backup.exists()) {
            if (target.exists()) delete(backup);
            else if (!backup.renameTo(target)) {
                toast("Не удалось восстановить предыдущий файл " + name);
                return;
            }
        }
        part.delete();
        long total = 0;
        byte[] buffer = new byte[1 << 16];
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("Источник файла недоступен");
            try (OutputStream out = new FileOutputStream(part)) {
                for (int n; (n = in.read(buffer)) != -1; ) {
                    total += n;
                    if (total > MAX_IMPORTED_PACKAGE) throw new IOException("Файл больше 512 МБ");
                    out.write(buffer, 0, n);
                }
            }
        } catch (IOException | RuntimeException e) {
            part.delete();
            toast("Не удалось добавить: " + e.getMessage());
            return;
        }
        if (total == 0) {
            part.delete();
            toast("Файл пуст.");
            return;
        }
        if (dir.equals(packsDir())) {
            try (ZipFile zip = new ZipFile(part)) {
                if (zip.getEntry("pack.mcmeta") == null) {
                    part.delete();
                    toast("В архиве нет pack.mcmeta в корне. Распакуй вложенную папку и запакуй её заново.");
                    return;
                }
            } catch (IOException | RuntimeException e) {
                part.delete();
                toast("Это не zip-архив.");
                return;
            }
        }

        ModPackageInfo importedMod = null;
        if (dir.equals(modsDir())) {
            importedMod = inspectModPackage(part);
            if (importedMod.error != null) {
                part.delete();
                toast("Мод не совместим: " + importedMod.error);
                return;
            }
            // Horizon resolves the package by manifest id and expects <id>.hmod.
            String canonicalName = importedMod.id + ".hmod";
            File canonicalPart = new File(dir, canonicalName + ".part");
            if (!canonicalPart.equals(part)) {
                if (canonicalPart.exists()) delete(canonicalPart);
                if (!part.renameTo(canonicalPart)) {
                    part.delete();
                    toast("Не удалось переименовать пакет в " + canonicalName);
                    return;
                }
                part = canonicalPart;
            }
            name = canonicalName;
            target = new File(dir, name);
            backup = new File(dir, name + ".previous");
        }

        if (backup.exists()) {
            if (target.exists()) delete(backup);
            else if (!backup.renameTo(target)) {
                part.delete();
                toast("Не удалось восстановить предыдущий файл " + name);
                return;
            }
        }
        if (target.exists() && !target.renameTo(backup)) {
            part.delete();
            toast("Не удалось сохранить предыдущий файл " + name);
            return;
        }
        if (!part.renameTo(target)) {
            part.delete();
            if (backup.exists()) backup.renameTo(target);
            toast("Не удалось сохранить " + name);
            return;
        }
        if (importedMod != null) {
            try {
                Catalog.setEnabled(new File(getFilesDir(), "game"), importedMod.id, true);
            } catch (IOException e) {
                delete(target);
                if (backup.exists()) backup.renameTo(target);
                toast("Файл сохранён, но не удалось включить мод: " + e.getMessage());
                return;
            }
        }
        boolean importedResourcePack = dir.equals(packsDir());
        if (importedResourcePack) {
            List<String> enabled = enabledPacks();
            String packId = "file/" + name;
            enabled.remove(packId);
            enabled.add(packId);
            saveEnabledPacks(enabled);
        }
        delete(backup);
        show(after);
        toast(importedMod != null
                ? importedMod.name + " добавлен как " + name + " и включён. Перезапусти игру."
                : importedResourcePack ? name + " добавлен и включён. Изменения применятся при следующем запуске."
                : name + " добавлен. " + done);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == PICK_MOD && result == RESULT_OK && data != null && data.getData() != null) {
            addPackage(data.getData(), modsDir(), ".hmod", MODS, "Мод будет включён автоматически.");
            return;
        }
        if (request == PICK_PACK && result == RESULT_OK && data != null && data.getData() != null) {
            addPackage(data.getData(), packsDir(), ".zip", PACKS, "Включи его на этой странице или в игре.");
            return;
        }
        if (request != PICK_ZIP || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        importing = true;
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        show(HOME);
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
                setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                show(page);
                if (failed != null) toast("Импорт не удался: " + failed);
            });
        }).start();
    }

    /** Safely unpacks a resource archive and replaces the previous version only after validation. */
    private void unpack(Uri uri) throws IOException {
        File temp = new File(shared, "import.tmp");
        delete(temp);
        if (!temp.mkdirs() && !temp.isDirectory()) throw new IOException("не создать временную папку импорта");
        String root = temp.getCanonicalPath() + File.separator;
        byte[] buffer = new byte[1 << 16];
        long expanded = 0;
        int count = 0;
        int entries = 0;
        try {
            InputStream source = getContentResolver().openInputStream(uri);
            if (source == null) throw new IOException("Не удалось открыть выбранный ZIP");
            InputStream bounded = new java.io.FilterInputStream(source) {
                private long total;

                private void account(long amount) throws IOException {
                    total += amount;
                    if (total > MAX_RESOURCE_ARCHIVE) {
                        throw new IOException("сжатый ZIP больше 3 ГБ");
                    }
                }

                @Override public int read() throws IOException {
                    int value = super.read();
                    if (value != -1) account(1);
                    return value;
                }

                @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                    int count = super.read(bytes, offset, length);
                    if (count > 0) account(count);
                    return count;
                }
            };
            try (InputStream in = bounded; ZipInputStream zip = new ZipInputStream(in)) {
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                    if (++entries > MAX_RESOURCE_FILES) throw new IOException("в ZIP слишком много элементов");
                    String name = entry.getName();
                    if (name == null || name.isEmpty() || name.startsWith("/")
                            || name.contains("\\") || name.indexOf('\0') >= 0) {
                        throw new IOException("недопустимое имя файла в ZIP");
                    }
                    String[] pathParts = name.split("/", -1);
                    for (int i = 0; i < pathParts.length; i++) {
                        String part = pathParts[i];
                        if (part.equals(".") || part.equals("..")
                                || (part.isEmpty() && i != pathParts.length - 1)) {
                            throw new IOException("недопустимый сегмент пути в ZIP");
                        }
                    }
                    File outFile = new File(temp, name);
                    if (!outFile.getCanonicalPath().startsWith(root)) {
                        throw new IOException("плохой путь в архиве");
                    }
                    if (entry.isDirectory()) {
                        if (!outFile.isDirectory() && !outFile.mkdirs()) throw new IOException("не создать " + outFile);
                        continue;
                    }
                    if (++count > MAX_RESOURCE_FILES) throw new IOException("в архиве слишком много файлов");
                    if (entry.getSize() > MAX_RESOURCE_EXPANDED) throw new IOException("один файл в архиве слишком большой");
                    if (outFile.exists()) throw new IOException("повторяющийся файл в архиве: " + name);
                    File parent = outFile.getParentFile();
                    if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("не создать " + parent);
                    try (OutputStream stream = new FileOutputStream(outFile)) {
                        for (int n; (n = zip.read(buffer)) != -1; ) {
                            expanded += n;
                            if (expanded > MAX_RESOURCE_EXPANDED) {
                                throw new IOException("распакованный архив больше 6 ГБ");
                            }
                            stream.write(buffer, 0, n);
                        }
                    }
                    if (count % 250 == 0) {
                        int done = count;
                        runOnUiThread(() -> {
                            if (status != null) status.setText("Распаковываю: " + done + " файлов");
                        });
                    }
                    zip.closeEntry();
                }
            }
            File[] roots = temp.listFiles();
            if (roots == null || roots.length != 1 || !roots[0].isDirectory()) {
                throw new IOException("архив должен содержать одну корневую папку версии");
            }
            File fresh = roots[0];
            String version = fresh.getName();
            if (!version.matches("[A-Za-z0-9._-]+")) throw new IOException("неверное имя версии ресурсов");
            File metadata = new File(fresh, "horizon-resources.json");
            if (!metadata.isFile() || metadata.length() <= 0 || metadata.length() > (1 << 20)) {
                throw new IOException("в архиве нет корректного horizon-resources.json");
            }
            JSONObject resourceInfo;
            try (InputStream in = new java.io.FileInputStream(metadata)) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                for (int n; (n = in.read(buffer)) != -1; ) {
                    if (bytes.size() + n > (1 << 20)) throw new IOException("manifest ресурсов слишком большой");
                    bytes.write(buffer, 0, n);
                }
                resourceInfo = new JSONObject(bytes.toString("UTF-8"));
            } catch (JSONException e) {
                throw new IOException("manifest ресурсов повреждён", e);
            }
            int expectedSchema = expectedResourceSchema();
            if (expectedSchema <= 0) {
                throw new IOException("в APK не найден ожидаемый формат ресурсов Horizon");
            }
            if (resourceInfo.optInt("schema", -1) != expectedSchema) {
                throw new IOException("несовместимая schema ресурсов: получено "
                        + resourceInfo.optInt("schema", -1) + ", APK ожидает " + expectedSchema);
            }
            if (!version.equals(resourceInfo.optString("minecraft", ""))) {
                throw new IOException("папка ресурсов " + version
                        + " не совпадает с Minecraft-версией в manifest");
            }
            String commit = installedBuild()[1];
            if (!commit.matches("[0-9a-fA-F]{40}")) {
                throw new IOException("не удалось определить commit Horizon текущего APK");
            }
            File embeddedCommit = new File(fresh, "tnlom-horizon-commit.txt");
            if (!embeddedCommit.isFile() || embeddedCommit.length() > 128) {
                throw new IOException("в ZIP нет commit-маркера. Создай архив скриптом prepare_on_phone.py --zip");
            }
            try (InputStream in = new FileInputStream(embeddedCommit)) {
                byte[] bytes = new byte[128];
                int n = in.read(bytes);
                String actual = n > 0 ? markerText(new String(bytes, 0, n, StandardCharsets.UTF_8)) : "";
                if (!actual.equalsIgnoreCase(commit)) {
                    throw new IOException("ZIP создан для другого commit Horizon (" + actual + ")");
                }
            }
            if (!embeddedCommit.delete()) {
                throw new IOException("не удалось убрать служебный commit-маркер из папки ресурсов");
            }
            File markerDir = new File(shared, ".tnlom-commits");
            if (!markerDir.isDirectory() && !markerDir.mkdirs()) {
                throw new IOException("не удалось создать папку меток ресурсов");
            }
            File marker = new File(markerDir, version + ".txt");
            File markerTemp = new File(markerDir, version + ".part");
            File markerBackup = new File(markerDir, version + ".previous");
            File target = new File(shared, version);
            File backup = new File(shared, version + ".previous");
            File current = new File(shared, "current-version.txt");
            File currentTemp = new File(shared, "current-version.txt.part");
            boolean targetMatches = resourcesMatchInstalledBuild(target);
            boolean markerTempMatches = false;
            if (markerTemp.isFile() && markerTemp.length() <= 128) {
                try (InputStream in = new FileInputStream(markerTemp)) {
                    byte[] bytes = new byte[128];
                    int n = in.read(bytes);
                    markerTempMatches = n > 0 && markerText(new String(bytes, 0, n, StandardCharsets.UTF_8))
                            .equalsIgnoreCase(commit);
                }
            }
            if (backup.exists()) {
                if (target.exists() && targetMatches) {
                    delete(backup);
                    delete(markerBackup);
                } else {
                    if (target.exists()) delete(target);
                    if (!backup.renameTo(target)) {
                        throw new IOException("не удалось восстановить предыдущую папку ресурсов");
                    }
                    if (markerBackup.exists()) {
                        delete(marker);
                        if (!markerBackup.renameTo(marker)) {
                            throw new IOException("не удалось восстановить метку предыдущих ресурсов");
                        }
                    }
                }
            } else if (target.exists() && !marker.exists() && markerTempMatches) {
                if (!markerTemp.renameTo(marker)) {
                    throw new IOException("не удалось завершить восстановление commit-метки ресурсов");
                }
                delete(markerBackup);
            } else if (markerBackup.exists()) {
                if (marker.exists()) delete(markerBackup);
                else if (!markerBackup.renameTo(marker)) {
                    throw new IOException("не удалось восстановить метку ресурсов");
                }
            }
            delete(markerTemp);
            delete(currentTemp);
            try (FileOutputStream markerOut = new FileOutputStream(markerTemp)) {
                markerOut.write((commit + "\n").getBytes(StandardCharsets.UTF_8));
            }
            boolean hadTarget = target.exists();
            boolean hadMarker = marker.exists();
            if (hadTarget && !target.renameTo(backup)) {
                delete(markerTemp);
                throw new IOException("не удалось сохранить предыдущую папку ресурсов");
            }
            if (hadMarker && !marker.renameTo(markerBackup)) {
                if (hadTarget && backup.exists()) backup.renameTo(target);
                delete(markerTemp);
                throw new IOException("не удалось сохранить метку старых ресурсов");
            }
            if (!fresh.renameTo(target)) {
                if (hadMarker && markerBackup.exists()) markerBackup.renameTo(marker);
                if (hadTarget && backup.exists()) backup.renameTo(target);
                delete(markerTemp);
                throw new IOException("не удалось установить новые ресурсы");
            }
            if (!markerTemp.renameTo(marker)) {
                delete(target);
                if (hadTarget && backup.exists()) backup.renameTo(target);
                if (hadMarker && markerBackup.exists()) markerBackup.renameTo(marker);
                throw new IOException("не удалось сохранить commit-метку ресурсов");
            }
            try (FileOutputStream selected = new FileOutputStream(currentTemp)) {
                selected.write((version + "\n").getBytes(StandardCharsets.UTF_8));
            }
            if (!currentTemp.renameTo(current)) {
                delete(target);
                delete(marker);
                if (hadTarget && backup.exists()) backup.renameTo(target);
                if (hadMarker && markerBackup.exists()) markerBackup.renameTo(marker);
                delete(currentTemp);
                throw new IOException("не удалось выбрать версию ресурсов");
            }
            delete(backup);
            delete(markerBackup);
            prefs.edit().putString("minecraftVersion", version).apply();
        } finally {
            delete(temp);
        }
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
        File file = new File(getFilesDir(), "log.txt");
        if (!file.isFile()) file = new File(shared, "log.txt");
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
