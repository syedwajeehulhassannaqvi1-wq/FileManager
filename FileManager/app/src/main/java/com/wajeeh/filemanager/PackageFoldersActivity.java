package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public class PackageFoldersActivity extends Activity implements RowAdapter.Listener {
    private static final String TYPE = "packages";
    private static final String[] EXTENSIONS = {"apk", "aab", "x", "exe", "msi", "dll", "sys", "bat", "zip", "nvda-addon"};
    private static final String[] LABELS = {"APK", "AAB", "X", "EXE", "MSI", "DLL", "SYS", "BAT", "ZIP", "NVDA add-on"};

    private TextView status;
    private ListView lv;
    private RowAdapter adapter;
    private final List<String> keys = new ArrayList<String>();
    private int generation = 0;
    private volatile String shown = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Special Files folders");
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
        root.addView(lv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        invalidateOptionsMenu();
        refresh();
    }

    private void refresh() {
        final boolean hidden = HiddenOption.isOn(this, TYPE);
        final Context app = getApplicationContext();
        final int mine = ++generation;
        SectionSnapshot saved = SectionCache.saved(this, TYPE, hidden);
        if (saved != null) {
            show(saved.groups);
        } else {
            shown = null;
            keys.clear();
            adapter.clear();
            adapter.notifyDataSetChanged();
            status.setText("Loading list...");
        }
        new Thread(new Runnable() {
            @Override public void run() {
                if (shown == null) deliver(mine, SectionCache.list(app, TYPE, hidden, false));
                Map<String, List<File>> now = SectionCache.list(app, TYPE, hidden, true);
                SectionCache.save(app, TYPE, hidden, now, SectionCache.times(now));
                deliver(mine, now);
            }
        }).start();
    }

    private void deliver(final int mine, final Map<String, List<File>> groups) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (mine == generation && !isFinishing()) show(groups);
            }
        });
    }

    private String folderName(String key) {
        File dir = new File(key);
        if (dir.equals(Util.internalRoot())) return "Internal Storage";
        if (dir.equals(Util.sdCardRoot(this))) return "Memory Card";
        return dir.getName();
    }

    private static String describe(List<File> files) {
        int[] count = new int[EXTENSIONS.length];
        for (File f : files) {
            String e = Util.ext(f.getName());
            for (int i = 0; i < EXTENSIONS.length; i++) if (EXTENSIONS[i].equals(e)) count[i]++;
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < count.length; i++) {
            if (count[i] == 0) continue;
            if (b.length() > 0) b.append(", ");
            b.append(count[i]).append(' ').append(LABELS[i]);
        }
        return b.toString();
    }

    private void show(final Map<String, List<File>> groups) {
        List<String> sorted = new ArrayList<String>();
        for (Map.Entry<String, List<File>> e : groups.entrySet()) {
            if (!e.getValue().isEmpty()) sorted.add(e.getKey());
        }
        Collections.sort(sorted, new Comparator<String>() {
            @Override public int compare(String a, String b) {
                int c = folderName(a).compareToIgnoreCase(folderName(b));
                return c != 0 ? c : a.compareTo(b);
            }
        });
        StringBuilder all = new StringBuilder();
        List<String> rows = new ArrayList<String>();
        for (String key : sorted) {
            String row = "Folder: " + folderName(key) + ", " + describe(groups.get(key));
            rows.add(row);
            all.append(key).append('\n').append(row).append('\n');
        }
        if (all.toString().equals(shown)) return;
        shown = all.toString();
        int first = lv.getFirstVisiblePosition();
        keys.clear();
        adapter.clear();
        for (int i = 0; i < sorted.size(); i++) {
            keys.add(sorted.get(i));
            adapter.add(rows.get(i), folderName(sorted.get(i)), false);
        }
        if (keys.isEmpty()) adapter.add("No folders with these files", "", false);
        status.setText(keys.size() + (keys.size() == 1 ? " folder" : " folders"));
        adapter.notifyDataSetChanged();
        lv.setSelection(first);
    }

    @Override
    public void onOpen(int pos) {
        if (pos < 0 || pos >= keys.size()) return;
        Intent i = new Intent(this, BrowserActivity.class);
        i.putExtra("path", keys.get(pos));
        i.putExtra("title", folderName(keys.get(pos)));
        i.putExtra("place", TYPE);
        startActivity(i);
    }

    @Override
    public void onMore(int pos) {
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        HiddenOption.addTo(menu, HiddenOption.isOn(this, TYPE), true);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        HiddenOption.sync(menu, HiddenOption.isOn(this, TYPE), true);
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == HiddenOption.MENU_ID) {
            boolean now = !HiddenOption.isOn(this, TYPE);
            HiddenOption.set(this, TYPE, "this list", now);
            item.setChecked(now);
            refresh();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
