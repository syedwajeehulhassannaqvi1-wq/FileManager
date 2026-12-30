package com.wajeeh.filemanager;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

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
