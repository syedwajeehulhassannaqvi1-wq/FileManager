package com.wajeeh.filemanager;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;

/** All image-processing helpers of the photo editor. Every method returns a NEW bitmap (the source is never changed). */
public class ImageOps {

    public static final int TOOL_BLUR = 10;
    public static final int TOOL_PIX = 11;
    public static final int TOOL_ERASE = 12;
    public static final int TOOL_TRANS = 13;
    public static final int TOOL_DRAW = 14;

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ------------------------------------------------------------------
    // Blur (3 x box blur, close to a gaussian blur)
    // ------------------------------------------------------------------

    public static Bitmap boxBlur(Bitmap src, int radius) {
        int w = src.getWidth(), h = src.getHeight();
        if (radius < 1) radius = 1;
        int[] a = new int[w * h];
        int[] b = new int[w * h];
        src.getPixels(a, 0, w, 0, 0, w, h);
        for (int i = 0; i < 3; i++) {
            boxH(a, b, w, h, radius);
            boxV(b, a, w, h, radius);
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(a, 0, w, 0, 0, w, h);
        return out;
    }

    private static void boxH(int[] in, int[] out, int w, int h, int r) {
        int div = 2 * r + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int a = 0, rr = 0, g = 0, bl = 0;
            for (int i = -r; i <= r; i++) {
                int p = in[row + clamp(i, 0, w - 1)];
                a += p >>> 24;
                rr += (p >> 16) & 255;
                g += (p >> 8) & 255;
                bl += p & 255;
            }
            for (int x = 0; x < w; x++) {
                out[row + x] = ((a / div) << 24) | ((rr / div) << 16) | ((g / div) << 8) | (bl / div);
                int pa = in[row + clamp(x + r + 1, 0, w - 1)];
                int ps = in[row + clamp(x - r, 0, w - 1)];
                a += (pa >>> 24) - (ps >>> 24);
                rr += ((pa >> 16) & 255) - ((ps >> 16) & 255);
                g += ((pa >> 8) & 255) - ((ps >> 8) & 255);
                bl += (pa & 255) - (ps & 255);
            }
        }
    }

    private static void boxV(int[] in, int[] out, int w, int h, int r) {
        int div = 2 * r + 1;
        for (int x = 0; x < w; x++) {
            int a = 0, rr = 0, g = 0, bl = 0;
            for (int i = -r; i <= r; i++) {
                int p = in[clamp(i, 0, h - 1) * w + x];
                a += p >>> 24;
                rr += (p >> 16) & 255;
                g += (p >> 8) & 255;
                bl += p & 255;
            }
            for (int y = 0; y < h; y++) {
                out[y * w + x] = ((a / div) << 24) | ((rr / div) << 16) | ((g / div) << 8) | (bl / div);
                int pa = in[clamp(y + r + 1, 0, h - 1) * w + x];
                int ps = in[clamp(y - r, 0, h - 1) * w + x];
                a += (pa >>> 24) - (ps >>> 24);
                rr += ((pa >> 16) & 255) - ((ps >> 16) & 255);
                g += ((pa >> 8) & 255) - ((ps >> 8) & 255);
                bl += (pa & 255) - (ps & 255);
            }
        }
    }

    // ------------------------------------------------------------------
    // Pixelate (mosaic)
    // ------------------------------------------------------------------

    public static Bitmap pixelate(Bitmap src, int block) {
        int w = src.getWidth(), h = src.getHeight();
        if (block < 2) block = 2;
        int sw = Math.max(1, w / block), sh = Math.max(1, h / block);
        Bitmap small = Bitmap.createScaledBitmap(src, sw, sh, true);
        Bitmap big = Bitmap.createScaledBitmap(small, w, h, false);
        if (small != big && small != src) small.recycle();
        return big;
    }

    // ------------------------------------------------------------------
    // Sharpen (unsharp mask)
    // ------------------------------------------------------------------

    private static int sharpCh(int o, int b) {
        int v = o + (o - b) * 3 / 2;
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    public static Bitmap sharpen(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        int[] o = new int[w * h];
        src.getPixels(o, 0, w, 0, 0, w, h);
        Bitmap bl = boxBlur(src, 2);
        int[] b = new int[w * h];
        bl.getPixels(b, 0, w, 0, 0, w, h);
        bl.recycle();
        for (int i = 0; i < o.length; i++) {
            int po = o[i], pb = b[i];
            int a = po >>> 24;
            int r = sharpCh((po >> 16) & 255, (pb >> 16) & 255);
            int g = sharpCh((po >> 8) & 255, (pb >> 8) & 255);
            int bb = sharpCh(po & 255, pb & 255);
            o[i] = (a << 24) | (r << 16) | (g << 8) | bb;
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(o, 0, w, 0, 0, w, h);
        return out;
    }

    // ------------------------------------------------------------------
    // Colour matrices: brightness / contrast / saturation, and filters
    // ------------------------------------------------------------------

    /** b, c, s are each -100 .. +100 (0 = no change). */
    public static ColorMatrix adjustMatrix(int b, int c, int s) {
        float sat = 1f + s / 100f;
        float scale = 1f + c / 100f;
        float t = 128f * (1f - scale) + b * 1.28f;
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(sat);
        ColorMatrix cc = new ColorMatrix(new float[]{
                scale, 0, 0, 0, t,
                0, scale, 0, 0, t,
                0, 0, scale, 0, t,
                0, 0, 0, 1, 0});
        cm.postConcat(cc);
        return cm;
    }

    public static final String[] FILTER_NAMES = {
            "Grayscale", "Sepia", "Black and white", "Invert (negative)", "Warm", "Cool", "Vintage", "Sharpen"
    };

    /** Matrix for filter number i (0..6). Sharpen (7) is not a matrix. */
    public static ColorMatrix filterMatrix(int i) {
        ColorMatrix cm = new ColorMatrix();
        switch (i) {
            case 0:
                cm.setSaturation(0f);
                break;
            case 1:
                cm.set(new float[]{
                        0.393f, 0.769f, 0.189f, 0, 0,
                        0.349f, 0.686f, 0.168f, 0, 0,
                        0.272f, 0.534f, 0.131f, 0, 0,
                        0, 0, 0, 1, 0});
                break;
            case 2: {
                cm.setSaturation(0f);
                ColorMatrix hc = new ColorMatrix(new float[]{
                        2.5f, 0, 0, 0, -192f,
                        0, 2.5f, 0, 0, -192f,
                        0, 0, 2.5f, 0, -192f,
                        0, 0, 0, 1, 0});
                cm.postConcat(hc);
                break;
            }
            case 3:
                cm.set(new float[]{
                        -1, 0, 0, 0, 255,
                        0, -1, 0, 0, 255,
                        0, 0, -1, 0, 255,
                        0, 0, 0, 1, 0});
                break;
            case 4:
                cm.set(new float[]{
                        1.1f, 0, 0, 0, 10,
                        0, 1f, 0, 0, 0,
                        0, 0, 0.9f, 0, -10,
                        0, 0, 0, 1, 0});
                break;
            case 5:
                cm.set(new float[]{
                        0.9f, 0, 0, 0, -10,
                        0, 1f, 0, 0, 0,
                        0, 0, 1.1f, 0, 10,
                        0, 0, 0, 1, 0});
                break;
            default: {
                cm.set(new float[]{
                        0.393f, 0.769f, 0.189f, 0, 0,
                        0.349f, 0.686f, 0.168f, 0, 0,
                        0.272f, 0.534f, 0.131f, 0, 0,
                        0, 0, 0, 1, 0});
                ColorMatrix fade = new ColorMatrix(new float[]{
                        0.9f, 0, 0, 0, 20,
                        0, 0.9f, 0, 0, 20,
                        0, 0, 0.9f, 0, 20,
                        0, 0, 0, 1, 0});
                cm.postConcat(fade);
                break;
            }
        }
        return cm;
    }

    public static Bitmap applyMatrix(Bitmap src, ColorMatrix cm) {
        Bitmap nb = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(nb);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        c.drawBitmap(src, 0, 0, p);
        return nb;
    }

    // ------------------------------------------------------------------
    // Geometry
    // ------------------------------------------------------------------

    public static Bitmap transform(Bitmap src, Matrix m) {
        Bitmap t = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
        return ensureMutable(t, src);
    }

    /** Makes sure the result is a mutable ARGB_8888 bitmap that is not the same object as "notSame". */
    public static Bitmap ensureMutable(Bitmap b, Bitmap notSame) {
        if (b == notSame || !b.isMutable() || b.getConfig() != Bitmap.Config.ARGB_8888) {
            Bitmap c = b.copy(Bitmap.Config.ARGB_8888, true);
            if (c != null) {
                if (b != notSame) b.recycle();
                return c;
            }
        }
        return b;
    }

    // ------------------------------------------------------------------
    // Brush / area tools
    // ------------------------------------------------------------------

    private static void setStyle(Paint p, boolean fill, float bw) {
        if (fill) {
            p.setStyle(Paint.Style.FILL);
        } else {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(bw);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }
    }

    /**
     * Applies one tool to the area described by "path" (a finger stroke of width bw, or a filled rectangle).
     * param = blur radius or pixel block size, color = pen colour.
     */
    public static Bitmap renderTool(Bitmap src, int tool, Path path, boolean fill, float bw, int param, int color) {
        Bitmap nb = src.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(nb);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        setStyle(p, fill, bw);
        if (tool == TOOL_BLUR || tool == TOOL_PIX) {
            Bitmap eff = (tool == TOOL_BLUR) ? boxBlur(src, param) : pixelate(src, param);
            p.setShader(new BitmapShader(eff, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            c.drawPath(path, p);
            if (eff != src) eff.recycle();
        } else if (tool == TOOL_TRANS) {
            p.setColor(Color.TRANSPARENT);
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
            c.drawPath(path, p);
        } else if (tool == TOOL_DRAW) {
            p.setColor(color);
            c.drawPath(path, p);
        } else if (tool == TOOL_ERASE) {
            inpaintRegion(nb, path, fill, bw);
        }
        return nb;
    }

    /** Erase: the painted area is filled from the colours around it. */
    private static void inpaintRegion(Bitmap nb, Path path, boolean fill, float bw) {
        int w = nb.getWidth(), h = nb.getHeight();
        RectF rb = new RectF();
        path.computeBounds(rb, true);
        float pad = (fill ? 0f : bw / 2f) + 8f;
        int l = Math.max(0, (int) Math.floor(rb.left - pad));
        int t = Math.max(0, (int) Math.floor(rb.top - pad));
        int r = Math.min(w, (int) Math.ceil(rb.right + pad));
        int b = Math.min(h, (int) Math.ceil(rb.bottom + pad));
        int rw = r - l, rh = b - t;
        if (rw <= 2 || rh <= 2) return;

        Bitmap mk = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888);
        Canvas mc = new Canvas(mk);
        Paint mp = new Paint(Paint.ANTI_ALIAS_FLAG);
        mp.setColor(Color.WHITE);
        setStyle(mp, fill, bw);
        mc.translate(-l, -t);
        mc.drawPath(path, mp);
        int[] mpx = new int[rw * rh];
        mk.getPixels(mpx, 0, rw, 0, 0, rw, rh);
        mk.recycle();

        int n = rw * rh;
        boolean[] mask = new boolean[n];
        for (int i = 0; i < n; i++) {
            if ((mpx[i] >>> 24) > 96) mask[i] = true;
        }
        mpx = null;
        // grow the mask by one pixel so no light edge is left behind
        boolean[] grown = mask.clone();
        for (int y = 0; y < rh; y++) {
            for (int x = 0; x < rw; x++) {
                int i = y * rw + x;
                if (!mask[i]) continue;
                if (x > 0) grown[i - 1] = true;
                if (x < rw - 1) grown[i + 1] = true;
                if (y > 0) grown[i - rw] = true;
                if (y < rh - 1) grown[i + rw] = true;
            }
        }
        mask = grown;

        int[] px = new int[n];
        nb.getPixels(px, 0, rw, l, t, rw, rh);
        inpaint(px, mask, rw, rh);
        nb.setPixels(px, 0, rw, l, t, rw, rh);
    }

    private static boolean hasKnownNeighbor(boolean[] known, int x, int y, int w, int h) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dy == 0) continue;
                int nx = x + dx, ny = y + dy;
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                if (known[ny * w + nx]) return true;
            }
        }
        return false;
    }

    private static int avgKnown(int[] px, boolean[] known, int x, int y, int w, int h) {
        int a = 0, r = 0, g = 0, b = 0, cnt = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dy == 0) continue;
                int nx = x + dx, ny = y + dy;
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                int j = ny * w + nx;
                if (!known[j]) continue;
                int p = px[j];
                a += p >>> 24;
                r += (p >> 16) & 255;
                g += (p >> 8) & 255;
                b += p & 255;
                cnt++;
            }
        }
        if (cnt == 0) return 0xFF808080;
        return ((a / cnt) << 24) | ((r / cnt) << 16) | ((g / cnt) << 8) | (b / cnt);
    }

    /** Fills every masked pixel from the outside inwards (layer by layer), then smooths the filled area. */
    private static void inpaint(int[] px, boolean[] mask, int w, int h) {
        int n = w * h;
        boolean[] known = new boolean[n];
        int total = 0;
        for (int i = 0; i < n; i++) {
            if (mask[i]) total++; else known[i] = true;
        }
        if (total == 0 || total == n) return;

        int[] front = new int[total];
        int[] next = new int[total];
        int[] col = new int[total];
        boolean[] queued = new boolean[n];
        int fc = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (mask[i] && hasKnownNeighbor(known, x, y, w, h)) {
                    front[fc++] = i;
                    queued[i] = true;
                }
            }
        }
        while (fc > 0) {
            for (int k = 0; k < fc; k++) {
                int i = front[k];
                col[k] = avgKnown(px, known, i % w, i / w, w, h);
            }
            for (int k = 0; k < fc; k++) {
                px[front[k]] = col[k];
            }
            for (int k = 0; k < fc; k++) {
                known[front[k]] = true;
            }
            int nc = 0;
            for (int k = 0; k < fc; k++) {
                int i = front[k];
                int x = i % w, y = i / w;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0) continue;
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                        int j = ny * w + nx;
                        if (mask[j] && !known[j] && !queued[j]) {
                            queued[j] = true;
                            next[nc++] = j;
                        }
                    }
                }
            }
            int[] tmp = front;
            front = next;
            next = tmp;
            fc = nc;
        }

        // smoothing pass inside the filled area only
        int[] idx = new int[total];
        int ic = 0;
        for (int i = 0; i < n; i++) {
            if (mask[i]) idx[ic++] = i;
        }
        int[] out = new int[ic];
        for (int iter = 0; iter < 24; iter++) {
            for (int k = 0; k < ic; k++) {
                int i = idx[k];
                int x = i % w, y = i / w;
                int a = 0, r = 0, g = 0, b = 0, cnt = 0;
                if (x > 0) { int p = px[i - 1]; a += p >>> 24; r += (p >> 16) & 255; g += (p >> 8) & 255; b += p & 255; cnt++; }
                if (x < w - 1) { int p = px[i + 1]; a += p >>> 24; r += (p >> 16) & 255; g += (p >> 8) & 255; b += p & 255; cnt++; }
                if (y > 0) { int p = px[i - w]; a += p >>> 24; r += (p >> 16) & 255; g += (p >> 8) & 255; b += p & 255; cnt++; }
                if (y < h - 1) { int p = px[i + w]; a += p >>> 24; r += (p >> 16) & 255; g += (p >> 8) & 255; b += p & 255; cnt++; }
                out[k] = cnt == 0 ? px[i] : (((a / cnt) << 24) | ((r / cnt) << 16) | ((g / cnt) << 8) | (b / cnt));
            }
            for (int k = 0; k < ic; k++) px[idx[k]] = out[k];
        }
    }

    // ------------------------------------------------------------------
    // Text
    // ------------------------------------------------------------------

    /** pos: 0 = top, 1 = centre, 2 = bottom. */
    public static Bitmap drawText(Bitmap src, String text, float size, int color, int pos) {
        Bitmap nb = src.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(nb);
        int w = nb.getWidth(), h = nb.getHeight();
        String[] lines = text.split("\n");
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTextSize(size);
        float widest = 0f;
        for (String ln : lines) widest = Math.max(widest, tp.measureText(ln));
        if (widest > w * 0.94f && widest > 0f) {
            size = size * (w * 0.94f) / widest;
            tp.setTextSize(size);
        }
        tp.setColor(color);
        tp.setShadowLayer(Math.max(2f, size / 10f), 0f, 0f, color == Color.BLACK ? Color.WHITE : Color.BLACK);
        float lh = size * 1.2f;
        float total = lh * lines.length;
        float y0;
        if (pos == 0) y0 = size * 1.1f;
        else if (pos == 1) y0 = (h - total) / 2f + size;
        else y0 = h - total - size * 0.3f + size;
        for (int i = 0; i < lines.length; i++) {
            c.drawText(lines[i], w / 2f, y0 + i * lh, tp);
        }
        return nb;
    }
}
