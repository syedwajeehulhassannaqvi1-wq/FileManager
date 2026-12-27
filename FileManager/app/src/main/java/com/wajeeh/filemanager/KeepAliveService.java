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

/**
 * Keeps the work of files opened from other apps ("Open with") alive when the screen goes off or the
 * person leaves the screen: video playback, reading a PDF or text file, saving a copy.
 *
 * Every screen registers itself with begin() and removes itself with end(). While at least one
 * registration exists this service runs in the foreground (with a notification) and holds a partial
 * wake lock, so Android does not stop the work. It ends when the last screen is closed with Back,
 * with the "Stop and close" button of the notification, or when the app is closed from the recent apps list.
 */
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
    private boolean stopping = false;   // the last registration ended and the service is closing itself

    // ------------------------------------------------------------------ used by the screens

    /**
     * A screen starts work that must go on with the screen off.
     * token: a name that is unique for this screen. label: what the person sees in the notification.
     * media: true for audio / video playback. owner: the screen to bring back when the notification is tapped.
     * onStop: called when the person taps "Stop and close" in the notification (may be null).
     */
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

    /** The screen has finished its work (the person pressed Back, or the screen was closed). */
    static void end(Context c, String token) {
        boolean had;
        synchronized (entries) {
            had = entries.remove(token) != null;
        }
        KeepAliveService s = instance;
        if (had && s != null) s.update(false);
    }

    /** Asks once for the notification permission (Android 13 and newer) so the person can see and stop the work. */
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

    // ------------------------------------------------------------------ service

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

    /** Closing the app from the recent apps list ends everything that was kept alive. */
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

    /**
     * Shows or removes the notification and the wake lock to match the registrations.
     * fromStartCommand: a start request must always show a notification first, even if we stop right after.
     */
    private void update(boolean fromStartCommand) {
        List<Entry> snap;
        synchronized (entries) {
            snap = new ArrayList<Entry>(entries.values());
        }
        if (snap.isEmpty()) {
            stopping = true;
            if (fromStartCommand) goForeground(snap);   // Android requires this after startForegroundService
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

    /** Keeps the processor awake so reading, playing and saving go on with the screen off. */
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
