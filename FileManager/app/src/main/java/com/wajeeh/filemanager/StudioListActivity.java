package com.wajeeh.filemanager;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Media Studio: lists the phone's audio or video files folder-wise; tapping one opens the editor. */
public class StudioListActivity extends Activity implements RowAdapter.Listener {

    /** Set by the editor's Join tool: choose several files and give them back. */
    static final String EXTRA_PICK = "pick";
    static final String EXTRA_PATHS = "paths";
    /** With EXTRA_PICK: the first file tapped is given back at once (Audio to Video). */
    static final String EXTRA_SINGLE = "single";

    private boolean picking = false;
    private boolean askedPermission = false;
    private final Set<String> picked = new LinkedHashSet<String>();   // keeps the order of tapping
    private Button addBtn;

    private String type;
    private TextView status;
    private ListView lv;
    private RowAdapter adapter;

    private Map<String, List<File>> groups = new TreeMap<String, List<File>>();
    private final List<String> folderKeys = new ArrayList<String>();
    private final List<File> shownFiles = new ArrayList<File>();
    private String openFolder = null;
    private boolean scanning = true;
    private volatile boolean hiddenOn = false;   // "Show Hidden Files" in More options (this section only)

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        type = getIntent().getStringExtra("type");
        if (type == null) type = "audio";
        setTitle(type.equals("video") ? "Media Studio: Video" : "Media Studio: Audio");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this);
        status.setTextSize(16);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        status.setPadding(pad, pad, pad, pad);
        root.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        lv = new ListView(this);
        adapter = new RowAdapter(this, this);
        lv.setAdapter(adapter);
        root.addView(lv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        picking = getIntent().getBooleanExtra(EXTRA_PICK, false);
        if (picking) {
            setTitle(type.equals("video") ? "Choose videos to join" : "Choose audio files to join");
            if (getIntent().getBooleanExtra(EXTRA_SINGLE, false)) setTitle("Choose one audio file");
            addBtn = new Button(this);
            addBtn.setAllCaps(false);
            addBtn.setTextSize(18);
            addBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
                @Override public void onClick(View v) { returnPicked(); }
            }));
            updateAddButton();
            if (getIntent().getBooleanExtra(EXTRA_SINGLE, false)) addBtn.setVisibility(View.GONE);
            root.addView(addBtn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        setContentView(root);

        startScan();
    }

    @Override
    public void onOpen(int pos) {
        if (scanning) return;
        if (openFolder == null) {
            if (pos >= 0 && pos < folderKeys.size()) showFiles(folderKeys.get(pos));
        } else {
            if (picking && pos >= 0 && pos < shownFiles.size()) {
                togglePicked(pos);
            } else if (pos >= 0 && pos < shownFiles.size()) {
                Intent i = new Intent(this, StudioEditorActivity.class);
                i.putExtra("path", shownFiles.get(pos).getAbsolutePath());
                startActivity(i);
            }
        }
    }

    private void togglePicked(int pos) {
        String p = shownFiles.get(pos).getAbsolutePath();
        if (getIntent().getBooleanExtra(EXTRA_SINGLE, false)) {
            picked.clear();
            picked.add(p);
            returnPicked();
            return;
        }
        boolean on = !picked.remove(p);
        if (on) picked.add(p);
        adapter.setSelected(pos, on);
        adapter.notifyDataSetChanged();
        updateAddButton();
        status.announceForAccessibility((on ? "Selected. " : "Not selected. ") + picked.size() + " selected");
    }

    private void updateAddButton() {
        if (addBtn != null) addBtn.setText("Add selected files (" + picked.size() + ")");
    }

    private void returnPicked() {
        if (picked.isEmpty()) {
            DetailLog.toast(DetailLog.EDIT, this, "First select one or more files", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent data = new Intent();
        data.putStringArrayListExtra(EXTRA_PATHS, new ArrayList<String>(picked));
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    public void onMore(int pos) {
        // no extra menu in Media Studio lists
    }

    @Override
    protected void onResume() {
        super.onResume();
        // a file saved by the editor should show up in the list
        if (!scanning && lastStamp != Util.changeStamp) startScan();
    }

    private long lastStamp = 0;

    private boolean matches(File f) {
        return type.equals("video") ? Util.isVideo(f) : Util.isAudio(f);
    }

    /** The permission to read this kind of file. */
    private String readPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            return type.equals("video") ? Manifest.permission.READ_MEDIA_VIDEO : Manifest.permission.READ_MEDIA_AUDIO;
        }
        return Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean canRead() {
        if (Build.VERSION.SDK_INT < 23) return true;
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) return true;
        return checkSelfPermission(readPermission()) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (canRead()) {
            startScan();
        } else {
            status.setText("Permission is needed to show your " + type + " files");
        }
    }

    /** Loads the list from Android's file database (no folder search), like the Audio and Video buttons. */
    private void startScan() {
        scanning = true;
        if (!canRead()) {
            status.setText("Permission is needed to show your " + type + " files");
            if (!askedPermission) {
                askedPermission = true;
                requestPermissions(new String[]{readPermission()}, 1);
            }
            return;
        }
        lastStamp = Util.changeStamp;
        final String keep = openFolder;
        final boolean hidden = hiddenOn;
        status.setText("Loading list...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                Map<String, List<File>> loaded = new TreeMap<String, List<File>>();
                try {
                    loaded = MediaIndex.load(StudioListActivity.this, type, hidden);
                    if (hidden) MediaIndex.addHidden(StudioListActivity.this, type, loaded);
                    else removeHidden(loaded);
                    addSavedFiles(loaded);
                } catch (Throwable t) {
                    Logger.log("Media Studio list error (" + type + ")", t);
                }
                final Map<String, List<File>> g = loaded;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        groups = g;
                        scanning = false;
                        if (keep != null && groups.containsKey(keep)) showFiles(keep);
                        else showFolders();
                    }
                });
            }
        }).start();
    }

    private static void removeHidden(Map<String, List<File>> g) {
        for (Iterator<Map.Entry<String, List<File>>> it = g.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, List<File>> e = it.next();
            if (e.getKey().contains("/.")) {
                it.remove();
                continue;
            }
            for (Iterator<File> f = e.getValue().iterator(); f.hasNext(); ) {
                if (f.next().getName().startsWith(".")) f.remove();
            }
            if (e.getValue().isEmpty()) it.remove();
        }
    }

    /** Files just saved by the editor may not be in the database yet: add them from their one folder. */
    private void addSavedFiles(Map<String, List<File>> g) {
        File dir = new File(Util.internalRoot(), "Media Studio");
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (!f.isFile() || f.getName().startsWith(".") || !matches(f)) continue;
            List<File> l = g.get(dir.getAbsolutePath());
            if (l == null) {
                l = new ArrayList<File>();
                g.put(dir.getAbsolutePath(), l);
            }
            if (!l.contains(f)) l.add(f);
        }
    }

    private void showFolders() {
        openFolder = null;
        invalidateOptionsMenu();
        folderKeys.clear();
        shownFiles.clear();
        adapter.clear();
        int total = 0;
        for (Map.Entry<String, List<File>> e : groups.entrySet()) {
            folderKeys.add(e.getKey());
            int n = e.getValue().size();
            total += n;
            String name = new File(e.getKey()).getName();
            adapter.add("Folder: " + name + ", " + n + (n == 1 ? " file" : " files"), name, false);
        }
        if (folderKeys.isEmpty()) {
            adapter.add("No files found", "", false);
            status.setText("Nothing found");
        } else {
            status.setText(folderKeys.size() + " folders, " + total + " files in total");
        }
        adapter.notifyDataSetChanged();
        lv.setSelection(0);
    }

    private void showFiles(String key) {
        openFolder = key;
        invalidateOptionsMenu();
        shownFiles.clear();
        adapter.clear();
        List<File> list = new ArrayList<File>(groups.get(key));
        Collections.sort(list, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File f : list) {
            shownFiles.add(f);
            adapter.add(f.getName() + ", " + Util.humanSize(f.length()), f.getName(), false,
                    !picking || getIntent().getBooleanExtra(EXTRA_SINGLE, false) ? 0 : (picked.contains(f.getAbsolutePath()) ? 2 : 1));
        }
        status.setText(new File(key).getName() + ": " + list.size() + " files. "
                + (getIntent().getBooleanExtra(EXTRA_SINGLE, false) ? "Tap a file to choose it."
                : picking ? "Tap files in the order in which they must be joined." : "Tap a file to edit it."));
        adapter.notifyDataSetChanged();
        lv.setSelection(0);
    }

    // ------------------------------------------------------------------ More options: Show Hidden Files, New folder

    private static final int MENU_NEW_FOLDER = 9102;

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        HiddenOption.addTo(menu, hiddenOn, true);
        menu.add(Menu.NONE, MENU_NEW_FOLDER, Menu.NONE, "New folder")
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        HiddenOption.sync(menu, hiddenOn, true);
        MenuItem nf = menu.findItem(MENU_NEW_FOLDER);
        if (nf != null) nf.setVisible(openFolder != null);
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_NEW_FOLDER) {
            if (openFolder != null) FileOps.newFolder(this, new File(openFolder), null);
            return true;
        }
        if (item.getItemId() == HiddenOption.MENU_ID) {
            if (scanning) {
                DetailLog.toast(DetailLog.EDIT, this, "Please wait until the search is finished", Toast.LENGTH_SHORT).show();
                return true;
            }
            hiddenOn = !hiddenOn;
            item.setChecked(hiddenOn);
            Logger.log("Hidden files " + (hiddenOn ? "shown" : "hidden") + " in Media Studio " + type);
            DetailLog.toast(DetailLog.EDIT, this, hiddenOn ? "Hidden files and folders are shown in this section"
                    : "Hidden files and folders are hidden again", Toast.LENGTH_SHORT).show();
            startScan();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onBackPressed() {
        if (openFolder != null) showFolders();
        else finish();
    }

    @Override
    public boolean onMenuItemSelected(int featureId, android.view.MenuItem item) {
        DetailLog.menu(this, item);
        return super.onMenuItemSelected(featureId, item);
    }
}
