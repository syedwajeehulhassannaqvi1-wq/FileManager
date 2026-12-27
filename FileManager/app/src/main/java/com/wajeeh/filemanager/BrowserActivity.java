package com.wajeeh.filemanager;

import android.app.Activity;
import android.os.Bundle;
import android.system.Os;
import android.view.View;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.ListView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Browses real folders (Internal Storage, SD Card, Downloads).
 * Hidden files and folders are shown only in the folder where "Show Hidden Files" (More options) is ticked.
 * More options also has: Select multiple, Search here, Paste, New folder / file, Sort, Properties.
 *
 * Selecting: long press on any file or folder selects it and starts selecting (works with and without
 * TalkBack). After that a normal tap (double tap with TalkBack) on another item selects or unselects it.
 * While selecting, the top bar shows Delete and Cut next to More options; everything else
 * (Copy, Share, Create ZIP File, Extract, Rename, Properties ...) is inside More options.
 */
public class BrowserActivity extends Activity implements RowAdapter.Listener {

    private String loggedFolder;   // the folder last written to the logs

    private File root;
    private File cur;
    private String rootTitle;
    private ListView lv;
    private RowAdapter adapter;
    private final List<File> items = new ArrayList<File>();
    private long seenStamp = 0;

    /** What is on screen now, to notice on return whether anything changed. */
    private File shownDir;
    private String shownSig = "";
    private final Set<String> shownNames = new HashSet<String>();
    /** Folders where the person chose a sort order, and when: older files are not moved to the top there. */
    private static final Map<String, Long> sortChosenAt = new HashMap<String, Long>();

    /** Folders in which the person ticked "Show Hidden Files" (each folder is remembered on its own). */
    private final Set<String> hiddenDirs = new HashSet<String>();

    /** Select multiple mode. */
    private boolean selecting = false;
    private final Set<String> selected = new HashSet<String>();

    /** Search results (null when not searching). */
    private List<File> searchResults = null;
    private String searchQuery = "";

    private static final int M_SEL_RENAME = 9019, M_SEL_EXTRACT = 9020, M_SEL_OPEN_WITH = 9021,
            M_SEL_PROPS = 9022, M_SEL_CANCEL = 9025, M_SEL_FORMATS = 9026, M_SEL_PATH = 9023, M_SEL_EDIT = 9024;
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
        adapter.setLongListener(new RowAdapter.LongListener() {
            @Override public boolean onLongPress(int pos) {
                if (pos < 0 || pos >= items.size()) return false;
                if (selecting) { toggle(items.get(pos)); return true; }
                startSelect(pos);
                return true;
            }
        });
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
        if (cur == null) return;
        if (Util.changeStamp != seenStamp) {
            load();
        } else if (!selecting && searchResults == null) {
            Set<String> names = new HashSet<String>();
            if (!signature(cur, hiddenHere(), names).equals(shownSig)) {
                names.removeAll(shownNames);
                reload(!names.isEmpty());   // something new: show the top, once
            }
        }
    }

    private static String signature(File dir, boolean hidden, Set<String> names) {
        File[] fs = dir.listFiles();
        if (fs == null) return "";
        Arrays.sort(fs);
        StringBuilder b = new StringBuilder();
        for (File f : fs) {
            if (!hidden && f.getName().startsWith(".") || SectionFolders.documentsOnly(f)) continue;
            names.add(f.getName());
            b.append(f.getName()).append('/').append(f.length()).append('/').append(f.lastModified()).append('\n');
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ newest first

    /** The Download folder of the phone or the memory card, or anything inside it. */
    private boolean isDownloads(File dir) {
        List<File> roots = new ArrayList<File>();
        roots.add(Util.downloadsDir());
        File sd = Util.sdCardRoot(this);
        if (sd != null) roots.add(new File(sd, "Download"));
        for (File r : roots) {
            if (FileMover.isInside(dir, r)) return true;
        }
        return false;
    }

    /**
     * When the item appeared here. Some apps give a download the old date of the server, so the
     * system's change time is looked at too; the recorded move time covers memory cards.
     */
    private static long arrivedAt(File f) {
        long t = Math.max(f.lastModified(), Arrivals.time(f));
        try {
            t = Math.max(t, Os.stat(f.getAbsolutePath()).st_ctime * 1000L);
        } catch (Exception ignored) {
        }
        return t;
    }

    // ------------------------------------------------------------------ listing

    private void load() {
        reload(false);
    }

    /**
     * Rebuilds the list. In the same folder the scroll place is kept, unless
     * forceTop is set or something else is now first (a new arrival).
     */
    private void reload(boolean forceTop) {
        int first = lv.getFirstVisiblePosition();
        View top = lv.getChildAt(0);
        int offset = top == null ? 0 : top.getTop();
        File oldFirst = items.isEmpty() ? null : items.get(0);
        File anchor = first < items.size() ? items.get(first) : null;
        boolean sameFolder = searchResults == null && cur.equals(shownDir);
        shownDir = searchResults == null ? cur : null;
        shownNames.clear();
        shownSig = searchResults == null ? signature(cur, hiddenHere(), shownNames) : "";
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
                    adapter.add(what + ", in " + where, f.getName(), !selecting, selState(f));
                    hideMoreOfFolder(f);
                }
            }
        } else {
            final boolean hidden = hiddenDirs.contains(cur.getAbsolutePath());   // More options checkbox, this folder only
            if (FileOps.isMoving()) {
                setTitle("File Manager");   // while moving, no folder or storage name at the top
            } else if (cur.equals(root)) {
                setTitle(rootTitle == null ? cur.getName() : rootTitle);
            } else {
                setTitle(cur.getName());
            }
            if (!cur.getAbsolutePath().equals(loggedFolder)) {   // once, not at every reload
                loggedFolder = cur.getAbsolutePath();
                DetailLog.add(DetailLog.FILES, "Folder opened: " + loggedFolder);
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
                    if (!hidden && x.getName().startsWith(".") || SectionFolders.documentsOnly(x)) continue;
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
                final boolean downloads = isDownloads(cur);
                final int m = downloads ? Util.downloadSortMode : Util.sortMode;
                final boolean newest = downloads && m == 1;   // files and folders together
                // read every time once, so the order cannot change in the middle of sorting
                final Map<File, Long> times = new HashMap<File, Long>();
                final Map<File, Long> pins = new HashMap<File, Long>();
                long now = System.currentTimeMillis();
                for (File f : list) {
                    times.put(f, newest ? arrivedAt(f) : f.lastModified());
                    long a = Math.max(f.lastModified(), Arrivals.time(f));
                    Long chosen = sortChosenAt.get(cur.getAbsolutePath());
                    boolean fresh = !downloads && !f.isDirectory() && now - a < Arrivals.PIN_MS
                            && (chosen == null || a > chosen);
                    pins.put(f, fresh ? a : 0L);
                }
                Collections.sort(list, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        int pin = pins.get(b).compareTo(pins.get(a));   // just moved here: on top
                        if (pin != 0) return pin;
                        boolean da = a.isDirectory(), db = b.isDirectory();
                        if (da != db && !newest) return da ? -1 : 1;
                        if (m == 1) {
                            int c = times.get(b).compareTo(times.get(a));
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
                                if ((subHidden || !sn.startsWith(".")) && !SectionFolders.documentsOnly(new File(f, sn))) n++;
                            }
                        }
                        adapter.add("Folder: " + f.getName() + ", " + n + (n == 1 ? " item" : " items"),
                                f.getName(), !selecting, selState(f));
                        hideMoreOfFolder(f);
                    } else {
                        adapter.add(f.getName() + ", " + Util.humanSize(f.length()), f.getName(), !selecting, selState(f));
                    }
                }
            }
        }
        if (selecting) setTitle(selected.size() + " selected");
        adapter.notifyDataSetChanged();
        boolean sameTop = oldFirst != null && !items.isEmpty() && oldFirst.equals(items.get(0));
        if (forceTop || !sameFolder || !sameTop && first == 0) {
            lv.setSelection(0);
        } else {
            int at = items.indexOf(anchor);   // the same item stays in view even if others came above it
            lv.setSelectionFromTop(at < 0 ? first : at, offset);
        }
    }

    /** No folder has a "More" button (long press still starts selecting). */
    private void hideMoreOfFolder(File f) {
        if (f.isDirectory()) adapter.hideMoreButtonOfLastRow();
    }

    private int selState(File f) {
        if (!selecting) return 0;
        return selected.contains(f.getAbsolutePath()) ? 2 : 1;
    }

    // ------------------------------------------------------------------ select multiple

    private void say(String text) {
        DetailLog.add(DetailLog.FILES, text);
        try {
            lv.announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
    }

    /** Long press: this item is selected and selecting starts. */
    private void startSelect(int pos) {
        File f = items.get(pos);
        selecting = true;
        selected.clear();
        selected.add(f.getAbsolutePath());
        load();
        lv.setSelection(pos);
        say("Selected, " + f.getName() + ". 1 selected. Tap other items to select them. "
                + "Delete and Cut are at the top. More options has the rest.");
    }

    /** Select or unselect one item without rebuilding the list (keeps the scroll place and TalkBack focus). */
    private void toggle(File f) {
        String p = f.getAbsolutePath();
        boolean now = !selected.remove(p);
        if (now) selected.add(p);
        int idx = items.indexOf(f);
        adapter.setSelected(idx, now);
        adapter.notifyDataSetChanged();
        setTitle(selected.size() + " selected");
        invalidateOptionsMenu();
        say((now ? "Selected, " : "Unselected, ") + f.getName() + ". " + selected.size() + " selected");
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

    /** Properties of several selected items together: how many, and the total size. */
    private void multiProperties(final List<File> l) {
        new Thread(new Runnable() {
            @Override public void run() {
                final long[] cnt = new long[3];
                int topFiles = 0, topFolders = 0;
                for (File f : l) {
                    try {
                        FileOps.count(f, cnt, 0);
                    } catch (Throwable ignored) {
                    }
                    if (f.isDirectory()) topFolders++;
                    else topFiles++;
                }
                final String msg = "Selected: " + l.size() + " items (" + topFiles
                        + (topFiles == 1 ? " file, " : " files, ") + topFolders
                        + (topFolders == 1 ? " folder)\n" : " folders)\n")
                        + "Total size: " + Util.humanSize(cnt[0]) + " (" + cnt[0] + " bytes)\n"
                        + "Files inside the folders: " + cnt[1] + ", folders inside: " + cnt[2];
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        new android.app.AlertDialog.Builder(BrowserActivity.this)
                                .setTitle("Properties")
                                .setMessage(msg)
                                .setPositiveButton("Close", null)
                                .show();
                    }
                });
            }
        }).start();
    }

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
            if (!withHidden && n.startsWith(".") || SectionFolders.documentsOnly(k)) continue;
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

    /** A button that stays in the top bar, next to More options. */
    private void addBarButton(Menu menu, int id, String title) {
        if (menu.findItem(id) == null) {
            menu.add(Menu.NONE, id, Menu.NONE, title)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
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
        // While selecting: Delete and Cut in the top bar, the rest under More options
        addBarButton(menu, M_SEL_DELETE, "Delete");
        addBarButton(menu, M_SEL_CUT, "Cut");
        addBarButton(menu, M_SEL_CANCEL, "Cancel");
        addBarButton(menu, M_SEL_ALL, "Select all");
        addMenu(menu, M_SEL_NONE, "Select none");
        addMenu(menu, M_SEL_COPY, "Copy");
        addMenu(menu, M_SEL_SHARE, "Share");
        addMenu(menu, M_SEL_ZIP, "Create ZIP File");
        addMenu(menu, M_SEL_FORMATS, "Other archive formats (7z, tar ...)");
        addMenu(menu, M_SEL_EXTRACT, "Extract");
        addMenu(menu, M_SEL_RENAME, "Rename / change extension");
        addMenu(menu, M_SEL_OPEN_WITH, "Open with another app");
        addMenu(menu, M_SEL_EDIT, "Edit text (inside File Manager)");
        addMenu(menu, M_SEL_PATH, "Copy path");
        addMenu(menu, M_SEL_PROPS, "Properties");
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
                M_SEL_ZIP, M_SEL_SHARE, M_SEL_CANCEL, M_SEL_PROPS}) {
            show(menu, id, selecting);
        }
        // Items that only make sense for exactly one selected item, or not for items in Trash
        List<File> sel = selecting ? selectedFiles() : new ArrayList<File>();
        boolean one = sel.size() == 1;
        boolean anyTrash = false;
        for (File f : sel) if (Util.isInTrash(f)) anyTrash = true;
        File f1 = one ? sel.get(0) : null;
        show(menu, M_SEL_CUT, selecting && !anyTrash);
        show(menu, M_SEL_COPY, selecting && !anyTrash);
        show(menu, M_SEL_ZIP, selecting && !anyTrash);
        show(menu, M_SEL_RENAME, one && !anyTrash);
        show(menu, M_SEL_FORMATS, one && !anyTrash && f1.isDirectory());
        show(menu, M_SEL_EXTRACT, one && !anyTrash && ArchiveUtil.isArchive(f1));
        show(menu, M_SEL_OPEN_WITH, one && f1.isFile());
        show(menu, M_SEL_EDIT, one && f1.isFile() && !anyTrash && Util.canEdit(f1));
        show(menu, M_SEL_PATH, one);
        MenuItem sa = menu.findItem(M_SEL_ALL);
        if (sa != null) sa.setEnabled(selected.size() < items.size());
        MenuItem sn = menu.findItem(M_SEL_NONE);
        if (sn != null) sn.setEnabled(!selected.isEmpty());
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
        if (id == M_PASTE) {
            FileOps.paste(this, cur, new Runnable() {
                @Override public void run() { reload(true); }   // show what has just arrived
            });
            return true;
        }
        if (id == M_NEW_FOLDER) { FileOps.newFolder(this, cur, reload); return true; }
        if (id == M_NEW_FILE) { FileOps.newFile(this, cur, reload); return true; }
        if (id == M_SORT) {
            final boolean downloads = isDownloads(cur);
            FileOps.chooseSort(this, downloads ? Util.downloadSortMode : Util.sortMode, new FileOps.SortChosen() {
                @Override public void chosen(int mode) {
                    if (downloads) Util.downloadSortMode = mode;
                    else Util.sortMode = mode;
                    Arrivals.unpin(cur);
                    sortChosenAt.put(cur.getAbsolutePath(), System.currentTimeMillis());
                    reload(true);
                }
            });
            return true;
        }
        if (id == M_PROPS) { FileOps.properties(this, cur); return true; }
        if (id == M_REFRESH) { load(); return true; }
        if (id == M_SEARCH) { searchHere(); return true; }
        if (id == M_SEL_FORMATS) {
            List<File> one = selectedFiles();
            if (one.size() == 1) FileOps.compress(this, one.get(0), afterSelectAction);
            return true;
        }
        if (id == M_SELECT) {
            selecting = true;
            selected.clear();
            DetailLog.toast(DetailLog.FILES, this, "Tap items to select or unselect them. Delete and Cut are at the top. "
                    + "More options has the rest.", Toast.LENGTH_LONG).show();
            load();
            return true;
        }
        if (id == M_SEL_ALL) {
            for (File f : items) selected.add(f.getAbsolutePath());
            load();
            say("All selected. " + selected.size() + " selected");
            return true;
        }
        if (id == M_SEL_NONE) {
            selected.clear();
            load();
            say("Nothing is selected");
            return true;
        }
        if (id == M_SEL_CANCEL) {
            exitSelect();
            say("Selecting cancelled");
            return true;
        }
        if (id == M_SEL_RENAME || id == M_SEL_EXTRACT || id == M_SEL_OPEN_WITH || id == M_SEL_EDIT
                || id == M_SEL_PATH || id == M_SEL_PROPS) {
            List<File> l = selectedFiles();
            if (l.isEmpty()) {
                DetailLog.toast(DetailLog.FILES, this, "Nothing is selected", Toast.LENGTH_SHORT).show();
                return true;
            }
            final File f = l.get(0);
            if (id == M_SEL_PROPS) {
                if (l.size() == 1) FileOps.properties(this, f);
                else multiProperties(l);
            } else if (l.size() != 1) {
                DetailLog.toast(DetailLog.FILES, this, "Please select only one item for this", Toast.LENGTH_SHORT).show();
            } else if (id == M_SEL_RENAME) {
                ItemActions.showRename(this, f, afterSelectAction);
            } else if (id == M_SEL_EXTRACT) {
                FileOps.archiveChoice(this, f, f.getParentFile(), new FileOps.ExtractDone() {
                    @Override public void done(File outDir) { afterSelectAction.run(); }
                });
            } else if (id == M_SEL_OPEN_WITH) {
                Util.openExternal(this, f);
            } else if (id == M_SEL_EDIT) {
                Util.openEditor(this, f);
            } else {
                FileOps.copyPath(this, f);
            }
            return true;
        }
        if (id == M_SEL_DONE) { exitSelect(); return true; }
        if (id == M_SEL_COPY || id == M_SEL_CUT) {
            List<File> l = selectedFiles();
            if (l.isEmpty()) {
                DetailLog.toast(DetailLog.FILES, this, "Nothing is selected", Toast.LENGTH_SHORT).show();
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
            if (l.isEmpty()) DetailLog.toast(DetailLog.FILES, this, "Nothing is selected", Toast.LENGTH_SHORT).show();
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
            DetailLog.toast(DetailLog.FILES, this, now ? "Hidden files and folders are shown in this folder"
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

    @Override
    public boolean onMenuItemSelected(int featureId, android.view.MenuItem item) {
        DetailLog.menu(this, item);
        return super.onMenuItemSelected(featureId, item);
    }
}
