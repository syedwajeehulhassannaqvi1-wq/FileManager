package com.wajeeh.fmplayer;

/** Small tools for PCM sound: any sample type to 16 bit, and surround sound down to stereo. */
public final class FmPcm {

    private FmPcm() {
    }

    // the same numbers as android.media.AudioFormat.ENCODING_PCM_*
    public static final int ENC_16BIT = 2;
    public static final int ENC_8BIT = 3;
    public static final int ENC_FLOAT = 4;
    public static final int ENC_24BIT_PACKED = 21;
    public static final int ENC_32BIT = 22;

    public static int bytesPerSample(int encoding) {
        switch (encoding) {
            case ENC_8BIT: return 1;
            case ENC_24BIT_PACKED: return 3;
            case ENC_FLOAT:
            case ENC_32BIT: return 4;
            default: return 2;
        }
    }

    /** Little endian bytes to 16 bit samples. Returns the number of samples written to dst. */
    public static int toShorts(byte[] src, int off, int len, int encoding, short[] dst, int dstOff) {
        int bps = bytesPerSample(encoding);
        int n = len / bps;
        switch (encoding) {
            case ENC_8BIT:
                for (int i = 0; i < n; i++) dst[dstOff + i] = (short) (((src[off + i] & 0xFF) - 128) << 8);
                break;
            case ENC_FLOAT:
                for (int i = 0; i < n; i++) {
                    int p = off + i * 4;
                    int bits = (src[p] & 0xFF) | ((src[p + 1] & 0xFF) << 8) | ((src[p + 2] & 0xFF) << 16)
                            | ((src[p + 3] & 0xFF) << 24);
                    float f = Float.intBitsToFloat(bits);
                    long v = Math.round(f * 32768.0f);
                    if (v > 32767) v = 32767;
                    else if (v < -32768) v = -32768;
                    dst[dstOff + i] = (short) v;
                }
                break;
            case ENC_24BIT_PACKED:
                for (int i = 0; i < n; i++) {
                    int p = off + i * 3;
                    dst[dstOff + i] = (short) ((src[p + 1] & 0xFF) | (src[p + 2] << 8));   // the top 16 of 24 bits
                }
                break;
            case ENC_32BIT:
                for (int i = 0; i < n; i++) {
                    int p = off + i * 4;
                    dst[dstOff + i] = (short) ((src[p + 2] & 0xFF) | (src[p + 3] << 8));   // the top 16 of 32 bits
                }
                break;
            default:
                for (int i = 0; i < n; i++) {
                    int p = off + i * 2;
                    dst[dstOff + i] = (short) ((src[p] & 0xFF) | (src[p + 1] << 8));
                }
                break;
        }
        return n;
    }

    private static final float C = 0.7071f;

    /**
     * Mixes 3 to 8 channels (standard order: front left, front right, centre, low frequency, back / side ...)
     * down to 2. The low frequency channel is dropped like most players do.
     */
    public static void downmixToStereo(short[] src, int srcOff, int frames, int channels, short[] dst, int dstOff) {
        final float g = 1f / (1f + C);
        for (int f = 0; f < frames; f++) {
            int p = srcOff + f * channels;
            float l = src[p], r = src[p + 1];
            switch (channels) {
                case 3:
                    l += C * src[p + 2];
                    r += C * src[p + 2];
                    break;
                case 4:
                    l += C * src[p + 2];
                    r += C * src[p + 3];
                    break;
                case 5:
                    l += C * src[p + 2] + C * src[p + 3];
                    r += C * src[p + 2] + C * src[p + 4];
                    break;
                case 6:
                    l += C * src[p + 2] + C * src[p + 4];
                    r += C * src[p + 2] + C * src[p + 5];
                    break;
                case 7:
                    l += C * src[p + 2] + C * src[p + 5] + 0.5f * C * src[p + 4];
                    r += C * src[p + 2] + C * src[p + 6] + 0.5f * C * src[p + 4];
                    break;
                default:   // 8: L R C LFE BL BR SL SR
                    l += C * src[p + 2] + C * src[p + 4] + C * src[p + 6];
                    r += C * src[p + 2] + C * src[p + 5] + C * src[p + 7];
                    break;
            }
            long lv = Math.round(l * g), rv = Math.round(r * g);
            if (lv > 32767) lv = 32767;
            else if (lv < -32768) lv = -32768;
            if (rv > 32767) rv = 32767;
            else if (rv < -32768) rv = -32768;
            dst[dstOff + f * 2] = (short) lv;
            dst[dstOff + f * 2 + 1] = (short) rv;
        }
    }
}
