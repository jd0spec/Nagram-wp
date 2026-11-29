package org.telegram.messenger;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Keeps the app (and the WARP helper program it started) alive in the background, like a VPN app does.
 * It shows one quiet notification with a Close button that stops WARP and closes the app.
 */
public class WarpService extends Service {

    public static final String ACTION_CLOSE = "org.telegram.messenger.WARP_CLOSE";

    private static final int NOTIFICATION_ID = 21001;
    private static final String CHANNEL_ID = "warp_service";

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CLOSE.equals(intent.getAction())) {
            // The Close button: stop WARP, switch its proxy off, then end the whole app.
            try {
                WarpTunnel.closeAll(this);
            } catch (Throwable e) {
                FileLog.e(e);
            }
            stopForeground(true);
            stopSelf();
            new Handler(Looper.getMainLooper()).postDelayed(
                    () -> android.os.Process.killProcess(android.os.Process.myPid()), 500);
            return START_NOT_STICKY;
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "WARP connection", NotificationManager.IMPORTANCE_MIN);
                ch.setShowBadge(false);
                if (nm != null) {
                    nm.createNotificationChannel(ch);
                }
                b = new Notification.Builder(this, CHANNEL_ID);
            } else {
                b = new Notification.Builder(this);
            }
            Intent close = new Intent(this, WarpService.class).setAction(ACTION_CLOSE);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent closePi = PendingIntent.getService(this, 0, close, piFlags);
            b.setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setContentTitle("WARP is running")
                    .setContentText("Keeps Telegram connected in the background")
                    .setOngoing(true)
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Close", closePi);
            Notification n = b.build();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
        } catch (Throwable e) {
            FileLog.e(e);
            stopSelf();
        }
        // Not sticky: WARP starts this service again by itself whenever it connects.
        return START_NOT_STICKY;
    }

    /** Starts or stops the service. Never throws. */
    public static void ensure(Context ctx, boolean on) {
        try {
            Intent i = new Intent(ctx, WarpService.class);
            if (on) {
                if (Build.VERSION.SDK_INT >= 26) {
                    ctx.startForegroundService(i);
                } else {
                    ctx.startService(i);
                }
            } else {
                ctx.stopService(i);
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }
}
