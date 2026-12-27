package com.wajeeh.filemanager;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Shows the photo fitted to the screen. Handles finger strokes (brush tools) and the draggable crop frame. */
public class EditorView extends View {

    public interface Listener {
        void onStroke(Path path);
        void onCropChanged(RectF cropInBitmapPixels);
    }

    public static final int MODE_NONE = 0;
    public static final int MODE_CROP = 1;
    // any mode >= 10 is a brush tool (see ImageOps.TOOL_*)

    private static final int HL = 1, HT = 2, HR = 4, HB = 8, HMOVE = 16;

    private Bitmap bitmap;
    private Bitmap shown;            // smaller copy used only for drawing very large photos
    private float shownF = 1f;       // shown = bitmap * shownF
    private float scale = 1f, offX = 0f, offY = 0f;
    private int mode = MODE_NONE;
    private Path stroke;
    private float brushW = 20f;
    private int strokeColor = 0x883355FF;
    private final RectF crop = new RectF();
    private ColorFilter preview;
    private Listener listener;
    private final float density;

    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint bgPaint = new Paint();
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimPaint = new Paint();
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int dragType = 0;
    private float lastX, lastY;

    public EditorView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        bgPaint.setColor(0xFFCCCCCC);
        dimPaint.setColor(0xAA000000);
        linePaint.setColor(0xFFFFFFFF);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2f * density);
        handlePaint.setColor(0xFFFFFFFF);
        handlePaint.setStyle(Paint.Style.FILL);
        setFocusable(true);
    }

    public void setListener(Listener l) { listener = l; }

    public void setBitmap(Bitmap b) {
        bitmap = b;
        if (shown != null) {
            shown.recycle();
            shown = null;
        }
        shownF = 1f;
        if (b != null) {
            int mx = Math.max(b.getWidth(), b.getHeight());
            if (mx > 2048) {
                try {
                    shownF = 2048f / mx;
                    shown = Bitmap.createScaledBitmap(b,
                            Math.max(1, Math.round(b.getWidth() * shownF)),
                            Math.max(1, Math.round(b.getHeight() * shownF)), true);
                } catch (Throwable t) {
                    shown = null;
                    shownF = 1f;
                    Logger.log("display copy failed", t);
                }
            }
        }
        fit();
        invalidate();
    }

    public void setMode(int m) {
        mode = m;
        stroke = null;
        invalidate();
    }

    public void setBrush(float widthInBitmapPixels, int overlayColor) {
        brushW = widthInBitmapPixels;
        strokeColor = overlayColor;
        invalidate();
    }

    public void setPreview(ColorFilter f) {
        preview = f;
        invalidate();
    }

    public void setCropRect(RectF r) {
        crop.set(r);
        invalidate();
    }

    public RectF getCrop() { return new RectF(crop); }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        fit();
    }

    private void fit() {
        if (bitmap == null || getWidth() == 0 || getHeight() == 0) return;
        float m = 8f * density;
        float sx = (getWidth() - 2 * m) / bitmap.getWidth();
        float sy = (getHeight() - 2 * m) / bitmap.getHeight();
        scale = Math.max(0.0001f, Math.min(sx, sy));
        offX = (getWidth() - bitmap.getWidth() * scale) / 2f;
        offY = (getHeight() - bitmap.getHeight() * scale) / 2f;
    }

    private float bx(float x) { return (x - offX) / scale; }
    private float by(float y) { return (y - offY) / scale; }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xFF303030);
        if (bitmap == null || bitmap.isRecycled()) return;
        int bw = bitmap.getWidth(), bh = bitmap.getHeight();
        canvas.save();
        canvas.translate(offX, offY);
        canvas.scale(scale, scale);
        canvas.drawRect(0, 0, bw, bh, bgPaint);
        bmpPaint.setColorFilter(preview);
        if (shown != null && !shown.isRecycled()) {
            canvas.save();
            canvas.scale(1f / shownF, 1f / shownF);
            canvas.drawBitmap(shown, 0, 0, bmpPaint);
            canvas.restore();
        } else {
            canvas.drawBitmap(bitmap, 0, 0, bmpPaint);
        }
        if (stroke != null) {
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(brushW);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            strokePaint.setColor(strokeColor);
            canvas.drawPath(stroke, strokePaint);
        }
        canvas.restore();
        if (mode == MODE_CROP) drawCrop(canvas, bw, bh);
    }

    private void drawCrop(Canvas canvas, int bw, int bh) {
        float l = offX + crop.left * scale, t = offY + crop.top * scale;
        float r = offX + crop.right * scale, b = offY + crop.bottom * scale;
        float il = offX, it = offY, ir = offX + bw * scale, ib = offY + bh * scale;
        canvas.drawRect(il, it, ir, t, dimPaint);
        canvas.drawRect(il, b, ir, ib, dimPaint);
        canvas.drawRect(il, t, l, b, dimPaint);
        canvas.drawRect(r, t, ir, b, dimPaint);
        canvas.drawRect(l, t, r, b, linePaint);
        float hs = 7f * density;
        float mx = (l + r) / 2f, my = (t + b) / 2f;
        float[] xs = {l, mx, r, l, r, l, mx, r};
        float[] ys = {t, t, t, my, my, b, b, b};
        for (int i = 0; i < 8; i++) {
            canvas.drawRect(xs[i] - hs, ys[i] - hs, xs[i] + hs, ys[i] + hs, handlePaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (bitmap == null || bitmap.isRecycled()) return false;
        float px = bx(e.getX()), py = by(e.getY());
        if (mode == MODE_CROP) return cropTouch(e, px, py);
        if (mode >= 10) return brushTouch(e, px, py);
        return false;
    }

    private boolean brushTouch(MotionEvent e, float px, float py) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                stroke = new Path();
                stroke.moveTo(px, py);
                stroke.lineTo(px + 0.1f, py);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (stroke != null) {
                    stroke.lineTo(px, py);
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (stroke != null) {
                    stroke.lineTo(px, py);
                    Path done = stroke;
                    stroke = null;
                    invalidate();
                    if (listener != null) listener.onStroke(done);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                stroke = null;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    private static float cl(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private boolean cropTouch(MotionEvent e, float px, float py) {
        float bw = bitmap.getWidth(), bh = bitmap.getHeight();
        float minSz = Math.max(8f, Math.min(bw, bh) * 0.03f);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float tol = (36f * density) / scale;
                boolean inX = px >= crop.left - tol && px <= crop.right + tol;
                boolean inY = py >= crop.top - tol && py <= crop.bottom + tol;
                float dl = Math.abs(px - crop.left), dr = Math.abs(px - crop.right);
                float dt = Math.abs(py - crop.top), db = Math.abs(py - crop.bottom);
                int type = 0;
                if (inY) {
                    if (dl <= tol && dl <= dr) type |= HL;
                    else if (dr <= tol) type |= HR;
                }
                if (inX) {
                    if (dt <= tol && dt <= db) type |= HT;
                    else if (db <= tol) type |= HB;
                }
                if (type == 0 && crop.contains(px, py)) type = HMOVE;
                dragType = type;
                lastX = px;
                lastY = py;
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (dragType == 0) return true;
                float dx = px - lastX, dy = py - lastY;
                lastX = px;
                lastY = py;
                if (dragType == HMOVE) {
                    float w = crop.width(), h = crop.height();
                    float nl = cl(crop.left + dx, 0f, bw - w);
                    float nt = cl(crop.top + dy, 0f, bh - h);
                    crop.set(nl, nt, nl + w, nt + h);
                } else {
                    if ((dragType & HL) != 0) crop.left = cl(crop.left + dx, 0f, crop.right - minSz);
                    if ((dragType & HR) != 0) crop.right = cl(crop.right + dx, crop.left + minSz, bw);
                    if ((dragType & HT) != 0) crop.top = cl(crop.top + dy, 0f, crop.bottom - minSz);
                    if ((dragType & HB) != 0) crop.bottom = cl(crop.bottom + dy, crop.top + minSz, bh);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragType = 0;
                invalidate();
                if (listener != null) listener.onCropChanged(new RectF(crop));
                return true;
            default:
                return true;
        }
    }
}
