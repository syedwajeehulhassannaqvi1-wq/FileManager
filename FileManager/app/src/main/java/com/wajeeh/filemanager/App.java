package com.wajeeh.filemanager;

import android.app.Application;
import android.os.Build;

public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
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
        Logger.log("App started. Device: " + Build.MANUFACTURER + " " + Build.MODEL
                + ", Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
    }
}
