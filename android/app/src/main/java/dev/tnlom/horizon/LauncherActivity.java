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
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.text.InputFilter;
import android.text.InputType;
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
    private static final String VERSION = "26.3";
    private static final int PICK_ZIP = 1;
    private static final int PICK_MOD = 2;
    private static final int HOME = 0, MODS = 1, PROFILE = 2, SETTINGS = 3, LOG = 4, CATALOG = 5;
    private static final String[] PAGES = {"Horizon", "Мои моды", "Профиль", "Настройки", "Журнал", "Каталог"};

    /* The desktop launcher's themes: background, sidebar, card, card border, button border,
       accent, second accent, banner top, banner bottom. */
    private static final String[] THEMES = {"Aurora", "AMOLED", "Ember", "Cyber"};
    private static final int[][] COLORS = {
        {0xFF08080D, 0xFF0D0D15, 0xFF131320, 0xFF1F1F2E, 0xFF26263A, 0xFF7C6CFF, 0xFFA855F7, 0xFF2D2186, 0xFF0C0B1D},
        {0xFF000000, 0xFF050508, 0xFF0B0B10, 0xFF17171F, 0xFF1F1F2A, 0xFF7C6CFF, 0xFFA855F7, 0xFF1C1456, 0xFF000000},
        {0xFF0D0807, 0xFF15100E, 0xFF201614, 0xFF2F211D, 0xFF3A2823, 0xFFFF7A45, 0xFFEF4444, 0xFF86341F, 0xFF1D0C09},
        {0xFF05090C, 0xFF081015, 0xFF0C1820, 0xFF15242E, 0xFF1B2F3B, 0xFF00F0FF, 0xFF3B82F6, 0xFF0A4A63, 0xFF07151D},
    };
    private static final int TEXT = 0xFFECEBF5, MUTED = 0xFF7B7B92, OK = 0xFF34D399;
    private static final int WARN = 0xFFFBBF24, BAD = 0xFFF87171;

    private final File shared = new File(Environment.getExternalStorageDirectory(), "Horizon");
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
        c = COLORS[Math.min(prefs.getInt("theme", 0), COLORS.length - 1)];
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
        nav.setPadding(dp(10), dp(10), dp(10), dp(10));
        View bar;
        if (wide) {
            ScrollView side = new ScrollView(this);
            side.addView(nav);
            bar = side;
        } else {
            HorizontalScrollView top = new HorizontalScrollView(this);
            top.setHorizontalScrollBarEnabled(false);
            top.addView(nav);
            bar = top;
        }
        bar.setBackgroundColor(c[1]);
        root.addView(bar, wide
                ? new LinearLayout.LayoutParams(dp(170), LinearLayout.LayoutParams.MATCH_PARENT)
                : new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(16), dp(16), dp(24));
        scroll = new ScrollView(this);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        getWindow().setStatusBarColor(c[1]);
        getWindow().setNavigationBarColor(c[0]);
        setContentView(root);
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
        if (wide) nav.addView(text("TNLOM", 20, TEXT, true));
        for (int i : new int[] {HOME, CATALOG, MODS, PROFILE, SETTINGS, LOG}) {
            int target = i;
            Button item = new Button(this);
            item.setText(PAGES[i]);
            item.setAllCaps(false);
            item.setTextColor(i == page ? TEXT : MUTED);
            item.setBackground(shape(i == page ? (c[5] & 0x00FFFFFF) | 0x33000000 : 0,
                    i == page ? c[5] : 0, 12));
            item.setOnClickListener(v -> show(target));
            if (wide) item.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    wide ? LinearLayout.LayoutParams.MATCH_PARENT : LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(44));
            params.setMargins(0, dp(4), wide ? 0 : dp(4), 0);
            nav.addView(item, params);
        }
        content.removeAllViews();
        status = null;
        log = null;
        switch (page) {
            case MODS: modsPage(); break;
            case PROFILE: profilePage(); break;
            case SETTINGS: settingsPage(); break;
            case LOG: logPage(); break;
            case CATALOG: catalogPage(); break;
            default: homePage();
        }
    }

    private void homePage() {
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(20), dp(20), dp(20), dp(20));
        hero.setBackground(banner());
        hero.addView(text("MINECRAFT НА RUST", 11, 0xFFB9AEFF, true));
        hero.addView(text("Horizon", 36, 0xFFFFFFFF, true));
        hero.addView(text("Нативный клиент " + VERSION + " на Vulkan", 13, 0xFFC9C4EE, false));
        add(content, hero, LinearLayout.LayoutParams.WRAP_CONTENT, 0);

        boolean allowed = hasAccess();
        boolean ready = allowed && new File(shared, VERSION + "/horizon-resources.json").isFile();
        LinearLayout who = card();
        who.addView(text(nick().isEmpty() ? "Player" : nick(), 18, TEXT, true));
        String server = prefs.getString("server", "");
        who.addView(text("Версия " + VERSION + (server.isEmpty() ? "" : " · сервер " + server), 13, MUTED, false));

        LinearLayout state = card();
        status = text(importing ? "Распаковываю..." : !allowed ? "Нужен доступ ко всем файлам."
                : ready ? "Всё готово к запуску." : "Нет ресурсов: импортируй Horizon-" + VERSION + ".zip.",
                14, ready && !importing ? OK : WARN, false);
        state.addView(status);

        Button play = button(content, "ИГРАТЬ", v -> play());
        play.setTextSize(18);
        play.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {c[5], c[6]});
        fill.setCornerRadius(dp(16));
        play.setBackground(fill);
        enable(play, ready && !importing);

        if (!allowed) button(content, "Дать доступ к файлам", v -> requestAccess());
        button(content, "Настроить кнопки на экране",
                v -> startActivity(new Intent(this, EditorActivity.class)));
        enable(button(content, "Импортировать ресурсы (.zip)", v -> pickZip()), allowed && !importing);
    }

    private void modsPage() {
        title("Моды Horizon");
        note("Здесь свои .hmod и всё установленное; готовые моды есть в разделе «Каталог». Моды .jar (Fabric, Forge) не работают.");
        button(content, "Добавить мод (.hmod)", v -> pickMod());
        File[] files = modsDir().listFiles();
        int shown = 0;
        if (files != null) {
            java.util.Arrays.sort(files);
            for (File mod : files) {
                // The game keeps its own bookkeeping files next to the packages.
                if (!mod.isDirectory() && !mod.getName().endsWith(".hmod")) continue;
                shown++;
                LinearLayout row = card();
                row.addView(text(mod.getName(), 15, TEXT, true));
                Button remove = button(row, "Удалить", v -> new android.app.AlertDialog.Builder(this)
                        .setMessage("Удалить " + mod.getName() + "?")
                        .setPositiveButton("Удалить", (d, w) -> {
                            delete(mod);
                            try {
                                Catalog.setEnabled(new File(getFilesDir(), "game"),
                                        mod.getName().replaceAll("\\.hmod$", ""), null);
                            } catch (IOException e) {
                                toast("Не удалось обновить список модов: " + e.getMessage());
                            }
                            show(MODS);
                        })
                        .setNegativeButton("Отмена", null)
                        .show());
                remove.setTextColor(BAD);
            }
        }
        if (shown == 0) note("Пока ни одного мода.");
    }

    private List<Catalog.Project> catalog;
    private String query = "", kind = "mod";
    private boolean byName;
    private int shown = 20;
    private boolean loading, downloading;
    private LinearLayout results;
    private final Map<String, Bitmap> icons = new HashMap<>();
    private final ExecutorService network = Executors.newFixedThreadPool(3);

    private void catalogPage() {
        title("Каталог");
        note("Официальный реестр horizon-mods. Каждый файл проверяется по SHA-256.");
        EditText search = field("Поиск: название или автор", query, InputType.TYPE_CLASS_TEXT);
        button(content, "Найти", v -> {
            query = search.getText().toString().trim();
            shown = 20;
            fill();
        });
        String[][] kinds = {{"mod", "Моды"}, {"resourcepack", "Ресурспаки"}, {"shader", "Шейдеры"}, {"", "Всё"}};
        LinearLayout chips = new LinearLayout(this);
        for (String[] k : kinds) {
            Button chip = new Button(this);
            chip.setText(k[1]);
            chip.setAllCaps(false);
            chip.setTextColor(k[0].equals(kind) ? TEXT : MUTED);
            chip.setBackground(shape(c[2], k[0].equals(kind) ? c[5] : c[3], 12));
            chip.setOnClickListener(v -> {
                kind = k[0];
                shown = 20;
                show(CATALOG);
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(44), 1);
            params.rightMargin = dp(4);
            chips.addView(chip, params);
        }
        add(content, chips, LinearLayout.LayoutParams.WRAP_CONTENT, 8);
        button(content, byName ? "Порядок: по названию" : "Порядок: популярные", v -> {
            byName = !byName;
            show(CATALOG);
        });
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        add(content, results, LinearLayout.LayoutParams.WRAP_CONTENT, 0);
        if (catalog == null) load();
        fill();
    }

    private void load() {
        if (loading) return;
        loading = true;
        network.execute(() -> {
            List<Catalog.Project> found = null;
            String error = null;
            try {
                found = Catalog.fetch(new File(getCacheDir(), "hmod-index.json"));
            } catch (IOException | org.json.JSONException e) {
                error = e.getMessage();
            }
            List<Catalog.Project> list = found;
            String failed = error;
            runOnUiThread(() -> {
                loading = false;
                catalog = list;
                if (page != CATALOG) return;
                if (failed == null) fill();
                else toast("Каталог недоступен: " + failed);
            });
        });
    }

    private void fill() {
        results.removeAllViews();
        if (catalog == null) {
            results.addView(text(loading ? "Загружаю каталог..." : "Каталог не загружен.", 14, MUTED, false));
            return;
        }
        List<Catalog.Project> items = new ArrayList<>();
        String needle = query.toLowerCase(Locale.ROOT);
        for (Catalog.Project p : catalog) {
            boolean right = kind.isEmpty() || p.kind.equals(kind) || kind.equals("shader") && p.kind.equals("shaderpack");
            String hay = (p.id + " " + p.name + " " + p.summary + " " + p.authors).toLowerCase(Locale.ROOT);
            if (right && hay.contains(needle)) items.add(p);
        }
        items.sort(byName ? (a, b) -> a.name.compareToIgnoreCase(b.name)
                : (a, b) -> Long.compare(b.downloads, a.downloads));
        if (items.isEmpty()) results.addView(text("Ничего не найдено.", 14, MUTED, false));
        for (Catalog.Project p : items.subList(0, Math.min(shown, items.size()))) project(p);
        if (items.size() > shown) {
            button(results, "Показать ещё", v -> {
                shown += 20;
                fill();
            });
        }
    }

    private void project(Catalog.Project p) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        box.setBackground(shape(c[2], c[3], 16));
        add(results, box, LinearLayout.LayoutParams.WRAP_CONTENT, 10);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(44), dp(44));
        size.rightMargin = dp(12);
        head.addView(icon, size);
        icon(p, icon);
        head.addView(text(p.name, 16, TEXT, true));
        box.addView(head);
        box.addView(text(p.summary, 13, MUTED, false));
        String info = p.kindName() + (p.version == null ? "" : " · v" + p.version)
                + (p.game == null || p.game.isEmpty() ? "" : " · для " + p.game)
                + " · " + p.authors + " · скачиваний " + p.downloads;
        box.addView(text(info, 12, MUTED, false));
        if (!p.installable()) {
            box.addView(text(p.bad != null ? p.bad : "На Android не устанавливается", 12, WARN, false));
            return;
        }
        File game = new File(getFilesDir(), "game");
        File file = new File(new File(game, p.folder()), p.file);
        boolean installed = file.exists();
        Button action = button(box, installed ? "Удалить" : "Установить", null);
        action.setTextColor(installed ? BAD : TEXT);
        action.setOnClickListener(v -> {
            if (installed) {
                delete(file);
                try {
                    if (p.kind.equals("mod")) Catalog.setEnabled(game, p.id, null);
                } catch (IOException e) {
                    toast("Не удалось обновить список модов: " + e.getMessage());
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
            network.execute(() -> {
                String error = null;
                try {
                    Catalog.install(p, game);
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
        title("Настройки");
        note("Дальность прорисовки, 2–128 чанков. Пусто — как в настройках игры.");
        EditText distance = field("12", prefs.getString("distance", ""), InputType.TYPE_CLASS_NUMBER);
        note("Сервер для быстрого входа. Пусто — главное меню.");
        EditText server = field("example.com:25565", prefs.getString("server", ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        note("Дополнительные аргументы запуска.");
        EditText extra = field("--no-pause", prefs.getString("extra", ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        button(content, "Сохранить", v -> {
            String chunks = distance.getText().toString().trim();
            if (!chunks.isEmpty() && (chunks.length() > 3 || Integer.parseInt(chunks) < 2
                    || Integer.parseInt(chunks) > 128)) {
                toast("Дальность: от 2 до 128");
                return;
            }
            prefs.edit().putString("distance", chunks)
                    .putString("server", server.getText().toString().trim().replaceAll("\\s", ""))
                    .putString("extra", extra.getText().toString().replaceAll("\\s+", " ").trim())
                    .apply();
            toast("Сохранено");
        });

        title("Тема");
        int theme = prefs.getInt("theme", 0);
        for (int i = 0; i < THEMES.length; i++) {
            int chosen = i;
            Button b = button(content, (i == theme ? "● " : "") + THEMES[i], v -> {
                prefs.edit().putInt("theme", chosen).apply();
                recreate();
            });
            b.setTextColor(COLORS[i][5]);
        }

        title("Для разработчика");
        button(content, "Проверить Java", v -> checkJava());
        log = text("", 12, MUTED, false);
        log.setTextIsSelectable(true);
        content.addView(log);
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
        startActivity(new Intent(this, MainActivity.class));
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
        field.setPadding(dp(14), dp(12), dp(14), dp(12));
        field.setBackground(shape(c[2], c[4], 12));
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

    private void title(String value) {
        add(content, text(value, 22, TEXT, true), LinearLayout.LayoutParams.WRAP_CONTENT, 8);
    }

    private void note(String value) {
        add(content, text(value, 13, MUTED, false), LinearLayout.LayoutParams.WRAP_CONTENT, 10);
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

    /** The banner: the theme's gradient with a pink glow in one corner and a blue one in the other. */
    private Drawable banner() {
        GradientDrawable base = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {c[7], c[8]});
        base.setCornerRadius(dp(20));
        return new LayerDrawable(new Drawable[] {base, glow(0x66EC4899, 0.95f, 0.1f), glow(0x5538BDF8, 0.55f, 1f)});
    }

    private GradientDrawable glow(int color, float x, float y) {
        GradientDrawable glow = new GradientDrawable();
        glow.setCornerRadius(dp(20));
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glow.setGradientCenter(x, y);
        glow.setGradientRadius(dp(160));
        glow.setColors(new int[] {color, color & 0x00FFFFFF});
        return glow;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setBackground(shape(c[2], c[3], 16));
        add(content, card, LinearLayout.LayoutParams.WRAP_CONTENT, 10);
        return card;
    }

    private Button button(LinearLayout parent, String text, View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(TEXT);
        b.setOnClickListener(action);
        b.setBackground(shape(c[2], c[4], 14));
        add(parent, b, dp(52), 8);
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

    /** Copies a package into the game's mods folder; the game's Mods screen turns it on. */
    private void addMod(Uri uri) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(
                uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        }
        if (name == null || !name.endsWith(".hmod") || name.contains("/")) {
            toast("Нужен файл с расширением .hmod");
            return;
        }
        File mods = modsDir();
        if (!mods.isDirectory() && !mods.mkdirs()) {
            toast("Не удалось создать папку модов");
            return;
        }
        byte[] buffer = new byte[1 << 16];
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(new File(mods, name))) {
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            show(MODS);
            toast("Мод " + name + " добавлен. Включи его в игре: Options → Mods.");
        } catch (IOException e) {
            toast("Не удалось добавить мод: " + e.getMessage());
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
                    runOnUiThread(() -> {
                        if (status != null) status.setText("Распаковываю: " + done + " файлов");
                    });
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
