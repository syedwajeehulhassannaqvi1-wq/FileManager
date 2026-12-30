package com.wajeeh.filemanager;

import android.content.Context;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.Toast;

final class HiddenOption {
    static final int MENU_ID = 9001;

    private HiddenOption() {
    }

    static boolean isOn(Context c, String place) {
        return Util.showHidden(c, place);
    }

    static void set(Context c, String place, String name, boolean on) {
        Util.setShowHidden(c, place, on);
        DetailLog.toast(DetailLog.FILES, c, "Hidden files and folders are " + (on ? "shown" : "hidden")
                + " in " + name, Toast.LENGTH_SHORT).show();
    }

    static void addTo(Menu menu, boolean checked, boolean enabled) {
        MenuItem mi = menu.findItem(MENU_ID);
        if (mi == null) {
            mi = menu.add(Menu.NONE, MENU_ID, Menu.NONE, "Show Hidden Files");
            mi.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
            mi.setCheckable(true);
        }
        mi.setChecked(checked);
        mi.setEnabled(enabled);
    }

    static void sync(Menu menu, boolean checked, boolean enabled) {
        MenuItem mi = menu.findItem(MENU_ID);
        if (mi != null) {
            mi.setChecked(checked);
            mi.setEnabled(enabled);
        }
    }
}
