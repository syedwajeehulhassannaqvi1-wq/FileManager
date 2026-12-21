package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Media Studio: lists the phone's audio or video files folder-wise; tapping one opens the editor. */
public class StudioListActivity extends Activity implements RowAdapter.Listener {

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
        setContentView(root);

        startScan();
    }

    @Override
    public void onOpen(int pos) {
        if (scanning) return;
        if (openFolder == null) {
            if (pos >= 0 && pos < folderKeys.size()) showFiles(folderKeys.get(pos));
        } else {
            if (pos >= 0 && pos < shownFiles.size()) {
                Intent i = new Intent(this, StudioEditorActivity.class);
                i.putExtra("path", shownFiles.get(pos).getAbsolutePath());
                startActivity(i);
            }
        }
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
        String n = f.getName();
        if (n.startsWith(".") && !hiddenOn) return false;
        return type.equals("video") ? Util.isVideo(f) : Util.isAudio(f);
    }

    private void startScan() {
        scanning = true;
        lastStamp = Util.changeStamp;
        final String keep = openFolder;
        status.setText("Searching your phone, please wait...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Map<String, List<File>> g = new TreeMap<String, List<File>>();
                try {
                    walk(Util.internalRoot(), g, 0);
                    File sd = Util.sdCardRoot(StudioListActivity.this);
                    if (sd != null) walk(sd, g, 0);
                } catch (Throwable t) {
                    Logger.log("Media Studio scan error (" + type + ")", t);
                }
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

    private void walk(File dir, Map<String, List<File>> g, int depth) {
        if (depth > 30) return;
        String path = dir.getAbsolutePath();
        if (path.endsWith("/Android/data") || path.endsWith("/Android/obb")) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) {
                String n = f.getName();
                if (n.equals(Util.TRASH_NAME)) continue;
                if (n.startsWith(".") && !hiddenOn) continue;
                walk(f, g, depth + 1);
            } else if (matches(f)) {
                List<File> l = g.get(path);
                if (l == null) {
                    l = new ArrayList<File>();
                    g.put(path, l);
                }
                l.add(f);
            }
        }
    }

    private String shortPath(String p) {
        String prefix = Util.internalRoot().getAbsolutePath() + "/";
        if (p.startsWith(prefix)) return p.substring(prefix.length());
        return p;
    }

    private void showFolders() {
        openFolder = null;
        folderKeys.clear();
        shownFiles.clear();
        adapter.clear();
        int total = 0;
        for (Map.Entry<String, List<File>> e : groups.entrySet()) {
            folderKeys.add(e.getKey());
            int n = e.getValue().size();
            total += n;
            String name = new File(e.getKey()).getName();
            adapter.add("Folder: " + name + ", " + n + (n == 1 ? " file" : " files")
                    + ", location " + shortPath(e.getKey()), name, false);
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
            adapter.add(f.getName() + ", " + Util.humanSize(f.length()), f.getName(), false);
        }
        status.setText(new File(key).getName() + ": " + list.size() + " files. Tap a file to edit it.");
        adapter.notifyDataSetChanged();
        lv.setSelection(0);
    }

    // ------------------------------------------------------------------ More options: Show Hidden Files

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        HiddenOption.addTo(menu, hiddenOn, true);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        HiddenOption.sync(menu, hiddenOn, true);
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == HiddenOption.MENU_ID) {
            if (scanning) {
                Toast.makeText(this, "Please wait until the search is finished", Toast.LENGTH_SHORT).show();
                return true;
            }
            hiddenOn = !hiddenOn;
            item.setChecked(hiddenOn);
            Logger.log("Hidden files " + (hiddenOn ? "shown" : "hidden") + " in Media Studio " + type);
            Toast.makeText(this, hiddenOn ? "Hidden files and folders are shown in this section"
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
}
