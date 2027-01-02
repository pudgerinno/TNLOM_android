package dev.tnlom.horizon;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Moves, resizes, hides and adds the on-screen buttons, and writes {@code touch.json}, which the
 * game reads when it starts (Horizon's touch settings; missing fields keep their defaults), and
 * {@code touch_accent.txt}, the colour the game draws the buttons in.
 */
public class EditorActivity extends Activity {
    /** Horizon's controls in its order: the index is the place in the file's arrays. */
    private static final int CONTROLS = 14;
    private static final String[] NAMES = {"Джойстик", "Бег", "Прыжок", "Присед", "Удар", "Использовать",
            null, "Пауза", null, "Инвентарь", null, null, null, null};
    private static final float[][] DEFAULTS = {
            {0.13f, 0.76f, 0.32f}, {0.72f, 0.78f, 0.105f}, {0.92f, 0.78f, 0.16f}, {0.81f, 0.86f, 0.115f},
            {0.80f, 0.64f, 0.16f}, {0.92f, 0.52f, 0.16f}, {0.46f, 0.055f, 0.075f}, {0.50f, 0.055f, 0.075f},
            {0.54f, 0.055f, 0.075f}, {0.73f, 0.95f, 0.075f}, {0.42f, 0.055f, 0.075f}, {0.58f, 0.055f, 0.075f},
            {0.80f, 0.96f, 0.075f}, {0.92f, 0.36f, 0.12f}};
    private static final int HIDDEN = 2;
    private static final float GRID = 0.025f;

    /** Accent choices: name and colour. The first is the game's own default. */
    private static final String[] ACCENT_NAMES = {"Синий", "Красный", "Зелёный", "Золотой", "Фиолетовый",
            "Бирюзовый", "Розовый", "Белый"};
    private static final int[] ACCENTS = {0xFF55E5CF, 0xFF8D82FF, 0xFF52AFFF, 0xFFFFC46B,
            0xFFFF7185, 0xFF69D8B8, 0xFFEE86C5, 0xFFF4F7FF};

    /** What a new button can send: the name on the button and the game's token. */
    private static final String[][] KEYS = keys();

    private static final class Item {
        int control = -1;      // -1 for the player's own button
        String key, name, label = "";
        float x, y, size, opacity = 0.65f;
        boolean hidden;

        Item copy() {
            Item item = new Item();
            item.control = control;
            item.key = key;
            item.name = name;
            item.label = label;
            item.x = x;
            item.y = y;
            item.size = size;
            item.opacity = opacity;
            item.hidden = hidden;
            return item;
        }
    }

    private final List<Item> items = new ArrayList<>();
    private final Deque<List<Item>> history = new ArrayDeque<>();
    private Item selected;
    private Board board;
    private LinearLayout panel;
    private HorizontalScrollView toolbar;
    private TextView panelTitle;
    private SeekBar sizeBar, fadeBar;
    private Button hide, duplicate, delete, change, snapButton, undoButton;
    private SharedPreferences prefs;
    private boolean snap;
    private boolean syncing;
    private int accent = ACCENTS[0];

    /** Name in the list, the game's token, and the short text drawn on the button. */
    private static String[][] keys() {
        List<String[]> list = new ArrayList<>();
        String[][] fixed = {
                {"Удар (ЛКМ)", "action:key.attack", "Hit"}, {"Использовать (ПКМ)", "action:key.use", "Use"},
                {"Выбросить предмет", "action:key.drop", "Drop"}, {"Вторая рука", "action:key.swapOffhand", "Hand"},
                {"Смена вида (F5)", "action:key.togglePerspective", "F5"}, {"Бег (Ctrl)", "action:key.sprint", "Run"},
                {"Список игроков (Tab)", "action:key.playerlist", "Tab"}, {"Взять блок (СКМ)", "action:key.pickItem", "Pick"},
                {"Прыжок (пробел)", "key.keyboard.space", "Jump"}, {"Присед (Shift)", "key.keyboard.left.shift", "Shift"},
                {"Чат (T)", "key.keyboard.t", "Chat"}, {"Команда (/)", "key.keyboard.slash", "/"},
                {"Скриншот (F2)", "key.keyboard.f2", "F2"}, {"Скрыть интерфейс (F1)", "key.keyboard.f1", "F1"},
                {"Отладка (F3)", "key.keyboard.f3", "F3"}};
        for (String[] f : fixed) list.add(f);
        for (int i = 1; i <= 9; i++) list.add(new String[] {"Слот хотбара " + i, "key.keyboard." + i, "" + i});
        for (int i = 4; i <= 12; i++) {
            if (i != 5) list.add(new String[] {"F" + i, "key.keyboard.f" + i, "F" + i});
        }
        for (char c = 'a'; c <= 'z'; c++) {
            list.add(new String[] {"Клавиша " + Character.toUpperCase(c), "key.keyboard." + c,
                    "" + Character.toUpperCase(c)});
        }
        return list.toArray(new String[0][]);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("editor", MODE_PRIVATE);
        snap = prefs.getBoolean("snap", true);
        loadAccent();
        load();
        FrameLayout root = new FrameLayout(this);
        board = new Board();
        root.addView(board);

        LinearLayout bar = new LinearLayout(this);
        bar.setPadding(dp(6), dp(4), dp(6), dp(4));
        tool(bar, "✕ Выйти", this::leave);
        undoButton = tool(bar, "↶ Отменить", this::undo);
        tool(bar, "Пресеты", this::presets);
        snapButton = tool(bar, "", () -> {
            snap = !snap;
            prefs.edit().putBoolean("snap", snap).apply();
        });
        tool(bar, "Зеркало", () -> {
            remember();
            for (Item item : items) item.x = clamp(1 - item.x, 0.025f, 0.975f);
        });
        tool(bar, "Все меньше", () -> {
            remember();
            for (Item item : items) item.size = clamp(item.size / 1.1f, 0.045f, 0.45f);
        });
        tool(bar, "Все больше", () -> {
            remember();
            for (Item item : items) item.size = clamp(item.size * 1.1f, 0.045f, 0.45f);
        });
        tool(bar, "Цвет", this::pickAccent);
        tool(bar, "+ Кнопка", this::add);
        tool(bar, "Сброс", () -> new AlertDialog.Builder(this)
                .setMessage("Вернуть стандартные кнопки и убрать свои?")
                .setPositiveButton("Сбросить", (d, w) -> {
                    remember();
                    reset();
                    update();
                })
                .setNegativeButton("Отмена", null)
                .show());
        Button saveButton = tool(bar, "✓ Сохранить", () -> {
            if (save()) finish();
        });
        saveButton.setBackground(pill(accent, 0, 20));
        toolbar = new HorizontalScrollView(this);
        toolbar.setHorizontalScrollBarEnabled(false);
        toolbar.setBackground(pill(0xE60B1321, 0x55344765, 0));
        toolbar.addView(bar);
        root.addView(toolbar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(10), dp(14), dp(10));
        panel.setBackground(pill(0xE6111C2D, 0xFF344A65, 20));
        panelTitle = label("", 15, true);
        panel.addView(panelTitle);
        sizeBar = slider(panel, "Размер", progress -> {
            if (selected != null) selected.size = 0.045f + 0.405f * progress / 100f;
        });
        fadeBar = slider(panel, "Прозрачность", progress -> {
            if (selected != null) selected.opacity = 0.15f + 0.85f * progress / 100f;
        });
        LinearLayout row = new LinearLayout(this);
        hide = tool(row, "Скрыть", () -> {
            if (selected != null && selected.control >= 0) {
                remember();
                selected.hidden = !selected.hidden;
            }
        });
        change = tool(row, "Действие", () -> {
            if (selected != null && selected.control < 0) choose(selected, false);
        });
        duplicate = tool(row, "Дублировать", () -> {
            if (selected != null && selected.control < 0 && customCount() < 32) {
                remember();
                Item copy = selected.copy();
                copy.x = clamp(copy.x + 0.06f, 0.025f, 0.975f);
                copy.y = clamp(copy.y + 0.06f, 0.025f, 0.975f);
                items.add(copy);
                selected = copy;
            }
        });
        delete = tool(row, "Удалить", () -> {
            if (selected != null && selected.control < 0) {
                remember();
                items.remove(selected);
                selected = null;
            }
        });
        panel.addView(row);
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(dp(340),
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        panelParams.bottomMargin = dp(8);
        root.addView(panel, panelParams);

        Button panelToggle = new Button(this);
        panelToggle.setText("☰");
        panelToggle.setTextColor(Color.WHITE);
        panelToggle.setBackground(pill(0xE60C1524, 0xFF344A65, 20));
        panelToggle.setOnClickListener(v -> {
            boolean show = toolbar.getVisibility() != View.VISIBLE;
            toolbar.setVisibility(show ? View.VISIBLE : View.GONE);
            update();
        });
        FrameLayout.LayoutParams toggleParams = new FrameLayout.LayoutParams(dp(44), dp(44),
                Gravity.BOTTOM | Gravity.START);
        toggleParams.setMargins(dp(8), 0, 0, dp(8));
        root.addView(panelToggle, toggleParams);
        setContentView(root);
        update();
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        // Full screen, as the game is, so positions match.
        if (focus) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override
    public void onBackPressed() {
        leave();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable pill(int fill, int border, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (border != 0) shape.setStroke(dp(1), border);
        return shape;
    }

    private TextView label(String text, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(0xFFF4F7FF);
        view.setTextSize(size);
        if (bold) view.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return view;
    }

    private Button tool(LinearLayout bar, String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(0xFFF4F7FF);
        b.setBackground(pill(0xFF172338, 0xFF344A65, 18));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setOnClickListener(v -> {
            action.run();
            update();
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
        params.setMargins(dp(3), 0, dp(3), 0);
        bar.addView(b, params);
        return b;
    }

    private interface Change {
        void set(int progress);
    }

    private SeekBar slider(LinearLayout parent, String name, Change change) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView text = label(name, 12, false);
        text.setTextColor(0xFF9BAAC2);
        row.addView(text, new LinearLayout.LayoutParams(dp(96), LinearLayout.LayoutParams.WRAP_CONTENT));
        SeekBar bar = new SeekBar(this);
        bar.setMax(100);
        bar.getProgressDrawable().setTint(accent);
        bar.getThumb().setTint(accent);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seek, int progress, boolean fromUser) {
                if (!fromUser || syncing) return;
                change.set(progress);
                board.invalidate();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seek) {
                remember();
            }

            @Override
            public void onStopTrackingTouch(SeekBar seek) {
            }
        });
        row.addView(bar, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        parent.addView(row);
        return bar;
    }

    private int customCount() {
        int n = 0;
        for (Item i : items) if (i.control < 0) n++;
        return n;
    }

    /** Refreshes the panel, the buttons' texts and the board from the current selection. */
    private void update() {
        boolean any = selected != null;
        panel.setVisibility(any ? View.VISIBLE : View.GONE);
        if (any) {
            panelTitle.setText(selected.name);
            syncing = true;
            sizeBar.setProgress(Math.round((selected.size - 0.045f) / 0.405f * 100));
            fadeBar.setProgress(Math.round((selected.opacity - 0.15f) / 0.85f * 100));
            syncing = false;
            hide.setEnabled(selected.control >= 0);
            hide.setAlpha(selected.control >= 0 ? 1f : 0.4f);
            hide.setText(selected.hidden ? "Показать" : "Скрыть");
            change.setEnabled(selected.control < 0);
            change.setAlpha(selected.control < 0 ? 1f : 0.4f);
            duplicate.setEnabled(selected.control < 0);
            duplicate.setAlpha(selected.control < 0 ? 1f : 0.4f);
            delete.setEnabled(selected.control < 0);
            delete.setAlpha(selected.control < 0 ? 1f : 0.4f);
            // The panel stays out of the way of the button being edited.
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) panel.getLayoutParams();
            boolean low = selected.y > 0.55f;
            params.gravity = (low ? Gravity.TOP : Gravity.BOTTOM) | Gravity.CENTER_HORIZONTAL;
            params.topMargin = low ? dp(52) : 0;
            panel.setLayoutParams(params);
        }
        snapButton.setText(snap ? "Сетка: вкл" : "Сетка: выкл");
        undoButton.setEnabled(!history.isEmpty());
        undoButton.setAlpha(history.isEmpty() ? 0.4f : 1f);
        board.invalidate();
    }

    /** Saves the current layout for Undo. */
    private void remember() {
        List<Item> snapshot = new ArrayList<>();
        for (Item item : items) snapshot.add(item.copy());
        history.push(snapshot);
        while (history.size() > 40) history.removeLast();
    }

    private void undo() {
        if (history.isEmpty()) return;
        Item was = selected;
        int at = was == null ? -1 : items.indexOf(was);
        items.clear();
        items.addAll(history.pop());
        selected = at >= 0 && at < items.size() ? items.get(at) : null;
    }

    private void leave() {
        if (history.isEmpty()) {
            finish();
            return;
        }
        new AlertDialog.Builder(this).setMessage("Выйти без сохранения изменений?")
                .setPositiveButton("Выйти", (d, w) -> finish())
                .setNegativeButton("Остаться", null)
                .show();
    }

    private void presets() {
        String[] names = {"Минимум: джойстик, прыжок, удар, использовать, пауза, инвентарь",
                "Классика: все кнопки", "Для левши: зеркальная раскладка", "Крупные кнопки"};
        new AlertDialog.Builder(this).setTitle("Раскладка").setItems(names, (d, which) -> {
            remember();
            List<Item> keep = new ArrayList<>();
            for (Item item : items) if (item.control < 0) keep.add(item);
            List<Item> fresh = defaultItems();
            for (Item item : fresh) {
                if (which == 1) item.hidden = false;
                if (which == 2) item.x = 1 - item.x;
                if (which == 3) item.size = clamp(item.size * 1.3f, 0.045f, 0.45f);
            }
            if (which == 2) for (Item item : keep) item.x = 1 - item.x;
            items.clear();
            items.addAll(fresh);
            items.addAll(keep);
            selected = null;
            update();
        }).show();
    }

    private void pickAccent() {
        new AlertDialog.Builder(this).setTitle("Цвет кнопок в игре")
                .setItems(ACCENT_NAMES, (d, which) -> {
                    accent = ACCENTS[which];
                    sizeBar.getProgressDrawable().setTint(accent);
                    sizeBar.getThumb().setTint(accent);
                    fadeBar.getProgressDrawable().setTint(accent);
                    fadeBar.getThumb().setTint(accent);
                    update();
                }).show();
    }

    private void add() {
        if (customCount() >= 32) {
            Toast.makeText(this, "Не больше 32 своих кнопок", Toast.LENGTH_SHORT).show();
            return;
        }
        Item item = new Item();
        item.x = 0.5f;
        item.y = 0.5f;
        item.size = 0.105f;
        // The first free spot on a grid, so new buttons do not land on top of each other
        // (or under the toolbar).
        search:
        for (float gy = 0.25f; gy <= 0.8f; gy += 0.12f) {
            for (float gx = 0.3f; gx <= 0.7f; gx += 0.1f) {
                boolean free = true;
                for (Item other : items) {
                    float dx = (other.x - gx) * board.getWidth(), dy = (other.y - gy) * board.getHeight();
                    if (Math.hypot(dx, dy) < (other.size + item.size) * board.getHeight() / 2) free = false;
                }
                if (free) {
                    item.x = gx;
                    item.y = gy;
                    break search;
                }
            }
        }
        choose(item, true);
    }

    /** Asks what the button does; a new button joins the board only once that is answered. */
    private void choose(Item item, boolean isNew) {
        String[] names = new String[KEYS.length];
        for (int i = 0; i < names.length; i++) names[i] = KEYS[i][0];
        new AlertDialog.Builder(this).setTitle("Что делает кнопка")
                .setItems(names, (d, which) -> {
                    remember();
                    item.name = KEYS[which][0];
                    item.key = KEYS[which][1];
                    item.label = KEYS[which][2];
                    if (isNew) items.add(item);
                    selected = item;
                    update();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private static float clamp(float value, float low, float high) {
        return Math.max(low, Math.min(high, value));
    }

    private File file() {
        return new File(getFilesDir(), "touch.json");
    }

    private File accentFile() {
        return new File(getFilesDir(), "touch_accent.txt");
    }

    private void loadAccent() {
        try (InputStream in = new FileInputStream(accentFile())) {
            byte[] bytes = new byte[16];
            int n = in.read(bytes);
            accent = 0xFF000000 | Integer.parseInt(new String(bytes, 0, Math.max(n, 0),
                    StandardCharsets.UTF_8).trim(), 16);
        } catch (IOException | RuntimeException e) {
            accent = ACCENTS[0];
        }
    }

    /** The minimum on screen: stick, jump, hit, use, pause, inventory. Sprint and sneak start hidden. */
    private static List<Item> defaultItems() {
        List<Item> list = new ArrayList<>();
        for (int i = 0; i < CONTROLS; i++) {
            if (NAMES[i] == null) continue;
            Item item = new Item();
            item.control = i;
            item.name = NAMES[i];
            item.x = DEFAULTS[i][0];
            item.y = DEFAULTS[i][1];
            item.size = DEFAULTS[i][2];
            item.hidden = i == 1 || i == 3;
            list.add(item);
        }
        return list;
    }

    private void reset() {
        items.clear();
        selected = null;
        items.addAll(defaultItems());
    }

    /** First start: writes the minimal layout, so the game does not show every button. */
    static void ensureDefaults(Context context) {
        File file = new File(context.getFilesDir(), "touch.json");
        if (file.isFile()) return;
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(toJson(defaultItems()).toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            // The game then uses its own layout.
        }
    }

    private static void place(Item item, JSONObject from) throws JSONException {
        item.x = (float) from.getJSONArray("center").getDouble(0);
        item.y = (float) from.getJSONArray("center").getDouble(1);
        item.size = (float) from.getDouble("size");
        item.opacity = (float) from.getDouble("opacity");
    }

    private void load() {
        reset();
        if (!file().isFile()) return;
        try (InputStream in = new FileInputStream(file())) {
            byte[] bytes = new byte[(int) file().length()];
            for (int at = 0, n; at < bytes.length && (n = in.read(bytes, at, bytes.length - at)) > 0; at += n) { }
            JSONObject json = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            for (Item item : items) {
                item.hidden = json.getJSONArray("button_visibility").getInt(item.control) == HIDDEN;
                place(item, json.getJSONArray("layouts").getJSONArray(0).getJSONObject(item.control));
            }
            JSONArray custom = json.getJSONArray("custom_buttons");
            for (int i = 0; i < custom.length(); i++) {
                Item item = new Item();
                item.key = custom.getJSONObject(i).getString("key");
                item.name = item.key;
                item.label = custom.getJSONObject(i).optString("label", "");
                for (String[] known : KEYS) {
                    if (known[1].equals(item.key)) {
                        item.name = known[0];
                        if (item.label.isEmpty()) item.label = known[2];
                    }
                }
                place(item, custom.getJSONObject(i).getJSONArray("layouts").getJSONObject(0));
                items.add(item);
            }
        } catch (IOException | JSONException e) {
            reset();
        }
    }

    private static JSONObject placement(float x, float y, float size, float opacity) throws JSONException {
        return new JSONObject().put("center", new JSONArray().put(x).put(y))
                .put("size", size).put("opacity", opacity);
    }

    /** The three control schemes get the same layout; the game on Android uses the first. */
    private static JSONObject toJson(List<Item> items) throws JSONException {
        JSONArray visibility = new JSONArray();
        JSONArray row = new JSONArray();
        for (int i = 0; i < CONTROLS; i++) {
            visibility.put(0);
            row.put(placement(DEFAULTS[i][0], DEFAULTS[i][1], DEFAULTS[i][2], 0.65f));
        }
        JSONArray custom = new JSONArray();
        for (Item item : items) {
            JSONObject at = placement(item.x, item.y, item.size, item.opacity);
            if (item.control >= 0) {
                row.put(item.control, at);
                visibility.put(item.control, item.hidden ? HIDDEN : 0);
            } else {
                custom.put(new JSONObject().put("key", item.key).put("label", item.label)
                        .put("layouts", new JSONArray().put(at).put(at).put(at)));
            }
        }
        return new JSONObject().put("button_visibility", visibility)
                .put("layouts", new JSONArray().put(row).put(row).put(row))
                .put("custom_buttons", custom);
    }

    private boolean save() {
        try {
            JSONObject json = toJson(items);
            try (OutputStream out = new FileOutputStream(file())) {
                out.write(json.toString().getBytes(StandardCharsets.UTF_8));
            }
            try (OutputStream out = new FileOutputStream(accentFile())) {
                out.write(String.format("%06X", accent & 0xFFFFFF).getBytes(StandardCharsets.UTF_8));
            }
            Toast.makeText(this, "Сохранено. Применится при следующем запуске игры.", Toast.LENGTH_LONG).show();
            return true;
        } catch (IOException | JSONException e) {
            Toast.makeText(this, "Не удалось сохранить: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private final class Board extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float grabX, grabY;
        private boolean dragging;

        Board() {
            super(EditorActivity.this);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            // A stand-in for the game view: sky and ground, so the buttons are judged on a scene.
            paint.setShader(new LinearGradient(0, 0, 0, h, 0xFF172943, 0xFF080D18, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, paint);
            paint.setShader(null);
            if (snap) {
                paint.setColor(0x14FFFFFF);
                paint.setStrokeWidth(1);
                for (float g = GRID; g < 1; g += GRID) {
                    canvas.drawLine(g * w, 0, g * w, h, paint);
                    canvas.drawLine(0, g * h, w, g * h, paint);
                }
            }
            // Crosshair and hotbar, where the game puts them.
            paint.setColor(0x99FFFFFF);
            paint.setStrokeWidth(dp(2));
            canvas.drawLine(w / 2 - dp(8), h / 2, w / 2 + dp(8), h / 2, paint);
            canvas.drawLine(w / 2, h / 2 - dp(8), w / 2, h / 2 + dp(8), paint);
            float slot = h * 0.075f, left = w / 2 - slot * 4.5f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x55000000);
            canvas.drawRect(left, h - slot - dp(4), left + slot * 9, h - dp(4), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2);
            paint.setColor(0x44FFFFFF);
            for (int i = 0; i < 9; i++) {
                canvas.drawRect(left + i * slot, h - slot - dp(4), left + (i + 1) * slot, h - dp(4), paint);
            }

            for (Item item : items) {
                float x = item.x * w, y = item.y * h, r = item.size * h / 2;
                int alpha = item.hidden ? 40 : (int) (item.opacity * 255);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFF070B14);
                paint.setAlpha(alpha * 3 / 5);
                canvas.drawCircle(x, y, r, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(item == selected ? dp(3) : dp(2));
                paint.setColor(item == selected ? 0xFFFFFFFF : accent);
                paint.setAlpha(item == selected ? 255 : Math.max(alpha, 60));
                canvas.drawCircle(x, y, r, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(item.hidden ? 0xFF7B7B92 : 0xFFECEBF5);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(Math.max(h * 0.026f, dp(10)));
                String text = item.hidden ? item.name + " (скрыта)" : item.control < 0 ? item.label : item.name;
                float fit = 2 * r * 0.9f / Math.max(1f, paint.measureText(text));
                if (fit < 1) paint.setTextSize(paint.getTextSize() * fit);
                canvas.drawText(text, x, y + paint.getTextSize() / 3, paint);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float x = event.getX() / getWidth(), y = event.getY() / getHeight();
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                dragging = false;
                Item hit = null;
                for (int i = items.size() - 1; i >= 0 && hit == null; i--) {
                    Item item = items.get(i);
                    if (Math.hypot((item.x - x) * getWidth(), (item.y - y) * getHeight())
                            <= Math.max(item.size * getHeight() / 2, dp(24))) {
                        hit = item;
                    }
                }
                selected = hit;
                if (hit != null) {
                    remember();
                    grabX = hit.x - x;
                    grabY = hit.y - y;
                    dragging = true;
                }
                update();
            } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && dragging) {
                float nx = x + grabX, ny = y + grabY;
                if (snap) {
                    nx = Math.round(nx / GRID) * GRID;
                    ny = Math.round(ny / GRID) * GRID;
                }
                selected.x = clamp(nx, 0.025f, 0.975f);
                selected.y = clamp(ny, 0.025f, 0.975f);
                invalidate();
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP && dragging) {
                // A tap that moved nothing is not a change worth an Undo step.
                if (!history.isEmpty() && sameAsLast()) history.pop();
                dragging = false;
                update();
            }
            return true;
        }

        private boolean sameAsLast() {
            List<Item> last = history.peek();
            if (last == null || last.size() != items.size()) return false;
            for (int i = 0; i < last.size(); i++) {
                Item a = last.get(i), b = items.get(i);
                if (a.x != b.x || a.y != b.y) return false;
            }
            return true;
        }
    }
}
