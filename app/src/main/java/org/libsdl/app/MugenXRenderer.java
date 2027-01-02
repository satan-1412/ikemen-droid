package org.libsdl.app;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * MugenXRenderer - 高性能 EGL14 + OpenGL ES 2.0 硬件纹理直出渲染器
 * - 独立渲染线程，直接将 MugenXServer 提交的画面通过 GPU 纹理渲染到 SurfaceView
 * - 片段着色器内完成 BGRA/ARGB 零拷贝通道映射，避免 CPU 逐像素重排
 * - 支持 VSync 开关（eglSwapInterval 0/1），配合高刷屏与解除帧率上限实现极低输入延迟
 * - 自动保持画面比例居中缩放，并提供实时 FPS 与帧计数供 Debug HUD 展示
 */
public class MugenXRenderer {

    private static final String TAG = "MugenXRenderer";

    private static final String VERT_SHADER =
            "attribute vec2 aPos;\n" +
            "attribute vec2 aTex;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "  vTex = aTex;\n" +
            "}\n";

    // Android IntBuffer 小端序 0xAARRGGBB 在 GL_RGBA 下读作 (B, G, R, A)，着色器零开销还原为 (R, G, B, 1.0)
    private static final String FRAG_SHADER =
            "precision mediump float;\n" +
            "uniform sampler2D uTex;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  vec4 c = texture2D(uTex, vTex);\n" +
            "  gl_FragColor = vec4(c.b, c.g, c.r, 1.0);\n" +
            "}\n";

    private final boolean mVsyncEnabled;
    private final Object mFrameLock = new Object();
    private final AtomicBoolean mRunning = new AtomicBoolean(false);

    private volatile Surface mPendingSurface = null;
    private volatile int mSurfaceWidth = 1280;
    private volatile int mSurfaceHeight = 720;
    private volatile boolean mSurfaceChanged = false;

    private int[] mPendingPixels = null;
    private ByteBuffer mPendingDirectBuf = null;
    private int mFrameWidth = 0;
    private int mFrameHeight = 0;
    private boolean mFrameDirty = false;

    private volatile int mCurrentFps = 0;
    private volatile long mTotalPresentedFrames = 0;
    private Thread mRenderThread;
    private volatile android.content.Context mAppContext = null;
    private volatile int mTargetFps = 60;

    public MugenXRenderer(boolean vsyncEnabled) {
        this.mVsyncEnabled = vsyncEnabled;
    }

    public void attachContext(android.content.Context ctx) {
        this.mAppContext = (ctx != null) ? ctx.getApplicationContext() : null;
    }

    public void setTargetFps(int fps) {
        this.mTargetFps = fps;
    }

    public int getCurrentFps() {
        return mCurrentFps;
    }

    public long getTotalPresentedFrames() {
        return mTotalPresentedFrames;
    }

    public void onSurfaceAvailable(Surface surface, int width, int height) {
        synchronized (mFrameLock) {
            mPendingSurface = surface;
            mSurfaceWidth = Math.max(1, width);
            mSurfaceHeight = Math.max(1, height);
            mSurfaceChanged = true;
            mFrameLock.notifyAll();
        }
        if (mRunning.compareAndSet(false, true)) {
            mRenderThread = new Thread(new RenderLoop(), "MugenXRenderer");
            mRenderThread.setPriority(Thread.MAX_PRIORITY);
            mRenderThread.start();
        }
    }

    public void onSurfaceSizeChanged(int width, int height) {
        synchronized (mFrameLock) {
            mSurfaceWidth = Math.max(1, width);
            mSurfaceHeight = Math.max(1, height);
            mSurfaceChanged = true;
            mFrameLock.notifyAll();
        }
    }

    public void onSurfaceDestroyed() {
        synchronized (mFrameLock) {
            mPendingSurface = null;
            mSurfaceChanged = true;
            mFrameLock.notifyAll();
        }
    }

    public void submitFrame(int[] pixels, int width, int height) {
        if (pixels == null || width <= 0 || height <= 0) return;
        synchronized (mFrameLock) {
            int need = width * height;
            if (mPendingPixels == null || mPendingPixels.length != need) {
                mPendingPixels = new int[need];
            }
            System.arraycopy(pixels, 0, mPendingPixels, 0, Math.min(need, pixels.length));
            mPendingDirectBuf = null;
            mFrameWidth = width;
            mFrameHeight = height;
            mFrameDirty = true;
            mFrameLock.notifyAll();
        }
    }

    /**
     * 零拷贝直传原生 Xvfb mmap 帧缓冲（BGRX 32-bit，直接由片段着色器完成 RGB 通道映射）
     */
    public void submitDirectBuffer(ByteBuffer directBuf, int width, int height) {
        if (directBuf == null || width <= 0 || height <= 0) return;
        synchronized (mFrameLock) {
            mPendingDirectBuf = directBuf;
            mFrameWidth = width;
            mFrameHeight = height;
            mFrameDirty = true;
            mFrameLock.notifyAll();
        }
    }

    public void shutdown() {
        mRunning.set(false);
        synchronized (mFrameLock) {
            mPendingSurface = null;
            mFrameLock.notifyAll();
        }
        if (mRenderThread != null) {
            try { mRenderThread.join(400L); } catch (InterruptedException ignored) {}
            mRenderThread = null;
        }
    }

    private final class RenderLoop implements Runnable {
        private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
        private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
        private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
        private EGLConfig eglConfig = null;
        private int program = 0;
        private int texId = 0;
        private int texW = 0, texH = 0;
        private IntBuffer uploadBuf = null;
        private FloatBuffer quadBuf = null;

        @Override
        public void run() {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
            } catch (Throwable ignored) {}

            if (!initEgl()) {
                Log.e(TAG, "EGL14 init failed");
                return;
            }

            Object adpfSession = null;
            if (android.os.Build.VERSION.SDK_INT >= 31 && mAppContext != null) {
                try {
                    android.os.PerformanceHintManager phm =
                            (android.os.PerformanceHintManager) mAppContext.getSystemService(android.content.Context.PERFORMANCE_HINT_SERVICE);
                    if (phm != null) {
                        long targetNs = (mTargetFps <= 0) ? 8_333_333L : (1_000_000_000L / Math.max(30, mTargetFps));
                        adpfSession = phm.createHintSession(new int[]{ android.os.Process.myTid() }, targetNs);
                    }
                } catch (Throwable ignored) {}
            }

            long fpsWindowStart = System.nanoTime();
            int fpsCounter = 0;

            try {
                while (mRunning.get()) {
                    Surface surf;
                    int[] pixelsCopy = null;
                    ByteBuffer directBufCopy = null;
                    int fw = 0, fh = 0;
                    int sw, sh;
                    boolean surfDirty;

                    synchronized (mFrameLock) {
                        while (mRunning.get() && !mFrameDirty && !mSurfaceChanged) {
                            try { mFrameLock.wait(250L); } catch (InterruptedException ignored) {}
                        }
                        if (!mRunning.get()) break;
                        surf = mPendingSurface;
                        sw = mSurfaceWidth;
                        sh = mSurfaceHeight;
                        surfDirty = mSurfaceChanged;
                        mSurfaceChanged = false;
                        if (mFrameDirty) {
                            fw = mFrameWidth;
                            fh = mFrameHeight;
                            if (mPendingDirectBuf != null) {
                                directBufCopy = mPendingDirectBuf;
                            } else if (mPendingPixels != null) {
                                pixelsCopy = mPendingPixels;
                            }
                            mFrameDirty = false;
                        }
                    }

                    long workStartNs = System.nanoTime();

                    if (surfDirty) {
                        destroyWindowSurface();
                        if (surf != null && surf.isValid()) {
                            createWindowSurface(surf);
                            if (program == 0) initGlObjects();
                        }
                    }

                    if (eglSurface == EGL14.EGL_NO_SURFACE) continue;

                    if (directBufCopy != null && fw > 0 && fh > 0) {
                        uploadDirectBuffer(directBufCopy, fw, fh);
                    } else if (pixelsCopy != null && fw > 0 && fh > 0) {
                        uploadTexture(pixelsCopy, fw, fh);
                    }

                    if (texW > 0 && texH > 0) {
                        drawQuad(sw, sh, texW, texH);
                        EGL14.eglSwapBuffers(eglDisplay, eglSurface);
                        long now = System.nanoTime();
                        if (adpfSession != null && android.os.Build.VERSION.SDK_INT >= 31) {
                            try {
                                ((android.os.PerformanceHintManager.Session) adpfSession)
                                        .reportActualWorkDuration(Math.max(1L, now - workStartNs));
                            } catch (Throwable ignored) {}
                        }
                        mTotalPresentedFrames++;
                        fpsCounter++;
                        if (now - fpsWindowStart >= 1_000_000_000L) {
                            mCurrentFps = fpsCounter;
                            fpsCounter = 0;
                            fpsWindowStart = now;
                        }
                    }
                }
            } finally {
                if (adpfSession != null && android.os.Build.VERSION.SDK_INT >= 31) {
                    try {
                        ((android.os.PerformanceHintManager.Session) adpfSession).close();
                    } catch (Throwable ignored) {}
                }
                releaseEgl();
            }
        }

        private boolean initEgl() {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false;
            int[] ver = new int[2];
            if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) return false;

            int[] attrib = {
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] num = new int[1];
            if (!EGL14.eglChooseConfig(eglDisplay, attrib, 0, configs, 0, 1, num, 0) || num[0] <= 0) {
                return false;
            }
            eglConfig = configs[0];
            int[] ctxAttrib = { EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE };
            eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttrib, 0);
            return eglContext != EGL14.EGL_NO_CONTEXT;
        }

        private void createWindowSurface(Surface surface) {
            if (android.os.Build.VERSION.SDK_INT >= 30 && surface != null && surface.isValid()) {
                try {
                    float rate = (mTargetFps <= 0) ? 120f : (float) Math.max(60, mTargetFps);
                    surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                } catch (Throwable ignored) {}
            }
            int[] surfAttrib = { EGL14.EGL_NONE };
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, surfAttrib, 0);
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext);
                EGL14.eglSwapInterval(eglDisplay, mVsyncEnabled ? 1 : 0);
            }
        }

        private void destroyWindowSurface() {
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                EGL14.eglDestroySurface(eglDisplay, eglSurface);
                eglSurface = EGL14.EGL_NO_SURFACE;
            }
        }

        private void initGlObjects() {
            int vs = compileShader(GLES20.GL_VERTEX_SHADER, VERT_SHADER);
            int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAG_SHADER);
            program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vs);
            GLES20.glAttachShader(program, fs);
            GLES20.glLinkProgram(program);
            GLES20.glDeleteShader(vs);
            GLES20.glDeleteShader(fs);

            int[] t = new int[1];
            GLES20.glGenTextures(1, t, 0);
            texId = t[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            quadBuf = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        }

        private int compileShader(int type, String src) {
            int s = GLES20.glCreateShader(type);
            GLES20.glShaderSource(s, src);
            GLES20.glCompileShader(s);
            return s;
        }

        private void uploadTexture(int[] pixels, int w, int h) {
            int count = w * h;
            if (uploadBuf == null || uploadBuf.capacity() < count) {
                uploadBuf = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
            }
            uploadBuf.clear();
            uploadBuf.put(pixels, 0, count);
            uploadBuf.position(0);

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
            if (w != texW || h != texH) {
                texW = w;
                texH = h;
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, uploadBuf);
            } else {
                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, uploadBuf);
            }
        }

        private void uploadDirectBuffer(ByteBuffer directBuf, int w, int h) {
            ByteBuffer view = directBuf.duplicate();
            view.position(0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
            if (w != texW || h != texH) {
                texW = w;
                texH = h;
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, view);
            } else {
                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, view);
            }
        }

        private void drawQuad(int sw, int sh, int fw, int fh) {
            GLES20.glViewport(0, 0, sw, sh);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

            // 等比自适应居中（不拉伸变形）
            float sAspect = (float) sw / (float) Math.max(1, sh);
            float fAspect = (float) fw / (float) Math.max(1, fh);
            float sx = 1f, sy = 1f;
            if (sAspect > fAspect) {
                sx = fAspect / sAspect;
            } else {
                sy = sAspect / fAspect;
            }

            float[] verts = {
                -sx, -sy, 0f, 1f,
                 sx, -sy, 1f, 1f,
                -sx,  sy, 0f, 0f,
                 sx,  sy, 1f, 0f
            };
            quadBuf.clear();
            quadBuf.put(verts);
            quadBuf.position(0);

            GLES20.glUseProgram(program);
            int aPos = GLES20.glGetAttribLocation(program, "aPos");
            int aTex = GLES20.glGetAttribLocation(program, "aTex");
            int uTex = GLES20.glGetUniformLocation(program, "uTex");

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
            GLES20.glUniform1i(uTex, 0);

            quadBuf.position(0);
            GLES20.glEnableVertexAttribArray(aPos);
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quadBuf);

            quadBuf.position(2);
            GLES20.glEnableVertexAttribArray(aTex);
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quadBuf);

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(aPos);
            GLES20.glDisableVertexAttribArray(aTex);
        }

        private void releaseEgl() {
            destroyWindowSurface();
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext);
                eglContext = EGL14.EGL_NO_CONTEXT;
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglTerminate(eglDisplay);
                eglDisplay = EGL14.EGL_NO_DISPLAY;
            }
        }
    }
}