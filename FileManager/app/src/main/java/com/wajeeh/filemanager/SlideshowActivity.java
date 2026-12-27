package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/** Slideshow of the selected pictures: Previous, Play/Pause, Next, interval and repeat. */
public class SlideshowActivity extends Activity {

    private static final int[] INTERVALS = {2, 3, 5, 8, 10, 15, 30};

    private String[] paths;
    private int index = 0;
    private int intervalSec = 5;
    private boolean playing = true;
    private boolean repeat = false;
    private int generation = 0;

    private ImageView image;
    private TextView info;
    private Button playBtn, repeatBtn, intervalBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable advance = new Runnable() {
        @Override
        public void run() {
            if (!playing) return;
            if (index + 1 < paths.length) {
                show(index + 1);
                handler.postDelayed(this, intervalSec * 1000L);
            } else if (repeat && paths.length > 1) {
                show(0);
                handler.postDelayed(this, intervalSec * 1000L);
            } else {
                playing = false;
                updateButtons();
                say("Slideshow finished");
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        paths = getIntent().getStringArrayExtra("paths");
        if (paths == null || paths.length == 0) {
            DetailLog.toast(DetailLog.IMAGE, this, "No pictures for the slideshow", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        index = Math.max(0, Math.min(paths.length - 1, getIntent().getIntExtra("index", 0)));
        setTitle("Slideshow");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Logger.log("Slideshow started with " + paths.length + " pictures");

        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        playBtn = makeButton("Pause");
        root.addView(playBtn, matchWrap());

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button prev = makeButton("Previous");
        prev.setContentDescription("Previous picture");
        Button next = makeButton("Next");
        next.setContentDescription("Next picture");
        row.addView(prev, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(next, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row, matchWrap());

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        intervalBtn = makeButton("");
        repeatBtn = makeButton("");
        row2.addView(intervalBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(repeatBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row2, matchWrap());

        info = new TextView(this);
        info.setTextSize(16);
        info.setPadding(pad, pad, pad, pad);
        root.addView(info, matchWrap());

        image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(image, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        playBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                playing = !playing;
                handler.removeCallbacks(advance);
                if (playing) {
                    if (index + 1 >= paths.length && !repeat) show(0);
                    handler.postDelayed(advance, intervalSec * 1000L);
                }
                updateButtons();
                say(playing ? "Slideshow playing" : "Slideshow paused");
            }
        }));
        prev.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (index > 0) show(index - 1);
                else say("This is the first picture");
                restartTimer();
            }
        }));
        next.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (index + 1 < paths.length) show(index + 1);
                else say("This is the last picture");
                restartTimer();
            }
        }));
        intervalBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { chooseInterval(); }
        }));
        repeatBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                repeat = !repeat;
                updateButtons();
                say(repeat ? "Repeat is on" : "Repeat is off");
            }
        }));

        updateButtons();
        show(index);
        handler.postDelayed(advance, intervalSec * 1000L);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private Button makeButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(18);
        b.setAllCaps(false);
        return b;
    }

    private void say(String text) {
        try {
            info.announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
        DetailLog.toast(DetailLog.IMAGE, this, text, Toast.LENGTH_SHORT).show();
    }

    private void restartTimer() {
        handler.removeCallbacks(advance);
        if (playing) handler.postDelayed(advance, intervalSec * 1000L);
    }

    private void updateButtons() {
        playBtn.setText(playing ? "Pause" : "Play");
        playBtn.setContentDescription(playing ? "Pause the slideshow" : "Play the slideshow");
        intervalBtn.setText("Time: " + intervalSec + " s");
        intervalBtn.setContentDescription("Time for each picture is " + intervalSec
                + " seconds. Double tap to change");
        repeatBtn.setText(repeat ? "Repeat: On" : "Repeat: Off");
        repeatBtn.setContentDescription(repeat
                ? "Repeat is on. Double tap to turn repeat off"
                : "Repeat is off. Double tap to start again from the first picture at the end");
    }

    private void chooseInterval() {
        String[] labels = new String[INTERVALS.length];
        int checked = 0;
        for (int i = 0; i < INTERVALS.length; i++) {
            labels[i] = INTERVALS[i] + " seconds for each picture";
            if (INTERVALS[i] == intervalSec) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("Time for each picture")
                .setSingleChoiceItems(labels, checked, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        intervalSec = INTERVALS[which];
                        updateButtons();
                        restartTimer();
                        d.dismiss();
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    /** Shows picture number i (loads it in the background). */
    private void show(int i) {
        index = i;
        final File f = new File(paths[i]);
        final String desc = "Picture " + (i + 1) + " of " + paths.length + ": " + f.getName();
        DetailLog.add(DetailLog.IMAGE, "Slideshow: " + desc);
        info.setText(desc);
        image.setContentDescription(desc);
        try {
            info.announceForAccessibility(desc);
        } catch (Throwable ignored) {
        }
        final int gen = ++generation;
        final int target = Math.max(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Bitmap b = decode(f, target);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != generation || isFinishing()) return;
                        if (b != null) {
                            image.setImageBitmap(b);
                        } else {
                            image.setImageDrawable(null);
                            DetailLog.toast(DetailLog.IMAGE, SlideshowActivity.this,
                                    "Cannot show " + f.getName(), Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }).start();
    }

    private static Bitmap decode(File f, int target) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            int big = Math.max(o.outWidth, o.outHeight);
            while (big / sample > target * 2) sample *= 2;
            Bitmap b = null;
            for (int attempt = 0; attempt < 3 && b == null; attempt++) {
                try {
                    BitmapFactory.Options o2 = new BitmapFactory.Options();
                    o2.inSampleSize = sample;
                    b = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
                    if (b == null) return null;
                } catch (OutOfMemoryError e) {
                    sample *= 2;   // not enough memory: try a smaller version
                }
            }
            if (b == null) return null;
            int ori = ExifInterface.ORIENTATION_NORMAL;
            try {
                ExifInterface ex = new ExifInterface(f.getAbsolutePath());
                ori = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            } catch (Throwable ignored) {
            }
            Matrix m = new Matrix();
            switch (ori) {
                case ExifInterface.ORIENTATION_ROTATE_90: m.postRotate(90); break;
                case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180); break;
                case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270); break;
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1, 1); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.postScale(1, -1); break;
                default: return b;
            }
            Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            if (r != b) b.recycle();
            return r;
        } catch (Throwable t) {
            Logger.log("Slideshow decode failed " + f.getAbsolutePath(), t);
            return null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        restartTimer();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(advance);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(advance);
        generation++;
        super.onDestroy();
    }
}
