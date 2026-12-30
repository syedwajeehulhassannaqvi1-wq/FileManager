package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.Application;
import android.os.Build;
import android.os.Bundle;

public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        DetailLog.init(this);
        logMediaScreens();
        Arrivals.init(new java.io.File(getFilesDir(), "arrivals.txt"));
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                Logger.log("CRASH in thread " + t.getName(), e);
                if (prev != null) prev.uncaughtException(t, e);
            }
        });
        new Thread(new Runnable() {
            @Override public void run() {
                ExternalSource.cleanTemp(App.this, 60 * 1000L);
                try {
                    Util.autoPurge(App.this);
                } catch (Throwable t) {
                    Logger.log("Trash auto purge error", t);
                }
            }
        }).start();
        DetailLog.add(DetailLog.GENERAL, "App started. Device: " + Build.MANUFACTURER + " " + Build.MODEL
                + ", Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
    }

    private void logMediaScreens() {
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle state) { note(a, "Screen opened"); }
            @Override public void onActivityDestroyed(Activity a) { note(a, "Screen closed"); }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityResumed(Activity a) { }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle out) { }
        });
    }

    private static void note(Activity a, String what) {
        if (!DetailLog.isEnabled() || a instanceof LogsActivity) return;
        DetailLog.add(DetailLog.sectionFor(a), what + ": " + DetailLog.screenName(a));
    }
}
