package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;

/**
 * Picture viewer: opens fast even for big photos, zoom and move, Previous / Next picture of the folder
 * (also with a swipe), details, slideshow, share, and Edit (opens the picture editor).
 */
public class PictureViewerActivity extends Activity {

    private final List<File> files = new ArrayList<File>();
    private int index = 0;
    private ZoomImageView zoom;
    private TextView status;
    private LinearLayout navRow;
    private int generation = 0;
    private int curW = 0, curH = 0;
    private long seenStamp = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String p = getIntent().getStringExtra("path");
        if (p == null) {
            finish();
            return;
        }
        File f = new File(p);
        seenStamp = Util.changeStamp;
        buildList(f, 0);
        buildScreen();
        show(index);
    }

    // ------------------------------------------------------------------ screen

    private Button makeButton(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(18);
        b.setAllCaps(false);
        b.setOnClickListener(Tap.w(l));
        return b;
    }

    private void buildScreen() {
        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        Button more = makeButton("More", new View.OnClickListener() {
            @Override public void onClick(View v) { showMore(); }
        });
        more.setContentDescription("More options: edit, zoom, details, slideshow, share, file actions");
        root.addView(more, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        navRow = new LinearLayout(this);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        Button prev = makeButton("Previous picture", new View.OnClickListener() {
            @Override public void onClick(View v) { go(-1); }
        });
        Button next = makeButton("Next picture", new View.OnClickListener() {
            @Override public void onClick(View v) { go(1); }
        });
        navRow.addView(prev, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        navRow.addView(next, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(navRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(pad * 2, pad, pad * 2, pad);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        zoom = new ZoomImageView(this);
        zoom.setListener(new ZoomImageView.Listener() {
            @Override public void onSwipe(int direction) {
                go(direction);
            }
        });
        root.addView(zoom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        navRow.setVisibility(files.size() > 1 ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------------ the pictures of the folder

    /** Lists the pictures next to f. If f is gone, index fallback is used. */
    private void buildList(File anchor, int fallbackIndex) {
        files.clear();
        File dir = anchor.getParentFile();
        File[] all = dir == null ? null : dir.listFiles();
        if (all != null) {
            for (File x : all) {
                if (x.isFile() && Util.isImage(x) && (!x.getName().startsWith(".") || x.equals(anchor))) files.add(x);
            }
        }
        Collections.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        int i = -1;
        for (int k = 0; k < files.size(); k++) {
            if (files.get(k).getAbsolutePath().equals(anchor.getAbsolutePath())) {
                i = k;
                break;
            }
        }
        if (i < 0) {
            if (anchor.exists() && files.isEmpty()) {
                files.add(anchor);
                i = 0;
            } else {
                i = Math.max(0, Math.min(fallbackIndex, files.size() - 1));
            }
        }
        index = i;
    }

    private void go(int delta) {
        int n = index + delta;
        if (n < 0) {
            say("This is the first picture");
        } else if (n >= files.size()) {
            say("This is the last picture");
        } else {
            show(n);
        }
    }

    private void say(String text) {
        DetailLog.toast(DetailLog.IMAGE, this, text, Toast.LENGTH_SHORT).show();
        try {
            status.announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ showing a picture

    private void show(int i) {
        if (files.isEmpty()) {
            finish();
            return;
        }
        index = Math.max(0, Math.min(i, files.size() - 1));
        final File f = files.get(index);
        final String desc = "Picture " + (index + 1) + " of " + files.size() + ": " + f.getName();
        setTitle(f.getName());
        DetailLog.add(DetailLog.IMAGE, desc);
        status.setText(desc);
        zoom.setContentDescription(desc);
        final int gen = ++generation;
        final int target = Math.min(4096, Math.max(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels) * 2);
        new Thread(new Runnable() {
            @Override public void run() {
                final int[] dims = new int[2];
                final Bitmap b = decode(f, target, dims);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (gen != generation || isFinishing()) return;
                        if (b != null) {
                            curW = dims[0];
                            curH = dims[1];
                            zoom.setBitmap(b);
                            status.setText(desc + ". " + curW + " x " + curH + " pixels, " + Util.humanSize(f.length()));
                        } else {
                            curW = 0;
                            curH = 0;
                            zoom.setBitmap(null);
                            status.setText(desc + ". This picture cannot be shown here. Use More, Open with another app.");
                        }
                    }
                });
            }
        }).start();
    }

    /** Decodes a picture reduced to about "target" pixels on the long side, turned the right way up. */
    private static Bitmap decode(File f, int target, int[] dims) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int ori = ExifInterface.ORIENTATION_NORMAL;
            try {
                ExifInterface ex = new ExifInterface(f.getAbsolutePath());
                ori = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            } catch (Throwable ignored) {
            }
            boolean swap = ori == 5 || ori == 6 || ori == 7 || ori == 8;
            dims[0] = swap ? o.outHeight : o.outWidth;
            dims[1] = swap ? o.outWidth : o.outHeight;
            int sample = 1;
            int big = Math.max(o.outWidth, o.outHeight);
            while (big / sample > target) sample *= 2;
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    BitmapFactory.Options o2 = new BitmapFactory.Options();
                    o2.inSampleSize = sample;
                    o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
                    if (b == null) return null;
                    Matrix m = new Matrix();
                    switch (ori) {
                        case 2: m.postScale(-1, 1); break;
                        case 3: m.postRotate(180); break;
                        case 4: m.postScale(1, -1); break;
                        case 5: m.postRotate(90); m.postScale(-1, 1); break;
                        case 6: m.postRotate(90); break;
                        case 7: m.postRotate(270); m.postScale(-1, 1); break;
                        case 8: m.postRotate(270); break;
                        default: return b;
                    }
                    Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
                    if (r != b) b.recycle();
                    return r;
                } catch (OutOfMemoryError e) {
                    sample *= 2;   // not enough memory: try a smaller version
                }
            }
            return null;
        } catch (Throwable t) {
            Logger.log("Picture decode failed " + f.getAbsolutePath(), t);
            DetailLog.failed(DetailLog.IMAGE, "Show picture " + f.getName(), 0, String.valueOf(t));
            return null;
        }
    }

    // ------------------------------------------------------------------ More

    private void showMore() {
        DetailLog.add(DetailLog.IMAGE, "More options opened");
        final File f = files.isEmpty() ? null : files.get(index);
        if (f == null) return;
        final String[] labels = {
                "Edit this picture (crop, rotate, blur, draw ...)",
                "Zoom in",
                "Zoom out",
                "Fit to screen",
                "Rotate the view (for looking only)",
                "Details",
                "Slideshow of this folder",
                "Share",
                "Open with another app",
                "File actions (rename, copy, delete ...)",
                "Copy path",
                "Save a copy in another format (JPEG, PNG, WEBP)",
                "Set as wallpaper or contact photo",
                "Copy the picture",
                "Print",
                "Save a copy without location",
                "Change date taken (saves a copy)",
                "Favourite, rating, tags, map",
                "360 view, motion photo, places, statistics"};
        final Runnable again = new Runnable() {
            @Override public void run() { refreshAfterChange(); }
        };
        new AlertDialog.Builder(this)
                .setTitle("More")
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        switch (which) {
                            case 0: edit(f); break;
                            case 1: zoom.zoomIn(); break;
                            case 2: zoom.zoomOut(); break;
                            case 3: zoom.reset(); say("Fit to screen"); break;
                            case 4: rotateView(); break;
                            case 5: showDetails(f); break;
                            case 6: slideshow(); break;
                            case 7: Util.share(PictureViewerActivity.this, f); break;
                            case 8: Util.openExternal(PictureViewerActivity.this, f); break;
                            case 9:
                                ItemActions.showMore(PictureViewerActivity.this, f, new Runnable() {
                                    @Override public void run() { refreshAfterChange(); }
                                });
                                break;
                            case 11: PhotoExtras.convert(PictureViewerActivity.this, f, again); break;
                            case 12: PhotoExtras.setAs(PictureViewerActivity.this, f); break;
                            case 13: PhotoExtras.copyPicture(PictureViewerActivity.this, f); break;
                            case 14: PhotoExtras.print(PictureViewerActivity.this, f); break;
                            case 15: PhotoExtras.removeLocation(PictureViewerActivity.this, f, again); break;
                            case 16: PhotoExtras.editDate(PictureViewerActivity.this, f, again); break;
                            case 17: PhotoMarks.open(PictureViewerActivity.this, f); break;
                            case 18: PhotoMore.open(PictureViewerActivity.this, f); break;
                            default: FileOps.copyPath(PictureViewerActivity.this, f); break;
                        }
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void edit(File f) {
        DetailLog.add(DetailLog.IMAGE, "Edit picture");
        Intent i = new Intent(this, ImageEditorActivity.class);
        i.putExtra("path", f.getAbsolutePath());
        startActivity(i);
    }

    private void rotateView() {
        DetailLog.add(DetailLog.IMAGE, "Rotate view");
        Bitmap b = zoom.getBitmap();
        if (b == null) {
            say("There is no picture to turn");
            return;
        }
        try {
            Matrix m = new Matrix();
            m.postRotate(90);
            Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            zoom.setBitmap(r);
            say("Turned to the right. The file itself is not changed. Use Edit to save a turned picture.");
        } catch (Throwable t) {
            Logger.log("rotate view error", t);
            DetailLog.failed(DetailLog.IMAGE, "Turn picture", 0, String.valueOf(t));
            say("Not enough memory to turn this picture");
        }
    }

    private void slideshow() {
        DetailLog.add(DetailLog.IMAGE, "Slideshow");
        if (files.isEmpty()) return;
        String[] paths = new String[files.size()];
        for (int i = 0; i < paths.length; i++) paths[i] = files.get(i).getAbsolutePath();
        Intent i = new Intent(this, SlideshowActivity.class);
        i.putExtra("paths", paths);
        i.putExtra("index", index);
        startActivity(i);
    }

    private void showDetails(File f) {
        DetailLog.add(DetailLog.IMAGE, "Picture details");
        StringBuilder sb = new StringBuilder();
        sb.append("Name: ").append(f.getName()).append("\n");
        sb.append("Folder: ").append(f.getParent()).append("\n");
        sb.append("Size: ").append(Util.humanSize(f.length())).append(" (").append(f.length()).append(" bytes)\n");
        if (curW > 0) sb.append("Pixels: ").append(curW).append(" x ").append(curH).append("\n");
        sb.append("Modified: ").append(DateFormat.format("yyyy-MM-dd HH:mm", new Date(f.lastModified())));
        try {
            ExifInterface ex = new ExifInterface(f.getAbsolutePath());
            String taken = ex.getAttribute("DateTimeOriginal");
            if (taken != null) sb.append("\nTaken: ").append(taken);
            String make = ex.getAttribute("Make");
            String model = ex.getAttribute("Model");
            if (make != null || model != null) {
                sb.append("\nCamera: ").append(make == null ? "" : make).append(make != null && model != null ? " " : "")
                        .append(model == null ? "" : model);
            }
            float[] ll = new float[2];
            if (ex.getLatLong(ll)) sb.append("\nLocation: ").append(ll[0]).append(", ").append(ll[1]);
        } catch (Throwable ignored) {
        }
        new AlertDialog.Builder(this).setTitle("Details").setMessage(sb.toString())
                .setPositiveButton("Close", null).show();
    }

    /** After a rename, delete or edit: the list and the picture are read again. */
    private void refreshAfterChange() {
        File cur = index >= 0 && index < files.size() ? files.get(index) : null;
        int old = index;
        if (cur == null) {
            finish();
            return;
        }
        buildList(cur, old);
        if (files.isEmpty()) {
            finish();
            return;
        }
        navRow.setVisibility(files.size() > 1 ? View.VISIBLE : View.GONE);
        show(index);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Util.changeStamp != seenStamp) {
            seenStamp = Util.changeStamp;
            refreshAfterChange();   // for example the editor saved or replaced a picture
        }
    }

    @Override
    protected void onDestroy() {
        generation++;
        super.onDestroy();
    }
}
