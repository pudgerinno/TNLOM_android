package dev.tnlom.horizon;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.Process;

/**
 * Keeps the game's process at foreground priority while the game is minimised, so Android does
 * not stop it to free memory. Runs in the game's process; the notification brings the game
 * back, or ends it.
 */
public class KeepAliveService extends Service {
    private static final String CHANNEL = "game";
    private static final String QUIT = "dev.tnlom.horizon.QUIT";
    /** ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, API 34. */
    private static final int SPECIAL_USE = 0x40000000;

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && QUIT.equals(intent.getAction())) {
            stopForeground(true);
            stopSelf();
            Process.killProcess(Process.myPid());
            return START_NOT_STICKY;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Игра",
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent quit = PendingIntent.getService(this, 1,
                new Intent(this, KeepAliveService.class).setAction(QUIT), PendingIntent.FLAG_IMMUTABLE);
        Notification note = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_cube)
                .setContentTitle("Horizon запущен")
                .setContentText("Нажми, чтобы вернуться в игру")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Закрыть игру", quit).build())
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, note, SPECIAL_USE);
        } else {
            startForeground(1, note);
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
