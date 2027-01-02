package dev.tnlom.horizon;

import android.app.NativeActivity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.hardware.input.InputManager;
import android.view.Display;
import android.view.InputDevice;
import android.view.WindowManager;

/** The game itself. Runs in its own process, so every start of the native code is a fresh one. */
public class MainActivity extends NativeActivity {
    @Override
    protected void onCreate(Bundle state) {
        installWasmStandardLibrary();
        super.onCreate(state);
        hideSystemBars();
        preferHighestRefreshRate();
        watchGamepads();
        keepProcessAlive(true);
    }

    /** Copies the WASM std member before NativeActivity starts the native game thread. */
    private void installWasmStandardLibrary() {
        java.io.File game = new java.io.File(getFilesDir(), "game");
        java.io.File target = new java.io.File(game, "horizon-wasm-std.wasm");
        if (target.isFile() && target.length() > 8) return;
        if (!game.isDirectory() && !game.mkdirs()) {
            android.util.Log.e("Horizon", "Could not create game directory for WASM std");
            return;
        }
        java.io.File temp = new java.io.File(game, "horizon-wasm-std.wasm.part");
        try (java.io.InputStream in = getAssets().open("horizon-wasm-std.wasm");
             java.io.FileOutputStream out = new java.io.FileOutputStream(temp)) {
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
            out.getFD().sync();
            if (target.exists() && !target.delete()) throw new java.io.IOException("cannot replace old WASM std");
            if (!temp.renameTo(target)) throw new java.io.IOException("cannot publish WASM std");
        } catch (java.io.IOException e) {
            temp.delete();
            android.util.Log.e("Horizon", "Could not install WASM standard library", e);
        }
    }

    @Override
    protected void onDestroy() {
        stopWatchingGamepads();
        KeyboardButton.detach();
        keepProcessAlive(false);
        super.onDestroy();
    }

    private InputManager.InputDeviceListener gamepadListener;

    /** Tells the game, through {@code gamepad.txt}, whether a gamepad is connected right now. */
    private void watchGamepads() {
        InputManager manager = (InputManager) getSystemService(INPUT_SERVICE);
        if (manager == null) return;
        gamepadListener = new InputManager.InputDeviceListener() {
            @Override
            public void onInputDeviceAdded(int id) {
                writeGamepad();
            }

            @Override
            public void onInputDeviceRemoved(int id) {
                writeGamepad();
            }

            @Override
            public void onInputDeviceChanged(int id) {
                writeGamepad();
            }
        };
        manager.registerInputDeviceListener(gamepadListener, null);
        writeGamepad();
    }

    private void stopWatchingGamepads() {
        InputManager manager = (InputManager) getSystemService(INPUT_SERVICE);
        if (manager != null && gamepadListener != null) manager.unregisterInputDeviceListener(gamepadListener);
        gamepadListener = null;
        writeGamepadFile(false);
    }

    private void writeGamepad() {
        boolean found = false;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            if (device == null || device.isVirtual()) continue;
            int sources = device.getSources();
            if ((sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
                found = true;
            }
        }
        writeGamepadFile(found);
    }

    private void writeGamepadFile(boolean connected) {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(getFilesDir(), "gamepad.txt"))) {
            out.write((connected ? "1" : "0").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException e) {
            // Without the file the on-screen controls simply stay.
        }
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
            unbufferedInput();
            // The window is on screen now, so the button's own window can sit over it.
            getWindow().getDecorView().post(() -> KeyboardButton.attach(this));
        }
    }

    /**
     * Ask Android to hand stick and touch events over as they arrive instead of batching them
     * with the next frame. Needs Android 12; older versions simply keep the default.
     */
    private void unbufferedInput() {
        if (android.os.Build.VERSION.SDK_INT < 31) return;
        try {
            // SOURCE_CLASS_JOYSTICK | SOURCE_CLASS_POINTER | SOURCE_CLASS_POSITION
            getWindow().getDecorView().requestUnbufferedDispatch(0x01000010 | 0x2 | 0x8);
        } catch (Throwable ignored) {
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
