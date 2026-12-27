package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.ListView;
import android.widget.Toast;


import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * File chooser: other apps (attach a file, upload, choose a document ...) can pick a file
 * from this File Manager. One file is returned to the app that asked.
 */
public class PickerActivity extends Activity implements RowAdapter.Listener {

    private File cur = null;                       // null = start list (storage places)
    private final List<File> items = new ArrayList<File>();
    private final List<String> places = new ArrayList<String>();
    private final List<File> placeDirs = new ArrayList<File>();
    private final List<String> wanted = new ArrayList<String>();
    private ListView lv;
    private RowAdapter adapter;
    /** Folders in which "Show Hidden Files" (More options) is ticked; each folder on its own. */
    private final Set<String> hiddenDirs = new HashSet<String>();
    /** The other app allows several files (EXTRA_ALLOW_MULTIPLE): tap to tick, then "Done". */
    private boolean multiple;
    private final Set<File> chosen = new LinkedHashSet<File>();
    private static final int MENU_DONE = 9101, MENU_NEW_FOLDER = 9102;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Choose a file");

        if (!hasAccess()) {
            DetailLog.toast(DetailLog.FILES, this, "Please open File Manager once and allow All files access, then try again",
                    Toast.LENGTH_LONG).show();
            setResult(RESULT_CANCELED);
            finish();
            return;
        }

        multiple = getIntent().getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
        String[] more = getIntent().getStringArrayExtra(Intent.EXTRA_MIME_TYPES);
        if (more != null && more.length > 0) {
            for (String m : more) wanted.add(m);   // these decide; the main type is then only "*/*"
        } else {
            String t = getIntent().getType();
            if (t != null) wanted.add(t);
        }
        if (multiple) setTitle("Choose files");

        placeDirs.add(Util.internalRoot());
        places.add("Internal Storage");
        File sd = Util.sdCardRoot(this);
        if (sd != null) {
            placeDirs.add(sd);
            places.add("SD Card");
        }
        placeDirs.add(Util.downloadsDir());
        places.add("Downloads");

        lv = new ListView(this);
        adapter = new RowAdapter(this, this);
        lv.setAdapter(adapter);
        setContentView(lv);
        load();
    }

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) {
            return checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private boolean accepts(File f) {
        if (wanted.isEmpty()) return true;
        String m = Util.mimeFor(f);
        for (String w : wanted) {
            if (w == null || w.equals("*/*") || w.equals("*")) return true;
            if (w.endsWith("/*") && m.startsWith(w.substring(0, w.length() - 1))) return true;
            if (w.equals(m)) return true;
        }
        return false;
    }

    private boolean isPlaceRoot(File f) {
        for (File d : placeDirs) {
            if (d.equals(f)) return true;
        }
        return false;
    }

    private void load() {
        items.clear();
        adapter.clear();
        if (cur == null) {
            setTitle(multiple ? "Choose files" : "Choose a file");
            for (int i = 0; i < places.size(); i++) {
                items.add(placeDirs.get(i));
                adapter.add("Folder: " + places.get(i), places.get(i), false);
            }
        } else {
            setTitle(cur.getName());
            boolean hidden = hiddenDirs.contains(cur.getAbsolutePath());
            File[] fs = null;
            try {
                fs = cur.listFiles();
            } catch (Throwable t) {
                Logger.log("Picker list error " + cur, t);
            }
            if (fs == null) {
                adapter.add("Cannot open this folder", "", false);
            } else {
                List<File> list = new ArrayList<File>();
                for (File x : fs) {
                    if (!hidden && x.getName().startsWith(".")) continue;
                    if (x.getName().equals(Util.TRASH_NAME) || SectionFolders.documentsOnly(x)) continue;
                    if (x.isDirectory() || accepts(x)) list.add(x);
                }
                Collections.sort(list, new Comparator<File>() {
                    @Override public int compare(File a, File b) {
                        boolean da = a.isDirectory(), db = b.isDirectory();
                        if (da != db) return da ? -1 : 1;
                        return a.getName().compareToIgnoreCase(b.getName());
                    }
                });
                for (File f : list) {
                    items.add(f);
                    if (f.isDirectory()) adapter.add("Folder: " + f.getName(), f.getName(), false);
                    else adapter.add(f.getName() + ", " + Util.humanSize(f.length()), f.getName(), false,
                            multiple ? (chosen.contains(f) ? 2 : 1) : 0);
                }
                if (list.isEmpty()) adapter.add("This folder has no files you can choose", "", false);
            }
        }
        adapter.notifyDataSetChanged();
        lv.setSelection(0);
        invalidateOptionsMenu();
    }

    private boolean hiddenHere() {
        return cur != null && hiddenDirs.contains(cur.getAbsolutePath());
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        HiddenOption.addTo(menu, hiddenHere(), cur != null);
        menu.add(Menu.NONE, MENU_NEW_FOLDER, Menu.NONE, "New folder")
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        if (multiple) {
            MenuItem d = menu.add(Menu.NONE, MENU_DONE, Menu.NONE, "Done");
            d.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        }
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        HiddenOption.sync(menu, hiddenHere(), cur != null);
        MenuItem nf = menu.findItem(MENU_NEW_FOLDER);
        if (nf != null) nf.setVisible(cur != null);
        MenuItem d = menu.findItem(MENU_DONE);
        if (d != null) {
            d.setTitle(chosen.isEmpty() ? "Done" : "Done (" + chosen.size() + ")");
            d.setEnabled(!chosen.isEmpty());
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_NEW_FOLDER) {
            if (cur != null) FileOps.newFolder(this, cur, new Runnable() {
                @Override public void run() { load(); }
            });
            return true;
        }
        if (item.getItemId() == MENU_DONE) {
            giveBack(new ArrayList<File>(chosen));
            return true;
        }
        if (item.getItemId() == HiddenOption.MENU_ID) {
            if (cur == null) return true;
            boolean now = !hiddenHere();
            if (now) hiddenDirs.add(cur.getAbsolutePath());
            else hiddenDirs.remove(cur.getAbsolutePath());
            item.setChecked(now);
            DetailLog.toast(DetailLog.FILES, this, now ? "Hidden files and folders are shown in this folder"
                    : "Hidden files and folders are hidden again", Toast.LENGTH_SHORT).show();
            load();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onOpen(int pos) {
        if (pos < 0 || pos >= items.size()) return;
        File f = items.get(pos);
        if (f.isDirectory()) {
            cur = f;
            load();
            return;
        }
        if (multiple) {
            boolean on = chosen.add(f);
            if (!on) chosen.remove(f);
            adapter.setSelected(pos, on);
            adapter.notifyDataSetChanged();
            invalidateOptionsMenu();
            return;
        }
        List<File> one = new ArrayList<File>();
        one.add(f);
        giveBack(one);
    }

    /** Returns the chosen file(s) to the app that asked, with permission to read exactly these. */
    private void giveBack(List<File> files) {
        if (files.isEmpty()) return;
        try {
            Intent r = new Intent();
            ClipData clip = null;
            int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
            int asked = getIntent().getFlags();
            // an app that asked for write permission (an editor) gets it, for these files only
            if ((asked & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0) flags |= Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            if ((asked & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0) flags |= Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION;
            for (File f : files) {
                Uri u = FmFileProvider.getUriForFile(this, f);
                if (clip == null) {
                    clip = ClipData.newRawUri(f.getName(), u);
                    r.setData(u);
                } else {
                    clip.addItem(new ClipData.Item(u));
                }
                Logger.log("Picker returned " + f.getAbsolutePath());
            }
            r.setClipData(clip);
            r.addFlags(flags);
            setResult(RESULT_OK, r);
            finish();
        } catch (Throwable t) {
            Logger.log("Picker error", t);
            DetailLog.toast(DetailLog.FILES, this, "Cannot choose this file", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onMore(int pos) {
        // no extra menu while choosing a file
    }

    @Override
    public void onBackPressed() {
        if (cur == null) {
            setResult(RESULT_CANCELED);
            finish();
        } else if (isPlaceRoot(cur) || cur.getParentFile() == null) {
            cur = null;
            load();
        } else {
            cur = cur.getParentFile();
            load();
        }
    }

    @Override
    public boolean onMenuItemSelected(int featureId, android.view.MenuItem item) {
        DetailLog.menu(this, item);
        return super.onMenuItemSelected(featureId, item);
    }
}
