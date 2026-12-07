package com.commute.busboard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import com.commute.busboard.FavoritesStore.Favorite;
import com.commute.busboard.TransitSource.Arrival;

import org.json.JSONException;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class ArrivalReminder extends Service {
    private static final String TRACKING_CHANNEL = "tracking", ARRIVAL_CHANNEL = "arrival";
    private static final int FOREGROUND_ID = 10, ARRIVAL_ID = 11;
    private static final long DURATION = 45 * 60_000L;
    private static String activeKey;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newCachedThreadPool();
    private Future<?> job;
    private TransitSources sources;
    private Favorite target;
    private String targetJson;
    private long deadline;
    private PowerManager.WakeLock wakeLock;

    static boolean isTracking(String key) { return key.equals(activeKey); }

    @Override public void onCreate() {
        super.onCreate();
        sources = new TransitSources(this);
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "候车:到站提醒");
        wakeLock.setReferenceCounted(false);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(TRACKING_CHANNEL, "候车进度", NotificationManager.IMPORTANCE_LOW));
            manager.createNotificationChannel(new NotificationChannel(ARRIVAL_CHANNEL, "到站提醒", NotificationManager.IMPORTANCE_HIGH));
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getBooleanExtra("cancel", false)) {
            finish();
            return START_NOT_STICKY;
        }
        try {
            targetJson = intent.getStringExtra("target");
            target = Favorite.fromJson(new org.json.JSONObject(targetJson));
        } catch (JSONException | NullPointerException e) {
            finish();
            return START_NOT_STICKY;
        }
        activeKey = target.key();
        main.removeCallbacksAndMessages(null);
        if (job != null) job.cancel(true);
        deadline = SystemClock.elapsedRealtime() + DURATION;
        startForeground(FOREGROUND_ID, notification("正在等 " + target.route.name, "正在查询 " + target.stop.name, true));
        wakeLock.acquire(DURATION + 30_000L);
        poll();
        return START_NOT_STICKY;
    }

    private void poll() {
        if (SystemClock.elapsedRealtime() >= deadline) {
            post("到站提醒已结束", target.route.name + " · " + target.stop.name + " · 已等候 45 分钟", false);
            finish();
            return;
        }
        Favorite current = target;
        job = network.submit(() -> {
            Arrival arrival = null;
            try {
                arrival = sources.get(current.source).arrival(current.city, current.route, current.stop);
            } catch (IOException | JSONException e) {
                Log.w("BusBoard", "Reminder query failed", e);
            }
            Arrival result = arrival;
            main.post(() -> {
                if (target != current) return;
                if (result != null && result.shouldNotify()) {
                    post(current.route.name + " · " + result.headline, current.stop.name + " · " + current.route.heading(), false);
                    finish();
                } else {
                    post("正在等 " + current.route.name, current.stop.name + " · "
                            + (result == null ? "查询失败，稍后重试" : result.headline), true);
                    main.postDelayed(this::poll, 15_000L);
                }
            });
        });
    }

    private void post(String title, String text, boolean tracking) {
        getSystemService(NotificationManager.class).notify(tracking ? FOREGROUND_ID : ARRIVAL_ID,
                notification(title, text, tracking));
    }

    @SuppressWarnings("deprecation")
    private Notification notification(String title, String text, boolean tracking) {
        Intent open = new Intent(this, MainActivity.class).putExtra("reminder", targetJson)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openApp = PendingIntent.getActivity(this, 10, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, tracking ? TRACKING_CHANNEL : ARRIVAL_CHANNEL)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_notification_bus).setContentTitle(title).setContentText(text)
                .setContentIntent(openApp).setOngoing(tracking).setAutoCancel(!tracking).setOnlyAlertOnce(tracking);
        if (tracking) {
            PendingIntent cancel = PendingIntent.getService(this, 11,
                    new Intent(this, ArrivalReminder.class).putExtra("cancel", true),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            builder.setPriority(Notification.PRIORITY_LOW)
                    .addAction(new Notification.Action.Builder(null, "结束提醒", cancel).build());
        } else builder.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
        return builder.build();
    }

    private void finish() {
        target = null;
        activeKey = null;
        if (wakeLock.isHeld()) wakeLock.release();
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        activeKey = null;
        target = null;
        if (wakeLock.isHeld()) wakeLock.release();
        main.removeCallbacksAndMessages(null);
        network.shutdownNow();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
