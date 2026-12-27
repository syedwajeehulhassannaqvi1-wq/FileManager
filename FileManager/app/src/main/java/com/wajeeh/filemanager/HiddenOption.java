package com.wajeeh.filemanager;

import android.view.Menu;
import android.view.MenuItem;

/**
 * "More options" (top right) with a "Show Hidden Files" checkbox.
 * Every screen keeps its OWN state: ticking it shows hidden files and folders only in the
 * folder or section the person is in right now, and unticking hides them again.
 */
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
