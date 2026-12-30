package com.wajeeh.filemanager;

import android.content.Context;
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
    private boolean shownHidden = false;
    private boolean special = false;
    private static final int M_SPECIAL = 9311;
    private static final String SPECIAL_KEY = "special_files";
    private List<File> searchResults = null;
    private String searchQuery = "";
    private int sortMode = 1;
    private static final int M_PACKAGES = 9310;
    private static final Map<String, Integer> chosenSort = new java.util.HashMap<String, Integer>();
    private volatile Map<File, Long> arrived = new java.util.concurrent.ConcurrentHashMap<File, Long>();
    private String shownOrder = "";
    private final Runnable rescan = new Runnable() {
        @Override public void run() { startScan(); }
    };
    private long seenStamp = 0;

    private LinearLayout selBar;
    private Button selAllBtn, selClearBtn, slideBtn;
    private boolean selectMode = false;
    private final Set<String> selected = new HashSet<String>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        type = getIntent().getStringExtra("type");
        if (type == null) type = "docs";
        Integer chosen = chosenSort.get(type);
        if (chosen != null) sortMode = chosen;
        special = type.equals("docs") && getPreferences(MODE_PRIVATE).getBoolean(SPECIAL_KEY, false);
        setTitle(sectionTitle());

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
                if (scanning || pos < 0 || pos >= (folderList() ? folderKeys.size() : shownFiles.size())) return false;
                if (selectMode) { toggleSelected(pos); return true; }
                String name = folderList() ? folderName(folderKeys.get(pos)) : shownFiles.get(pos).getName();
                selectMode = true;
                selected.clear();
                selected.add(pathAt(pos));
                refreshRows();
                lv.setSelection(pos);
                announce("Selected, " + name + ". 1 selected. Tap other items to select them. "
                        + "Delete and Cut are at the top. More options has the rest.");
                return true;
            }
        });
        root.addView(lv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        shownHidden = HiddenOption.isOn(this, type);
        SectionSnapshot saved = SectionCache.saved(this, listType(), listHidden());
        if (saved == null) {
            startScan();
        } else {
            groups = saved.groups;
            arrived = saved.times;
            scanning = false;
            seenStamp = Util.changeStamp;
            showFolders();
        }
    }

    @Override
    public void onOpen(int pos) {
        if (scanning) return;
        if (searchResults == null && openFolder == null) {
            if (selectMode) {
                toggleSelected(pos);
                return;
            }
            if (pos >= 0 && pos < folderKeys.size()) showFiles(folderKeys.get(pos));
        } else {
            if (selectMode) {
                toggleSelected(pos);
                return;
            }
            if (pos < 0 || pos >= shownFiles.size()) return;
            File f = shownFiles.get(pos);
            if (f.isDirectory()) showFiles(f.getAbsolutePath());
            else Util.openFile(this, f);
        }
    }

    @Override
    public void onMore(int pos) {
        if (scanning || (openFolder == null && searchResults == null)) return;
        if (selectMode) { toggleSelected(pos); return; }
        if (pos < 0 || pos >= shownFiles.size()) return;
        ItemActions.showMore(this, shownFiles.get(pos), rescan);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (scanning) return;
        invalidateOptionsMenu();
        if (!special && shownHidden != HiddenOption.isOn(this, type)) {
            applyHidden();
        } else if (Util.changeStamp != seenStamp) {
            startScan();
        } else if (!selectMode && searchResults == null) {
            lookForArrivals();
        }
    }

    private String listType() {
        return special ? "packages" : type;
    }

    private boolean listHidden() {
        return special || shownHidden;
    }

    private boolean madeHere(File dir) {
        return !special && SectionFolders.madeIn(dir, type);
    }

    private List<File> subFolders(File dir) {
        return special ? new ArrayList<File>() : SectionFolders.children(dir, type);
    }

    private void toggleSpecial() {
        special = !special;
        getPreferences(MODE_PRIVATE).edit().putBoolean(SPECIAL_KEY, special).apply();
        DetailLog.toast(DetailLog.FILES, this, special ? "Special Files: APK, AAB, X, EXE, MSI, DLL, SYS, BAT, ZIP and NVDA add-on files"
                : "Normal Documents list", Toast.LENGTH_SHORT).show();
        selectMode = false;
        selected.clear();
        searchResults = null;
        openFolder = null;
        shownHidden = HiddenOption.isOn(this, type);
        SectionSnapshot saved = SectionCache.saved(this, listType(), listHidden());
        if (saved != null) {
            groups = saved.groups;
            arrived = saved.times;
            showFolders();
            lookForArrivals();
        } else {
            groups = new TreeMap<String, List<File>>();
            folderKeys.clear();
            shownFiles.clear();
            adapter.clear();
            adapter.notifyDataSetChanged();
            selBar.setVisibility(View.GONE);
            updateTitle();
            startScan();
        }
    }

    private void lookForArrivals() {
        final String listType = listType();
        final boolean hidden = listHidden();
        final Map<String, List<File>> before = groups;
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                final Map<String, List<File>> now = SectionCache.list(app, listType, hidden, true);
                final Map<File, Long> times = SectionCache.times(now);
                SectionCache.save(app, listType, hidden, now, times);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (scanning || selectMode || searchResults != null || groups != before
                                || !listType.equals(listType()) || hidden != listHidden() || isFinishing()) return;
                        groups = now;
                        arrived = times;
                        if (orderNow().equals(shownOrder)) return;
                        if (openFolder != null && (groups.containsKey(openFolder)
                                || madeHere(new File(openFolder)))) {
                            showFiles(openFolder);
                        } else {
                            showFolders();
                        }
                    }
                });
            }
        }).start();
    }

    private String orderNow() {
        StringBuilder k = new StringBuilder();
        if (openFolder == null) {
            for (String key : sortedFolders()) k.append(key).append(' ').append(groups.get(key).size()).append('\n');
        } else {
            for (File f : folderContent(openFolder)) k.append(f.getPath()).append(' ').append(f.length()).append('\n');
        }
        return k.toString();
    }

    private long timeOf(File f) {
        Long t = arrived.get(f);
        if (t == null) {
            t = BrowserActivity.arrivedAt(f);
            arrived.put(f, t);
        }
        return t;
    }

    private long activityOf(String key) {
        File dir = key.length() == 0 ? null : new File(key);
        boolean own = dir != null && madeHere(dir);
        List<File> files = new ArrayList<File>();
        if (own) {
            files = filesOf(key);
        } else {
            boolean show = listHidden();
            for (File f : groups.get(key)) if (show || !f.getName().startsWith(".")) files.add(f);
        }
        return SectionOrder.activity(dir, files, dir == null ? 0 : Arrivals.time(dir), new SectionOrder.Times() {
            @Override public long arrived(File f) { return timeOf(f); }
        }, own ? new SectionOrder.Content() {
            @Override public List<File> files(File d) { return filesOf(d.getAbsolutePath()); }
            @Override public List<File> folders(File d) { return subFolders(d); }
        } : null);
    }

    private String folderName(String key) {
        if (key.length() == 0) return "Files without a folder";
        if (special && new File(key).equals(Util.internalRoot())) return "Internal Storage";
        if (special && new File(key).equals(Util.sdCardRoot(this))) return "Memory Card";
        return new File(key).getName();
    }

    private void applyHidden() {
        shownHidden = HiddenOption.isOn(this, type);
        selectMode = false;
        selected.clear();
        SectionSnapshot saved = SectionCache.saved(this, type, shownHidden);
        if (saved != null) {
            groups = saved.groups;
            arrived = saved.times;
        } else if (!shownHidden) {
            Map<String, List<File>> visible = new TreeMap<String, List<File>>();
            for (Map.Entry<String, List<File>> e : groups.entrySet()) {
                if (Util.isHiddenPath(e.getKey())) continue;
                List<File> files = new ArrayList<File>();
                for (File f : e.getValue()) if (!Util.isHiddenPath(f.getPath())) files.add(f);
                if (!files.isEmpty() || e.getValue().isEmpty()) visible.put(e.getKey(), files);
            }
            groups = visible;
        } else {
            startScan();
            return;
        }
        if (openFolder != null && (groups.containsKey(openFolder)
                || madeHere(new File(openFolder)))
                && (shownHidden || !Util.isHiddenPath(openFolder))) {
            showFiles(openFolder);
        } else {
            showFolders();
        }
        lookForArrivals();
    }

    private void startScan() {
        scanning = true;
        seenStamp = Util.changeStamp;
        final String keep = openFolder;
        final String listType = listType();
        final boolean hidden = listHidden();
        status.setText("Loading list...");
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Map<String, List<File>> g = SectionCache.list(app, listType, hidden, false);
                final Map<File, Long> times = SectionCache.times(g);
                SectionCache.save(app, listType, hidden, g, times);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        groups = g;
                        arrived = times;
                        scanning = false;
                        searchResults = null;
                        if (!special && shownHidden != HiddenOption.isOn(CategoryActivity.this, type)) {
                            applyHidden();
                        } else if (keep != null && (groups.containsKey(keep)
                                || madeHere(new File(keep)))) {
                            showFiles(keep);
                        } else {
                            showFolders();
                        }
                        if (special) lookForArrivals();
                    }
                });
            }
        }).start();
    }

    private String saidEmpty = null;

    private String emptyMessage() {
        if (searchResults != null || openFolder == null || openFolder.length() == 0) return "No files found";
        String[] inside = new File(openFolder).list();
        if (inside != null && inside.length == 0) return "This folder is empty. There is nothing inside";
        return "No files to show in this folder for " + (special ? "Special Files" : sectionTitle());
    }

    private void sayEmpty() {
        if (openFolder == null || openFolder.equals(saidEmpty)) return;
        final String key = openFolder;
        final String text = emptyMessage();
        saidEmpty = key;
        lv.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing() || searchResults != null || !key.equals(openFolder) || !shownFiles.isEmpty()) return;
                DetailLog.add(DetailLog.FILES, text);
                lv.announceForAccessibility(text);
            }
        }, 700);
    }

    private void showFolders() {
        saidEmpty = null;
        selectMode = false;
        selected.clear();
        searchResults = null;
        selBar.setVisibility(View.GONE);
        openFolder = null;
        folderKeys.clear();
        shownFiles.clear();
        folderKeys.addAll(sortedFolders());
        shownOrder = orderNow();
        renderFolders();
        invalidateOptionsMenu();
        lv.setSelection(0);
    }

    private List<String> sortedFolders() {
        List<String> keys = new ArrayList<String>(groups.keySet());
        if (sortMode == 1 || sortMode == 2) {
            final Map<String, Long> value = new java.util.HashMap<String, Long>();
            for (String k : keys) {
                long v = 0;
                if (sortMode == 1) v = activityOf(k);
                else for (File f : groups.get(k)) v += f.length();
                value.put(k, v);
            }
            Collections.sort(keys, new Comparator<String>() {
                @Override public int compare(String a, String b) { return value.get(b).compareTo(value.get(a)); }
            });
        }
        return keys;
    }

    private void renderFolders() {
        adapter.clear();
        int total = 0;
        for (String key : folderKeys) {
            int n = groups.get(key).size();
            total += n;
            String name = folderName(key);
            String label = key.length() == 0
                    ? name + " (directly in storage, not inside any folder), " + n + (n == 1 ? " file" : " files")
                    : "Folder: " + name + ", " + n + (n == 1 ? " file" : " files");
            adapter.add(label, name, false, selectMode ? (selected.contains(key) ? 2 : 1) : 0);
        }
        if (folderKeys.isEmpty()) {
            adapter.add("No files found", "", false);
            status.setText("Nothing found");
        } else if (selectMode) {
            status.setText(selected.size() + " of " + folderKeys.size() + " folders selected");
        } else {
            status.setText(folderKeys.size() + " folders, " + total + " files in total");
        }
        adapter.notifyDataSetChanged();
        updateTitle();
    }

    private String sectionTitle() {
        return type.equals("audio") ? "Audio" : type.equals("video") ? "Video"
                : type.equals("images") ? "Images" : type.equals("reading") ? "Reading Files" : "Documents";
    }

    private void updateTitle() {
        setTitle(selectMode ? selected.size() + " selected" : sectionTitle());
    }

    private String pathAt(int pos) {
        return folderList() ? folderKeys.get(pos) : shownFiles.get(pos).getAbsolutePath();
    }

    private List<File> filesOf(String key) {
        boolean show = listHidden();
        List<File> list = new ArrayList<File>();
        List<File> group = groups.get(key);
        if (special) {
            if (group != null) list.addAll(group);
            return list;
        }
        if (key.length() > 0 && madeHere(new File(key))) {
            File[] kids = new File(key).listFiles();
            if (kids != null) {
                for (File f : kids) {
                    if (f.isFile() && inSection(f) && (show || !f.getName().startsWith("."))) list.add(f);
                }
            }
        } else if (group != null) {
            for (File f : group) if (show || !f.getName().startsWith(".")) list.add(f);
        }
        if (show) {
            List<File> dirs = new ArrayList<File>();
            if (key.length() > 0) {
                dirs.add(new File(key));
            } else {
                dirs.add(Util.internalRoot());
                File sd = Util.sdCardRoot(this);
                if (sd != null) dirs.add(sd);
            }
            for (File d : dirs) {
                for (File f : MediaIndex.hiddenIn(d, type)) if (!list.contains(f)) list.add(f);
            }
        }
        return list;
    }

    private boolean inSection(File f) {
        if (f.getName().startsWith(SectionFolders.MARK)) return false;
        if (type.equals("audio")) return Util.isAudio(f);
        if (type.equals("video")) return Util.isVideo(f);
        if (type.equals("images")) return Util.isImage(f);
        if (type.equals("reading")) return Util.isReading(f);
        return !Util.isAudio(f) && !Util.isVideo(f) && !Util.isPackageFile(f);
    }

    private void sortFiles(List<File> list) {
        Collections.sort(list, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                int c = 0;
                if (sortMode == 1) c = Long.valueOf(timeOf(b)).compareTo(timeOf(a));
                else if (sortMode == 2) c = Long.valueOf(b.length()).compareTo(a.length());
                else if (sortMode == 3) c = Util.ext(a.getName()).compareTo(Util.ext(b.getName()));
                return c != 0 ? c : a.getName().compareToIgnoreCase(b.getName());
            }
        });
    }

    private void showFiles(String key) {
        selectMode = false;
        selected.clear();
        searchResults = null;
        openFolder = key;
        List<File> list = folderContent(key);
        int files = 0;
        for (File f : list) if (!f.isDirectory()) files++;
        showList(list, folderName(key) + ": " + files + " files");
        if (list.isEmpty()) sayEmpty();
        else saidEmpty = null;
        shownOrder = orderNow();
    }

    private List<File> folderContent(String key) {
        List<File> list = filesOf(key);
        sortFiles(list);
        if (key.length() == 0) return list;
        List<File> dirs = subFolders(new File(key));
        if (!shownHidden) {
            for (java.util.Iterator<File> it = dirs.iterator(); it.hasNext(); ) {
                if (it.next().getName().startsWith(".")) it.remove();
            }
        }
        if (sortMode != 1) {
            list.addAll(0, dirs);
            return list;
        }
        for (File d : dirs) {
            long at = activityOfFolder(d);
            arrived.put(d, at);
        }
        list.addAll(dirs);
        sortFiles(list);
        for (File d : dirs) arrived.remove(d);
        return list;
    }

    private long activityOfFolder(File d) {
        return SectionOrder.activity(d, filesOf(d.getAbsolutePath()), Arrivals.time(d), new SectionOrder.Times() {
            @Override public long arrived(File f) { return timeOf(f); }
        }, new SectionOrder.Content() {
            @Override public List<File> files(File x) { return filesOf(x.getAbsolutePath()); }
            @Override public List<File> folders(File x) { return subFolders(x); }
        });
    }

    private void showList(List<File> list, String title) {
        shownFiles.clear();
        shownFiles.addAll(list);
        adapter.clear();
        for (File f : shownFiles) {
            adapter.add(rowLabel(f), f.getName(), true);
            if (!rowsHaveMoreButton() || f.isDirectory()) adapter.hideMoreButtonOfLastRow();
        }
        if (shownFiles.isEmpty()) adapter.add(emptyMessage(), "", false);
        status.setText(title);
        adapter.notifyDataSetChanged();
        lv.setSelection(0);
        updateSelectionBar();
        invalidateOptionsMenu();
    }

    private String rowLabel(File f) {
        return f.isDirectory() ? "Folder: " + f.getName() : f.getName() + ", " + Util.humanSize(f.length());
    }

    private boolean rowsHaveMoreButton() {
        return !(type.equals("audio") || type.equals("video") || type.equals("docs")
                || type.equals("reading"));
    }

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

        selAllBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                selectMode = true;
                selected.clear();
                for (File f : shownFiles) if (f.isFile()) selected.add(f.getAbsolutePath());
                refreshRows();
                announce("All " + shownFiles.size() + " pictures of this folder are selected");
            }
        }));
        selClearBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                selectMode = false;
                selected.clear();
                refreshRows();
                announce("Selection cancelled");
            }
        }));
        slideBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { startSlideshow(); }
        }));
    }

    private Button barButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(16);
        return b;
    }

    private void announce(String text) {
        DetailLog.add(DetailLog.FILES, text);
        try {
            status.announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
        DetailLog.toast(DetailLog.FILES, this, text, Toast.LENGTH_SHORT).show();
    }

    private boolean imagesFolderOpen() {
        return type.equals("images") && openFolder != null && !scanning;
    }

    private void updateSelectionBar() {
        updateTitle();
        invalidateOptionsMenu();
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

    private boolean folderList() {
        return openFolder == null && searchResults == null;
    }

    private void toggleSelected(int pos) {
        if (pos < 0 || pos >= (folderList() ? folderKeys.size() : shownFiles.size())) return;
        String p = pathAt(pos);
        String name = folderList() ? folderName(p) : shownFiles.get(pos).getName();
        boolean now = !selected.remove(p);
        if (now) selected.add(p);
        adapter.setSelected(pos, now);
        adapter.notifyDataSetChanged();
        if (folderList()) {
            status.setText(selected.size() + " of " + folderKeys.size() + " folders selected");
        } else {
            status.setText(selected.size() + " of " + shownFiles.size() + " selected");
        }
        updateTitle();
        updateSelectionBar();
        String text = (now ? "Selected, " : "Unselected, ") + name + ". " + selected.size() + " selected";
        DetailLog.add(DetailLog.FILES, text);
        try {
            lv.announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
    }

    private void refreshRows() {
        if (folderList()) {
            int at = lv.getFirstVisiblePosition();
            renderFolders();
            lv.setSelection(at);
            invalidateOptionsMenu();
            return;
        }
        int first = lv.getFirstVisiblePosition();
        adapter.clear();
        for (File f : shownFiles) {
            if (selectMode) {
                adapter.add(rowLabel(f), f.getName(), false,
                        selected.contains(f.getAbsolutePath()) ? 2 : 1);
            } else {
                adapter.add(rowLabel(f), f.getName(), true);
                if (!rowsHaveMoreButton() || f.isDirectory()) adapter.hideMoreButtonOfLastRow();
            }
        }
        if (shownFiles.isEmpty()) adapter.add("No files found", "", false);
        adapter.notifyDataSetChanged();
        lv.setSelection(first);
        if (!selectMode) status.setText(listTitle());
        else status.setText(selected.size() + " of " + shownFiles.size() + " selected");
        updateSelectionBar();
    }

    private void startSlideshow() {
        List<String> chosen = new ArrayList<String>();
        for (File f : shownFiles) {
            if (f.isFile() && selected.contains(f.getAbsolutePath())) chosen.add(f.getAbsolutePath());
        }
        if (chosen.isEmpty()) {
            DetailLog.toast(DetailLog.FILES, this, "First select pictures, or use Select all pictures in this folder",
                    Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(this, SlideshowActivity.class);
        i.putExtra("paths", chosen.toArray(new String[0]));
        i.putExtra("index", 0);
        startActivity(i);
    }

    private static final int M_PASTE = 1, M_NEW_FOLDER = 2, M_NEW_FILE = 3, M_SORT = 4, M_PROPS = 5,
            M_REFRESH = 6, M_SEARCH = 7, M_SELECT = 8, M_ALL = 9, M_NONE = 10, M_COPY = 11, M_CUT = 12,
            M_DELETE = 13, M_ZIP = 14, M_SHARE = 15, M_CANCEL = 16, M_RENAME = 17, M_EXTRACT = 18,
            M_OPEN_WITH = 19, M_EDIT = 20, M_PATH = 21, M_SEL_PROPS = 22;

    private String listTitle() {
        if (searchResults != null) return "Search: " + searchQuery + ", " + shownFiles.size() + " found";
        return folderName(openFolder) + ": " + shownFiles.size() + " files";
    }

    private File currentDir() {
        if (searchResults != null || openFolder == null) return null;
        return openFolder.length() == 0 ? Util.internalRoot() : new File(openFolder);
    }

    private boolean hiddenHere() {
        return HiddenOption.isOn(this, type);
    }

    private void item(Menu menu, int id, String title) {
        menu.add(Menu.NONE, id, Menu.NONE, title).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
    }

    private void barItem(Menu menu, int id, String title) {
        menu.add(Menu.NONE, id, Menu.NONE, title)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.clear();
        if (!selectMode) {
            File dir = currentDir();
            boolean browsing = searchResults == null;
            item(menu, M_SELECT, "Select multiple");
            if (browsing) {
                item(menu, M_SEARCH, "Search here");
                if (!special) {
                item(menu, M_PASTE, dir == null ? "Paste here (open a folder first)"
                        : FileOps.hasClip() ? "Paste here: " + FileOps.clipName() : "Paste here (nothing copied)");
                item(menu, M_NEW_FOLDER, "New folder");
                item(menu, M_NEW_FILE, dir == null ? "New text file (open a folder first)" : "New text file");
                menu.findItem(M_PASTE).setEnabled(dir != null && FileOps.hasClip());
                menu.findItem(M_NEW_FILE).setEnabled(dir != null);
                }
                item(menu, M_SORT, "Sort by");
                item(menu, M_PROPS, dir == null ? "Properties of this folder (open a folder first)"
                        : "Properties of this folder");
                menu.findItem(M_PROPS).setEnabled(dir != null);
            }
            item(menu, M_REFRESH, "Refresh");
            if (type.equals("docs")) item(menu, M_PACKAGES, "Special Files folders");
            if (browsing && type.equals("docs")) {
                MenuItem box = menu.add(Menu.NONE, M_SPECIAL, Menu.NONE, "Special Files");
                box.setCheckable(true);
                box.setChecked(special);
            }
            if (browsing) HiddenOption.addTo(menu, hiddenHere(), !special);
            return true;
        }
        List<File> sel = selectedFiles();
        boolean oneFile = !folderList() && sel.size() == 1 && sel.get(0).isFile();
        boolean oneSub = !folderList() && sel.size() == 1 && sel.get(0).isDirectory();
        boolean oneFolder = folderList() && selected.size() == 1 && selected.iterator().next().length() > 0;
        barItem(menu, M_DELETE, "Delete");
        barItem(menu, M_CUT, "Cut");
        barItem(menu, M_CANCEL, "Cancel");
        barItem(menu, M_ALL, "Select all");
        item(menu, M_NONE, "Select none");
        item(menu, M_COPY, "Copy");
        item(menu, M_SHARE, "Share");
        item(menu, M_ZIP, "Create ZIP File");
        if (oneFile) {
            File f = sel.get(0);
            if (ArchiveUtil.isArchive(f)) item(menu, M_EXTRACT, "Extract");
            item(menu, M_RENAME, "Rename / change extension");
            item(menu, M_OPEN_WITH, "Open with another app");
            if (Util.canEdit(f)) item(menu, M_EDIT, "Edit text (inside File Manager)");
        }
        if (oneSub || oneFolder && madeHere(new File(selected.iterator().next()))) {
            item(menu, M_RENAME, "Rename folder");
        }
        if (oneFile || oneFolder || oneSub) item(menu, M_PATH, "Copy path");
        item(menu, M_SEL_PROPS, "Properties");
        return true;
    }

    private List<File> selectedFiles() {
        List<File> l = new ArrayList<File>();
        if (folderList()) {
            for (String k : folderKeys) {
                if (!selected.contains(k)) continue;
                if (k.length() > 0 && madeHere(new File(k))) l.add(new File(k));
                else l.addAll(filesOf(k));
            }
        } else {
            for (File f : shownFiles) if (selected.contains(f.getAbsolutePath())) l.add(f);
        }
        return l;
    }

    private void endSelect() {
        selectMode = false;
        selected.clear();
        refreshRows();
    }

    private void afterChange() {
        selectMode = false;
        selected.clear();
        startScan();
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        final int id = item.getItemId();
        if (scanning) {
            DetailLog.toast(DetailLog.FILES, this, "Please wait until the list is loaded", Toast.LENGTH_SHORT).show();
            return true;
        }
        if (id == M_SPECIAL) {
            toggleSpecial();
            return true;
        }
        if (id == HiddenOption.MENU_ID) {
            boolean now = !hiddenHere();
            HiddenOption.set(this, type, sectionTitle(), now);
            item.setChecked(now);
            applyHidden();
            return true;
        }
        if (id == M_PACKAGES) {
            startActivity(new Intent(this, PackageFoldersActivity.class));
            return true;
        }
        final File dir = currentDir();
        if (id == M_SELECT) {
            selectMode = true;
            selected.clear();
            refreshRows();
            announce("Tap items to select or unselect them. Delete and Cut are at the top. More options has the rest.");
        } else if (id == M_SEARCH) {
            search();
        } else if (id == M_PASTE && dir != null) {
            FileOps.paste(this, dir, rescan);
        } else if (id == M_NEW_FOLDER) {
            if (openFolder != null && openFolder.length() > 0) FileOps.newFolder(this, dir, rescan, type);
            else newFolderOutside();
        } else if (id == M_NEW_FILE && dir != null) {
            FileOps.newFile(this, dir, rescan);
        } else if (id == M_PROPS && dir != null) {
            FileOps.properties(this, dir);
        } else if (id == M_SORT) {
            FileOps.chooseSort(this, sortMode, new FileOps.SortChosen() {
                @Override public void chosen(int mode) {
                    sortMode = mode;
                    chosenSort.put(type, mode);
                    if (openFolder == null) showFolders();
                    else showFiles(openFolder);
                }
            });
        } else if (id == M_REFRESH) {
            startScan();
        } else if (id == M_CANCEL) {
            endSelect();
            announce("Selecting cancelled");
        } else if (id == M_ALL || id == M_NONE) {
            selected.clear();
            if (id == M_ALL) {
                if (folderList()) selected.addAll(folderKeys);
                else for (File f : shownFiles) selected.add(f.getAbsolutePath());
            }
            refreshRows();
            announce(selected.size() + " selected");
        } else {
            selectionAction(id);
        }
        return true;
    }

    private void newFolderOutside() {
        final File sd = Util.sdCardRoot(this);
        if (sd == null) {
            FileOps.newFolder(this, Util.internalRoot(), rescan, type);
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Make the new folder in")
                .setItems(new String[]{"Internal Storage", "SD Card"},
                        Tap.w(new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface d, int which) {
                                FileOps.newFolder(CategoryActivity.this, which == 0 ? Util.internalRoot() : sd,
                                        rescan, type);
                            }
                        }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void selectionAction(int id) {
        if (selected.isEmpty()) {
            DetailLog.toast(DetailLog.FILES, this, "Nothing is selected", Toast.LENGTH_SHORT).show();
            return;
        }
        List<File> l = selectedFiles();
        boolean folder = id != M_RENAME && folderList() && selected.size() == 1 && selected.iterator().next().length() > 0;
        if (folder && id == M_PATH) {
            FileOps.copyPath(this, new File(selected.iterator().next()));
            return;
        }
        if (folder && id == M_SEL_PROPS) {
            FileOps.properties(this, new File(selected.iterator().next()));
            return;
        }
        if (l.isEmpty()) return;
        final File f = l.get(0);
        final Runnable done = new Runnable() {
            @Override public void run() { afterChange(); }
        };
        if (id == M_DELETE) {
            FileOps.deleteMany(this, l, done);
        } else if (id == M_COPY || id == M_CUT) {
            FileOps.setClipMany(this, l, id == M_CUT);
            endSelect();
        } else if (id == M_SHARE) {
            FileOps.shareMany(this, l);
        } else if (id == M_ZIP) {
            File parent = f.getParentFile();
            FileOps.compressMany(this, l, parent, done);
        } else if (id == M_SEL_PROPS) {
            if (l.size() == 1) FileOps.properties(this, f);
            else {
                long size = 0;
                for (File x : l) size += x.length();
                new android.app.AlertDialog.Builder(this)
                        .setTitle("Properties")
                        .setMessage("Selected files: " + l.size() + "\nTotal size: " + Util.humanSize(size)
                                + " (" + size + " bytes)")
                        .setPositiveButton("Close", null)
                        .show();
            }
        } else if (id == M_PATH) {
            FileOps.copyPath(this, f);
        } else if (id == M_RENAME) {
            ItemActions.showRename(this, f, done);
        } else if (id == M_EXTRACT) {
            FileOps.archiveChoice(this, f, f.getParentFile(), new FileOps.ExtractDone() {
                @Override public void done(File outDir) { afterChange(); }
            });
        } else if (id == M_OPEN_WITH) {
            Util.openExternal(this, f);
        } else if (id == M_EDIT) {
            Util.openEditor(this, f);
        }
    }

    private void search() {
        FileOps.prompt(this, "Search here", "Part of the file name", "", false, new FileOps.Input() {
            @Override public void ok(String text) {
                String q = text.trim().toLowerCase(java.util.Locale.ROOT);
                if (q.length() == 0) return;
                List<File> found = new ArrayList<File>();
                List<String> where = openFolder == null ? folderKeys : Collections.singletonList(openFolder);
                for (String k : where) {
                    List<File> all = new ArrayList<File>(filesOf(k));
                    List<File> subs = new ArrayList<File>();
                    if (k.length() > 0) subs.addAll(subFolders(new File(k)));
                    for (int i = 0; i < subs.size(); i++) {
                        all.addAll(filesOf(subs.get(i).getAbsolutePath()));
                        subs.addAll(subFolders(subs.get(i)));
                    }
                    for (File f : all) {
                        if (f.getName().toLowerCase(java.util.Locale.ROOT).contains(q)) found.add(f);
                    }
                }
                sortFiles(found);
                searchResults = found;
                searchQuery = text.trim();
                showList(found, "Search: " + searchQuery + ", " + found.size() + " found");
            }
        }, null);
    }

    @Override
    public void onBackPressed() {
        if (selectMode) {
            endSelect();
            return;
        }
        if (searchResults != null) {
            if (openFolder != null) showFiles(openFolder);
            else showFolders();
        } else if (openFolder != null) {
            File parent = openFolder.length() == 0 ? null : new File(openFolder).getParentFile();
            if (parent != null && madeHere(new File(openFolder))
                    && !SectionFolders.isStorageTop(this, parent)) {
                showFiles(parent.getAbsolutePath());
            } else {
                showFolders();
            }
        } else {
            finish();
        }
    }

    @Override
    public boolean onMenuItemSelected(int featureId, android.view.MenuItem item) {
        DetailLog.menu(this, item);
        return super.onMenuItemSelected(featureId, item);
    }
}
