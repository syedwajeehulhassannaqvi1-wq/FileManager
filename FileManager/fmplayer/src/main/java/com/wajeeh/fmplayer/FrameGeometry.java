package com.wajeeh.fmplayer;

/**
 * Where every corner of the new picture comes from when a video is turned, mirrored, cut to a new shape or put on a
 * picture of another size. No Android classes. Coordinates go from 0 to 1 and start at the bottom left (as in OpenGL).
 */
public final class FrameGeometry {

    private FrameGeometry() {
    }

    /** Size after turning by quarter turns (degrees are a multiple of 90). */
    public static int[] turnedSize(int w, int h, int degrees) {
        return norm(degrees) % 180 == 0 ? new int[]{w, h} : new int[]{h, w};
    }

    /** Biggest even size with the shape aspect (width / height) inside w x h. aspect 0 keeps the shape. */
    public static int[] croppedSize(int w, int h, float aspect) {
        if (aspect <= 0f) return new int[]{w, h};
        int cw = w, ch = h;
        if (w > h * (double) aspect) cw = (int) Math.round(h * (double) aspect);
        else ch = (int) Math.round(w / (double) aspect);
        return new int[]{Math.max(2, cw & ~1), Math.max(2, ch & ~1)};
    }

    /**
     * Source position of the four output corners, in the order bottom left, bottom right, top left, top right
     * (x, y for each).
     *
     * @param w       width of the decoded picture
     * @param h       height of the decoded picture
     * @param degrees total clockwise turn from the decoded picture to the new one
     * @param mirrorH swap left and right (after the turn)
     * @param mirrorV swap top and bottom (after the turn)
     * @param aspect  shape of the part that is kept from the middle, 0 = all
     */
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

    /**
     * How much of the new picture (width, height; 1 = all of it) a picture of size w x h covers when it is fitted
     * inside without changing its shape. The rest stays black. A difference of less than 1.5 percent is filled.
     */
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
