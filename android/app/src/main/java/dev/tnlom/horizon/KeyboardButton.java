package dev.tnlom.horizon;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * A small button over the game, in menus and in play, that opens the on-screen keyboard. A tap
 * shows it, a long press hides it, and dragging moves the button. Typed keys reach the game as
 * ordinary key events, like a hardware keyboard's. Its place and whether it shows are kept in
 * {@code keyboard_button.txt}: {@code <1|0> <x> <y>}, the place as fractions of the screen.
 */
final class KeyboardButton {
    private static final float SIZE_DP = 44;

    private KeyboardButton() {}

    private static File file(Context context) {
        return new File(context.getFilesDir(), "keyboard_button.txt");
    }

    /** {visible, x, y}: shown by default, top right. */
    private static float[] read(Context context) {
        float[] value = {1, 0.95f, 0.1f};
        try (java.io.InputStream in = new java.io.FileInputStream(file(context))) {
            byte[] bytes = new byte[64];
            String[] parts = new String(bytes, 0, Math.max(0, in.read(bytes)), StandardCharsets.UTF_8)
                    .trim().split("\\s+");
            for (int i = 0; i < 3 && i < parts.length; i++) value[i] = Float.parseFloat(parts[i]);
        } catch (IOException | RuntimeException e) {
            // The defaults stand.
        }
        value[1] = Math.max(0.03f, Math.min(0.97f, value[1]));
        value[2] = Math.max(0.05f, Math.min(0.95f, value[2]));
        return value;
    }

    private static void write(Context context, float[] value) {
        try (FileOutputStream out = new FileOutputStream(file(context))) {
            out.write(String.format(java.util.Locale.ROOT, "%d %.4f %.4f", (int) value[0], value[1], value[2])
                    .getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // The place is then not remembered.
        }
    }

    static boolean visible(Context context) {
        return read(context)[0] != 0;
    }

    static void setVisible(Context context, boolean visible) {
        float[] value = read(context);
        value[0] = visible ? 1 : 0;
        write(context, value);
    }

    /** Puts the button over the activity's content, unless it is turned off. */
    static void attach(Activity activity) {
        float[] saved = read(activity);
        if (saved[0] == 0) return;
        float density = activity.getResources().getDisplayMetrics().density;
        int size = Math.round(SIZE_DP * density);

        TextView button = new TextView(activity);
        button.setText("⌨");
        button.setTextColor(Color.WHITE);
        button.setTextSize(20);
        button.setGravity(Gravity.CENTER);
        button.setAlpha(0.8f);
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(0xCC08080D);
        shape.setStroke(Math.round(2 * density), 0xFF5B8CFF);
        button.setBackground(shape);

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(size, size);
        activity.addContentView(button, params);

        // Placed once the screen's size is known, then kept as fractions.
        View root = activity.getWindow().getDecorView();
        float[] place = {saved[1], saved[2]};
        Runnable put = () -> {
            button.setX(place[0] * root.getWidth() - size / 2f);
            button.setY(place[1] * root.getHeight() - size / 2f);
        };
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> put.run());
        root.post(put);

        InputMethodManager input = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        View decor = root;
        int slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        int longPress = ViewConfiguration.getLongPressTimeout();
        float[] down = new float[4];
        boolean[] moved = {false}, hidden = {false};
        Runnable hide = () -> {
            hidden[0] = true;
            input.hideSoftInputFromWindow(decor.getWindowToken(), 0);
        };
        button.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = event.getRawX();
                    down[1] = event.getRawY();
                    down[2] = button.getX();
                    down[3] = button.getY();
                    moved[0] = false;
                    hidden[0] = false;
                    button.postDelayed(() -> {
                        if (!moved[0] && button.isPressed()) hide.run();
                    }, longPress);
                    button.setPressed(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - down[0], dy = event.getRawY() - down[1];
                    if (!moved[0] && Math.hypot(dx, dy) > slop) moved[0] = true;
                    if (moved[0]) {
                        float x = Math.max(0, Math.min(root.getWidth() - size, down[2] + dx));
                        float y = Math.max(0, Math.min(root.getHeight() - size, down[3] + dy));
                        button.setX(x);
                        button.setY(y);
                        place[0] = (x + size / 2f) / root.getWidth();
                        place[1] = (y + size / 2f) / root.getHeight();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    button.setPressed(false);
                    if (moved[0]) {
                        write(activity, new float[] {1, place[0], place[1]});
                    } else if (!hidden[0]) {
                        decor.requestFocus();
                        input.showSoftInput(decor, InputMethodManager.SHOW_FORCED);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    button.setPressed(false);
                    return true;
                default:
                    return true;
            }
        });
    }
}
