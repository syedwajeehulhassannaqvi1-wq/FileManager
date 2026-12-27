package com.wajeeh.filemanager;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/** The system tells us which app was chosen, so that the next group of parts goes to the same app. */
public class ShareChosenReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        ComponentName n = intent.getParcelableExtra(Intent.EXTRA_CHOSEN_COMPONENT);
        String key = intent.getStringExtra("key");
        if (n != null && key != null) {
            c.getSharedPreferences(AutoTrimActivity.PREFS, Context.MODE_PRIVATE).edit()
                    .putString("app:" + key, n.flattenToString()).apply();
        }
    }
}
