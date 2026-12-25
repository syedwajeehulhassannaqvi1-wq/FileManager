package com.wajeeh.fmedit;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * Takes the pictures that the video decoder makes and draws them (in the size of the new video) on the input surface of
 * the video encoder. This is how the picture is made smaller. Uses only Android's own EGL and OpenGL ES 2 classes.
 * Must be created, used and released on one thread.
 */
final class GlBridge {

    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    private static final String VERTEX =
            "uniform mat4 uSTMatrix;\n"
                    + "attribute vec4 aPosition;\n"
                    + "attribute vec4 aTexCoord;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "void main() {\n"
                    + "  gl_Position = aPosition;\n"
                    + "  vTexCoord = (uSTMatrix * aTexCoord).xy;\n"
                    + "}\n";

    private static final String FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n"
                    + "precision mediump float;\n"
                    + "varying vec2 vTexCoord;\n"
                    + "uniform samplerExternalOES sTexture;\n"
                    + "void main() {\n"
                    + "  gl_FragColor = texture2D(sTexture, vTexCoord);\n"
                    + "}\n";

    // x, y, u, v for a triangle strip that covers the whole output
    private static final float[] QUAD = {
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f};

    private final int width, height;
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private int program = 0, texId = 0;
    private int aPosition, aTexCoord, uMatrix;
    private SurfaceTexture texture;
    private Surface decoderSurface;
    private HandlerThread callbackThread;
    private final FloatBuffer quad;
    private final float[] matrix = new float[16];
    private final Object lock = new Object();
    private boolean frameAvailable = false;

    GlBridge(Surface encoderInput, int width, int height) {
        this.width = width;
        this.height = height;
        quad = ByteBuffer.allocateDirect(QUAD.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(QUAD).position(0);
        try {
            setupEgl(encoderInput);
            setupGl();
        } catch (RuntimeException e) {
            release();
            throw e;
        }
    }

    Surface getDecoderSurface() {
        return decoderSurface;
    }

    private void setupEgl(Surface encoderInput) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display == EGL14.EGL_NO_DISPLAY) throw new RuntimeException("No EGL display");
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw new RuntimeException("EGL cannot start");
        int[] attribs = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] num = new int[1];
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) || num[0] < 1) {
            throw new RuntimeException("No EGL configuration for video");
        }
        int[] ctxAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
        if (context == EGL14.EGL_NO_CONTEXT) throw new RuntimeException("EGL context failed");
        int[] surfAttribs = {EGL14.EGL_NONE};
        eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], encoderInput, surfAttribs, 0);
        if (eglSurface == EGL14.EGL_NO_SURFACE) throw new RuntimeException("EGL surface failed");
        if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) throw new RuntimeException("EGL makeCurrent failed");
    }

    private static int compile(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(s);
            GLES20.glDeleteShader(s);
            throw new RuntimeException("Shader error: " + log);
        }
        return s;
    }

    private void setupGl() {
        int vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX);
        int fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT);
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException("Shader link error: " + GLES20.glGetProgramInfoLog(program));
        aPosition = GLES20.glGetAttribLocation(program, "aPosition");
        aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord");
        uMatrix = GLES20.glGetUniformLocation(program, "uSTMatrix");

        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        texId = tex[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        callbackThread = new HandlerThread("FmEdit-gl");
        callbackThread.start();
        texture = new SurfaceTexture(texId);
        texture.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            @Override public void onFrameAvailable(SurfaceTexture st) {
                synchronized (lock) {
                    frameAvailable = true;
                    lock.notifyAll();
                }
            }
        }, new Handler(callbackThread.getLooper()));
        decoderSurface = new Surface(texture);
    }

    /** Waits until the decoder has delivered the picture that was just released to the surface. */
    void awaitFrame(long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (!frameAvailable) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) throw new RuntimeException("The decoder did not deliver a picture");
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("Interrupted");
                }
            }
            frameAvailable = false;
        }
    }

    /**
     * How the next pictures are drawn. corners: source position of the bottom left, bottom right, top left and top
     * right corner (x, y each). scaleX, scaleY: part of the output that is covered; the rest is black.
     */
    void setLayout(float[] corners, float scaleX, float scaleY) {
        for (int i = 0; i < 4; i++) {
            quad.put(i * 4, (i & 1) == 0 ? -scaleX : scaleX);
            quad.put(i * 4 + 1, (i & 2) == 0 ? -scaleY : scaleY);
            quad.put(i * 4 + 2, corners[i * 2]);
            quad.put(i * 4 + 3, corners[i * 2 + 1]);
        }
    }

    /** Draws the newest picture on the encoder surface. ptsNs: its time in the new video, in nanoseconds. */
    void draw(long ptsNs) {
        texture.updateTexImage();
        texture.getTransformMatrix(matrix);
        GLES20.glViewport(0, 0, width, height);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glUniformMatrix4fv(uMatrix, 1, false, matrix, 0);
        quad.position(0);
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(aPosition);
        quad.position(2);
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(aTexCoord);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(aPosition);
        GLES20.glDisableVertexAttribArray(aTexCoord);
        EGLExt.eglPresentationTimeANDROID(display, eglSurface, ptsNs);
        if (!EGL14.eglSwapBuffers(display, eglSurface)) throw new RuntimeException("EGL swap failed");
    }

    void release() {
        try {
            if (decoderSurface != null) decoderSurface.release();
        } catch (Throwable ignored) {
            // already released
        }
        try {
            if (texture != null) texture.release();
        } catch (Throwable ignored) {
            // already released
        }
        decoderSurface = null;
        texture = null;
        if (callbackThread != null) {
            callbackThread.quitSafely();
            callbackThread = null;
        }
        if (display != EGL14.EGL_NO_DISPLAY) {
            try {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface);
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
                EGL14.eglReleaseThread();
                EGL14.eglTerminate(display);
            } catch (Throwable ignored) {
                // nothing more to do
            }
        }
        display = EGL14.EGL_NO_DISPLAY;
        context = EGL14.EGL_NO_CONTEXT;
        eglSurface = EGL14.EGL_NO_SURFACE;
    }
}
