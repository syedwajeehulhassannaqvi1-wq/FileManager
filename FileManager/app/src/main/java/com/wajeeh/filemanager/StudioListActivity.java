package com.wajeeh.filemanager;

import android.content.Context;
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

public class StudioListActivity extends Activity implements RowAdapter.Listener {
    static final String EXTRA_PICK = "pick";
    static final String EXTRA_PATHS = "paths";
    static final String EXTRA_SINGLE = "single";

    private boolean picking = false;
    private boolean askedPermission = false;
    private final Set<String> picked = new LinkedHashSet<String>();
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
    private boolean shownHidden = false;
    private static int sortMode = 1;
    private static final int MENU_SORT = 7301;
    private Map<File, Long> arrived = new java.util.HashMap<File, Long>();
    private String shownOrder = "";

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

        shownHidden = HiddenOption.isOn(this, "studio_" + type);
        if (!showSaved()) startScan();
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
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (scanning) return;
        invalidateOptionsMenu();
        if (shownHidden != HiddenOption.isOn(this, "studio_" + type)) {
            shownHidden = !shownHidden;
            if (!showSaved()) startScan();
            else lookForArrivals();
        } else if (lastStamp != Util.changeStamp) startScan();
        else lookForArrivals();
    }

    private void lookForArrivals() {
        final boolean hidden = shownHidden;
        final Context app = getApplicationContext();
        final Map<String, List<File>> before = groups;
        new Thread(new Runnable() {
            @Override public void run() {
                final Map<String, List<File>> now = readList(hidden);
                final Map<File, Long> times = readTimes(now);
                SectionCache.save(app, "studio_" + type, hidden, now, times);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (scanning || groups != before || hidden != shownHidden || isFinishing()) return;
                        groups = now;
                        arrived = times;
                        if (openFolder != null && !groups.containsKey(openFolder)) showFolders();
                        else if (orderNow().equals(shownOrder)) return;
                        else if (openFolder != null) showFiles(openFolder);
                        else showFolders();
                    }
                });
            }
        }).start();
    }

    private Map<String, List<File>> readList(boolean hidden) {
        Map<String, List<File>> loaded = new TreeMap<String, List<File>>();
        try {
            loaded = MediaIndex.load(this, type, hidden);
            if (hidden) MediaIndex.addHidden(this, type, loaded);
            else removeHidden(loaded);
            addSavedFiles(loaded);
        } catch (Throwable t) {
            Logger.log("Media Studio list error (" + type + ")", t);
        }
        return loaded;
    }

    private static Map<File, Long> readTimes(Map<String, List<File>> g) {
        Map<File, Long> times = new java.util.HashMap<File, Long>();
        for (List<File> l : g.values()) for (File f : l) times.put(f, BrowserActivity.arrivedAt(f));
        return times;
    }

    private long timeOf(File f) {
        Long t = arrived.get(f);
        if (t == null) {
            t = BrowserActivity.arrivedAt(f);
            arrived.put(f, t);
        }
        return t;
    }

    private List<String> sortedFolders() {
        List<String> keys = new ArrayList<String>(groups.keySet());
        if (sortMode != 1 && sortMode != 2) return keys;
        final Map<String, Long> value = new java.util.HashMap<String, Long>();
        for (String k : keys) {
            long v = 0;
            if (sortMode == 1) {
                File dir = new File(k);
                v = SectionOrder.activity(dir, groups.get(k), Arrivals.time(dir), new SectionOrder.Times() {
                    @Override public long arrived(File f) { return timeOf(f); }
                }, null);
            } else {
                for (File f : groups.get(k)) v += f.length();
            }
            value.put(k, v);
        }
        Collections.sort(keys, new Comparator<String>() {
            @Override public int compare(String a, String b) { return value.get(b).compareTo(value.get(a)); }
        });
        return keys;
    }

    private List<File> sortedFiles(String key) {
        List<File> list = new ArrayList<File>(groups.get(key));
        Collections.sort(list, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                int c = 0;
                if (sortMode == 1) c = Long.valueOf(timeOf(b)).compareTo(timeOf(a));
                else if (sortMode == 2) c = Long.valueOf(b.length()).compareTo(a.length());
                else if (sortMode == 3) c = Util.ext(a.getName()).compareTo(Util.ext(b.getName()));
                return c != 0 ? c : a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return list;
    }

    private String orderNow() {
        StringBuilder k = new StringBuilder();
        if (openFolder == null) {
            for (String key : sortedFolders()) k.append(key).append(' ').append(groups.get(key).size()).append('\n');
        } else {
            for (File f : sortedFiles(openFolder)) k.append(f.getPath()).append(' ').append(f.length()).append('\n');
        }
        return k.toString();
    }

    private long lastStamp = 0;

    private boolean matches(File f) {
        return type.equals("video") ? Util.isVideo(f) : Util.isAudio(f);
    }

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
        final boolean hidden = shownHidden;
        status.setText("Loading list...");
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Map<String, List<File>> g = readList(hidden);
                final Map<File, Long> times = readTimes(g);
                SectionCache.save(app, "studio_" + type, hidden, g, times);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        groups = g;
                        arrived = times;
                        scanning = false;
                        if (keep != null && groups.containsKey(keep)) showFiles(keep);
                        else showFolders();
                    }
                });
            }
        }).start();
    }

    private boolean showSaved() {
        if (!canRead()) return false;
        SectionSnapshot saved = SectionCache.saved(this, "studio_" + type, shownHidden);
        if (saved == null) return false;
        groups = saved.groups;
        arrived = saved.times;
        scanning = false;
        lastStamp = Util.changeStamp;
        if (openFolder != null && groups.containsKey(openFolder)) showFiles(openFolder);
        else showFolders();
        return true;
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

    private static final String[] SAVE_FOLDERS = {"Media Studio", "Change speed", "Volume", "Mute video",
            "Extract the sound", "Reduce file size", "Fade in and fade out", "Join videos", "Join audio files",
            "Audio to Video", "Trim"};

    private void addSavedFiles(Map<String, List<File>> g) {
        for (String folder : SAVE_FOLDERS) {
            addSavedFiles(g, new File(Util.internalRoot(), folder));
            addSavedFiles(g, Util.toolFolder(folder));
        }
    }

    private void addSavedFiles(Map<String, List<File>> g, File dir) {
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
        for (String key : sortedFolders()) {
            folderKeys.add(key);
            int n = groups.get(key).size();
            total += n;
            String name = new File(key).getName();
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
        shownOrder = orderNow();
    }

    private void showFiles(String key) {
        openFolder = key;
        invalidateOptionsMenu();
        shownFiles.clear();
        adapter.clear();
        List<File> list = sortedFiles(key);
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
        shownOrder = orderNow();
    }

    private static final int MENU_NEW_FOLDER = 9102;

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        HiddenOption.addTo(menu, HiddenOption.isOn(this, "studio_" + type), true);
        menu.add(Menu.NONE, MENU_SORT, Menu.NONE, "Sort by").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        menu.add(Menu.NONE, MENU_NEW_FOLDER, Menu.NONE, "New folder")
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        HiddenOption.sync(menu, HiddenOption.isOn(this, "studio_" + type), true);
        MenuItem nf = menu.findItem(MENU_NEW_FOLDER);
        if (nf != null) nf.setVisible(openFolder != null);
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_SORT) {
            if (scanning) {
                DetailLog.toast(DetailLog.EDIT, this, "Please wait until the list is loaded", Toast.LENGTH_SHORT).show();
                return true;
            }
            FileOps.chooseSort(this, sortMode, new FileOps.SortChosen() {
                @Override public void chosen(int mode) {
                    sortMode = mode;
                    if (openFolder == null) showFolders();
                    else showFiles(openFolder);
                }
            });
            return true;
        }
        if (item.getItemId() == MENU_NEW_FOLDER) {
            if (openFolder != null) FileOps.newFolder(this, new File(openFolder), null);
            return true;
        }
        if (item.getItemId() == HiddenOption.MENU_ID) {
            if (scanning) {
                DetailLog.toast(DetailLog.EDIT, this, "Please wait until the search is finished", Toast.LENGTH_SHORT).show();
                return true;
            }
            boolean now = !HiddenOption.isOn(this, "studio_" + type);
            HiddenOption.set(this, "studio_" + type, "this section", now);
            item.setChecked(now);
            shownHidden = now;
            if (!showSaved()) startScan();
            else lookForArrivals();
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
