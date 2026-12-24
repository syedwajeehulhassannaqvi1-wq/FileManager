package com.wajeeh.fmplayer;

/** Sound conversion for the editor: number of channels and sample rate (16 bit interleaved samples). */
public final class FmAudioConvert {

    private FmAudioConvert() {
    }

    /**
     * Changes the number of channels. Supported: any number to 1 or 2 channels (more than 2 are mixed down like in FmPcm).
     * Returns the number of frames (the same as the input). dst must have room for frames * outCh samples.
     */
    public static int channels(short[] src, int srcOff, int frames, int srcCh, int outCh, short[] dst, int dstOff) {
        if (srcCh == outCh) {
            System.arraycopy(src, srcOff, dst, dstOff, frames * outCh);
            return frames;
        }
        if (outCh == 2) {
            if (srcCh == 1) {
                for (int i = 0; i < frames; i++) {
                    short v = src[srcOff + i];
                    dst[dstOff + 2 * i] = v;
                    dst[dstOff + 2 * i + 1] = v;
                }
            } else {
                FmPcm.downmixToStereo(src, srcOff, frames, srcCh, dst, dstOff);
            }
            return frames;
        }
        // outCh == 1
        if (srcCh == 2) {
            for (int i = 0; i < frames; i++) {
                dst[dstOff + i] = (short) ((src[srcOff + 2 * i] + src[srcOff + 2 * i + 1]) / 2);
            }
        } else {
            short[] st = new short[frames * 2];
            FmPcm.downmixToStereo(src, srcOff, frames, srcCh, st, 0);
            for (int i = 0; i < frames; i++) dst[dstOff + i] = (short) ((st[2 * i] + st[2 * i + 1]) / 2);
        }
        return frames;
    }
}
