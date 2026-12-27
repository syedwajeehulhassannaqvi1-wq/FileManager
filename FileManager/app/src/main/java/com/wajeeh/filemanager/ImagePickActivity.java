package com.wajeeh.filemanager;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.format.DateFormat;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.Checkable;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** All pictures of the phone in a grid. Tap to choose, in the order wanted, then press OK. */
public class ImagePickActivity extends Activity {

    static final String EXTRA_PICKED = "pictures";

    /** Only the numbers of the pictures are handed between screens: thousands of addresses would crash Android. */
    static long[] ids(java.util.Collection<String> uris) {
        long[] r = new long[uris.size()];
        int i = 0;
        for (String u : uris) r[i++] = ContentUris.parseId(Uri.parse(u));
        return r;
    }

    static ArrayList<String> uris(long[] ids) {
        ArrayList<String> r = new ArrayList<String>();
        if (ids != null) {
            for (long id : ids) {
                r.add(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id).toString());
            }
        }
        return r;
    }

    private static final class Picture {
        Uri uri;
        String name, folder;
        long modified;
    }

    private final ArrayList<Picture> all = new ArrayList<Picture>();
    private final LinkedHashSet<String> picked = new LinkedHashSet<String>();
    private final ExecutorService loader = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) {
            return b.getByteCount();
        }
    };
    private TextView status;
    private Button ok;
    private GridView grid;
    private BaseAdapter adapter;
    private boolean loaded, asked;

    /** One grid cell. It tells the screen reader that it can be ticked and whether it is. */
    private class Cell extends LinearLayout implements Checkable {
        final ImageView image;
        final TextView badge;
        private boolean checked;

        Cell(Context c) {
            super(c);
            setOrientation(VERTICAL);
            int d = dp(4);
            setPadding(d, d, d, d);
            image = new ImageView(c);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(image, new LayoutParams(-1, dp(100)));
            badge = new TextView(c);
            badge.setTextSize(14);
            badge.setSingleLine(true);
            badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(badge, new LayoutParams(-1, -2));
        }

        @Override public void setChecked(boolean c) {
            checked = c;
            setBackgroundColor(c ? 0xFF1565C0 : 0);
        }

        @Override public boolean isChecked() {
            return checked;
        }

        @Override public void toggle() {
            setChecked(!checked);
        }

        @Override public CharSequence getAccessibilityClassName() {
            return "android.widget.CheckBox";
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n) {
            super.onInitializeAccessibilityNodeInfo(n);
            n.setCheckable(true);
            n.setChecked(checked);
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Choose pictures");
        picked.addAll(uris(state != null ? state.getLongArray(EXTRA_PICKED)
                : getIntent().getLongArrayExtra(EXTRA_PICKED)));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this);
        status.setTextSize(16);
        status.setPadding(dp(12), dp(8), dp(12), dp(8));
        root.addView(status);
        LinearLayout bar = new LinearLayout(this);
        ok = button(bar, "OK", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (picked.isEmpty()) {
                    say("First choose at least one picture");
                    return;
                }
                setResult(RESULT_OK, new Intent().putExtra(EXTRA_PICKED, ids(picked)));
                finish();
            }
        });
        button(bar, "Select all", new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (Picture p : all) picked.add(p.uri.toString());
                changed();
                say(picked.size() + " pictures selected");
            }
        });
        button(bar, "Clear", new View.OnClickListener() {
            @Override public void onClick(View v) {
                picked.clear();
                changed();
                say("Selection cleared");
            }
        });
        root.addView(bar);
        grid = new GridView(this);
        grid.setNumColumns(3);
        adapter = new BaseAdapter() {
            @Override public int getCount() {
                return all.size();
            }

            @Override public Object getItem(int i) {
                return all.get(i);
            }

            @Override public long getItemId(int i) {
                return i;
            }

            @Override public View getView(int i, View old, ViewGroup parent) {
                Cell c = old instanceof Cell ? (Cell) old : new Cell(ImagePickActivity.this);
                bind(c, i);
                return c;
            }
        };
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(Tap.w(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View v, int pos, long id) {
                String u = all.get(pos).uri.toString();
                boolean on = !picked.remove(u);
                if (on) picked.add(u);
                changed();
                say(on ? "Selected as number " + picked.size() : "Removed. " + picked.size() + " selected");
            }
        }));
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        changed();
        load();
    }

    private Button button(LinearLayout bar, String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(Tap.w(l));
        bar.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void say(String t) {
        DetailLog.add(DetailLog.TRIM, t);
        grid.announceForAccessibility(t);
    }

    private void changed() {
        ok.setText("OK (" + picked.size() + ")");
        ok.setContentDescription("OK, use " + picked.size() + " selected pictures");
        if (loaded) status.setText(all.size() + " pictures. " + picked.size()
                + " selected. Tap pictures in the order in which they must appear.");
        // only the cells on the screen are updated, so the screen reader stays on the same picture
        for (int i = 0; grid != null && i < grid.getChildCount(); i++) {
            bind((Cell) grid.getChildAt(i), grid.getFirstVisiblePosition() + i);
        }
    }

    private void bind(final Cell c, int i) {
        final Picture p = all.get(i);
        final String key = p.uri.toString();
        int number = 0, n = 0;
        for (String s : picked) {
            n++;
            if (s.equals(key)) {
                number = n;
                break;
            }
        }
        c.setChecked(number > 0);
        c.badge.setText(number > 0 ? "Number " + number : p.name);
        c.setContentDescription("Picture " + (i + 1) + " of " + all.size() + ", " + p.name + ", folder " + p.folder
                + ", " + DateFormat.getMediumDateFormat(this).format(new Date(p.modified * 1000L))
                + (number > 0 ? ", number " + number + " in the video" : ""));
        c.image.setTag(key);
        Bitmap b = cache.get(key);
        c.image.setImageBitmap(b);
        if (b != null) return;
        loader.execute(new Runnable() {
            @Override public void run() {
                if (!key.equals(c.image.getTag())) return;   // scrolled away
                try {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    decode(p.uri, o);
                    o.inSampleSize = 1;
                    while (Math.min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= 200) o.inSampleSize *= 2;
                    o.inJustDecodeBounds = false;
                    final Bitmap small = decode(p.uri, o);
                    if (small == null) return;
                    cache.put(key, small);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (key.equals(c.image.getTag())) c.image.setImageBitmap(small);
                        }
                    });
                } catch (Throwable t) {
                    Logger.log("Picture preview failed", t);
                }
            }
        });
    }

    private Bitmap decode(Uri u, BitmapFactory.Options o) throws Exception {
        InputStream in = getContentResolver().openInputStream(u);
        try {
            return BitmapFactory.decodeStream(in, null, o);
        } finally {
            if (in != null) in.close();
        }
    }

    private String permission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private void load() {
        boolean can = (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager())
                || checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED;
        if (!can) {
            status.setText("Permission is needed to show your pictures");
            if (!asked) {
                asked = true;
                requestPermissions(new String[]{permission()}, 1);
            }
            return;
        }
        status.setText("Loading pictures...");
        new Thread(new Runnable() {
            @Override public void run() {
                final ArrayList<Picture> found = new ArrayList<Picture>();
                boolean read = false;
                try {
                    Uri table = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                    Cursor c = getContentResolver().query(table, new String[]{"_id", "_display_name",
                            "date_modified", "_data"}, null, null, "date_modified DESC");
                    if (c != null) {
                        try {
                            while (c.moveToNext()) {
                                Picture p = new Picture();
                                p.uri = ContentUris.withAppendedId(table, c.getLong(0));
                                p.name = c.getString(1) == null ? "picture" : c.getString(1);
                                p.modified = c.getLong(2);
                                String path = c.getString(3);
                                p.folder = "unknown";
                                if (path != null) {
                                    java.io.File parent = new java.io.File(path).getParentFile();
                                    if (parent != null) p.folder = parent.getName();
                                }
                                found.add(p);
                            }
                            read = true;
                        } finally {
                            c.close();
                        }
                    }
                } catch (Throwable t) {
                    Logger.log("Picture list error", t);
                }
                final boolean complete = read;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (complete) {   // forget chosen pictures that were deleted meanwhile
                            java.util.HashSet<String> there = new java.util.HashSet<String>();
                            for (Picture p : found) there.add(p.uri.toString());
                            picked.retainAll(there);
                        }
                        all.clear();
                        all.addAll(found);
                        loaded = true;
                        adapter.notifyDataSetChanged();
                        changed();
                        if (all.isEmpty()) status.setText("No pictures found");
                    }
                });
            }
        }).start();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        super.onRequestPermissionsResult(code, p, r);
        load();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putLongArray(EXTRA_PICKED, ids(picked));
    }

    @Override
    protected void onDestroy() {
        loader.shutdownNow();
        super.onDestroy();
    }
}
