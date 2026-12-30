package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

public class KeepAliveService extends Service {
    static final String ACTION_SYNC = "com.wajeeh.filemanager.keep.SYNC";
    static final String ACTION_STOP_ALL = "com.wajeeh.filemanager.keep.STOP_ALL";

    private static final String CHANNEL = "open_with_keep_alive";
    private static final int NOTIF_ID = 4712;
    private static final long WAKE_MS = 8L * 60 * 60 * 1000;

    private static final class Entry {
        String label;
        boolean media;
        Class<?> owner;
        Runnable onStop;
    }

    private static final LinkedHashMap<String, Entry> entries = new LinkedHashMap<String, Entry>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static KeepAliveService instance;

    private PowerManager.WakeLock wake;
    private boolean stopping = false;

    static void begin(Context c, String token, String label, boolean media, Class<?> owner, Runnable onStop) {
        Entry e = new Entry();
        e.label = label == null ? "" : label;
        e.media = media;
        e.owner = owner;
        e.onStop = onStop;
        synchronized (entries) {
            entries.put(token, e);
        }
        KeepAliveService s = instance;
        if (s != null && !s.stopping) {
            s.update(false);
            return;
        }
        Context app = c.getApplicationContext();
        Intent i = new Intent(app, KeepAliveService.class).setAction(ACTION_SYNC);
        try {
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i);
            else app.startService(i);
        } catch (Throwable t) {
            Logger.log("Keep-alive service could not start", t);
        }
    }

    static void end(Context c, String token) {
        boolean had;
        synchronized (entries) {
            had = entries.remove(token) != null;
        }
        KeepAliveService s = instance;
        if (had && s != null) s.update(false);
    }

    static void askNotificationPermission(Activity a) {
        try {
            if (Build.VERSION.SDK_INT < 33) return;
            if (a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED) return;
            SharedPreferences p = a.getSharedPreferences("keepalive", Context.MODE_PRIVATE);
            if (p.getBoolean("asked_notifications", false)) return;
            p.edit().putBoolean("asked_notifications", true).apply();
            a.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9002);
        } catch (Throwable t) {
            Logger.log("Notification permission request failed", t);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Files opened from other apps",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setSound(null, null);
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        stopping = false;
        if (intent != null && ACTION_STOP_ALL.equals(intent.getAction())) {
            final List<Runnable> callbacks = new ArrayList<Runnable>();
            synchronized (entries) {
                for (Entry e : entries.values()) if (e.onStop != null) callbacks.add(e.onStop);
                entries.clear();
            }
            update(true);
            main.post(new Runnable() {
                @Override public void run() {
                    for (Runnable r : callbacks) {
                        try {
                            r.run();
                        } catch (Throwable t) {
                            Logger.log("Stop callback failed", t);
                        }
                    }
                }
            });
            return START_NOT_STICKY;
        }
        update(true);
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        synchronized (entries) {
            entries.clear();
        }
        update(false);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        wake(false);
        if (instance == this) instance = null;
        super.onDestroy();
    }

    private void update(boolean fromStartCommand) {
        List<Entry> snap;
        synchronized (entries) {
            snap = new ArrayList<Entry>(entries.values());
        }
        if (snap.isEmpty()) {
            stopping = true;
            if (fromStartCommand) goForeground(snap);
            wake(false);
            try {
                stopForeground(true);
            } catch (Throwable ignored) {
            }
            stopSelf();
            return;
        }
        wake(true);
        goForeground(snap);
    }

    private void goForeground(List<Entry> snap) {
        try {
            boolean media = false;
            for (Entry e : snap) if (e.media) media = true;
            Notification n = buildNotification(snap);
            if (Build.VERSION.SDK_INT >= 29) {
                int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
                if (media) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
                startForeground(NOTIF_ID, n, type);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable t) {
            Logger.log("Keep-alive startForeground error", t);
        }
    }

    private Notification buildNotification(List<Entry> snap) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        String text;
        if (snap.isEmpty()) text = "Finishing";
        else if (snap.size() == 1) text = snap.get(0).label;
        else text = snap.size() + " files are open";
        b.setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("File Manager is working in the background")
                .setContentText(text)
                .setOngoing(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (!snap.isEmpty() && snap.get(snap.size() - 1).owner != null) {
            Intent open = new Intent(this, snap.get(snap.size() - 1).owner);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            b.setContentIntent(PendingIntent.getActivity(this, 1, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        }
        Intent stop = new Intent(this, KeepAliveService.class).setAction(ACTION_STOP_ALL);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        b.addAction(new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "Stop and close", stopPi).build());
        return b.build();
    }

    private void wake(boolean on) {
        try {
            if (wake == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FileManager:openwith");
                wake.setReferenceCounted(false);
            }
            if (on) wake.acquire(WAKE_MS);
            else if (wake.isHeld()) wake.release();
        } catch (Throwable t) {
            Logger.log("Keep-alive wake lock error", t);
        }
    }
}
