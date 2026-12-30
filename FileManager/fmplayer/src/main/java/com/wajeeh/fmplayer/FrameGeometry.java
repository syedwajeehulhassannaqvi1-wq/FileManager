package com.wajeeh.fmplayer;

public final class FrameGeometry {
    private FrameGeometry() {
    }

    public static int[] turnedSize(int w, int h, int degrees) {
        return norm(degrees) % 180 == 0 ? new int[]{w, h} : new int[]{h, w};
    }

    public static int[] croppedSize(int w, int h, float aspect) {
        if (aspect <= 0f) return new int[]{w, h};
        int cw = w, ch = h;
        if (w > h * (double) aspect) cw = (int) Math.round(h * (double) aspect);
        else ch = (int) Math.round(w / (double) aspect);
        return new int[]{Math.max(2, cw & ~1), Math.max(2, ch & ~1)};
    }

    public static float[] sourceCorners(int w, int h, int degrees, boolean mirrorH, boolean mirrorV, float aspect) {
        int[] turned = turnedSize(w, h, degrees);
        int[] kept = croppedSize(turned[0], turned[1], aspect);
        float halfX = 0.5f * kept[0] / turned[0];
        float halfY = 0.5f * kept[1] / turned[1];
        float[] r = new float[8];
        for (int i = 0; i < 4; i++) {
            float s = 0.5f + ((i & 1) == 0 ? -halfX : halfX);
            float t = 0.5f + ((i & 2) == 0 ? -halfY : halfY);
            if (mirrorH) s = 1f - s;
            if (mirrorV) t = 1f - t;
            float a = s, b = t;
            switch (norm(degrees)) {
                case 90:
                    a = 1f - t;
                    b = s;
                    break;
                case 180:
                    a = 1f - s;
                    b = 1f - t;
                    break;
                case 270:
                    a = t;
                    b = 1f - s;
                    break;
                default:
                    break;
            }
            r[i * 2] = a;
            r[i * 2 + 1] = b;
        }
        return r;
    }

    public static float[] fit(int w, int h, int canvasW, int canvasH) {
        double sx = 1, sy = 1;
        double ratio = (w / (double) h) / (canvasW / (double) canvasH);
        if (ratio > 1.015) sy = 1 / ratio;
        else if (ratio < 1 / 1.015) sx = ratio;
        return new float[]{(float) sx, (float) sy};
    }

    private static int norm(int degrees) {
        return ((degrees % 360) + 360) % 360;
    }
}
