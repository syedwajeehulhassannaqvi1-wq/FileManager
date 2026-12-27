package com.wajeeh.filemanager;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.Bundle;
import android.view.Surface;

import com.wajeeh.fmedit.MediaTranscoder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Makes an MP4 video that shows the pictures one after the other while the sound plays. */
final class SlideVideoMaker {

    interface Progress {
        void onProgress(int percent);
    }

    private static final long FRAME_US = 200000L;   // 5 frames a second is enough for still pictures

    private final Context ctx;
    private final AtomicBoolean cancel;
    private final Progress progress;

    private MediaCodec enc;
    private Surface input;
    private MediaMuxer mux;
    private MediaExtractor audio;
    private MediaFormat audioFormat;
    private int videoTrack = -1, audioTrack = -1;
    private boolean started;
    private long audioFirst;
    private ByteBuffer audioBuffer;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface surface = EGL14.EGL_NO_SURFACE;

    SlideVideoMaker(Context ctx, AtomicBoolean cancel, Progress progress) {
        this.ctx = ctx;
        this.cancel = cancel;
        this.progress = progress;
    }

    private void check() throws MediaTranscoder.CancelledException {
        if (cancel.get()) throw new MediaTranscoder.CancelledException();
    }

    private final MediaTranscoder.Progress converting = new MediaTranscoder.Progress() {
        @Override public void onProgress(int p) {
            progress.onProgress(p * 30 / 100);
        }
    };

    /** Call from a background thread. width and height: size of the new picture. */
    void make(List<Uri> pictures, Uri sound, int width, int height, File out) throws Exception {
        File temp = null;
        boolean ok = false;
        try {
            // a missing or damaged picture is reported at once, not after minutes of work
            for (int i = 0; i < pictures.size(); i++) {
                check();
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                try {
                    decode(pictures.get(i), o);
                } catch (IOException | SecurityException e) {
                    Logger.log("Slide video: picture cannot be opened", e);
                }
                if (o.outWidth <= 0) {
                    throw new IOException("Picture " + (i + 1) + " cannot be read. Remove it and try again");
                }
            }
            MediaFormat f = openAudio(sound);
            if (!"audio/mp4a-latm".equals(f.getString(MediaFormat.KEY_MIME))) {
                // MP4 cannot hold this kind of sound as it is: save it once as high quality AAC
                temp = new File(ctx.getCacheDir(), "slide_audio_" + System.currentTimeMillis() + ".m4a");
                MediaTranscoder.Job job = new MediaTranscoder.Job();
                job.video = false;
                job.audio = true;
                int rate = f.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? f.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 0;
                int ch = f.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
                if (rate >= 32000) job.audioBitrate = ch == 1 ? 160000 : 256000;
                job.clips.add(new MediaTranscoder.Clip(sound, 0, -1));
                audio.release();
                audio = null;
                try {
                    MediaTranscoder.run(ctx, job, temp, cancel, converting);
                } catch (MediaTranscoder.CancelledException e) {
                    throw e;
                } catch (Exception e) {
                    Logger.log("Slide video: high bitrate failed, using the automatic one", e);
                    job.audioBitrate = 0;
                    MediaTranscoder.run(ctx, job, temp, cancel, converting);
                }
                openAudio(Uri.fromFile(temp));
                videoFrom = 30;
            }
            long length = audioLength();
            if (length <= 0) throw new IOException("The length of this audio cannot be read");
            encode(pictures, width, height, length, out);
            ok = true;
        } finally {
            release();
            if (temp != null) temp.delete();
            if (!ok) out.delete();
        }
    }

    private MediaFormat openAudio(Uri u) throws IOException {
        if (audio != null) audio.release();
        audio = new MediaExtractor();
        audio.setDataSource(ctx, u, null);
        for (int i = 0; i < audio.getTrackCount(); i++) {
            MediaFormat f = audio.getTrackFormat(i);
            String m = f.getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith("audio/")) {
                audio.selectTrack(i);
                audioFormat = f;
                return f;
            }
        }
        throw new IOException("This file has no sound");
    }

    private long audioLength() {
        long first = audio.getSampleTime(), last = first, gap = 23000;
        long t;
        while ((t = audio.getSampleTime()) != -1 && !cancel.get()) {
            if (t > last) gap = t - last;
            last = Math.max(last, t);
            if (!audio.advance()) break;
        }
        audio.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        audioFirst = first;
        return first == -1 ? 0 : last - first + gap;
    }

    private void openEncoder(int width, int height) throws IOException {
        Exception last = null;
        // the chosen size, then the same rounded to 16, then two thirds, then half
        int[][] tries = {{width, height}, {width / 16 * 16, height / 16 * 16},
                {width * 2 / 3 / 16 * 16, height * 2 / 3 / 16 * 16}, {width / 32 * 16, height / 32 * 16}};
        for (int[] size : tries) {
            int w = size[0];
            int h = size[1];
            try {
                MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
                f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                f.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(1500000, w * h * 3));
                f.setInteger(MediaFormat.KEY_FRAME_RATE, 5);
                f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
                enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                input = enc.createInputSurface();
                enc.start();
                setupGl(w, h);
                return;
            } catch (Exception e) {
                last = e;
                Logger.log("Slide video: size " + w + "x" + h + " refused", e);
                releaseEncoder();
            }
        }
        throw new IOException("This phone cannot make the video" + (last == null ? "" : ": " + last.getMessage()));
    }

    private int outW, outH;
    private FloatBuffer quad;   // OpenGL keeps reading from it, so it must stay alive
    private int videoFrom = 0;  // progress already used for converting the sound

    private void setupGl(int w, int h) {
        outW = w;
        outH = h;
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        if (!EGL14.eglInitialize(display, v, 0, v, 1)) throw new RuntimeException("EGL cannot start");
        int[] attribs = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, 0x3142 /* recordable */, 1, EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] n = new int[1];
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, n, 0) || n[0] < 1) {
            throw new RuntimeException("No EGL configuration");
        }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        surface = EGL14.eglCreateWindowSurface(display, configs[0], input, new int[]{EGL14.EGL_NONE}, 0);
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) throw new RuntimeException("EGL failed");

        int program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER,
                "attribute vec2 p; attribute vec2 t; varying vec2 v; void main(){gl_Position=vec4(p,0.0,1.0); v=t;}"));
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER,
                "precision mediump float; varying vec2 v; uniform sampler2D s; "
                        + "void main(){gl_FragColor=texture2D(s,v);}"));
        GLES20.glLinkProgram(program);
        GLES20.glUseProgram(program);
        quad = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(new float[]{-1, -1, 0, 1, 1, -1, 1, 1, -1, 1, 0, 0, 1, 1, 1, 0});
        int p = GLES20.glGetAttribLocation(program, "p");
        int t = GLES20.glGetAttribLocation(program, "t");
        quad.position(0);
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(p);
        quad.position(2);
        GLES20.glVertexAttribPointer(t, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(t);
        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glViewport(0, 0, w, h);
    }

    private static int shader(int type, String code) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, code);
        GLES20.glCompileShader(s);
        return s;
    }

    /** The whole picture, upright, in the middle of a black frame: nothing is cut off. */
    private Bitmap frame(Uri u, int number) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        decode(u, o);
        if (o.outWidth <= 0) throw new IOException("Picture " + number + " cannot be read");
        int big = Math.max(outW, outH);
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= big) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        Bitmap src = decode(u, o);
        if (src == null) throw new IOException("Picture " + number + " cannot be read");
        Matrix m = new Matrix();
        int orientation = 1;
        try (InputStream in = ctx.getContentResolver().openInputStream(u)) {
            orientation = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
        } catch (Throwable ignored) {
            // no camera information: shown as it is
        }
        if (orientation == 2) m.postScale(-1, 1);
        else if (orientation == 3) m.postRotate(180);
        else if (orientation == 4) m.postScale(1, -1);
        else if (orientation == 5) { m.postRotate(90); m.postScale(-1, 1); }
        else if (orientation == 6) m.postRotate(90);
        else if (orientation == 7) { m.postRotate(270); m.postScale(-1, 1); }
        else if (orientation == 8) m.postRotate(270);
        RectF r = new RectF(0, 0, src.getWidth(), src.getHeight());
        m.mapRect(r);
        m.postTranslate(-r.left, -r.top);
        float scale = Math.min(outW / r.width(), outH / r.height());
        m.postScale(scale, scale);
        m.postTranslate((outW - r.width() * scale) / 2, (outH - r.height() * scale) / 2);
        Bitmap b = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.BLACK);
        c.drawBitmap(src, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        src.recycle();
        return b;
    }

    private Bitmap decode(Uri u, BitmapFactory.Options o) throws IOException {
        InputStream in = ctx.getContentResolver().openInputStream(u);
        if (in == null) throw new IOException("A picture cannot be opened");
        try {
            return BitmapFactory.decodeStream(in, null, o);
        } finally {
            in.close();
        }
    }

    private void encode(List<Uri> pictures, int width, int height, long length, File out) throws Exception {
        openEncoder(width, height);
        audioBuffer = ByteBuffer.allocate(Math.max(1 << 18,
                audioFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)
                        ? audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) : 0));
        mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        long[] starts = SplitPlan.slideStarts(length, pictures.size());
        int lastPct = -1;
        for (int i = 0; i < pictures.size(); i++) {
            check();
            Bitmap b = frame(pictures.get(i), i + 1);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
            b.recycle();
            Bundle key = new Bundle();
            key.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            enc.setParameters(key);   // every new picture starts clean
            for (long t = starts[i]; t < starts[i + 1]; t += FRAME_US) {
                check();
                drain(false);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                EGLExt.eglPresentationTimeANDROID(display, surface, t * 1000L);
                if (!EGL14.eglSwapBuffers(display, surface)) throw new IOException("Drawing failed");
                int pct = (int) Math.min(99, videoFrom + t * (100 - videoFrom) / length);
                if (pct != lastPct) {
                    lastPct = pct;
                    progress.onProgress(pct);
                }
            }
        }
        enc.signalEndOfInputStream();
        drain(true);
        if (!started) throw new IOException("The video could not be made");
        writeAudio(Long.MAX_VALUE);
        MediaCodec.BufferInfo end = new MediaCodec.BufferInfo();
        end.set(0, 0, length, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        mux.writeSampleData(videoTrack, ByteBuffer.allocate(1), end);   // the last frame lasts to the end
        mux.stop();
        started = false;
        progress.onProgress(100);
    }

    private void drain(boolean toEnd) throws Exception {
        long patience = System.currentTimeMillis() + 15000;
        while (true) {
            int i = enc.dequeueOutputBuffer(info, toEnd ? 10000 : 0);
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                videoTrack = mux.addTrack(enc.getOutputFormat());
                audioTrack = mux.addTrack(audioFormat);
                mux.start();
                started = true;
            } else if (i >= 0) {
                boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                if (!config && info.size > 0 && started) {
                    ByteBuffer ob = enc.getOutputBuffer(i);
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    long time = info.presentationTimeUs;
                    info.flags &= ~MediaCodec.BUFFER_FLAG_END_OF_STREAM;
                    mux.writeSampleData(videoTrack, ob, info);
                    writeAudio(time);
                }
                enc.releaseOutputBuffer(i, false);
                if (eos) return;
                patience = System.currentTimeMillis() + 15000;
            } else if (i == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!toEnd) return;
                check();
                if (System.currentTimeMillis() > patience) throw new IOException("The video encoder stopped answering");
            }
        }
    }

    private void writeAudio(long upToUs) {
        long t;
        while ((t = audio.getSampleTime()) != -1 && t - audioFirst <= upToUs) {
            audioBuffer.clear();
            int n = audio.readSampleData(audioBuffer, 0);
            if (n < 0) return;
            MediaCodec.BufferInfo a = new MediaCodec.BufferInfo();
            a.set(0, n, t - audioFirst, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            mux.writeSampleData(audioTrack, audioBuffer, a);
            audio.advance();
        }
    }

    private void releaseEncoder() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface);
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
            EGL14.eglReleaseThread();
            EGL14.eglTerminate(display);
        }
        display = EGL14.EGL_NO_DISPLAY;
        surface = EGL14.EGL_NO_SURFACE;
        context = EGL14.EGL_NO_CONTEXT;
        if (enc != null) {
            try {
                enc.stop();
            } catch (Throwable ignored) {
                // never started
            }
            enc.release();
            enc = null;
        }
        if (input != null) {
            input.release();
            input = null;
        }
    }

    private void release() {
        releaseEncoder();
        if (mux != null) {
            try {
                if (started) mux.stop();
            } catch (Throwable ignored) {
                // unfinished file, it is deleted
            }
            mux.release();
            mux = null;
        }
        if (audio != null) {
            audio.release();
            audio = null;
        }
    }
}
