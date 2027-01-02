package dev.tnlom.horizon;

import android.app.Activity;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;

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
        if (!Float.isFinite(value[0]) || !Float.isFinite(value[1]) || !Float.isFinite(value[2])) {
            value = new float[] {1, 0.95f, 0.1f};
        }
        value[0] = value[0] == 0 ? 0 : 1;
        value[1] = Math.max(0.03f, Math.min(0.97f, value[1]));
        value[2] = Math.max(0.05f, Math.min(0.95f, value[2]));
        return value;
    }

    private static void write(Context context, float[] value) {
        File target = file(context);
        File temp = new File(context.getFilesDir(), "keyboard_button.txt.part");
        File backup = new File(context.getFilesDir(), "keyboard_button.txt.previous");
        if (backup.exists()) {
            if (target.exists()) backup.delete();
            else if (!backup.renameTo(target)) return;
        }
        temp.delete();
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(String.format(java.util.Locale.ROOT, "%d %.4f %.4f", (int) value[0], value[1], value[2])
                    .getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            temp.delete();
            return;
        }
        boolean hadFile = target.exists();
        if (hadFile && !target.renameTo(backup)) {
            temp.delete();
            return;
        }
        if (!temp.renameTo(target)) {
            if (hadFile && backup.exists()) backup.renameTo(target);
            temp.delete();
            return;
        }
        backup.delete();
    }

    static boolean visible(Context context) {
        return read(context)[0] != 0;
    }

    static void setVisible(Context context, boolean visible) {
        float[] value = read(context);
        value[0] = visible ? 1 : 0;
        write(context, value);
    }

    private static android.widget.PopupWindow popup;
    private static EditText textInput;
    private static ClipboardManager clipboard;

    /**
     * Puts the button over the game, unless it is turned off. A native activity draws straight
     * into its window's surface and no view of it is ever shown, so the button is a window of
     * its own on top: call this once the activity's window is on screen (it has focus).
     */
    static void attach(Activity activity) {
        if (popup != null) return;
        float[] saved = read(activity);
        if (saved[0] == 0) return;
        View root = activity.getWindow().getDecorView();
        if (root.getWindowToken() == null || root.getWidth() == 0) return;
        float density = activity.getResources().getDisplayMetrics().density;
        int size = Math.round(SIZE_DP * density);

        TextView button = new TextView(activity);
        button.setText("⌨");
        button.setTextColor(Color.WHITE);
        button.setTextSize(20);
        button.setGravity(Gravity.CENTER);
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(0xCC08080D);
        shape.setStroke(Math.round(2 * density), 0xFF5B8CFF);
        button.setBackground(shape);
        button.setAlpha(0.85f);

        /*
         * NativeActivity has no editable Android view, so IMEs fall back to physical
         * keycodes: ':' can become ';' and non-Latin text is lost. Give the IME a real
         * EditText and forward committed Unicode through the clipboard paste shortcut.
         */
        LinearLayout host = new LinearLayout(activity);
        host.setOrientation(LinearLayout.VERTICAL);
        host.addView(button, new LinearLayout.LayoutParams(size, size));
        textInput = new EditText(activity) {
            @Override
            public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
                InputConnection target = super.onCreateInputConnection(outAttrs);
                if (target == null) return null;
                return new InputConnectionWrapper(target, true) {
                    @Override
                    public boolean commitText(CharSequence value, int newCursorPosition) {
                        if (value != null && value.length() > 0) pasteText(activity, value.toString());
                        return true;
                    }
                };
            }
        };
        textInput.setSingleLine(true);
        textInput.setTextColor(Color.TRANSPARENT);
        textInput.setBackgroundColor(Color.TRANSPARENT);
        textInput.setAlpha(0.01f);
        textInput.setTextSize(1);
        textInput.setPadding(0, 0, 0, 0);
        textInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        textInput.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_ACTION_NONE);
        host.addView(textInput, new LinearLayout.LayoutParams(1, 1));
        clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);

        popup = new android.widget.PopupWindow(host, size, size + 1, true);
        popup.setClippingEnabled(false);
        popup.setTouchable(true);
        popup.setFocusable(true);
        popup.setInputMethodMode(android.widget.PopupWindow.INPUT_METHOD_NEEDED);
        float[] place = {saved[1], saved[2]};
        int[] at = {Math.round(place[0] * root.getWidth() - size / 2f),
                Math.round(place[1] * root.getHeight() - size / 2f)};
        popup.showAtLocation(root, Gravity.TOP | Gravity.START, at[0], at[1]);

        InputMethodManager input = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        int slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        int longPress = ViewConfiguration.getLongPressTimeout();
        float[] down = new float[4];
        boolean[] moved = {false}, hidden = {false};
        button.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = event.getRawX();
                    down[1] = event.getRawY();
                    down[2] = at[0];
                    down[3] = at[1];
                    moved[0] = false;
                    hidden[0] = false;
                    button.setPressed(true);
                    button.postDelayed(() -> {
                        if (!moved[0] && button.isPressed()) {
                            hidden[0] = true;
                            input.hideSoftInputFromWindow(textInput.getWindowToken(), 0);
                        }
                    }, longPress);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - down[0], dy = event.getRawY() - down[1];
                    if (!moved[0] && Math.hypot(dx, dy) > slop) moved[0] = true;
                    if (moved[0]) {
                        at[0] = Math.round(Math.max(0, Math.min(root.getWidth() - size, down[2] + dx)));
                        at[1] = Math.round(Math.max(0, Math.min(root.getHeight() - size, down[3] + dy)));
                        popup.update(at[0], at[1], -1, -1);
                        place[0] = (at[0] + size / 2f) / root.getWidth();
                        place[1] = (at[1] + size / 2f) / root.getHeight();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    button.setPressed(false);
                    if (moved[0]) {
                        write(activity, new float[] {1, place[0], place[1]});
                    } else if (!hidden[0]) {
                        textInput.requestFocus();
                        input.showSoftInput(textInput, InputMethodManager.SHOW_IMPLICIT);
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

    /** Paste IME-committed Unicode into the native game's currently focused text field. */
    private static void pasteText(Activity activity, String value) {
        if (value == null || value.isEmpty() || clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText("Horizon keyboard", value));
        long now = android.os.SystemClock.uptimeMillis();
        int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        activity.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_CTRL_LEFT, 0, ctrl));
        activity.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN,
                KeyEvent.KEYCODE_V, 0, ctrl));
        activity.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_V, 0, ctrl));
        activity.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_CTRL_LEFT, 0, 0));
    }

    static void detach() {
        if (popup != null) {
            popup.dismiss();
            popup = null;
        }
        textInput = null;
        clipboard = null;
    }
}
