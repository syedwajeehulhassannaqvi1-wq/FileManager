package com.wajeeh.filemanager;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Shows a picture sent by another app ("Open with"), zoom and move. The picture is read straight from
 * its content address and is never copied. (Pictures that are on the device are shown by PictureViewerActivity.)
 */
public class ExternalPictureActivity extends Activity {

    private Uri uri;
    private String name;
    private ZoomImageView zoom;
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        uri = getIntent().getData();
        if (uri == null) {
            finish();
            return;
        }
        name = getIntent().getStringExtra("name");
        if (name == null || name.length() == 0) name = "Picture";
        setTitle(name);
        DetailLog.add(DetailLog.IMAGE, "Open: " + name);

        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this);
        status.setTextSize(14);
        status.setPadding(pad * 2, pad, pad * 2, pad);
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText("Loading, please wait...");
        root.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        zoom = new ZoomImageView(this);
        zoom.setContentDescription(name);
        root.addView(zoom, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        final int target = Math.min(4096, Math.max(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels) * 2);
        new Thread(new Runnable() {
            @Override public void run() {
                final int[] dims = new int[2];
                final Bitmap b = decode(target, dims);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        if (b != null) {
                            zoom.setBitmap(b);
                            status.setText(name + ". " + dims[0] + " x " + dims[1] + " pixels");
                        } else {
                            status.setText("This picture cannot be shown here.");
                        }
                    }
                });
            }
        }).start();
    }

    /** Back: a picture of another app can be saved before the screen closes. */
    @Override
    public void onBackPressed() {
        if (getIntent().getBooleanExtra(ExternalSave.EXTRA_FROM_EXTERNAL, false)) {
            ExternalSave.askOnExit(this, uri, name, new Runnable() {
                @Override public void run() {
                    finish();
                }
            });
            return;
        }
        super.onBackPressed();
    }

    private InputStream open() throws IOException {
        InputStream s = getContentResolver().openInputStream(uri);
        if (s == null) throw new FileNotFoundException("The other app did not give the file");
        return s;
    }

    /** Decodes the picture reduced to about "target" pixels on the long side, turned the right way up. */
    private Bitmap decode(int target, int[] dims) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            InputStream in = open();
            try {
                BitmapFactory.decodeStream(in, null, o);
            } finally {
                in.close();
            }
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int ori = ExifInterface.ORIENTATION_NORMAL;
            try {
                InputStream ein = open();
                try {
                    ExifInterface ex = new ExifInterface(ein);
                    ori = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                } finally {
                    ein.close();
                }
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
                    Bitmap b;
                    InputStream din = open();
                    try {
                        b = BitmapFactory.decodeStream(din, null, o2);
                    } finally {
                        din.close();
                    }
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
            Logger.log("Picture decode failed " + uri, t);
            return null;
        }
    }
}
