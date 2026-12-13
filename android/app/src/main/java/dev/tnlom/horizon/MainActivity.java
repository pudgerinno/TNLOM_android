package dev.tnlom.horizon;

import android.app.NativeActivity;
import android.os.Bundle;

/** The game itself. Runs in its own process, so every start of the native code is a fresh one. */
public class MainActivity extends NativeActivity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        hideSystemBars();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(0x1706);
    }
}
