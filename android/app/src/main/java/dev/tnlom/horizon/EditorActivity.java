package dev.tnlom.horizon;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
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
import java.util.ArrayList;
import java.util.List;

/**
 * Moves, resizes, hides and adds the on-screen buttons, and writes {@code touch.json}, which the
 * game reads when it starts (Horizon's touch settings; missing fields keep their defaults).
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

    /** What a new button can send: the name on the button and the game's token. */
    private static final String[][] KEYS = keys();

    private static final class Item {
        int control = -1;      // -1 for the player's own button
        String key, name;
        float x, y, size, opacity = 0.65f;
        boolean hidden;
    }

    private final List<Item> items = new ArrayList<>();
    private Item selected;
    private Board board;
    private Button hide, delete;

    private static String[][] keys() {
        List<String[]> list = new ArrayList<>();
        String[][] actions = {{"Выбросить", "key.drop"}, {"Вторая рука", "key.swapOffhand"},
                {"Вид (F5)", "key.togglePerspective"}, {"Бег", "key.sprint"},
                {"Список игроков", "key.playerlist"}, {"Взять блок", "key.pickItem"}};
        for (String[] a : actions) list.add(new String[] {a[0], "action:" + a[1]});
        for (char c = 'a'; c <= 'z'; c++) {
            list.add(new String[] {"Клавиша " + Character.toUpperCase(c), "key.keyboard." + c});
        }
        for (int i = 0; i <= 9; i++) list.add(new String[] {"Клавиша " + i, "key.keyboard." + i});
        for (int i = 1; i <= 12; i++) list.add(new String[] {"F" + i, "key.keyboard.f" + i});
        return list.toArray(new String[0][]);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        load();
        FrameLayout root = new FrameLayout(this);
        board = new Board();
        root.addView(board);
        LinearLayout bar = new LinearLayout(this);
        tool(bar, "Меньше", () -> resize(1 / 1.12f));
        tool(bar, "Больше", () -> resize(1.12f));
        tool(bar, "Прозрачнее", () -> fade(-0.1f));
        tool(bar, "Плотнее", () -> fade(0.1f));
        hide = tool(bar, "Скрыть", () -> {
            if (selected != null && selected.control >= 0) selected.hidden = !selected.hidden;
        });
        delete = tool(bar, "Удалить", () -> {
            if (selected != null && selected.control < 0) {
                items.remove(selected);
                selected = null;
            }
        });
        tool(bar, "+ Кнопка", this::add);
        tool(bar, "Сброс", () -> new AlertDialog.Builder(this)
                .setMessage("Вернуть стандартные кнопки и убрать свои?")
                .setPositiveButton("Сбросить", (d, w) -> {
                    reset();
                    update();
                })
                .setNegativeButton("Отмена", null)
                .show());
        tool(bar, "Сохранить", () -> {
            if (save()) finish();
        });
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.addView(bar);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER);
        root.addView(scroll, params);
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

    private Button tool(LinearLayout bar, String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(v -> {
            action.run();
            update();
        });
        bar.addView(b);
        return b;
    }

    private void update() {
        hide.setEnabled(selected != null && selected.control >= 0);
        hide.setText(selected != null && selected.hidden ? "Показать" : "Скрыть");
        delete.setEnabled(selected != null && selected.control < 0);
        board.invalidate();
    }

    private void resize(float factor) {
        if (selected != null) selected.size = clamp(selected.size * factor, 0.045f, 0.45f);
    }

    private void fade(float step) {
        if (selected != null) selected.opacity = clamp(selected.opacity + step, 0.15f, 1f);
    }

    private void add() {
        if (items.stream().filter(i -> i.control < 0).count() >= 32) return;
        String[] names = new String[KEYS.length];
        for (int i = 0; i < names.length; i++) names[i] = KEYS[i][0];
        new AlertDialog.Builder(this).setTitle("Что делает кнопка")
                .setItems(names, (d, which) -> {
                    Item item = new Item();
                    item.name = KEYS[which][0];
                    item.key = KEYS[which][1];
                    item.x = 0.5f;
                    item.y = 0.25f;
                    item.size = 0.105f;
                    items.add(item);
                    selected = item;
                    update();
                }).show();
    }

    private static float clamp(float value, float low, float high) {
        return Math.max(low, Math.min(high, value));
    }

    private File file() {
        return new File(getFilesDir(), "touch.json");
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
                for (String[] known : KEYS) if (known[1].equals(item.key)) item.name = known[0];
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
                custom.put(new JSONObject().put("key", item.key)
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
            setBackgroundColor(0xFF1B2430);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            for (Item item : items) {
                float x = item.x * w, y = item.y * h, r = item.size * h / 2;
                int alpha = item.hidden ? 40 : (int) (item.opacity * 255);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x08080D);
                paint.setAlpha(alpha);
                canvas.drawCircle(x, y, r, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(item == selected ? 6 : 3);
                paint.setColor(item == selected ? 0xFFFFFFFF : 0xFF7C6CFF);
                canvas.drawCircle(x, y, r, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(item.hidden ? 0xFF7B7B92 : 0xFFECEBF5);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(h * 0.028f);
                canvas.drawText(item.hidden ? item.name + " (скрыта)" : item.name, x, y, paint);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float x = event.getX() / getWidth(), y = event.getY() / getHeight();
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                dragging = false;
                for (int i = items.size() - 1; i >= 0 && !dragging; i--) {
                    Item item = items.get(i);
                    if (Math.hypot((item.x - x) * getWidth(), (item.y - y) * getHeight())
                            <= item.size * getHeight() / 2) {
                        selected = item;
                        grabX = item.x - x;
                        grabY = item.y - y;
                        dragging = true;
                    }
                }
                if (!dragging) selected = null;
                update();
            } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && dragging) {
                selected.x = clamp(x + grabX, 0.025f, 0.975f);
                selected.y = clamp(y + grabY, 0.025f, 0.975f);
                invalidate();
            }
            return true;
        }
    }
}
