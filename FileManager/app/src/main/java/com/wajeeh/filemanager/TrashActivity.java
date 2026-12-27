package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Trash: deleted items wait here. Restore them (one, several or all), delete them permanently,
 * or let old items be deleted automatically after some days.
 */
public class TrashActivity extends Activity implements RowAdapter.Listener {

    private static final int M_SELECT = 1, M_RESTORE_ALL = 2, M_AUTO = 3,
            M_SEL_ALL = 4, M_SEL_RESTORE = 5, M_SEL_DELETE = 6, M_SEL_DONE = 7;

    private RowAdapter adapter;
    private ListView lv;
    private TextView status;
    private final List<Util.TrashItem> items = new ArrayList<Util.TrashItem>();
    private boolean selecting = false;
    private final Set<String> selected = new HashSet<String>();
    private int generation = 0;

    private final Runnable reload = new Runnable() {
        @Override public void run() { load(); }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Trash");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        Button empty = new Button(this);
        empty.setText("Empty Trash (delete everything permanently)");
        empty.setAllCaps(false);
        empty.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmEmpty(); }
        }));
        root.addView(empty, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextSize(16);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        status.setPadding(pad, pad, pad, pad);
        root.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        adapter = new RowAdapter(this, this);
        lv = new ListView(this);
        lv.setAdapter(adapter);
        root.addView(lv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        load();

        // old items may have to go (only when the person chose "delete after some days")
        new Thread(new Runnable() {
            @Override public void run() {
                final int n = Util.autoPurge(TrashActivity.this);
                if (n > 0) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            DetailLog.toast(DetailLog.FILES, TrashActivity.this, n + " old items were deleted from Trash",
                                    Toast.LENGTH_LONG).show();
                            load();
                        }
                    });
                }
            }
        }).start();
    }

    private static String when(long t) {
        if (t <= 0) return "";
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(t));
    }

    private String prefix(Util.TrashItem t) {
        if (!selecting) return "";
        return selected.contains(t.holder.getAbsolutePath()) ? "Selected, " : "Not selected, ";
    }

    private void load() {
        invalidateOptionsMenu();
        items.clear();
        items.addAll(Util.listTrash(this));
        // forget selections of items that are gone
        Set<String> alive = new HashSet<String>();
        for (Util.TrashItem t : items) alive.add(t.holder.getAbsolutePath());
        selected.retainAll(alive);

        adapter.clear();
        for (Util.TrashItem t : items) {
            String kind = t.item.isDirectory() ? "Folder: " : "";
            String size = t.item.isDirectory() ? "" : ", " + Util.humanSize(t.item.length());
            String date = t.time > 0 ? ", deleted " + when(t.time) : "";
            String from = (t.origin == null) ? "" : ", from " + t.origin;
            adapter.add(prefix(t) + kind + t.item.getName() + size + date + from, t.item.getName(), !selecting);
            if (t.item.isDirectory()) adapter.hideMoreButtonOfLastRow();   // no "More" on folders
        }
        if (items.isEmpty()) {
            adapter.add("Trash is empty", "", false);
        }
        adapter.notifyDataSetChanged();
        showStatus(null);
    }

    /** Status line; the total size is worked out in the background. */
    private void showStatus(final String size) {
        if (selecting) {
            status.setText(selected.size() + " selected of " + items.size());
            return;
        }
        if (items.isEmpty()) {
            status.setText("Trash is empty");
            return;
        }
        String base = items.size() + (items.size() == 1 ? " item" : " items") + " in Trash";
        int days = Util.trashDays(this);
        String auto = days > 0 ? ". Items older than " + days + " days are deleted automatically" : "";
        status.setText(base + (size == null ? "" : ", " + size) + auto);
        if (size == null) {
            final int gen = ++generation;
            final List<Util.TrashItem> copy = new ArrayList<Util.TrashItem>(items);
            new Thread(new Runnable() {
                @Override public void run() {
                    long total = 0;
                    for (Util.TrashItem t : copy) total += Util.sizeOf(t.item);
                    final String text = Util.humanSize(total);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (gen == generation && !selecting) showStatus(text);
                        }
                    });
                }
            }).start();
        }
    }

    // ------------------------------------------------------------------ one item

    @Override
    public void onOpen(int pos) {
        if (pos < 0 || pos >= items.size()) return;
        if (selecting) {
            String key = items.get(pos).holder.getAbsolutePath();
            if (!selected.remove(key)) selected.add(key);
            int first = lv.getFirstVisiblePosition();
            load();
            lv.setSelection(first);
        } else {
            onMore(pos);
        }
    }

    @Override
    public void onMore(int pos) {
        if (selecting || pos < 0 || pos >= items.size()) return;
        final Util.TrashItem t = items.get(pos);
        final String[] labels = {"Restore", "Delete permanently", "Properties"};
        new AlertDialog.Builder(this)
                .setTitle(t.item.getName())
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) restoreOne(t);
                        else if (which == 1) confirmPurge(t);
                        else showProperties(t);
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void restoreOne(final Util.TrashItem t) {
        Work.run(this, "Restoring...", new Work.Job() {
            @Override public String run() {
                String r = Util.restore(t);
                Util.changeStamp = System.currentTimeMillis();
                if (r.startsWith("Restored to ")) {
                    Util.scanPath(TrashActivity.this, new File(r.substring("Restored to ".length())).getParent());
                }
                return r;
            }
        }, reload);
    }

    private void confirmPurge(final Util.TrashItem t) {
        new AlertDialog.Builder(this)
                .setTitle("Delete permanently")
                .setMessage("Permanently delete \"" + t.item.getName() + "\"? This cannot be undone.")
                .setPositiveButton("Yes", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        Work.run(TrashActivity.this, "Deleting...", new Work.Job() {
                            @Override public String run() {
                                Util.purge(t);
                                return t.holder.exists() ? "Could not delete everything" : "Deleted permanently";
                            }
                        }, reload);
                    }
                }))
                .setNegativeButton("No", null)
                .show();
    }

    private void showProperties(final Util.TrashItem t) {
        new Thread(new Runnable() {
            @Override public void run() {
                final long size = Util.sizeOf(t.item);
                final int inside = t.item.isDirectory() ? Util.countInside(t.item) : 0;
                final StringBuilder sb = new StringBuilder();
                sb.append("Name: ").append(t.item.getName()).append("\n");
                sb.append("Was in: ").append(t.origin == null ? "unknown" : t.origin).append("\n");
                sb.append("Deleted: ").append(t.time > 0 ? when(t.time) : "unknown").append("\n");
                sb.append("Type: ").append(t.item.isDirectory() ? "Folder" : "File").append("\n");
                sb.append("Size: ").append(Util.humanSize(size));
                if (t.item.isDirectory()) sb.append("\nContains: ").append(inside).append(inside == 1 ? " item" : " items");
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        new AlertDialog.Builder(TrashActivity.this).setTitle("Properties")
                                .setMessage(sb.toString()).setPositiveButton("Close", null).show();
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ many items

    private void restoreMany(final List<Util.TrashItem> list) {
        if (list.isEmpty()) {
            DetailLog.toast(DetailLog.FILES, this, "Nothing to restore", Toast.LENGTH_SHORT).show();
            return;
        }
        Work.run(this, "Restoring...", new Work.Job() {
            @Override public String run() {
                int ok = 0;
                for (Util.TrashItem t : list) {
                    String r = Util.restore(t);
                    if (r.startsWith("Restored")) {
                        ok++;
                        Util.scanPath(TrashActivity.this, new File(r.substring("Restored to ".length())).getParent());
                    }
                }
                Util.changeStamp = System.currentTimeMillis();
                return "Restored " + ok + " of " + list.size() + " items"
                        + (ok < list.size() ? ". The others could not be restored." : "");
            }
        }, new Runnable() {
            @Override public void run() {
                exitSelect();
            }
        });
    }

    private void purgeMany(final List<Util.TrashItem> list) {
        Work.run(this, "Deleting...", new Work.Job() {
            @Override public String run() {
                int ok = 0;
                for (Util.TrashItem t : list) {
                    Util.purge(t);
                    if (!t.holder.exists()) ok++;
                }
                return "Deleted " + ok + " of " + list.size() + " items permanently"
                        + (ok < list.size() ? ". The others could not be deleted." : "");
            }
        }, new Runnable() {
            @Override public void run() {
                exitSelect();
            }
        });
    }

    private List<Util.TrashItem> selectedItems() {
        List<Util.TrashItem> l = new ArrayList<Util.TrashItem>();
        for (Util.TrashItem t : items) if (selected.contains(t.holder.getAbsolutePath())) l.add(t);
        return l;
    }

    private void confirmEmpty() {
        if (items.isEmpty()) return;
        new AlertDialog.Builder(this)
                .setTitle("Empty Trash")
                .setMessage("Permanently delete all " + items.size() + " items in Trash? This cannot be undone.")
                .setPositiveButton("Yes", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        purgeMany(new ArrayList<Util.TrashItem>(items));
                    }
                }))
                .setNegativeButton("No", null)
                .show();
    }

    private void confirmRestoreAll() {
        if (items.isEmpty()) return;
        new AlertDialog.Builder(this)
                .setTitle("Restore all")
                .setMessage("Restore all " + items.size() + " items to the places they were deleted from?")
                .setPositiveButton("Yes", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        restoreMany(new ArrayList<Util.TrashItem>(items));
                    }
                }))
                .setNegativeButton("No", null)
                .show();
    }

    private void exitSelect() {
        selecting = false;
        selected.clear();
        load();
    }

    private void chooseAutoDelete() {
        final String[] labels = {"Never (keep until I empty the Trash)", "After 7 days", "After 30 days", "After 90 days"};
        final int[] days = {0, 7, 30, 90};
        int cur = Util.trashDays(this);
        int checked = 0;
        for (int i = 0; i < days.length; i++) if (days[i] == cur) checked = i;
        new AlertDialog.Builder(this)
                .setTitle("Delete old items automatically")
                .setSingleChoiceItems(labels, checked, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        Util.setTrashDays(TrashActivity.this, days[which]);
                        d.dismiss();
                        DetailLog.toast(DetailLog.FILES, TrashActivity.this, which == 0 ? "Items stay in Trash until you delete them"
                                : "Items older than " + days[which] + " days will be deleted automatically",
                                Toast.LENGTH_LONG).show();
                        load();
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    // ------------------------------------------------------------------ menu

    private void addMenu(Menu menu, int id, String title) {
        menu.add(Menu.NONE, id, Menu.NONE, title).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        addMenu(menu, M_SELECT, "Select multiple");
        addMenu(menu, M_RESTORE_ALL, "Restore all");
        addMenu(menu, M_AUTO, "Delete old items automatically");
        addMenu(menu, M_SEL_ALL, "Select all");
        addMenu(menu, M_SEL_RESTORE, "Restore selected");
        addMenu(menu, M_SEL_DELETE, "Delete selected permanently");
        addMenu(menu, M_SEL_DONE, "Done selecting");
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.findItem(M_SELECT).setVisible(!selecting);
        menu.findItem(M_RESTORE_ALL).setVisible(!selecting);
        menu.findItem(M_AUTO).setVisible(!selecting);
        menu.findItem(M_SEL_ALL).setVisible(selecting);
        menu.findItem(M_SEL_RESTORE).setVisible(selecting);
        menu.findItem(M_SEL_DELETE).setVisible(selecting);
        menu.findItem(M_SEL_DONE).setVisible(selecting);
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == M_SELECT) {
            if (items.isEmpty()) {
                DetailLog.toast(DetailLog.FILES, this, "Trash is empty", Toast.LENGTH_SHORT).show();
            } else {
                selecting = true;
                selected.clear();
                DetailLog.toast(DetailLog.FILES, this, "Tap items to select or unselect them. Use More options for actions.",
                        Toast.LENGTH_LONG).show();
                load();
            }
            return true;
        }
        if (id == M_RESTORE_ALL) { confirmRestoreAll(); return true; }
        if (id == M_AUTO) { chooseAutoDelete(); return true; }
        if (id == M_SEL_ALL) {
            for (Util.TrashItem t : items) selected.add(t.holder.getAbsolutePath());
            load();
            return true;
        }
        if (id == M_SEL_RESTORE) {
            restoreMany(selectedItems());
            return true;
        }
        if (id == M_SEL_DELETE) {
            final List<Util.TrashItem> l = selectedItems();
            if (l.isEmpty()) {
                DetailLog.toast(DetailLog.FILES, this, "Nothing is selected", Toast.LENGTH_SHORT).show();
            } else {
                new AlertDialog.Builder(this)
                        .setTitle("Delete permanently")
                        .setMessage("Permanently delete " + l.size() + " selected items? This cannot be undone.")
                        .setPositiveButton("Yes", Tap.w(new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                purgeMany(l);
                            }
                        }))
                        .setNegativeButton("No", null)
                        .show();
            }
            return true;
        }
        if (id == M_SEL_DONE) { exitSelect(); return true; }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onBackPressed() {
        if (selecting) exitSelect();
        else super.onBackPressed();
    }

    @Override
    public boolean onMenuItemSelected(int featureId, android.view.MenuItem item) {
        DetailLog.menu(this, item);
        return super.onMenuItemSelected(featureId, item);
    }
}
