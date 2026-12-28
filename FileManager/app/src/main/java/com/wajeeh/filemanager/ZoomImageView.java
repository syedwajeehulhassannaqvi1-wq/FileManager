package com.wajeeh.filemanager;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/** A picture that can be zoomed (pinch, double tap, or the zoom buttons) and moved with a finger. */
public class ZoomImageView extends View {

    public interface Listener {
        /** direction: +1 = next picture, -1 = previous picture (a quick swipe while not zoomed). */
        void onSwipe(int direction);
    }

    private Bitmap bmp;
    private final Matrix m = new Matrix();
    private final float[] vals = new float[9];
    private final RectF rect = new RectF();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private float fit = 1f;
    private Listener listener;
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestures;

    public ZoomImageView(Context c) {
        super(c);
        setFocusable(true);
        scaleDetector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                zoomBy(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }
        });
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                if (isZoomed()) reset();
                else zoomTo(2.5f, e.getX(), e.getY());
                return true;
            }

            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (!isZoomed() || scaleDetector.isInProgress()) return false;
                m.postTranslate(-dx, -dy);
                keepInside();
                invalidate();
                return true;
            }

            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (!isZoomed() && listener != null && Math.abs(vx) > 1200 && Math.abs(vx) > Math.abs(vy) * 1.5f) {
                    listener.onSwipe(vx < 0 ? 1 : -1);
                    return true;
                }
                return false;
            }
        });
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setBitmap(Bitmap b) {
        bmp = b;
        reset();
    }

    public Bitmap getBitmap() {
        return bmp;
    }

    private float scale() {
        m.getValues(vals);
        return vals[Matrix.MSCALE_X];
    }

    public boolean isZoomed() {
        return bmp != null && scale() > fit * 1.02f;
    }

    /** Shows the whole picture, as big as the screen allows. */
    public void reset() {
        if (bmp == null || getWidth() == 0 || getHeight() == 0) {
            invalidate();
            return;
        }
        float vw = getWidth(), vh = getHeight();
        float bw = bmp.getWidth(), bh = bmp.getHeight();
        fit = Math.min(vw / bw, vh / bh);
        m.reset();
        m.postScale(fit, fit);
        m.postTranslate((vw - bw * fit) / 2f, (vh - bh * fit) / 2f);
        invalidate();
    }

    public void zoomIn() {
        zoomBy(1.5f, getWidth() / 2f, getHeight() / 2f);
    }

    public void zoomOut() {
        zoomBy(1f / 1.5f, getWidth() / 2f, getHeight() / 2f);
    }

    private void zoomTo(float timesFit, float fx, float fy) {
        zoomBy(fit * timesFit / scale(), fx, fy);
    }

    private void zoomBy(float factor, float fx, float fy) {
        if (bmp == null) return;
        float s = scale();
        float target = Math.max(fit, Math.min(fit * 8f, s * factor));
        float f = target / s;
        m.postScale(f, f, fx, fy);
        keepInside();
        invalidate();
    }

    /** Keeps the picture from being moved away from the screen. */
    private void keepInside() {
        if (bmp == null) return;
        rect.set(0, 0, bmp.getWidth(), bmp.getHeight());
        m.mapRect(rect);
        float vw = getWidth(), vh = getHeight();
        float dx = 0, dy = 0;
        if (rect.width() <= vw) dx = (vw - rect.width()) / 2f - rect.left;
        else if (rect.left > 0) dx = -rect.left;
        else if (rect.right < vw) dx = vw - rect.right;
        if (rect.height() <= vh) dy = (vh - rect.height()) / 2f - rect.top;
        else if (rect.top > 0) dy = -rect.top;
        else if (rect.bottom < vh) dy = vh - rect.bottom;
        m.postTranslate(dx, dy);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        reset();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (bmp != null) canvas.drawBitmap(bmp, m, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        scaleDetector.onTouchEvent(e);
        gestures.onTouchEvent(e);
        return true;
    }
}
