package dev.tnlom.horizon;

import android.app.NativeActivity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.widget.Toast;

/** NativeActivity that first makes sure /sdcard/Horizon (prepared game resources) is readable. */
public class MainActivity extends NativeActivity {
    @Override
    protected void onCreate(Bundle state) {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            Toast.makeText(this, "Разреши доступ ко всем файлам и запусти Horizon снова", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            super.onCreate(state);
            finish();
            return;
        }
        getWindow().getDecorView().setSystemUiVisibility(0x1706);
        super.onCreate(state);
    }
}
