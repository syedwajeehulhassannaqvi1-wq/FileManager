package com.wajeeh.filemanager;

import android.view.Menu;
import android.view.MenuItem;

final class HiddenOption {
    static final int MENU_ID = 9001;

    private HiddenOption() {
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
