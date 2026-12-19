package com.wajeeh.filemanager;

import android.app.Activity;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.ListView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Browses real folders (Internal Storage, Memory Card, Downloads).
 * Hidden files and folders are shown only in the folder where "Show Hidden Files" (More options) is ticked.
 * More options also has: Select multiple, Search here, Paste, New folder / file, Sort, Properties.
 */
public class BrowserActivity extends Activity implements RowAdapter.Listener {

    private File root;
    private File cur;
    private String rootTitle;
    private ListView lv;
    private RowAdapter adapter;
    private final List<File> items = new ArrayList<File>();
    private long seenStamp = 0;
    /** Folders in which the person ticked "Show Hidden Files" (each folder is remembered on its own). */
    private final Set<String> hiddenDirs = new HashSet<String>();

    /** Select multiple mode. */
    private boolean selecting = false;
    private final Set<String> selected = new HashSet<String>();

    /** Search results (null when not searching). */
    private List<File> searchResults = null;
    private String searchQuery = "";

    private static final int M_PASTE = 9002, M_NEW_FOLDER = 9003, M_NEW_FILE = 9004,
            M_SORT = 9005, M_PROPS = 9006, M_REFRESH = 9007, M_SEARCH = 9008, M_SELECT = 9009,
            M_SEL_ALL = 9011, M_SEL_NONE = 9012, M_SEL_COPY = 9013, M_SEL_CUT = 9014,
            M_SEL_DELETE = 9015, M_SEL_ZIP = 9016, M_SEL_SHARE = 9017, M_SEL_DONE = 9018;

    private final Runnable reload = new Runnable() {
        @Override public void run() { load(); }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String p = getIntent().getStringExtra("path");
        rootTitle = getIntent().getStringExtra("title");
        if (p == null) {
            finish();
            return;
        }
        root = new File(p);
        cur = root;

        lv = new ListView(this);
        adapter = new RowAdapter(this, this);
        lv.setAdapter(adapter);
        setContentView(lv);
        load();
    }

    @Override
    public void onOpen(int pos) {
        if (pos < 0 || pos >= items.size()) return;
        File f = items.get(pos);
        if (selecting) {
            toggle(f);
            return;
        }
        if (f.isDirectory()) {
            searchResults = null;
            cur = f;
            load();
        } else if (ArchiveUtil.isArchive(f) && !Util.isInTrash(f)) {
            FileOps.archiveChoice(this, f, f.getParentFile(), new FileOps.ExtractDone() {
                @Override public void done(File outDir) {
                    load();
                }
            });
        } else {
            Util.openFile(this, f);
        }
    }

    @Override
    public void onMore(int pos) {
        if (selecting || pos < 0 || pos >= items.size()) return;
        ItemActions.showMore(this, items.get(pos), reload);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Util.changeStamp != seenStamp && cur != null) load();
    }

    // ------------------------------------------------------------------ listing

    private void load() {
        seenStamp = Util.changeStamp;
        invalidateOptionsMenu();
        items.clear();
        adapter.clear();

        if (searchResults != null) {
            setTitle("Search: " + searchQuery + ", " + searchResults.size() + " found");
            if (searchResults.isEmpty()) {
                adapter.add("Nothing found", "", false);
            } else {
                String base = cur.getAbsolutePath();
                for (File f : searchResults) {
                    items.add(f);
                    String parent = f.getParent() == null ? "" : f.getParent();
                    String where = parent.startsWith(base) ? parent.substring(base.length()) : parent;
                    if (where.length() == 0) where = "/";
                    String what = f.isDirectory() ? "Folder: " + f.getName() : f.getName() + ", " + Util.humanSize(f.length());
                    adapter.add(selPrefix(f) + what + ", in " + where, f.getName(), !selecting);
                }
            }
        } else {
            final boolean hidden = hiddenDirs.contains(cur.getAbsolutePath());   // More options checkbox, this folder only
            if (cur.equals(root)) {
                setTitle(rootTitle == null ? cur.getName() : rootTitle);
            } else {
                setTitle(cur.getName());
            }
            File[] fs = null;
            try {
                fs = cur.listFiles();
            } catch (Throwable t) {
                Logger.log("listFiles error " + cur, t);
            }
            List<File> visible = null;
            if (fs != null) {
                visible = new ArrayList<File>();
                for (File x : fs) {
                    if (!hidden && x.getName().startsWith(".")) continue;
                    visible.add(x);
                }
            }
            if (fs == null) {
                adapter.add("Cannot open this folder (no permission or it does not exist)", "", false);
                Logger.log("Cannot list " + cur.getAbsolutePath());
            } else if (visible.isEmpty()) {
                adapter.add("This folder is empty", "", false);
            } else {
                List<File> list = visible;
                Collections.sort(list, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        boolean da = a.isDirectory(), db = b.isDirectory();
                        if (da != db) return da ? -1 : 1;
                        int m = Util.sortMode;
                        if (m == 1) {
                            int c = a.lastModified() == b.lastModified() ? 0 : (a.lastModified() > b.lastModified() ? -1 : 1);
                            if (c != 0) return c;
                        } else if (m == 2 && !da) {
                            int c = a.length() == b.length() ? 0 : (a.length() > b.length() ? -1 : 1);
                            if (c != 0) return c;
                        } else if (m == 3 && !da) {
                            int c = Util.ext(a.getName()).compareTo(Util.ext(b.getName()));
                            if (c != 0) return c;
                        }
                        return a.getName().compareToIgnoreCase(b.getName());
                    }
                });
                for (File f : list) {
                    items.add(f);
                    if (f.isDirectory()) {
                        String[] sub = f.list();
                        int n = 0;
                        if (sub != null) {
                            boolean subHidden = hiddenDirs.contains(f.getAbsolutePath());
                            for (String sn : sub) {
                                if (subHidden || !sn.startsWith(".")) n++;
                            }
                        }
                        adapter.add(selPrefix(f) + "Folder: " + f.getName() + ", " + n + (n == 1 ? " item" : " items"),
                                f.getName(), !selecting);
                    } else {
                        adapter.add(selPrefix(f) + f.getName() + ", " + Util.humanSize(f.length()), f.getName(), !selecting);
                    }
                }
            }
        }
        if (selecting) setTitle(selected.size() + " selected");
        adapter.notifyDataSetChanged();
        lv.setSelection(0);
    }

    private String selPrefix(File f) {
        if (!selecting) return "";
        return selected.contains(f.getAbsolutePath()) ? "Selected, " : "Not selected, ";
    }

    // ------------------------------------------------------------------ select multiple

    private void toggle(File f) {
        String p = f.getAbsolutePath();
        if (!selected.remove(p)) selected.add(p);
        int first = lv.getFirstVisiblePosition();
        load();
        lv.setSelection(first);
    }

    private List<File> selectedFiles() {
        List<File> l = new ArrayList<File>();
        for (File f : items) if (selected.contains(f.getAbsolutePath())) l.add(f);
        return l;
    }

    private void exitSelect() {
        selecting = false;
        selected.clear();
        load();
    }

    private final Runnable afterSelectAction = new Runnable() {
        @Override public void run() {
            selecting = false;
            selected.clear();
            load();
        }
    };

    // ------------------------------------------------------------------ search

    private void searchHere() {
        FileOps.prompt(this, "Search in " + cur.getName(), "Part of the file or folder name", "", false,
                new FileOps.Input() {
                    @Override public void ok(String text) {
                        final String q = text.trim();
                        if (q.length() == 0) return;
                        final boolean withHidden = hiddenDirs.contains(cur.getAbsolutePath());
                        final File start = cur;
                        final List<File> found = new ArrayList<File>();
                        Work.run(BrowserActivity.this, "Searching, please wait...", new Work.Job() {
                            @Override public String run() throws Exception {
                                searchIn(start, q.toLowerCase(Locale.ROOT), found, withHidden, 0);
                                Collections.sort(found, new Comparator<File>() {
                                    @Override public int compare(File a, File b) {
                                        return a.getName().compareToIgnoreCase(b.getName());
                                    }
                                });
                                return null;
                            }
                        }, new Runnable() {
                            @Override public void run() {
                                searchResults = found;
                                searchQuery = q;
                                selecting = false;
                                selected.clear();
                                load();
                            }
                        });
                    }
                }, null);
    }

    private static void searchIn(File dir, String q, List<File> out, boolean withHidden, int depth) {
        if (depth > 40 || out.size() >= 1000) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            String n = k.getName();
            if (n.equals(Util.TRASH_NAME)) continue;
            if (!withHidden && n.startsWith(".")) continue;
            if (n.toLowerCase(Locale.ROOT).contains(q)) out.add(k);
            if (out.size() >= 1000) return;
            if (k.isDirectory() && !Util.isSymlink(k)) searchIn(k, q, out, withHidden, depth + 1);
        }
    }

    // ------------------------------------------------------------------ More options menu

    private boolean hiddenHere() {
        return cur != null && hiddenDirs.contains(cur.getAbsolutePath());
    }

    private void addMenu(Menu menu, int id, String title) {
        if (menu.findItem(id) == null) {
            menu.add(Menu.NONE, id, Menu.NONE, title).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        }
    }

    private void show(Menu menu, int id, boolean visible) {
        MenuItem mi = menu.findItem(id);
        if (mi != null) mi.setVisible(visible);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        addMenu(menu, M_SELECT, "Select multiple");
        addMenu(menu, M_SEARCH, "Search here");
        addMenu(menu, M_PASTE, "Paste here");
        addMenu(menu, M_NEW_FOLDER, "New folder");
        addMenu(menu, M_NEW_FILE, "New text file");
        addMenu(menu, M_SORT, "Sort by");
        addMenu(menu, M_PROPS, "Properties of this folder");
        addMenu(menu, M_REFRESH, "Refresh");
        HiddenOption.addTo(menu, hiddenHere(), true);
        addMenu(menu, M_SEL_ALL, "Select all");
        addMenu(menu, M_SEL_NONE, "Select none");
        addMenu(menu, M_SEL_COPY, "Copy selected");
        addMenu(menu, M_SEL_CUT, "Cut selected");
        addMenu(menu, M_SEL_DELETE, "Delete selected");
        addMenu(menu, M_SEL_ZIP, "Zip selected");
        addMenu(menu, M_SEL_SHARE, "Share selected");
        addMenu(menu, M_SEL_DONE, "Done selecting");
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        HiddenOption.sync(menu, hiddenHere(), searchResults == null);
        boolean normal = !selecting;
        boolean browsing = normal && searchResults == null;
        show(menu, M_SELECT, normal);
        show(menu, M_SEARCH, browsing);
        show(menu, M_PASTE, browsing);
        show(menu, M_NEW_FOLDER, browsing);
        show(menu, M_NEW_FILE, browsing);
        show(menu, M_SORT, browsing);
        show(menu, M_PROPS, browsing);
        show(menu, M_REFRESH, normal);
        show(menu, HiddenOption.MENU_ID, browsing);
        for (int id : new int[]{M_SEL_ALL, M_SEL_NONE, M_SEL_COPY, M_SEL_CUT, M_SEL_DELETE,
                M_SEL_ZIP, M_SEL_SHARE, M_SEL_DONE}) {
            show(menu, id, selecting);
        }
        MenuItem p = menu.findItem(M_PASTE);
        if (p != null) {
            p.setEnabled(FileOps.hasClip());
            p.setTitle(FileOps.hasClip() ? "Paste here: " + FileOps.clipName() : "Paste here (nothing copied)");
        }
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == M_PASTE) { FileOps.paste(this, cur, reload); return true; }
        if (id == M_NEW_FOLDER) { FileOps.newFolder(this, cur, reload); return true; }
        if (id == M_NEW_FILE) { FileOps.newFile(this, cur, reload); return true; }
        if (id == M_SORT) { FileOps.chooseSort(this, reload); return true; }
        if (id == M_PROPS) { FileOps.properties(this, cur); return true; }
        if (id == M_REFRESH) { load(); return true; }
        if (id == M_SEARCH) { searchHere(); return true; }
        if (id == M_SELECT) {
            selecting = true;
            selected.clear();
            Toast.makeText(this, "Tap items to select or unselect them. Use More options for actions.",
                    Toast.LENGTH_LONG).show();
            load();
            return true;
        }
        if (id == M_SEL_ALL) {
            for (File f : items) selected.add(f.getAbsolutePath());
            load();
            return true;
        }
        if (id == M_SEL_NONE) { selected.clear(); load(); return true; }
        if (id == M_SEL_DONE) { exitSelect(); return true; }
        if (id == M_SEL_COPY || id == M_SEL_CUT) {
            List<File> l = selectedFiles();
            if (l.isEmpty()) {
                Toast.makeText(this, "Nothing is selected", Toast.LENGTH_SHORT).show();
            } else {
                FileOps.setClipMany(this, l, id == M_SEL_CUT);
                exitSelect();
            }
            return true;
        }
        if (id == M_SEL_DELETE) {
            FileOps.deleteMany(this, selectedFiles(), afterSelectAction);
            return true;
        }
        if (id == M_SEL_ZIP) {
            List<File> l = selectedFiles();
            File dir = l.isEmpty() ? cur : l.get(0).getParentFile();
            FileOps.compressMany(this, l, dir == null ? cur : dir, afterSelectAction);
            return true;
        }
        if (id == M_SEL_SHARE) {
            List<File> l = selectedFiles();
            if (l.isEmpty()) Toast.makeText(this, "Nothing is selected", Toast.LENGTH_SHORT).show();
            else FileOps.shareMany(this, l);
            return true;
        }
        if (item.getItemId() == HiddenOption.MENU_ID) {
            if (cur == null) return true;
            boolean now = !hiddenHere();
            if (now) hiddenDirs.add(cur.getAbsolutePath());
            else hiddenDirs.remove(cur.getAbsolutePath());
            item.setChecked(now);
            Logger.log("Hidden files " + (now ? "shown" : "hidden") + " in " + cur.getAbsolutePath());
            Toast.makeText(this, now ? "Hidden files and folders are shown in this folder"
                    : "Hidden files and folders are hidden again", Toast.LENGTH_SHORT).show();
            load();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onBackPressed() {
        if (selecting) {
            exitSelect();
        } else if (searchResults != null) {
            searchResults = null;
            load();
        } else if (!cur.equals(root) && cur.getParentFile() != null) {
            cur = cur.getParentFile();
            load();
        } else {
            finish();
        }
    }
}
