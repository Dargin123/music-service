package io.heavyswag.music;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

public final class DownloadService extends Service {
    private static final String CHANNEL = "downloads";
    private static final int ID = 317;
    private DownloadQueue queue;
    private NotificationManager notifications;
    private final Runnable refresh = this::update;
    private boolean foreground;

    @Override public void onCreate() {
        super.onCreate();
        queue = DownloadQueue.get(this);
        notifications = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Загрузки", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        notifications.createNotificationChannel(channel);
        queue.observe(refresh);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(ID, notification(queue.active()));
        foreground = true;
        queue.start();
        update();
        return START_NOT_STICKY;
    }

    private void update() {
        if (!foreground) return;
        if (!queue.hasWork()) {
            foreground = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        notifications.notify(ID, notification(queue.active()));
    }

    private Notification notification(DownloadQueue.Job job) {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, ID, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.hsm_notification).setContentTitle(job == null ? "Загрузка музыки" : job.title)
            .setContentIntent(content).setCategory(Notification.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true).setOngoing(true);
        if (job == null) return builder.setProgress(0, 0, true).build();
        return builder.setContentText(job.completed + " / " + job.tracks.size() + " треков")
            .setProgress(1000, job.progress(), job.percent < 0 && job.completed == 0).build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        queue.forget(refresh);
        super.onDestroy();
    }
}
