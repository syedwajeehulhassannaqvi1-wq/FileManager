package com.wajeeh.filemanager;

import android.app.Activity;
import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;
import java.io.File;

/** Looks around inside a 360 degree photo (width twice the height). Drag, or tap to turn right. */
public class Photo360Activity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        final int sw, sh;
        final int[] src;
        try {
            Bitmap b = PhotoExtras.upright(new File(getIntent().getStringExtra("path")), 2048);
            sw = b.getWidth();
            sh = b.getHeight();
            src = new int[sw * sh];
            b.getPixels(src, 0, sw, 0, 0, sw, sh);
        } catch (Throwable t) {
            Logger.log("360 view", t);
            DetailLog.toast(DetailLog.IMAGE, this, "This photo cannot be opened", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        final double[] look = new double[2];   // 0: left and right, 1: up and down
        final View v = new View(this) {
            private float lastX, lastY, moved;
            private final int w = 270;
            private Bitmap out;
            private int[] px;

            @Override protected void onDraw(Canvas canvas) {
                int h = Math.max(1, w * getHeight() / Math.max(1, getWidth()));
                if (out == null || out.getHeight() != h) {
                    out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    px = new int[w * h];
                }
                double focal = w / 2.0 / Math.tan(Math.toRadians(40));
                double sin = Math.sin(look[1]), cos = Math.cos(look[1]);
                for (int y = 0; y < h; y++) {
                    double up = (h / 2.0 - y) * cos + focal * sin;
                    double front = focal * cos - (h / 2.0 - y) * sin;
                    for (int x = 0; x < w; x++) {
                        double side = x - w / 2.0;
                        double lon = Math.atan2(side, front) + look[0];
                        double lat = Math.atan2(up, Math.sqrt(side * side + front * front));
                        int sx = Math.floorMod((int) ((lon / (2 * Math.PI) + 0.5) * sw), sw);
                        int sy = Math.max(0, Math.min(sh - 1, (int) ((0.5 - lat / Math.PI) * sh)));
                        px[y * w + x] = src[sy * sw + sx];
                    }
                }
                out.setPixels(px, 0, w, 0, 0, w, h);
                canvas.drawBitmap(out, null, new Rect(0, 0, getWidth(), getHeight()), null);
            }

            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) moved = 0;
                if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    float dx = e.getX() - lastX, dy = e.getY() - lastY;
                    moved += Math.abs(dx) + Math.abs(dy);
                    look[0] -= dx * 1.4 / getWidth();
                    look[1] = Math.max(-1.4, Math.min(1.4, look[1] + dy * 1.4 / getWidth()));
                    invalidate();
                }
                if (e.getAction() == MotionEvent.ACTION_UP && moved < 20) performClick();
                lastX = e.getX();
                lastY = e.getY();
                return true;
            }

            @Override public boolean performClick() {
                super.performClick();
                look[0] += Math.PI / 4;
                invalidate();
                return true;
            }
        };
        v.setContentDescription("360 degree photo. Double tap to turn right");
        v.setClickable(true);
        // buttons, so that every direction can be reached without dragging
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.addView(v, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout row = new LinearLayout(this);
        final String[] names = {"Left", "Right", "Up", "Down"};
        final String[] spoken = {"Turned left", "Turned right", "Looking higher", "Looking lower"};
        for (int i = 0; i < names.length; i++) {
            final int dir = i;
            Button b = new Button(this);
            b.setText(names[i]);
            b.setAllCaps(false);
            b.setContentDescription("Look " + names[i].toLowerCase(java.util.Locale.ROOT));
            b.setOnClickListener(Tap.w(new View.OnClickListener() {
                @Override public void onClick(View button) {
                    if (dir == 0) look[0] -= Math.PI / 4;
                    else if (dir == 1) look[0] += Math.PI / 4;
                    else look[1] = Math.max(-1.4, Math.min(1.4, look[1] + (dir == 2 ? 0.35 : -0.35)));
                    v.invalidate();
                    button.announceForAccessibility(spoken[dir]);
                }
            }));
            row.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(row);
        setContentView(root);
    }
}
