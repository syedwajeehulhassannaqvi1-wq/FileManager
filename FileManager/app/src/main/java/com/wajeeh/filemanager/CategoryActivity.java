package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.Toast;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Audio / Video / Documents: finds every such file on the phone and lists them folder-wise. */
public class CategoryActivity extends Activity implements RowAdapter.Listener {

    private String type;
    private TextView status;
    private ListView lv;
    private RowAdapter adapter;

    private Map<String, List<File>> groups = new TreeMap<String, List<File>>();
    private final List<String> folderKeys = new ArrayList<String>();
    private final List<File> shownFiles = new ArrayList<File>();
    private String openFolder = null;
    private boolean scanning = true;
    private volatile boolean hiddenOn = false; // "Show Hidden Files" in More options (this section only, default off)
    private long seenStamp = 0;                // detects files saved by the image editor

    // Images: select pictures and view them as a slideshow
    private LinearLayout selBar;
    private Button selAllBtn, selClearBtn, slideBtn;
    private boolean selectMode = false;
    private final Set<String> selected = new HashSet<String>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        type = getIntent().getStringExtra("type");
        if (type == null) type = "docs";
        setTitle(type.equals("audio") ? "Audio" : type.equals("video") ? "Video"
                : type.equals("images") ? "Images" : type.equals("reading") ? "Reading Files" : "Documents");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this);
        status.setTextSize(16);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        status.setPadding(pad, pad, pad, pad);
        root.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        buildSelectionBar(root);

        lv = new ListView(this);
        adapter = new RowAdapter(this, this);
        lv.setAdapter(adapter);
        adapter.setLongListener(new RowAdapter.LongListener() {
            @Override public boolean onLongPress(int pos) {
                // Images folder: long press selects the picture and starts selecting
                if (!imagesFolderOpen() || selectMode) return false;
                if (pos < 0 || pos >= shownFiles.size()) return false;
                selectMode = true;
                selected.clear();
                selected.add(shownFiles.get(pos).getAbsolutePath());
                refreshRows();
                lv.setSelection(pos);
                announce("Selection started. 1 selected. Tap more pictures to select them, "
                        + "or use Select all pictures in this folder");
                return true;
            }
        });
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
            if (selectMode) {
                toggleSelected(pos);
                return;
            }
            if (pos >= 0 && pos < shownFiles.size()) Util.openFile(this, shownFiles.get(pos));
        }
    }

    @Override
    public void onMore(int pos) {
        if (scanning || openFolder == null) return;
        if (selectMode) { toggleSelected(pos); return; }
        if (pos < 0 || pos >= shownFiles.size()) return;
        ItemActions.showMore(this, shownFiles.get(pos), new Runnable() {
            @Override public void run() { startScan(); }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Util.changeStamp != seenStamp && !scanning) {
            startScan();
        }
    }

    /** Images and Reading Files: files lying directly in the storage root are shown as their own group. */
    private boolean looseGroupType() {
        return type.equals("images") || type.equals("reading");
    }

    private String folderName(String key) {
        if (key.length() == 0) return "Files without a folder";
        return new File(key).getName();
    }

    private void startScan() {
        scanning = true;
        seenStamp = Util.changeStamp;
        final String keep = openFolder;
        status.setText("Searching your phone, please wait...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Map<String, List<File>> g = new TreeMap<String, List<File>>();
                try {
                    walk(Util.internalRoot(), g, 0);
                    File sd = Util.sdCardRoot(CategoryActivity.this);
                    if (sd != null) walk(sd, g, 0);
                } catch (Throwable t) {
                    Logger.log("Scan error (" + type + ")", t);
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        groups = g;
                        scanning = false;
                        if (keep != null && groups.containsKey(keep)) {
                            showFiles(keep);
                        } else {
                            showFolders();
                        }
                    }
                });
            }
        }).start();
    }

    private boolean matches(File f) {
        String n = f.getName();
        if (n.startsWith(".") && !hiddenOn) return false;   // hidden files only when the checkbox is ticked
        if (type.equals("audio")) return Util.isAudio(f);
        if (type.equals("video")) return Util.isVideo(f);
        if (type.equals("images")) return Util.isImage(f);
        if (type.equals("reading")) return Util.isReading(f);
        // documents: every other file format (pdf, txt, doc, xls, zip, apk ...)
        if (n.equals(".nomedia")) return false;
        return !Util.isAudio(f) && !Util.isVideo(f);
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
                if (n.equals(Util.TRASH_NAME)) continue; // deleted items live in Trash only
                if (n.startsWith(".") && !hiddenOn) continue;
                walk(f, g, depth + 1);
            } else if (matches(f)) {
                String key = (depth == 0 && looseGroupType()) ? "" : path;
                List<File> l = g.get(key);
                if (l == null) {
                    l = new ArrayList<File>();
                    g.put(key, l);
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
        selectMode = false;
        selected.clear();
        selBar.setVisibility(View.GONE);
        openFolder = null;
        folderKeys.clear();
        shownFiles.clear();
        adapter.clear();
        int total = 0;
        for (Map.Entry<String, List<File>> e : groups.entrySet()) {
            folderKeys.add(e.getKey());
            int n = e.getValue().size();
            total += n;
            String name = folderName(e.getKey());
            if (e.getKey().length() == 0) {
                adapter.add(name + " (directly in storage, not inside any folder), " + n
                        + (n == 1 ? " file" : " files"), name, false);
            } else {
                adapter.add("Folder: " + name + ", " + n + (n == 1 ? " file" : " files")
                        + ", location " + shortPath(e.getKey()), name, false);
            }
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
        selectMode = false;
        selected.clear();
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
            adapter.add(f.getName() + ", " + Util.humanSize(f.length()), f.getName(), true);
        }
        status.setText(folderName(key) + ": " + list.size() + " files");
        adapter.notifyDataSetChanged();
        lv.setSelection(0);
        updateSelectionBar();
    }

    // ------------------------------------------------------------------ Images: select + slideshow

    private void buildSelectionBar(LinearLayout root) {
        selBar = new LinearLayout(this);
        selBar.setOrientation(LinearLayout.VERTICAL);
        selBar.setVisibility(View.GONE);

        selAllBtn = barButton("Select all pictures in this folder");
        selClearBtn = barButton("Cancel selection");
        slideBtn = barButton("Start slideshow");
        selBar.addView(selAllBtn);
        selBar.addView(selClearBtn);
        selBar.addView(slideBtn);
        root.addView(selBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        selAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                selectMode = true;
                selected.clear();
                for (File f : shownFiles) selected.add(f.getAbsolutePath());
                refreshRows();
                announce("All " + shownFiles.size() + " pictures of this folder are selected");
            }
        });
        selClearBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                selectMode = false;
                selected.clear();
                refreshRows();
                announce("Selection cancelled");
            }
        });
        slideBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startSlideshow(); }
        });
    }

    private Button barButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(16);
        return b;
    }

    private void announce(String text) {
        try {
            status.announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private boolean imagesFolderOpen() {
        return type.equals("images") && openFolder != null && !scanning;
    }

    /** Shows the selection buttons only inside an Images folder; shows what is possible right now. */
    private void updateSelectionBar() {
        if (!imagesFolderOpen() || !selectMode) {
            selBar.setVisibility(View.GONE);
            return;
        }
        selBar.setVisibility(View.VISIBLE);
        slideBtn.setText("Start slideshow (" + selected.size() + " selected)");
        slideBtn.setContentDescription("Start slideshow of the " + selected.size() + " selected pictures");
        if (selectMode) {
            status.setText(selected.size() + " of " + shownFiles.size() + " pictures selected");
        }
    }

    private void toggleSelected(int pos) {
        if (pos < 0 || pos >= shownFiles.size()) return;
        String p = shownFiles.get(pos).getAbsolutePath();
        boolean now;
        if (selected.contains(p)) {
            selected.remove(p);
            now = false;
        } else {
            selected.add(p);
            now = true;
        }
        int first = lv.getFirstVisiblePosition();
        refreshRows();
        lv.setSelection(first);
        try {
            status.announceForAccessibility((now ? "Selected. " : "Not selected. ")
                    + selected.size() + " selected");
        } catch (Throwable ignored) {
        }
    }

    /** Rebuilds the picture rows so they show Selected / Not selected while selecting. */
    private void refreshRows() {
        if (openFolder == null) return;
        int first = lv.getFirstVisiblePosition();
        adapter.clear();
        for (File f : shownFiles) {
            String base = f.getName() + ", " + Util.humanSize(f.length());
            if (selectMode) {
                boolean on = selected.contains(f.getAbsolutePath());
                adapter.add((on ? "Selected, " : "Not selected, ") + base, f.getName(), false);
            } else {
                adapter.add(base, f.getName(), true);
            }
        }
        adapter.notifyDataSetChanged();
        lv.setSelection(first);
        if (!selectMode) status.setText(folderName(openFolder) + ": " + shownFiles.size() + " files");
        updateSelectionBar();
    }

    private void startSlideshow() {
        List<String> chosen = new ArrayList<String>();
        for (File f : shownFiles) {
            if (selected.contains(f.getAbsolutePath())) chosen.add(f.getAbsolutePath());
        }
        if (chosen.isEmpty()) {
            Toast.makeText(this, "First select pictures, or use Select all pictures in this folder",
                    Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(this, SlideshowActivity.class);
        i.putExtra("paths", chosen.toArray(new String[0]));
        i.putExtra("index", 0);
        startActivity(i);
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
            Logger.log("Hidden files " + (hiddenOn ? "shown" : "hidden") + " in section " + type);
            Toast.makeText(this, hiddenOn ? "Hidden files and folders are shown in this section"
                    : "Hidden files and folders are hidden again", Toast.LENGTH_SHORT).show();
            startScan();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onBackPressed() {
        if (selectMode) {
            selectMode = false;
            selected.clear();
            refreshRows();
            return;
        }
        if (openFolder != null) {
            showFolders();
        } else {
            finish();
        }
    }
}
