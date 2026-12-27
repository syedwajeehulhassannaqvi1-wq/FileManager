package com.wajeeh.fmplayer;

import java.util.Arrays;

public final class GeometryTests {
    private static int checks = 0;

    private static void is(float[] got, float... want) {
        checks++;
        for (int i = 0; i < want.length; i++) {
            if (Math.abs(got[i] - want[i]) > 0.001f) {
                throw new AssertionError("got " + Arrays.toString(got) + " want " + Arrays.toString(want));
            }
        }
    }

    private static void is(int[] got, int... want) {
        checks++;
        if (!Arrays.equals(got, want)) throw new AssertionError("got " + Arrays.toString(got));
    }

    public static void main(String[] args) {
        // corners: bottom left, bottom right, top left, top right
        is(FrameGeometry.sourceCorners(100, 50, 0, false, false, 0), 0, 0, 1, 0, 0, 1, 1, 1);
        // turned right: the new top left corner shows the old bottom left corner
        is(FrameGeometry.sourceCorners(100, 50, 90, false, false, 0), 1, 0, 1, 1, 0, 0, 0, 1);
        is(FrameGeometry.sourceCorners(100, 50, 180, false, false, 0), 1, 1, 0, 1, 1, 0, 0, 0);
        is(FrameGeometry.sourceCorners(100, 50, 270, false, false, 0), 0, 1, 0, 0, 1, 1, 1, 0);
        is(FrameGeometry.sourceCorners(100, 50, 0, true, false, 0), 1, 0, 0, 0, 1, 1, 0, 1);
        is(FrameGeometry.sourceCorners(100, 50, 0, false, true, 0), 0, 1, 1, 1, 0, 0, 1, 0);
        // square out of a wide picture keeps the middle half
        is(FrameGeometry.sourceCorners(100, 50, 0, false, false, 1f), .25f, 0, .75f, 0, .25f, 1, .75f, 1);
        is(FrameGeometry.turnedSize(1920, 1080, 90), 1080, 1920);
        is(FrameGeometry.turnedSize(1920, 1080, -180), 1920, 1080);
        is(FrameGeometry.croppedSize(1920, 1080, 1f), 1080, 1080);
        is(FrameGeometry.croppedSize(1920, 1080, 9f / 16f), 608, 1080);
        is(FrameGeometry.croppedSize(1080, 1920, 16f / 9f), 1080, 606);
        is(FrameGeometry.fit(1280, 720, 1280, 720), 1, 1);
        is(FrameGeometry.fit(720, 1280, 1280, 720), 0.3164f, 1);
        is(FrameGeometry.fit(1280, 720, 720, 1280), 1, 0.3164f);
        is(new float[]{EditMath.cappedBitrate(2500000, 900000)}, 900000);
        is(new float[]{EditMath.cappedBitrate(600000, 0)}, 600000);
        is(new float[]{EditMath.silenceFrames(2000000, 48000, 48000)}, 48000);
        is(new float[]{EditMath.silenceFrames(1000000, 50000, 48000)}, 0);
        is(new float[]{EditMath.bytesNeeded(0, 1000000)}, 0);
        is(new float[]{EditMath.bytesNeeded(8000000, 10000000)}, (long) 11000000 + 10485760);
        System.out.println("Geometry: " + checks + " checks passed");
    }
}
