package com.wajeeh.fmedit;

public final class SoundDelay {
    private SoundDelay() {
    }

    public static int rate(MediaTranscoder.Job job) {
        return job.madeSoundRate;
    }

    public static int of(String encoder, int rate, int channels, int bitrate) {
        if (encoder == null) return -1;
        MediaTranscoder.Job job = new MediaTranscoder.Job();
        job.madeSoundEncoder = encoder;
        job.madeSoundRate = rate;
        job.madeSoundChannels = channels;
        job.madeSoundBitrate = bitrate;
        return AacDelay.of(job);
    }
}
