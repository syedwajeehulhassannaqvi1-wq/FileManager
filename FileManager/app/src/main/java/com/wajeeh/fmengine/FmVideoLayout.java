package com.wajeeh.fmengine;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/**
 * The picture of a video and the subtitle text on top of it. The picture can be shown in different sizes
 * (best fit, stretched, filled, 16:9, 4:3, original size). The subtitle is a real TextView, so a screen reader
 * can read it aloud, and Urdu / Arabic letters are joined and written from right to left by Android itself.
 */
public final class FmVideoLayout extends ViewGroup {

    public static final int FIT = 0, STRETCH = 1, FILL = 2, RATIO_16_9 = 3, RATIO_4_3 = 4, ORIGINAL = 5;

    public interface SurfaceListener {
        void surfaceReady(android.view.Surface surface);

        void surfaceGone();
    }

    private final SurfaceView surfaceView;
    private final TextView subtitleView;
    private int videoW = 0, videoH = 0;
    private int mode = FIT;
    private SurfaceListener listener;

    public FmVideoLayout(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        surfaceView = new SurfaceView(c);
        surfaceView.setContentDescription("Video picture");
        addView(surfaceView);
        subtitleView = new TextView(c);
        subtitleView.setTextColor(Color.WHITE);
        subtitleView.setTextSize(20);
        subtitleView.setTypeface(Typeface.DEFAULT_BOLD);
        subtitleView.setGravity(Gravity.CENTER);
        subtitleView.setShadowLayer(6f, 0f, 0f, Color.BLACK);
        subtitleView.setBackgroundColor(0x66000000);
        int p = (int) (6 * c.getResources().getDisplayMetrics().density);
        subtitleView.setPadding(p * 2, p, p * 2, p);
        subtitleView.setVisibility(View.GONE);
        addView(subtitleView);
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) {
                if (listener != null) listener.surfaceReady(h.getSurface());
            }

            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
            }

            @Override public void surfaceDestroyed(SurfaceHolder h) {
                if (listener != null) listener.surfaceGone();
            }
        });
    }

    public void setSurfaceListener(SurfaceListener l) {
        listener = l;
        if (l != null && surfaceView.getHolder().getSurface() != null && surfaceView.getHolder().getSurface().isValid()) {
            l.surfaceReady(surfaceView.getHolder().getSurface());
        }
    }

    public SurfaceView getVideoSurfaceView() {
        return surfaceView;
    }

    public TextView getSubtitleView() {
        return subtitleView;
    }

    /** The size of the picture as it should look on the screen (rotation and pixel shape already applied). */
    public void setVideoSize(int w, int h) {
        if (w == videoW && h == videoH) return;
        videoW = w;
        videoH = h;
        requestLayout();
    }

    public void setMode(int m) {
        mode = m;
        requestLayout();
    }

    public int getMode() {
        return mode;
    }

    /** null or empty hides the subtitle. */
    public void setSubtitle(String text) {
        if (text == null || text.length() == 0) {
            if (subtitleView.getVisibility() != View.GONE) {
                subtitleView.setText("");
                subtitleView.setVisibility(View.GONE);
            }
        } else {
            if (!text.contentEquals(subtitleView.getText())) subtitleView.setText(text);
            subtitleView.setVisibility(View.VISIBLE);
        }
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = MeasureSpec.getSize(hSpec);
        if (MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED) w = getSuggestedMinimumWidth();
        if (MeasureSpec.getMode(hSpec) == MeasureSpec.UNSPECIFIED) h = getSuggestedMinimumHeight();
        setMeasuredDimension(w, h);
        int[] r = videoRect(w, h);
        surfaceView.measure(MeasureSpec.makeMeasureSpec(r[2], MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(r[3], MeasureSpec.EXACTLY));
        subtitleView.measure(MeasureSpec.makeMeasureSpec(Math.max(0, (int) (w * 0.92f)), MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l, h = b - t;
        int[] v = videoRect(w, h);
        surfaceView.layout(v[0], v[1], v[0] + v[2], v[1] + v[3]);
        int sw = subtitleView.getMeasuredWidth(), sh = subtitleView.getMeasuredHeight();
        int bottomGap = (int) (h * 0.06f);
        int left = (w - sw) / 2;
        int bottom = h - bottomGap;
        subtitleView.layout(left, Math.max(0, bottom - sh), left + sw, bottom);
    }

    /** x, y, width, height of the picture inside a w x h area. */
    private int[] videoRect(int w, int h) {
        if (videoW <= 0 || videoH <= 0 || w <= 0 || h <= 0) return new int[]{0, 0, w, h};
        double vr = videoW / (double) videoH;
        double area = w / (double) h;
        int vw, vh;
        switch (mode) {
            case STRETCH:
                vw = w;
                vh = h;
                break;
            case FILL:
                if (vr > area) {
                    vh = h;
                    vw = (int) Math.round(h * vr);
                } else {
                    vw = w;
                    vh = (int) Math.round(w / vr);
                }
                break;
            case RATIO_16_9:
                vr = 16.0 / 9.0;
                if (vr > area) {
                    vw = w;
                    vh = (int) Math.round(w / vr);
                } else {
                    vh = h;
                    vw = (int) Math.round(h * vr);
                }
                break;
            case RATIO_4_3:
                vr = 4.0 / 3.0;
                if (vr > area) {
                    vw = w;
                    vh = (int) Math.round(w / vr);
                } else {
                    vh = h;
                    vw = (int) Math.round(h * vr);
                }
                break;
            case ORIGINAL:
                vw = videoW;
                vh = videoH;
                break;
            default:   // FIT
                if (vr > area) {
                    vw = w;
                    vh = (int) Math.round(w / vr);
                } else {
                    vh = h;
                    vw = (int) Math.round(h * vr);
                }
                break;
        }
        return new int[]{(w - vw) / 2, (h - vh) / 2, Math.max(1, vw), Math.max(1, vh)};
    }
}
