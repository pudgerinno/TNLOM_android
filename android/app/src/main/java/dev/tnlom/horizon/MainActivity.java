package dev.tnlom.horizon;

import android.app.NativeActivity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;
import android.view.WindowManager;

/** The game itself. Runs in its own process, so every start of the native code is a fresh one. */
public class MainActivity extends NativeActivity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        hideSystemBars();
        preferHighestRefreshRate();
        keepProcessAlive(true);
    }

    @Override
    protected void onDestroy() {
        KeyboardButton.detach();
        keepProcessAlive(false);
        super.onDestroy();
    }

    /** A foreground service makes Android keep the minimised game instead of stopping it. */
    private void keepProcessAlive(boolean on) {
        Intent service = new Intent(this, KeepAliveService.class);
        try {
            if (!on) {
                stopService(service);
            } else if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(service);
            } else {
                startService(service);
            }
        } catch (RuntimeException e) {
            // Without the service the game still runs; it may just be stopped sooner in the background.
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
            // The window is on screen now, so the button's own window can sit over it.
            getWindow().getDecorView().post(() -> KeyboardButton.attach(this));
        }
    }

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(0x1706);
    }

    /**
     * A game surface with no hint often runs at 60 Hz even on a 120 Hz screen, which doubles the
     * wait for the next frame. Ask for the fastest mode with the current resolution.
     */
    private void preferHighestRefreshRate() {
        Display display = getWindowManager().getDefaultDisplay();
        Display.Mode current = display.getMode();
        Display.Mode best = current;
        for (Display.Mode mode : display.getSupportedModes()) {
            if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                    && mode.getPhysicalHeight() == current.getPhysicalHeight()
                    && mode.getRefreshRate() > best.getRefreshRate()) {
                best = mode;
            }
        }
        WindowManager.LayoutParams params = getWindow().getAttributes();
        params.preferredDisplayModeId = best.getModeId();
        getWindow().setAttributes(params);
    }
}
