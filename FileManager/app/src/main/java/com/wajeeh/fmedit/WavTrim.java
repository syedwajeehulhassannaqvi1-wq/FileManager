package com.wajeeh.fmedit;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import com.wajeeh.fmplayer.FmPcm;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Trims sound to an exact WAV file: the whole file is decoded from the start and the samples are counted,
 * so no time is estimated and nothing is encoded again.
 */
public final class WavTrim {
    private WavTrim() {
    }

    public static void run(Context ctx, Uri uri, List<long[]> parts, File out, AtomicBoolean cancel,
                           MediaTranscoder.Progress progress) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        RandomAccessFile file = null;
        try {
            ex.setDataSource(ctx, uri, null);
            MediaFormat in = null;
            for (int i = 0; i < ex.getTrackCount() && in == null; i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    in = f;
                    ex.selectTrack(i);
                }
            }
            if (in == null) throw new IOException("There is no sound in this file");
            long lengthUs = in.containsKey(MediaFormat.KEY_DURATION) ? in.getLong(MediaFormat.KEY_DURATION) : 0;
            dec = MediaCodec.createDecoderByType(in.getString(MediaFormat.KEY_MIME));
            dec.configure(in, null, null, 0);
            dec.start();
            file = new RandomAccessFile(out, "rw");
            file.setLength(0);
            file.write(new byte[44]);

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            PcmCutter cutter = null;
            MediaFormat fmt = null;
            int rate = 0, channels = 0, encoding = FmPcm.ENC_16BIT, percent = -1;
            long written = 0, last = System.currentTimeMillis();
            boolean inputDone = false;
            while (true) {
                if (cancel.get()) throw new MediaTranscoder.CancelledException();
                if (!inputDone) {
                    int i = dec.dequeueInputBuffer(0);
                    if (i >= 0) {
                        int n = ex.readSampleData(dec.getInputBuffer(i), 0);
                        if (n < 0) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            dec.queueInputBuffer(i, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                        last = System.currentTimeMillis();
                    }
                }
                int o = dec.dequeueOutputBuffer(info, 5000);
                if (o < 0) {
                    if (System.currentTimeMillis() - last > 60000) throw new IOException("The decoder stopped answering");
                    continue;
                }
                last = System.currentTimeMillis();
                if (info.size > 0) {
                    if (cutter == null) {
                        fmt = dec.getOutputFormat();
                        rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                        if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            encoding = fmt.getInteger(MediaFormat.KEY_PCM_ENCODING);
                        }
                        cutter = new PcmCutter(parts, rate, Math.max(0, info.presentationTimeUs) * rate / 1000000L);
                    }
                    byte[] raw = new byte[info.size];
                    ByteBuffer ob = dec.getOutputBuffer(o);
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    ob.get(raw);
                    short[] s = new short[info.size / FmPcm.bytesPerSample(encoding)];
                    FmPcm.toShorts(raw, 0, info.size, encoding, s, 0);
                    final ByteBuffer pcm = ByteBuffer.allocate(s.length * 2).order(ByteOrder.LITTLE_ENDIAN);
                    pcm.asShortBuffer().put(s);
                    final RandomAccessFile to = file;
                    final int frameBytes = channels * 2;
                    final long[] added = {0};
                    cutter.block(s.length / channels, new PcmCutter.Sink() {
                        @Override public void keep(int from, int frames) throws IOException {
                            to.write(pcm.array(), from * frameBytes, frames * frameBytes);
                            added[0] += (long) frames * frameBytes;
                        }
                    });
                    written += added[0];
                    if (written > 0xFFFF0000L) throw new IOException("Too long for a WAV file. Choose M4A");
                    if (lengthUs > 0) {
                        int p = (int) Math.min(99, info.presentationTimeUs * 100 / lengthUs);
                        if (p != percent) progress.onProgress(percent = p);
                    }
                }
                boolean end = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                dec.releaseOutputBuffer(o, false);
                if (end || (cutter != null && cutter.finished())) break;
            }
            if (written == 0) throw new IOException("Nothing could be saved");
            file.seek(0);
            file.write(PcmCutter.wavHeader(rate, channels, written));
        } finally {
            if (file != null) file.close();
            if (dec != null) dec.release();
            ex.release();
        }
    }
}
