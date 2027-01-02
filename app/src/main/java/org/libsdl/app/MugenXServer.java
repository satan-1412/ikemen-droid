package org.libsdl.app;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * MugenXServer - 专为 Wine (winex11.drv) + MUGEN 裁剪的内置零依赖 X11 R6 服务端
 * - 基于 TCP 127.0.0.1:(6000 + displayNum) 监听，完美避开 Android Unix Socket / SELinux 权限限制
 * - 支持 BIG-REQUESTS 扩展（单包直传整帧 ZPixmap，1280x720 60+ FPS 无分片开销）
 * - 支持完整核心窗口/属性/Atom/GC/Pixmap/PutImage/CopyArea/键盘映射协议
 * - 支持实时 X11 KeyPress / KeyRelease 事件注入，直接对接 DynamicGamepadView 虚拟手柄与物理手柄
 */
public class MugenXServer {

    private static final String TAG = "MugenXServer";
    private static final int ROOT_WINDOW_ID = 0x00000001;
    private static final int DEFAULT_COLORMAP_ID = 0x00000020;
    private static final int DEFAULT_VISUAL_ID = 0x00000021;
    private static final int BIG_REQUESTS_OPCODE = 133;
    private static final int MIN_KEYCODE = 8;
    private static final int MAX_KEYCODE = 255;

    public interface FrameListener {
        void onFrameUpdated(int[] pixels, int width, int height);
    }

    public interface DirectFrameListener {
        void onDirectFrameUpdated(ByteBuffer buffer, int width, int height);
    }

    private final int mScreenWidth;
    private final int mScreenHeight;
    private final AtomicBoolean mRunning = new AtomicBoolean(false);
    private ServerSocket mServerSocket;
    private int mDisplayNumber = 0;
    private Thread mAcceptThread;
    private volatile FrameListener mFrameListener;
    private volatile DirectFrameListener mDirectFrameListener;

    // 原生 ARM64 X.Org Xvfb 后端（mmap 零拷贝读帧 + XTEST 按键注入）
    private File mRuntimeDir;
    private String mShortRootfs;
    private volatile boolean mUsingNativeXvfb = false;
    private Process mXvfbProcess;
    private Thread mXvfbFbThread;
    private Thread mXvfbLogThread;
    private Thread mXvfbWmThread;
    private Socket mXvfbWmSocket;
    private RandomAccessFile mXvfbFbRaf;
    private Socket mXtestSocket;
    private BufferedOutputStream mXtestOut;
    private volatile int mXtestMajorOpcode = -1;
    private final Object mXtestLock = new Object();

    // 共享 X11 状态表
    private final Object mStateLock = new Object();
    private final Map<Integer, XDrawable> mDrawables = new HashMap<>();
    private final Map<Integer, XGC> mGCs = new HashMap<>();
    private final Map<Integer, String> mAtomsById = new HashMap<>();
    private final Map<String, Integer> mAtomsByName = new HashMap<>();
    private int mNextAtomId = 69;
    private volatile int mFocusedWindowId = ROOT_WINDOW_ID;
    private volatile int mActiveRenderWindowId = ROOT_WINDOW_ID;
    private final CopyOnWriteArrayList<ClientSession> mClients = new CopyOnWriteArrayList<>();

    // X11 KeyCode <-> KeySym 映射表（与 MugenCoreEngine.KeyBridge 对齐）
    private final int[] mKeycodeToKeysym = new int[256];
    private final Map<Integer, Integer> mKeysymToKeycode = new HashMap<>();

    // 后台按键事件发送线程（提升至 URGENT_DISPLAY 优先级以压低出招输入延迟）
    private final java.util.concurrent.ExecutorService mKeyEventExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(final Runnable r) {
                    Thread t = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
                            } catch (Throwable ignored) {}
                            r.run();
                        }
                    }, "MugenKeyDispatch");
                    t.setPriority(Thread.MAX_PRIORITY);
                    return t;
                }
            });

    private volatile boolean mFullLogging = false;
    private volatile int mTargetFps = 60;

    public void setFullLoggingEnabled(boolean enabled) {
        mFullLogging = enabled;
    }

    public void setTargetFps(int fps) {
        mTargetFps = fps;
    }

    // 诊断日志环形缓冲（mXvfbDiagLog 专门置顶保存原生 Xvfb 输出，避免被后续 X11 客户端连接刷掉）
    private final List<String> mDiagLog = new ArrayList<>();
    private final List<String> mXvfbDiagLog = new ArrayList<>();
    private volatile int mTotalClients = 0;
    private volatile int mTotalFrames = 0;
    private volatile int mLastUnhandledOpcode = -1;
    private volatile int mActiveWinW = 0;
    private volatile int mActiveWinH = 0;
    private volatile int mMapWindowCount = 0;
    private volatile int mPutImageCount = 0;
    private volatile int mCopyAreaCount = 0;
    private volatile int mInjectedKeyCount = 0;
    private volatile String mLastPutInfo = "";
    private volatile String mLastProbeSignature = "";
    private int mSameProbeRepeatCount = 0;

    private static final class XDrawable {
        final int id;
        final boolean isWindow;
        int parentId;
        int x, y, width, height, depth;
        boolean mapped;
        int eventMask;
        ClientSession owner;
        int[] pixels;
        final Map<Integer, XProperty> properties = new HashMap<>();

        XDrawable(int id, boolean isWindow, int parentId, int x, int y, int w, int h, int depth, ClientSession owner) {
            this.id = id;
            this.isWindow = isWindow;
            this.parentId = parentId;
            this.x = x;
            this.y = y;
            this.width = Math.max(1, w);
            this.height = Math.max(1, h);
            this.depth = depth <= 0 ? 24 : depth;
            this.owner = owner;
        }

        void ensureBuffer() {
            int need = width * height;
            if (pixels == null || pixels.length != need) {
                pixels = new int[need];
                Arrays.fill(pixels, 0xFF000000);
            }
        }
    }

    private static final class XProperty {
        int type;
        int format;
        byte[] data;
        XProperty(int type, int format, byte[] data) {
            this.type = type;
            this.format = format;
            this.data = data;
        }
    }

    private static final class XGC {
        final int id;
        int foreground = 0xFFFFFFFF;
        int background = 0xFF000000;
        XGC(int id) { this.id = id; }
    }

    public MugenXServer(int screenWidth, int screenHeight) {
        this.mScreenWidth = Math.max(640, screenWidth);
        this.mScreenHeight = Math.max(480, screenHeight);
        initPredefinedAtoms();
        initKeymap();
        XDrawable root = new XDrawable(ROOT_WINDOW_ID, true, 0, 0, 0, mScreenWidth, mScreenHeight, 24, null);
        root.mapped = true;
        root.ensureBuffer();
        mDrawables.put(ROOT_WINDOW_ID, root);
    }

    public void setFrameListener(FrameListener listener) {
        this.mFrameListener = listener;
    }

    public void setDirectFrameListener(DirectFrameListener listener) {
        this.mDirectFrameListener = listener;
    }

    public void setRuntimeContext(File rtDir, String shortRootfs) {
        this.mRuntimeDir = rtDir;
        this.mShortRootfs = shortRootfs;
    }

    public boolean isUsingNativeXvfb() {
        return mUsingNativeXvfb;
    }

    public int getDisplayNumber() {
        return mDisplayNumber;
    }

    public String getDisplayEnvValue() {
        return "127.0.0.1:" + mDisplayNumber;
    }

    public int getTotalFrames() {
        return mTotalFrames;
    }

    public String getLiveStatusText() {
        if (mUsingNativeXvfb) {
            return "Xvfb(:" + mDisplayNumber + ") " + mScreenWidth + "x" + mScreenHeight
                    + " | frames:" + mTotalFrames + " | keys:" + mInjectedKeyCount;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("X11:").append(mClients.size()).append("/").append(mTotalClients)
          .append(" | map:").append(mMapWindowCount)
          .append(" put:").append(mPutImageCount)
          .append(" copy:").append(mCopyAreaCount);
        if (mActiveWinW > 0 && mActiveWinH > 0) {
            sb.append(" | ").append(mActiveWinW).append("x").append(mActiveWinH);
        }
        if (mLastUnhandledOpcode >= 0) {
            sb.append(" | op=").append(mLastUnhandledOpcode);
        }
        return sb.toString();
    }

    public synchronized String getDiagnosticSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append(mUsingNativeXvfb ? "Xvfb(Native) DISPLAY=" : "XServer DISPLAY=").append(getDisplayEnvValue())
          .append(" | clients=").append(mClients.size()).append("/").append(mTotalClients)
          .append(" | frames=").append(mTotalFrames)
          .append(" | map=").append(mMapWindowCount)
          .append(" put=").append(mPutImageCount)
          .append(" copy=").append(mCopyAreaCount)
          .append(" lastOp=").append(mLastUnhandledOpcode).append("\n");
        if (mLastPutInfo != null && !mLastPutInfo.isEmpty()) {
            sb.append("  LastPut: ").append(mLastPutInfo).append("\n");
        }
        if (!mXvfbDiagLog.isEmpty()) {
            sb.append("  --- Xvfb Startup ---\n");
            for (int i = 0; i < mXvfbDiagLog.size(); i++) {
                sb.append("  ").append(mXvfbDiagLog.get(i)).append("\n");
            }
        }
        int start = Math.max(0, mDiagLog.size() - 12);
        for (int i = start; i < mDiagLog.size(); i++) {
            String line = mDiagLog.get(i);
            if (!mXvfbDiagLog.isEmpty() && line != null
                    && (line.contains("Xvfb") || line.contains("startNativeXvfb"))) {
                continue;
            }
            sb.append("  ").append(line).append("\n");
        }
        return sb.toString();
    }

    private synchronized void logDiag(String msg) {
        Log.i(TAG, msg);
        if (msg != null && (msg.contains("Xvfb") || msg.contains("startNativeXvfb"))) {
            if (mXvfbDiagLog.size() >= 120) {
                mXvfbDiagLog.remove(0);
            }
            mXvfbDiagLog.add(msg);
        }
        if (mDiagLog.size() > 60) mDiagLog.remove(0);
        mDiagLog.add(msg);
    }

    public boolean start() {
        if (mRunning.get()) return true;

        // 优先启用完整原生 ARM64 X.Org Xvfb（与 Wine 10.x winex11.drv 100% 协议兼容）
        if (mRuntimeDir != null && new File(mRuntimeDir, "usr/bin/Xvfb").isFile()) {
            if (startNativeXvfb()) {
                return true;
            }
            logDiag("Native Xvfb startup failed, falling back to built-in Java X11 server");
        }

        InetAddress loopback;
        try {
            loopback = InetAddress.getByName("127.0.0.1");
        } catch (Exception e) {
            logDiag("Loopback resolve failed: " + e.getMessage());
            return false;
        }
        ServerSocket ss = null;
        for (int disp = 0; disp < 16; disp++) {
            try {
                ss = new ServerSocket(6000 + disp, 32, loopback);
                mDisplayNumber = disp;
                break;
            } catch (IOException ignored) {}
        }
        if (ss == null) {
            logDiag("Failed to bind any X11 TCP port 6000..6015");
            return false;
        }
        mServerSocket = ss;
        mRunning.set(true);
        logDiag("Listening on 127.0.0.1:" + (6000 + mDisplayNumber) + " (" + mScreenWidth + "x" + mScreenHeight + ")");

        mAcceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                int clientIdx = 1;
                while (mRunning.get()) {
                    try {
                        Socket sock = mServerSocket.accept();
                        sock.setTcpNoDelay(true);
                        sock.setReceiveBufferSize(512 * 1024);
                        sock.setSendBufferSize(256 * 1024);
                        mTotalClients++;
                        int baseId = (clientIdx++ & 0x3FF) << 21;
                        if (baseId == 0) baseId = 1 << 21;
                        ClientSession session = new ClientSession(sock, baseId);
                        mClients.add(session);
                        new Thread(session, "MugenXClient-" + clientIdx).start();
                    } catch (IOException e) {
                        if (mRunning.get()) {
                            logDiag("Accept error: " + e.getMessage());
                        }
                    }
                }
            }
        }, "MugenXServerAccept");
        mAcceptThread.start();
        return true;
    }

    private boolean startNativeXvfb() {
        final AtomicBoolean ok = new AtomicBoolean(false);
        Thread starter = new Thread(new Runnable() {
            @Override
            public void run() {
                ok.set(startNativeXvfbInternal());
            }
        }, "MugenXvfbStarter");
        starter.start();
        try { starter.join(14000L); } catch (InterruptedException ignored) {}
        return ok.get();
    }

    private boolean startNativeXvfbInternal() {
        try {
            InetAddress loopback = InetAddress.getByName("127.0.0.1");
            int freeDisp = -1;
            for (int disp = 0; disp < 16; disp++) {
                try {
                    ServerSocket probe = new ServerSocket(6000 + disp, 1, loopback);
                    probe.close();
                    freeDisp = disp;
                    break;
                } catch (IOException ignored) {}
            }
            if (freeDisp < 0) {
                logDiag("Xvfb: no free TCP port in 6000..6015");
                return false;
            }
            mDisplayNumber = freeDisp;

            String rt = mRuntimeDir.getAbsolutePath();
            String shortRt = (mShortRootfs != null && !mShortRootfs.isEmpty()) ? mShortRootfs : rt;

            File xvfbBin = new File(mRuntimeDir, "usr/bin/Xvfb");
            File xkbcompBin = new File(mRuntimeDir, "usr/bin/xkbcomp");
            boolean is64 = MugenCoreEngine.RuntimeManager.isDevice64Bit();
            String ldName = is64 ? "ld-linux-aarch64.so.1" : "ld-linux-armhf.so.3";
            File ldLinux = new File(mRuntimeDir, "lib/" + ldName);
            if (!ldLinux.isFile()) ldLinux = new File(mRuntimeDir, "usr/lib/" + ldName);
            if (!ldLinux.isFile()) {
                logDiag("Xvfb: " + ldName + " missing");
                return false;
            }

            xvfbBin.setExecutable(true, false);
            xvfbBin.setReadable(true, false);
            if (xkbcompBin.isFile()) {
                xkbcompBin.setExecutable(true, false);
                xkbcompBin.setReadable(true, false);
            }
            ldLinux.setExecutable(true, false);
            ldLinux.setReadable(true, false);

            File shBin = new File(mRuntimeDir, "bin/sh");
            if (shBin.isFile()) {
                shBin.setExecutable(true, false);
                shBin.setReadable(true, false);
            }
            File xvfbLibDir = new File(mRuntimeDir, "usr/lib/xvfb");
            if (xvfbLibDir.isDirectory()) {
                xvfbLibDir.setReadable(true, false);
                xvfbLibDir.setExecutable(true, false);
                File[] soFiles = xvfbLibDir.listFiles();
                if (soFiles != null) {
                    for (File sf : soFiles) {
                        sf.setReadable(true, false);
                        sf.setExecutable(true, false);
                    }
                }
            }

            File tmpDir = new File(mRuntimeDir, "tmp");
            File fbDir = new File(tmpDir, "xvfb_fb");
            File x11Unix = new File(tmpDir, ".X11-unix");
            File varXkbDir = new File(mRuntimeDir, "var/lib/xkb");
            File varTmpDir = new File(mRuntimeDir, "var/tmp");
            tmpDir.mkdirs();
            fbDir.mkdirs();
            x11Unix.mkdirs();
            varXkbDir.mkdirs();
            varTmpDir.mkdirs();
            // 清理上次残留的 X11 锁文件，防止二次启动撞锁
            File[] tmpFiles = tmpDir.listFiles();
            if (tmpFiles != null) {
                for (File tf : tmpFiles) {
                    String n = tf.getName();
                    if (n.endsWith("-lock") && (n.startsWith(".X") || n.startsWith(".tX"))) {
                        tf.delete();
                    }
                }
            }
            final File fbFile = new File(fbDir, "Xvfb_screen0");
            if (fbFile.exists()) fbFile.delete();

            String libPath = rt + "/lib:" + rt + "/usr/lib/xvfb:" + rt + "/usr/lib";
            List<String> cmd = new ArrayList<>();
            cmd.add(ldLinux.getAbsolutePath());
            cmd.add("--library-path");
            cmd.add(libPath);
            cmd.add(xvfbBin.getAbsolutePath());
            cmd.add(":" + mDisplayNumber);
            cmd.add("-screen");
            cmd.add("0");
            cmd.add(mScreenWidth + "x" + mScreenHeight + "x24");
            cmd.add("-fbdir");
            cmd.add(fbDir.getAbsolutePath());
            cmd.add("-xkbdir");
            cmd.add(rt + "/usr/share/X11/xkb");
            cmd.add("-listen");
            cmd.add("tcp");
            cmd.add("-nolisten");
            cmd.add("unix");
            cmd.add("-ac");
            cmd.add("-noreset");
            cmd.add("-nocursor");
            boolean hasMesaDri = new File(mRuntimeDir, "usr/lib/dri/swrast_dri.so").isFile();
            cmd.add(hasMesaDri ? "+extension" : "-extension");
            cmd.add("GLX");
            cmd.add("-extension");
            cmd.add("MIT-SHM");
            cmd.add("-extension");
            cmd.add("Composite");

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Map<String, String> env = pb.environment();
            env.put("MUGEN_ROOTFS", shortRt);
            env.put("TMPDIR", tmpDir.getAbsolutePath());
            env.put("LD_LIBRARY_PATH", libPath);
            if (!is64) {
                env.put("GLIBC_TUNABLES", "glibc.pthread.rseq=0");
            }
            if (hasMesaDri) {
                env.put("LIBGL_DRIVERS_PATH", rt + "/usr/lib/dri");
                env.put("LIBGL_ALWAYS_SOFTWARE", "1");
                env.put("GALLIUM_DRIVER", "llvmpipe");
            }
            env.put("PATH", rt + "/usr/bin:" + rt + "/bin");
            File redirectSo = new File(mRuntimeDir, "usr/lib/libmugen_path_redirect.so");
            if (redirectSo.isFile()) {
                redirectSo.setReadable(true, false);
                redirectSo.setExecutable(true, false);
                env.put("LD_PRELOAD", redirectSo.getAbsolutePath());
            }

            final Process proc = pb.start();
            mXvfbProcess = proc;
            logDiag("Starting native Xvfb :" + mDisplayNumber + " (" + mScreenWidth + "x" + mScreenHeight + "x24) ext=" + (hasMesaDri ? "+GLX" : "-GLX") + " -MIT-SHM -Composite");
            logDiag("Xvfb X11 libs: arm64_x11=" + new File(mRuntimeDir, "usr/lib/libX11.so.6").length()
                    + " arm64_xext=" + new File(mRuntimeDir, "usr/lib/libXext.so.6").length()
                    + " x64_x11=" + new File(mRuntimeDir, "usr/lib/x86_64-linux-gnu/libX11.so.6").length()
                    + " x64_xext=" + new File(mRuntimeDir, "usr/lib/x86_64-linux-gnu/libXext.so.6").length());

            mXvfbLogThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
                        String line;
                        while ((line = br.readLine()) != null) {
                            logDiag("Xvfb: " + line);
                        }
                    } catch (Throwable ignored) {}
                }
            }, "MugenXvfbLog");
            mXvfbLogThread.setDaemon(true);
            mXvfbLogThread.start();

            // 等待 Xvfb TCP 端口就绪（最长 12 秒）
            boolean portReady = false;
            long deadline = System.currentTimeMillis() + 12000L;
            while (System.currentTimeMillis() < deadline) {
                try {
                    int code = proc.exitValue();
                    try { mXvfbLogThread.join(300L); } catch (InterruptedException ignored) {}
                    logDiag("Xvfb exited early with code=" + code);
                    return false;
                } catch (IllegalThreadStateException stillRunning) {
                    // normal
                }
                Socket testSock = null;
                try {
                    testSock = new Socket(loopback, 6000 + mDisplayNumber);
                    portReady = true;
                    break;
                } catch (IOException ignored) {
                    try { Thread.sleep(50L); } catch (InterruptedException ie) { break; }
                } finally {
                    if (testSock != null) { try { testSock.close(); } catch (Throwable ignored) {} }
                }
            }

            if (!portReady) {
                logDiag("Xvfb TCP port 127.0.0.1:" + (6000 + mDisplayNumber) + " timed out (12000ms)");
                try { proc.destroy(); } catch (Throwable ignored) {}
                try { mXvfbLogThread.join(300L); } catch (InterruptedException ignored) {}
                mXvfbProcess = null;
                return false;
            }

            mUsingNativeXvfb = true;
            mRunning.set(true);
            logDiag("Native Xvfb ready on 127.0.0.1:" + (6000 + mDisplayNumber) + " (WM passthrough)");

            mXvfbFbThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    xvfbFramebufferLoop(fbFile);
                }
            }, "MugenXvfbFbReader");
            mXvfbFbThread.setPriority(Thread.MAX_PRIORITY - 1);
            mXvfbFbThread.start();
            return true;
        } catch (Throwable t) {
            logDiag("startNativeXvfb exception: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            if (mXvfbProcess != null) {
                try { mXvfbProcess.destroy(); } catch (Throwable ignored) {}
                mXvfbProcess = null;
            }
            return false;
        }
    }

    private static int readIntBE(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    private void xvfbFramebufferLoop(File fbFile) {
        try {
            long waitDeadline = System.currentTimeMillis() + 8000L;
            while (mRunning.get() && (!fbFile.exists() || fbFile.length() < 100L)) {
                if (System.currentTimeMillis() > waitDeadline) {
                    logDiag("Xvfb framebuffer file not created: " + fbFile.getAbsolutePath());
                    return;
                }
                try { Thread.sleep(30L); } catch (InterruptedException ignored) { return; }
            }
            if (!mRunning.get()) return;

            RandomAccessFile raf = new RandomAccessFile(fbFile, "r");
            mXvfbFbRaf = raf;
            byte[] hdr = new byte[100];
            raf.seek(0);
            raf.readFully(hdr);

            int headerSize = readIntBE(hdr, 0);
            int width = readIntBE(hdr, 16);
            int height = readIntBE(hdr, 20);
            int bpp = readIntBE(hdr, 44);
            int bytesPerLine = readIntBE(hdr, 48);
            int ncolors = readIntBE(hdr, 76);
            long pixelOffset = (long) headerSize + (long) ncolors * 12L;
            long frameBytes = (long) bytesPerLine * (long) height;

            logDiag("Xvfb XWD mapped: " + width + "x" + height + " bpp=" + bpp
                    + " stride=" + bytesPerLine + " offset=" + pixelOffset);

            if (width <= 0 || height <= 0 || bpp != 32 || frameBytes <= 0) {
                logDiag("Xvfb unexpected XWD header");
                return;
            }

            long sizeDeadline = System.currentTimeMillis() + 4000L;
            while (mRunning.get() && fbFile.length() < pixelOffset + frameBytes) {
                if (System.currentTimeMillis() > sizeDeadline) break;
                try { Thread.sleep(20L); } catch (InterruptedException ignored) { return; }
            }

            MappedByteBuffer mapped = raf.getChannel().map(FileChannel.MapMode.READ_ONLY, pixelOffset, frameBytes);
            int totalBytes = (int) frameBytes;
            int sampleStep = Math.max(4, (totalBytes / 64) & ~3);
            boolean sawNonBlack = false;
            long lastProbeMs = 0L;
            int probeCount = 0;

            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
            } catch (Throwable ignored) {}
            int fpsCfg = mTargetFps;
            final long targetFrameNs = (fpsCfg <= 0) ? 0L : (1_000_000_000L / Math.max(30, fpsCfg));
            long nextFrameNs = System.nanoTime() + targetFrameNs;

            while (mRunning.get()) {
                if (!sawNonBlack) {
                    for (int pos = 0; pos + 3 < totalBytes; pos += sampleStep) {
                        int b = mapped.get(pos) & 0xFF;
                        int g = mapped.get(pos + 1) & 0xFF;
                        int r = mapped.get(pos + 2) & 0xFF;
                        if ((r | g | b) != 0) {
                            sawNonBlack = true;
                            if (mFullLogging) {
                                logDiag("Xvfb first non-black frame detected!");
                                probeAndFixXvfbWindows(0);
                            }
                            break;
                        }
                    }
                    if (!sawNonBlack && mFullLogging) {
                        long nowMs = System.currentTimeMillis();
                        if (nowMs - lastProbeMs >= 2000L) {
                            lastProbeMs = nowMs;
                            probeCount++;
                            probeAndFixXvfbWindows(probeCount);
                        }
                    }
                }
                if (sawNonBlack) {
                    mTotalFrames++;
                }
                DirectFrameListener dfl = mDirectFrameListener;
                if (dfl != null) {
                    dfl.onDirectFrameUpdated(mapped, width, height);
                }
                if (targetFrameNs > 0L) {
                    long nowNs = System.nanoTime();
                    long remainNs = nextFrameNs - nowNs;
                    if (remainNs > 500_000L) {
                        java.util.concurrent.locks.LockSupport.parkNanos(remainNs);
                    }
                    nextFrameNs += targetFrameNs;
                    if (System.nanoTime() - nextFrameNs > targetFrameNs * 2L) {
                        nextFrameNs = System.nanoTime() + targetFrameNs;
                    }
                } else {
                    // 不限帧模式：极短让出防空转吃满单核
                    java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
                }
            }
        } catch (Throwable t) {
            if (mRunning.get()) {
                logDiag("Xvfb fb loop error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }
    }

    private static int readLE16(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }

    private static int readLE32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8)
                | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    private static void writeLE32(byte[] b, int o, int v) {
        b[o] = (byte) (v & 0xFF);
        b[o + 1] = (byte) ((v >>> 8) & 0xFF);
        b[o + 2] = (byte) ((v >>> 16) & 0xFF);
        b[o + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private byte[] readX11Reply(DataInputStream in) throws IOException {
        byte[] rep = new byte[32];
        for (int tries = 0; tries < 12; tries++) {
            in.readFully(rep);
            if (rep[0] == 1) {
                int extraBytes = readLE32(rep, 4) * 4;
                if (extraBytes <= 0) return rep;
                byte[] full = new byte[32 + extraBytes];
                System.arraycopy(rep, 0, full, 0, 32);
                in.readFully(full, 32, extraBytes);
                return full;
            }
            if (rep[0] == 0) return null;
        }
        return null;
    }

    private static void writeLE16(byte[] b, int o, int v) {
        b[o] = (byte) (v & 0xFF);
        b[o + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private int wmInternAtom(BufferedOutputStream out, DataInputStream in, String name) throws IOException {
        byte[] nb = name.getBytes(StandardCharsets.US_ASCII);
        int padLen = (nb.length + 3) & ~3;
        byte[] req = new byte[8 + padLen];
        req[0] = 16;
        req[1] = 0;
        writeLE16(req, 2, (8 + padLen) / 4);
        writeLE16(req, 4, nb.length);
        System.arraycopy(nb, 0, req, 8, nb.length);
        out.write(req);
        out.flush();
        byte[] rep = readX11Reply(in);
        return (rep != null) ? readLE32(rep, 8) : 0;
    }

    private void wmChangeProperty32(BufferedOutputStream out, int wid, int prop, int type, int... vals) throws IOException {
        int n = vals.length;
        byte[] req = new byte[24 + n * 4];
        req[0] = 18;
        req[1] = 0;
        writeLE16(req, 2, 6 + n);
        writeLE32(req, 4, wid);
        writeLE32(req, 8, prop);
        writeLE32(req, 12, type);
        req[16] = 32;
        writeLE32(req, 20, n);
        for (int i = 0; i < n; i++) {
            writeLE32(req, 24 + i * 4, vals[i]);
        }
        out.write(req);
    }

    private void wmChangePropertyUtf8(BufferedOutputStream out, int wid, int prop, int type, String text) throws IOException {
        byte[] tb = text.getBytes(StandardCharsets.UTF_8);
        int padLen = (tb.length + 3) & ~3;
        byte[] req = new byte[24 + padLen];
        req[0] = 18;
        req[1] = 0;
        writeLE16(req, 2, 6 + padLen / 4);
        writeLE32(req, 4, wid);
        writeLE32(req, 8, prop);
        writeLE32(req, 12, type);
        req[16] = 8;
        writeLE32(req, 20, tb.length);
        System.arraycopy(tb, 0, req, 24, tb.length);
        out.write(req);
    }

    private void wmConfigureAndMap(BufferedOutputStream out, int wid, int x, int y, int w, int h,
                                   boolean resize, boolean map, boolean focus,
                                   int atomWmState, int rootWid, int atomNetActive) throws IOException {
        if (resize && w > 0 && h > 0) {
            byte[] cfg = new byte[32];
            cfg[0] = 12;
            writeLE16(cfg, 2, 8);
            writeLE32(cfg, 4, wid);
            writeLE16(cfg, 8, 0x004F); // X | Y | W | H | StackMode
            writeLE32(cfg, 12, x);
            writeLE32(cfg, 16, y);
            writeLE32(cfg, 20, w);
            writeLE32(cfg, 24, h);
            writeLE32(cfg, 28, 0); // Above
            out.write(cfg);
        } else {
            byte[] cfg = new byte[24];
            cfg[0] = 12;
            writeLE16(cfg, 2, 6);
            writeLE32(cfg, 4, wid);
            writeLE16(cfg, 8, 0x0043); // X | Y | StackMode
            writeLE32(cfg, 12, x);
            writeLE32(cfg, 16, y);
            writeLE32(cfg, 20, 0); // Above
            out.write(cfg);
        }
        if (map) {
            byte[] mp = new byte[]{ 8, 0, 2, 0, 0, 0, 0, 0 };
            writeLE32(mp, 4, wid);
            out.write(mp);
            if (atomWmState != 0) {
                wmChangeProperty32(out, wid, atomWmState, atomWmState, 1, 0); // NormalState
            }
        }
        if (focus) {
            byte[] foc = new byte[]{ 42, 1, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0 };
            writeLE32(foc, 4, wid);
            out.write(foc);
            if (atomNetActive != 0) {
                wmChangeProperty32(out, rootWid, atomNetActive, 33, wid); // 33 = WINDOW
            }
        }
    }

    private void xvfbWindowManagerLoop() {
        Socket sock = null;
        try {
            sock = new Socket("127.0.0.1", 6000 + mDisplayNumber);
            sock.setTcpNoDelay(true);
            mXvfbWmSocket = sock;
            BufferedOutputStream out = new BufferedOutputStream(sock.getOutputStream(), 4096);
            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 4096));

            out.write(new byte[]{ 'l', 0, 11, 0, 0, 0, 0, 0, 0, 0, 0, 0 });
            out.flush();
            byte[] hdr = new byte[8];
            in.readFully(hdr);
            if (hdr[0] != 1) return;
            byte[] setup = new byte[readLE16(hdr, 6) * 4];
            in.readFully(setup);
            int resBase = readLE32(setup, 4);
            int vendorPad = (readLE16(setup, 16) + 3) & ~3;
            int numFormats = setup[21] & 0xFF;
            int screenOff = 32 + vendorPad + numFormats * 8;
            if (screenOff + 4 > setup.length) return;
            int rootWid = readLE32(setup, screenOff);

            int atomWmCheck = wmInternAtom(out, in, "_NET_SUPPORTING_WM_CHECK");
            int atomWmName = wmInternAtom(out, in, "_NET_WM_NAME");
            int atomUtf8 = wmInternAtom(out, in, "UTF8_STRING");
            int atomSupported = wmInternAtom(out, in, "_NET_SUPPORTED");
            int atomWorkarea = wmInternAtom(out, in, "_NET_WORKAREA");
            int atomNetActive = wmInternAtom(out, in, "_NET_ACTIVE_WINDOW");
            int atomNetWmState = wmInternAtom(out, in, "_NET_WM_STATE");
            int atomNetWmStateFs = wmInternAtom(out, in, "_NET_WM_STATE_FULLSCREEN");
            int atomNetWmStateAbove = wmInternAtom(out, in, "_NET_WM_STATE_ABOVE");
            int atomWmState = wmInternAtom(out, in, "WM_STATE");

            // 创建极简 EWMH WM 锚点窗口（1x1 InputOnly，完全不可见）
            int wmWin = resBase | 1;
            byte[] cw = new byte[32];
            cw[0] = 1;
            writeLE16(cw, 2, 8);
            writeLE32(cw, 4, wmWin);
            writeLE32(cw, 8, rootWid);
            writeLE16(cw, 12, -10);
            writeLE16(cw, 14, -10);
            writeLE16(cw, 16, 1);
            writeLE16(cw, 18, 1);
            writeLE16(cw, 22, 2); // InputOnly
            out.write(cw);

            if (atomWmCheck != 0) {
                wmChangeProperty32(out, rootWid, atomWmCheck, 33, wmWin);
                wmChangeProperty32(out, wmWin, atomWmCheck, 33, wmWin);
            }
            if (atomWmName != 0 && atomUtf8 != 0) {
                wmChangePropertyUtf8(out, wmWin, atomWmName, atomUtf8, "MugenWM");
            }
            if (atomSupported != 0) {
                wmChangeProperty32(out, rootWid, atomSupported, 4,
                        atomWmCheck, atomWmName, atomWorkarea, atomNetActive,
                        atomNetWmState, atomNetWmStateFs, atomNetWmStateAbove);
            }
            if (atomWorkarea != 0) {
                wmChangeProperty32(out, rootWid, atomWorkarea, 6, 0, 0, mScreenWidth, mScreenHeight);
            }

            // 接管根窗口 SubstructureRedirect + SubstructureNotify，实时响应 Wine 窗口映射与尺寸请求
            byte[] cwa = new byte[16];
            cwa[0] = 2;
            writeLE16(cwa, 2, 4);
            writeLE32(cwa, 4, rootWid);
            writeLE32(cwa, 8, 0x00000800); // CWEventMask
            writeLE32(cwa, 12, 0x00180000); // SubstructureRedirectMask | SubstructureNotifyMask
            out.write(cwa);
            out.flush();
            logDiag("Xvfb WM active (root=0x" + Integer.toHexString(rootWid)
                    + " wm=0x" + Integer.toHexString(wmWin) + ")");

            Map<Integer, int[]> winGeom = new HashMap<>();
            byte[] ev = new byte[32];
            while (mRunning.get()) {
                in.readFully(ev);
                int evType = ev[0] & 0x7F;
                if (evType == 16) { // CreateNotify
                    int win = readLE32(ev, 8);
                    int wx = (short) readLE16(ev, 12);
                    int wy = (short) readLE16(ev, 14);
                    int ww = readLE16(ev, 16);
                    int wh = readLE16(ev, 18);
                    winGeom.put(win, new int[]{ wx, wy, ww, wh });
                } else if (evType == 17) { // DestroyNotify
                    winGeom.remove(readLE32(ev, 8));
                } else if (evType == 23) { // ConfigureRequest
                    int win = readLE32(ev, 8);
                    int rx = (short) readLE16(ev, 16);
                    int ry = (short) readLE16(ev, 18);
                    int rw = readLE16(ev, 20);
                    int rh = readLE16(ev, 22);
                    int mask = readLE16(ev, 26);
                    int[] g = winGeom.get(win);
                    if (g == null) {
                        g = new int[]{ 0, 0, Math.max(1, rw), Math.max(1, rh) };
                        winGeom.put(win, g);
                    }
                    if ((mask & 0x01) != 0) g[0] = rx;
                    if ((mask & 0x02) != 0) g[1] = ry;
                    if ((mask & 0x04) != 0 && rw > 0) g[2] = rw;
                    if ((mask & 0x08) != 0 && rh > 0) g[3] = rh;
                    if (g[2] >= 320 && g[3] >= 200) {
                        g[0] = 0;
                        g[1] = 0;
                    }
                    wmConfigureAndMap(out, win, g[0], g[1], g[2], g[3], true, false, false,
                            atomWmState, rootWid, atomNetActive);
                    out.flush();
                } else if (evType == 20) { // MapRequest
                    int win = readLE32(ev, 8);
                    if (win == wmWin) continue;
                    int[] g = winGeom.get(win);
                    int gw = (g != null) ? g[2] : 0;
                    int gh = (g != null) ? g[3] : 0;
                    boolean isMain = (gw >= 320 && gh >= 200);
                    if (isMain) {
                        wmConfigureAndMap(out, win, 0, 0, gw, gh, true, true, true,
                                atomWmState, rootWid, atomNetActive);
                    } else {
                        byte[] mp = new byte[]{ 8, 0, 2, 0, 0, 0, 0, 0 };
                        writeLE32(mp, 4, win);
                        out.write(mp);
                        if (atomWmState != 0) {
                            wmChangeProperty32(out, win, atomWmState, atomWmState, 1, 0);
                        }
                    }
                    out.flush();
                    logDiag("Xvfb WM MapRequest 0x" + Integer.toHexString(win)
                            + " (" + gw + "x" + gh + ")" + (isMain ? " [MAIN]" : ""));
                } else if (evType == 33) { // ClientMessage
                    int win = readLE32(ev, 4);
                    int msgType = readLE32(ev, 8);
                    int d0 = readLE32(ev, 12);
                    int d1 = readLE32(ev, 16);
                    int d2 = readLE32(ev, 20);
                    if (msgType == atomNetWmState && (d1 == atomNetWmStateFs || d2 == atomNetWmStateFs)) {
                        if (d0 == 1 || d0 == 2) {
                            wmChangeProperty32(out, win, atomNetWmState, 4, atomNetWmStateFs);
                            wmConfigureAndMap(out, win, 0, 0, mScreenWidth, mScreenHeight, true, true, true,
                                    atomWmState, rootWid, atomNetActive);
                            out.flush();
                            logDiag("Xvfb WM Fullscreen 0x" + Integer.toHexString(win)
                                    + " -> " + mScreenWidth + "x" + mScreenHeight);
                        }
                    } else if (msgType == atomNetActive) {
                        wmConfigureAndMap(out, win, 0, 0, 0, 0, false, false, true,
                                atomWmState, rootWid, atomNetActive);
                        out.flush();
                    }
                }
            }
        } catch (Throwable t) {
            if (mRunning.get()) {
                logDiag("Xvfb WM stopped: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        } finally {
            if (sock != null) { try { sock.close(); } catch (Throwable ignored) {} }
            mXvfbWmSocket = null;
        }
    }

    private void probeAndFixXvfbWindows(int probeIndex) {
        Socket sock = null;
        try {
            sock = new Socket("127.0.0.1", 6000 + mDisplayNumber);
            sock.setSoTimeout(1500);
            BufferedOutputStream out = new BufferedOutputStream(sock.getOutputStream(), 1024);
            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 4096));

            out.write(new byte[]{ 'l', 0, 11, 0, 0, 0, 0, 0, 0, 0, 0, 0 });
            out.flush();
            byte[] hdr = new byte[8];
            in.readFully(hdr);
            if (hdr[0] != 1) return;
            byte[] setup = new byte[readLE16(hdr, 6) * 4];
            in.readFully(setup);
            int vendorPad = (readLE16(setup, 16) + 3) & ~3;
            int numFormats = setup[21] & 0xFF;
            int screenOff = 32 + vendorPad + numFormats * 8;
            if (screenOff + 4 > setup.length) return;
            int rootWid = readLE32(setup, screenOff);

            byte[] qt = new byte[]{ 15, 0, 2, 0, 0, 0, 0, 0 };
            writeLE32(qt, 4, rootWid);
            out.write(qt);
            out.flush();
            byte[] qtRep = readX11Reply(in);
            if (qtRep == null) return;
            int totalChildren = readLE16(qtRep, 16);
            int nChildren = Math.min(64, totalChildren);
            if (nChildren == 0) {
                String sig = "empty:" + rootWid;
                if (!sig.equals(mLastProbeSignature) || (++mSameProbeRepeatCount % 10 == 0)) {
                    mLastProbeSignature = sig;
                    logDiag("Xvfb Probe #" + probeIndex + ": root=0x" + Integer.toHexString(rootWid) + " children=0");
                }
                return;
            }
            StringBuilder summary = new StringBuilder();
            StringBuilder sigSb = new StringBuilder();
            sigSb.append(totalChildren).append(':');
            for (int i = 0; i < nChildren; i++) {
                int off = 32 + i * 4;
                if (off + 4 > qtRep.length) break;
                int cid = readLE32(qtRep, off);

                // 只读查询：GetWindowAttributes (opcode=3)
                byte[] wa = new byte[]{ 3, 0, 2, 0, 0, 0, 0, 0 };
                writeLE32(wa, 4, cid);
                out.write(wa);
                out.flush();
                byte[] waRep = readX11Reply(in);
                if (waRep == null || waRep.length < 32) continue;
                int mapState = waRep[26] & 0xFF; // 0=Unmapped, 1=Unviewable, 2=Viewable
                int overrideRedir = waRep[27] & 0xFF;

                // 只读查询：GetGeometry (opcode=14)
                byte[] gg = new byte[]{ 14, 0, 2, 0, 0, 0, 0, 0 };
                writeLE32(gg, 4, cid);
                out.write(gg);
                out.flush();
                byte[] ggRep = readX11Reply(in);
                if (ggRep == null || ggRep.length < 24) continue;
                int depth = ggRep[1] & 0xFF;
                int wx = (short) readLE16(ggRep, 12);
                int wy = (short) readLE16(ggRep, 14);
                int ww = readLE16(ggRep, 16);
                int wh = readLE16(ggRep, 18);

                if (summary.length() > 0) summary.append(", ");
                summary.append("0x").append(Integer.toHexString(cid))
                        .append("[ms=").append(mapState)
                        .append(",or=").append(overrideRedir)
                        .append(",d=").append(depth)
                        .append(",").append(ww).append("x").append(wh)
                        .append("@").append(wx).append(",").append(wy).append("]");
                sigSb.append(cid).append(',').append(mapState).append(',').append(ww).append('x').append(wh).append(';');
            }
            String sig = sigSb.toString();
            if (!sig.equals(mLastProbeSignature) || (++mSameProbeRepeatCount % 10 == 0)) {
                mLastProbeSignature = sig;
                logDiag("Xvfb Probe #" + probeIndex + ": children=" + totalChildren + " -> " + summary);
            }
        } catch (Throwable ignored) {
        } finally {
            if (sock != null) { try { sock.close(); } catch (Throwable ignored) {} }
        }
    }

    private boolean ensureXtestConnectionLocked() {
        if (mXtestSocket != null && !mXtestSocket.isClosed() && mXtestMajorOpcode > 0) {
            return true;
        }
        closeXtestLocked();
        try {
            Socket sock = new Socket("127.0.0.1", 6000 + mDisplayNumber);
            sock.setTcpNoDelay(true);
            sock.setSoTimeout(2000);
            BufferedOutputStream out = new BufferedOutputStream(sock.getOutputStream(), 1024);
            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 4096));

            // 1. X11 little-endian 握手请求（12 字节）
            byte[] setupReq = new byte[]{ 'l', 0, 11, 0, 0, 0, 0, 0, 0, 0, 0, 0 };
            out.write(setupReq);
            out.flush();

            byte[] hdr = new byte[8];
            in.readFully(hdr);
            if (hdr[0] != 1) {
                sock.close();
                return false;
            }
            int extraWords = (hdr[6] & 0xFF) | ((hdr[7] & 0xFF) << 8);
            int skipBytes = extraWords * 4;
            while (skipBytes > 0) {
                int s = in.skipBytes(skipBytes);
                if (s <= 0) break;
                skipBytes -= s;
            }

            // 2. QueryExtension(98) 查询 "XTEST" 主操作码
            byte[] qExt = new byte[]{
                98, 0, 4, 0, 5, 0, 0, 0,
                'X', 'T', 'E', 'S', 'T', 0, 0, 0
            };
            out.write(qExt);
            out.flush();

            byte[] rep = new byte[32];
            for (int tries = 0; tries < 8; tries++) {
                in.readFully(rep);
                if (rep[0] == 1) break;
            }
            if (rep[0] != 1 || rep[8] == 0) {
                logDiag("Xvfb XTEST extension not available");
                sock.close();
                return false;
            }
            mXtestMajorOpcode = rep[9] & 0xFF;
            mXtestSocket = sock;
            mXtestOut = out;
            logDiag("Xvfb XTEST connected (opcode=" + mXtestMajorOpcode + ")");
            return true;
        } catch (Throwable t) {
            closeXtestLocked();
            return false;
        }
    }

    private void closeXtestLocked() {
        mXtestMajorOpcode = -1;
        mXtestOut = null;
        if (mXtestSocket != null) {
            try { mXtestSocket.close(); } catch (Throwable ignored) {}
            mXtestSocket = null;
        }
    }

    private void sendXtestKey(int eventType, int keycode) {
        synchronized (mXtestLock) {
            if (!mRunning.get()) return;
            if (!ensureXtestConnectionLocked()) return;
            try {
                // XTestFakeInput: 36 bytes (9 words), minorOpcode=2
                byte[] pkt = new byte[36];
                pkt[0] = (byte) mXtestMajorOpcode;
                pkt[1] = 2;
                pkt[2] = 9;
                pkt[3] = 0;
                pkt[4] = (byte) eventType; // 2=KeyPress, 3=KeyRelease
                pkt[5] = (byte) keycode;
                mXtestOut.write(pkt);
                mXtestOut.flush();
                mInjectedKeyCount++;
            } catch (Throwable t) {
                closeXtestLocked();
            }
        }
    }

    public void stop() {
        mRunning.set(false);
        synchronized (mXtestLock) {
            closeXtestLocked();
        }
        try {
            if (mXvfbWmSocket != null) mXvfbWmSocket.close();
        } catch (Throwable ignored) {}
        mXvfbWmSocket = null;
        try {
            if (mXvfbFbRaf != null) mXvfbFbRaf.close();
        } catch (Throwable ignored) {}
        mXvfbFbRaf = null;
        Process xvfbProc = mXvfbProcess;
        mXvfbProcess = null;
        if (xvfbProc != null) {
            try { xvfbProc.destroy(); } catch (Throwable ignored) {}
            boolean exited = false;
            for (int i = 0; i < 10; i++) {
                try {
                    xvfbProc.exitValue();
                    exited = true;
                    break;
                } catch (IllegalThreadStateException stillRunning) {
                    try { Thread.sleep(50L); } catch (InterruptedException ignored) { break; }
                }
            }
            if (!exited && android.os.Build.VERSION.SDK_INT >= 26) {
                try { xvfbProc.destroyForcibly(); } catch (Throwable ignored) {}
                for (int i = 0; i < 10; i++) {
                    try {
                        xvfbProc.exitValue();
                        break;
                    } catch (IllegalThreadStateException stillRunning) {
                        try { Thread.sleep(50L); } catch (InterruptedException ignored) { break; }
                    }
                }
            }
        }
        if (mRuntimeDir != null) {
            try {
                File tmpDir = new File(mRuntimeDir, "tmp");
                File[] tmpFiles = tmpDir.listFiles();
                if (tmpFiles != null) {
                    for (File tf : tmpFiles) {
                        String n = tf.getName();
                        if (n.endsWith("-lock") && (n.startsWith(".X") || n.startsWith(".tX"))) {
                            tf.delete();
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        mUsingNativeXvfb = false;
        try {
            if (mServerSocket != null) mServerSocket.close();
        } catch (Throwable ignored) {}
        mServerSocket = null;
        for (ClientSession c : mClients) {
            c.closeQuietly();
        }
        mClients.clear();
        try {
            mKeyEventExecutor.shutdownNow();
        } catch (Throwable ignored) {}
    }

    /**
     * 向当前活跃的 MUGEN / Wine 窗口注入 X11 键盘事件
     */
    public void injectKeyEvent(int x11KeySym, int winScanCode, boolean pressed) {
        if (!mRunning.get() || x11KeySym == 0) return;
        if (!mUsingNativeXvfb && mClients.isEmpty()) return;
        Integer kcObj = mKeysymToKeycode.get(x11KeySym);
        if (kcObj == null) {
            // 尝试大小写回退
            if (x11KeySym >= 'A' && x11KeySym <= 'Z') {
                kcObj = mKeysymToKeycode.get(x11KeySym + 32);
            }
        }
        if (kcObj == null) return;
        final int eventType = pressed ? 2 : 3;
        final int keycode = kcObj;

        try {
            if (!mKeyEventExecutor.isShutdown()) {
                if (mUsingNativeXvfb) {
                    mKeyEventExecutor.execute(new Runnable() {
                        @Override
                        public void run() {
                            sendXtestKey(eventType, keycode);
                        }
                    });
                } else {
                    final int targetWin = (mActiveRenderWindowId != ROOT_WINDOW_ID) ? mActiveRenderWindowId : mFocusedWindowId;
                    final int ts = (int) (System.currentTimeMillis() & 0x7FFFFFFFL);
                    mKeyEventExecutor.execute(new Runnable() {
                        @Override
                        public void run() {
                            if (!mRunning.get()) return;
                            for (ClientSession c : mClients) {
                                try {
                                    c.sendKeyEvent(eventType, keycode, ts, targetWin);
                                } catch (Throwable ignored) {}
                            }
                        }
                    });
                }
            }
        } catch (Throwable ignored) {}
    }

    private void initPredefinedAtoms() {
        String[] std = {
            null, "PRIMARY", "SECONDARY", "ARC", "ATOM", "BITMAP", "CARDINAL", "COLORMAP",
            "CURSOR", "CUT_BUFFER0", "CUT_BUFFER1", "CUT_BUFFER2", "CUT_BUFFER3", "CUT_BUFFER4",
            "CUT_BUFFER5", "CUT_BUFFER6", "CUT_BUFFER7", "DRAWABLE", "FONT", "INTEGER", "PIXMAP",
            "POINT", "RECTANGLE", "RESOURCE_MANAGER", "RGB_COLOR_MAP", "RGB_BEST_MAP",
            "RGB_BLUE_MAP", "RGB_DEFAULT_MAP", "RGB_GRAY_MAP", "RGB_GREEN_MAP", "RGB_RED_MAP",
            "STRING", "VISUALID", "WINDOW", "WM_COMMAND", "WM_HINTS", "WM_CLIENT_MACHINE",
            "WM_ICON_NAME", "WM_ICON_SIZE", "WM_NAME", "WM_NORMAL_HINTS", "WM_SIZE_HINTS",
            "WM_ZOOM_HINTS", "MIN_SPACE", "NORM_SPACE", "MAX_SPACE", "END_SPACE", "SUPERSCRIPT_X",
            "SUPERSCRIPT_Y", "SUBSCRIPT_X", "SUBSCRIPT_Y", "UNDERLINE_POSITION", "UNDERLINE_THICKNESS",
            "STRIKEOUT_ASCENT", "STRIKEOUT_DESCENT", "ITALIC_ANGLE", "X_HEIGHT", "QUAD_WIDTH",
            "WEIGHT", "POINT_SIZE", "RESOLUTION", "COPYRIGHT", "NOTICE", "FONT_NAME", "FAMILY_NAME",
            "FULL_NAME", "CAP_HEIGHT", "WM_CLASS", "WM_TRANSIENT_FOR"
        };
        for (int i = 1; i < std.length; i++) {
            mAtomsById.put(i, std[i]);
            mAtomsByName.put(std[i], i);
        }
        String[] extra = {
            "WM_PROTOCOLS", "WM_DELETE_WINDOW", "WM_STATE", "UTF8_STRING",
            "_NET_SUPPORTED", "_NET_WM_NAME", "_NET_WM_STATE", "_NET_WM_STATE_FULLSCREEN",
            "_NET_WM_WINDOW_TYPE", "_NET_WM_WINDOW_TYPE_NORMAL", "_NET_ACTIVE_WINDOW",
            "_MOTIF_WM_HINTS", "CLIPBOARD", "TARGETS"
        };
        for (String name : extra) {
            internAtomLocked(name, false);
        }
    }

    private int internAtomLocked(String name, boolean onlyIfExists) {
        Integer existing = mAtomsByName.get(name);
        if (existing != null) return existing;
        if (onlyIfExists) return 0;
        int id = mNextAtomId++;
        mAtomsById.put(id, name);
        mAtomsByName.put(name, id);
        return id;
    }

    private void mapKey(int keycode, int keysym) {
        if (keycode >= MIN_KEYCODE && keycode <= MAX_KEYCODE) {
            mKeycodeToKeysym[keycode] = keysym;
            mKeysymToKeycode.put(keysym, keycode);
        }
    }

    private void initKeymap() {
        // 标准 evdev+8 X11 键码表（与 Wine winex11.drv 默认扫描码完全兼容）
        mapKey(9, 0xFF1B);   // Escape
        mapKey(10, '1'); mapKey(11, '2'); mapKey(12, '3'); mapKey(13, '4'); mapKey(14, '5');
        mapKey(15, '6'); mapKey(16, '7'); mapKey(17, '8'); mapKey(18, '9'); mapKey(19, '0');
        mapKey(20, '-'); mapKey(21, '='); mapKey(22, 0xFF08); mapKey(23, 0xFF09);
        mapKey(24, 'q'); mapKey(25, 'w'); mapKey(26, 'e'); mapKey(27, 'r'); mapKey(28, 't');
        mapKey(29, 'y'); mapKey(30, 'u'); mapKey(31, 'i'); mapKey(32, 'o'); mapKey(33, 'p');
        mapKey(34, '['); mapKey(35, ']'); mapKey(36, 0xFF0D); // Return
        mapKey(37, 0xFFE3); // Control_L
        mapKey(38, 'a'); mapKey(39, 's'); mapKey(40, 'd'); mapKey(41, 'f'); mapKey(42, 'g');
        mapKey(43, 'h'); mapKey(44, 'j'); mapKey(45, 'k'); mapKey(46, 'l');
        mapKey(47, ';'); mapKey(48, '\'');
        mapKey(50, 0xFFE1); // Shift_L
        mapKey(52, 'z'); mapKey(53, 'x'); mapKey(54, 'c'); mapKey(55, 'v'); mapKey(56, 'b');
        mapKey(57, 'n'); mapKey(58, 'm'); mapKey(59, ','); mapKey(60, '.'); mapKey(61, '/');
        mapKey(62, 0xFFE2); // Shift_R
        mapKey(64, 0xFFE9); // Alt_L
        mapKey(65, 0x0020); // Space
        mapKey(67, 0xFFBE); mapKey(68, 0xFFBF); mapKey(69, 0xFFC0); mapKey(70, 0xFFC1);
        mapKey(71, 0xFFC2); mapKey(72, 0xFFC3); mapKey(73, 0xFFC4); mapKey(74, 0xFFC5);
        mapKey(75, 0xFFC6); mapKey(76, 0xFFC7); mapKey(95, 0xFFC8); mapKey(96, 0xFFC9);
        // 小键盘 0..9
        mapKey(90, 0xFFB0); mapKey(87, 0xFFB1); mapKey(88, 0xFFB2); mapKey(89, 0xFFB3);
        mapKey(83, 0xFFB4); mapKey(84, 0xFFB5); mapKey(85, 0xFFB6);
        mapKey(79, 0xFFB7); mapKey(80, 0xFFB8); mapKey(81, 0xFFB9);
        mapKey(105, 0xFFE4); // Control_R
        mapKey(108, 0xFFEA); // Alt_R
        mapKey(111, 0xFF52); // Up
        mapKey(113, 0xFF51); // Left
        mapKey(114, 0xFF53); // Right
        mapKey(116, 0xFF54); // Down
    }

    // =========================================================================
    // 单个 X11 客户端连接会话
    // =========================================================================
    private final class ClientSession implements Runnable {
        private final Socket socket;
        private final int resourceIdBase;
        private DataInputStream in;
        private BufferedOutputStream out;
        private final Object writeLock = new Object();
        private boolean littleEndian = true;
        private int sequenceNumber = 0;
        private boolean bigRequestsEnabled = false;
        private volatile boolean closed = false;

        ClientSession(Socket socket, int resourceIdBase) {
            this.socket = socket;
            this.resourceIdBase = resourceIdBase;
        }

        @Override
        public void run() {
            try {
                in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 262144));
                out = new BufferedOutputStream(socket.getOutputStream(), 65536);

                if (!performHandshake()) {
                    closeQuietly();
                    return;
                }
                logDiag("Client connected (base=0x" + Integer.toHexString(resourceIdBase) + ")");

                while (mRunning.get() && !closed) {
                    int opcode;
                    try {
                        opcode = in.readUnsignedByte();
                    } catch (EOFException eof) {
                        break;
                    }
                    int dataByte = in.readUnsignedByte();
                    int lenWords = readU16();
                    int payloadBytes;
                    if (lenWords == 0 && bigRequestsEnabled) {
                        int bigWords = readU32();
                        payloadBytes = Math.max(0, (bigWords - 2) * 4);
                    } else {
                        payloadBytes = Math.max(0, (lenWords - 1) * 4);
                    }

                    byte[] payload = new byte[payloadBytes];
                    if (payloadBytes > 0) {
                        in.readFully(payload);
                    }
                    sequenceNumber = (sequenceNumber + 1) & 0xFFFF;
                    handleRequest(opcode, dataByte, payload);
                }
            } catch (Throwable t) {
                if (mRunning.get() && !closed) {
                    logDiag("Client disconnected: " + t.getClass().getSimpleName() + " " + t.getMessage());
                }
            } finally {
                closeQuietly();
                mClients.remove(this);
            }
        }

        private boolean performHandshake() throws IOException {
            int order = in.readUnsignedByte();
            littleEndian = (order == 'l');
            in.readUnsignedByte(); // pad
            readU16(); // major
            readU16(); // minor
            int authNameLen = readU16();
            int authDataLen = readU16();
            readU16(); // pad
            int skip = pad4(authNameLen) + pad4(authDataLen);
            if (skip > 0) in.skipBytes(skip);

            // 构造 X11R6 Setup Success 响应
            ByteArrayOutputStream body = new ByteArrayOutputStream(512);
            byte[] vendor = "IkemenDroid-MugenX".getBytes(StandardCharsets.US_ASCII);
            int vendorPad = pad4(vendor.length) - vendor.length;

            writeU32(body, 12000000); // release
            writeU32(body, resourceIdBase);
            writeU32(body, 0x001FFFFF); // resource-id-mask
            writeU32(body, 256); // motion-buffer-size
            writeU16(body, vendor.length);
            writeU16(body, 65535); // max-request-length
            body.write(1); // number of screens
            body.write(3); // number of pixmap formats (1, 24, 32)
            body.write(0); // image-byte-order LSBFirst
            body.write(0); // bitmap-bit-order LeastSignificant
            body.write(32); // bitmap-scanline-unit
            body.write(32); // bitmap-scanline-pad
            body.write(MIN_KEYCODE);
            body.write(MAX_KEYCODE);
            writeZeros(body, 4);

            body.write(vendor);
            writeZeros(body, vendorPad);

            // 3 Pixmap formats (each 8 bytes): depth=1/bpp=1, depth=24/bpp=32, depth=32/bpp=32
            writeFormat(body, 1, 1, 32);
            writeFormat(body, 24, 32, 32);
            writeFormat(body, 32, 32, 32);

            // 1 Screen
            writeU32(body, ROOT_WINDOW_ID);
            writeU32(body, DEFAULT_COLORMAP_ID);
            writeU32(body, 0x00FFFFFF); // white pixel
            writeU32(body, 0x00000000); // black pixel
            writeU32(body, 0); // current input masks
            writeU16(body, mScreenWidth);
            writeU16(body, mScreenHeight);
            writeU16(body, Math.max(100, (mScreenWidth * 254) / 960));
            writeU16(body, Math.max(100, (mScreenHeight * 254) / 960));
            writeU16(body, 1); // min installed maps
            writeU16(body, 1); // max installed maps
            writeU32(body, DEFAULT_VISUAL_ID);
            body.write(0); // backing stores
            body.write(0); // save unders
            body.write(24); // root depth
            body.write(2); // allowed depths count (24 and 32)

            // Depth 24 with 1 TrueColor Visual
            body.write(24);
            body.write(0);
            writeU16(body, 1); // visuals count
            writeZeros(body, 4);
            writeVisual(body, DEFAULT_VISUAL_ID);

            // Depth 32 with 1 TrueColor Visual
            body.write(32);
            body.write(0);
            writeU16(body, 1);
            writeZeros(body, 4);
            writeVisual(body, DEFAULT_VISUAL_ID + 1);

            byte[] bodyBytes = body.toByteArray();
            ByteArrayOutputStream hdr = new ByteArrayOutputStream(8 + bodyBytes.length);
            hdr.write(1); // Success
            hdr.write(0);
            writeU16(hdr, 11); // major
            writeU16(hdr, 0);  // minor
            writeU16(hdr, bodyBytes.length / 4);
            hdr.write(bodyBytes);

            synchronized (writeLock) {
                out.write(hdr.toByteArray());
                out.flush();
            }
            return true;
        }

        private void writeFormat(ByteArrayOutputStream b, int depth, int bpp, int pad) {
            b.write(depth);
            b.write(bpp);
            b.write(pad);
            writeZeros(b, 5);
        }

        private void writeVisual(ByteArrayOutputStream b, int visualId) {
            writeU32(b, visualId);
            b.write(4); // TrueColor
            b.write(8); // bits-per-rgb-value
            writeU16(b, 256); // colormap-entries
            writeU32(b, 0x00FF0000); // red mask
            writeU32(b, 0x0000FF00); // green mask
            writeU32(b, 0x000000FF); // blue mask
            writeZeros(b, 4);
        }

        private void handleRequest(int opcode, int dataByte, byte[] p) throws IOException {
            switch (opcode) {
                case 1: { // CreateWindow
                    int wid = getU32(p, 0);
                    int parent = getU32(p, 4);
                    int x = getI16(p, 8);
                    int y = getI16(p, 10);
                    int w = getU16(p, 12);
                    int h = getU16(p, 14);
                    synchronized (mStateLock) {
                        XDrawable win = new XDrawable(wid, true, parent, x, y, w, h, dataByte, this);
                        mDrawables.put(wid, win);
                    }
                    if (w >= 64 && h >= 64) {
                        logDiag("CreateWindow 0x" + Integer.toHexString(wid)
                                + " parent=0x" + Integer.toHexString(parent) + " (" + w + "x" + h + ")");
                    }
                    break;
                }
                case 2: // ChangeWindowAttributes
                    break;
                case 3: { // GetWindowAttributes
                    int wid = getU32(p, 0);
                    boolean mapped = false;
                    synchronized (mStateLock) {
                        XDrawable d = mDrawables.get(wid);
                        if (d != null) mapped = d.mapped;
                    }
                    ByteArrayOutputStream r = new ByteArrayOutputStream(44);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 3); // 3 extra 4-byte words (total 44 bytes)
                    writeU32(r, DEFAULT_VISUAL_ID);
                    writeU16(r, 1); // InputOutput
                    r.write(0); r.write(0);
                    writeU32(r, 0); writeU32(r, 0);
                    r.write(0); r.write(1); // mapIsInstalled
                    r.write(mapped ? 2 : 0); // IsViewable / IsUnmapped
                    r.write(0);
                    writeU32(r, DEFAULT_COLORMAP_ID);
                    writeU32(r, 0); writeU32(r, 0);
                    writeU16(r, 0); writeU16(r, 0);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 4: { // DestroyWindow
                    int wid = getU32(p, 0);
                    synchronized (mStateLock) {
                        if (wid != ROOT_WINDOW_ID) mDrawables.remove(wid);
                        if (mActiveRenderWindowId == wid) mActiveRenderWindowId = ROOT_WINDOW_ID;
                    }
                    break;
                }
                case 8: { // MapWindow
                    int wid = getU32(p, 0);
                    int x = 0, y = 0, w = mScreenWidth, h = mScreenHeight;
                    synchronized (mStateLock) {
                        XDrawable d = mDrawables.get(wid);
                        if (d != null) {
                            d.mapped = true;
                            x = d.x;
                            y = d.y;
                            w = d.width;
                            h = d.height;
                            if (w >= 160 && h >= 120) {
                                mActiveRenderWindowId = wid;
                                mFocusedWindowId = wid;
                                mActiveWinW = w;
                                mActiveWinH = h;
                            }
                        }
                    }
                    mMapWindowCount++;
                    logDiag("MapWindow 0x" + Integer.toHexString(wid) + " (" + w + "x" + h + ")");
                    sendConfigureNotify(wid, x, y, w, h);
                    sendMapAndExposeEvents(wid, w, h);
                    break;
                }
                case 9: { // MapSubwindows
                    int parentWid = getU32(p, 0);
                    List<XDrawable> children = new ArrayList<>();
                    synchronized (mStateLock) {
                        for (XDrawable d : mDrawables.values()) {
                            if (d.isWindow && d.parentId == parentWid && d.id != parentWid) {
                                d.mapped = true;
                                children.add(d);
                                if (d.width >= 160 && d.height >= 120) {
                                    mActiveRenderWindowId = d.id;
                                    mFocusedWindowId = d.id;
                                    mActiveWinW = d.width;
                                    mActiveWinH = d.height;
                                }
                            }
                        }
                    }
                    for (XDrawable c : children) {
                        mMapWindowCount++;
                        logDiag("MapSubwindow 0x" + Integer.toHexString(c.id) + " (" + c.width + "x" + c.height + ")");
                        sendMapAndExposeEvents(c.id, c.width, c.height);
                    }
                    break;
                }
                case 10: { // UnmapWindow
                    int wid = getU32(p, 0);
                    synchronized (mStateLock) {
                        XDrawable d = mDrawables.get(wid);
                        if (d != null) d.mapped = false;
                    }
                    break;
                }
                case 12: { // ConfigureWindow
                    int wid = getU32(p, 0);
                    int mask = getU16(p, 4);
                    int off = 8;
                    boolean sendNotify = false;
                    int nx = 0, ny = 0, nw = 0, nh = 0;
                    synchronized (mStateLock) {
                        XDrawable d = mDrawables.get(wid);
                        if (d != null) {
                            if ((mask & 0x01) != 0 && off + 4 <= p.length) { d.x = getI16(p, off); off += 4; }
                            if ((mask & 0x02) != 0 && off + 4 <= p.length) { d.y = getI16(p, off); off += 4; }
                            if ((mask & 0x04) != 0 && off + 4 <= p.length) { d.width = Math.max(1, getU16(p, off)); off += 4; }
                            if ((mask & 0x08) != 0 && off + 4 <= p.length) { d.height = Math.max(1, getU16(p, off)); off += 4; }
                            nx = d.x; ny = d.y; nw = d.width; nh = d.height;
                            sendNotify = d.isWindow;
                            if (d.isWindow && d.mapped && d.width >= 320 && d.height >= 200) {
                                mActiveRenderWindowId = wid;
                                mFocusedWindowId = wid;
                                mActiveWinW = d.width;
                                mActiveWinH = d.height;
                            }
                        }
                    }
                    if (sendNotify) {
                        sendConfigureNotify(wid, nx, ny, nw, nh);
                    }
                    break;
                }
                case 14: { // GetGeometry
                    int did = getU32(p, 0);
                    int x = 0, y = 0, w = mScreenWidth, h = mScreenHeight, depth = 24;
                    synchronized (mStateLock) {
                        XDrawable d = mDrawables.get(did);
                        if (d != null) {
                            x = d.x; y = d.y; w = d.width; h = d.height; depth = d.depth;
                        }
                    }
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(depth);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU32(r, ROOT_WINDOW_ID);
                    writeU16(r, x); writeU16(r, y);
                    writeU16(r, w); writeU16(r, h);
                    writeU16(r, 0); // border
                    writeZeros(r, 10);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 15: { // QueryTree
                    int wid = getU32(p, 0);
                    int parent = 0;
                    List<Integer> children = new ArrayList<>();
                    synchronized (mStateLock) {
                        XDrawable d = mDrawables.get(wid);
                        if (d != null) parent = d.parentId;
                        for (XDrawable c : mDrawables.values()) {
                            if (c.isWindow && c.parentId == wid && c.id != wid) children.add(c.id);
                        }
                    }
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32 + children.size() * 4);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, children.size());
                    writeU32(r, ROOT_WINDOW_ID);
                    writeU32(r, parent);
                    writeU16(r, children.size());
                    writeZeros(r, 14);
                    for (int cid : children) writeU32(r, cid);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 16: { // InternAtom
                    int nlen = getU16(p, 0);
                    String name = (4 + nlen <= p.length)
                            ? new String(p, 4, nlen, StandardCharsets.US_ASCII) : "";
                    int atom;
                    synchronized (mStateLock) {
                        atom = internAtomLocked(name, dataByte != 0);
                    }
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU32(r, atom);
                    writeZeros(r, 20);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 17: { // GetAtomName
                    int atom = getU32(p, 0);
                    String name;
                    synchronized (mStateLock) {
                        name = mAtomsById.get(atom);
                    }
                    if (name == null) name = "";
                    byte[] nb = name.getBytes(StandardCharsets.US_ASCII);
                    int pad = pad4(nb.length) - nb.length;
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32 + nb.length + pad);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, (nb.length + pad) / 4);
                    writeU16(r, nb.length);
                    writeZeros(r, 22);
                    r.write(nb);
                    writeZeros(r, pad);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 18: { // ChangeProperty
                    int wid = getU32(p, 0);
                    int propAtom = getU32(p, 4);
                    int typeAtom = getU32(p, 8);
                    int format = p[12] & 0xFF;
                    int numItems = getU32(p, 16);
                    int byteLen = Math.min(Math.max(0, p.length - 20), numItems * Math.max(1, format / 8));
                    byte[] val = new byte[byteLen];
                    if (byteLen > 0) System.arraycopy(p, 20, val, 0, byteLen);
                    synchronized (mStateLock) {
                        XDrawable d = mDrawables.get(wid);
                        if (d != null) d.properties.put(propAtom, new XProperty(typeAtom, format, val));
                    }
                    break;
                }
                case 19: { // DeleteProperty
                    int wid = getU32(p, 0);
                    int propAtom = getU32(p, 4);
                    synchronized (mStateLock) {
                        XDrawable d = mDrawables.get(wid);
                        if (d != null) d.properties.remove(propAtom);
                    }
                    break;
                }
                case 20: { // GetProperty
                    int wid = getU32(p, 0);
                    int propAtom = getU32(p, 4);
                    XProperty prop = null;
                    synchronized (mStateLock) {
                        XDrawable d = mDrawables.get(wid);
                        if (d != null) prop = d.properties.get(propAtom);
                    }
                    if (prop == null || prop.data == null) {
                        ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                        r.write(1); r.write(0);
                        writeU16(r, sequenceNumber);
                        writeU32(r, 0);
                        writeU32(r, 0); writeU32(r, 0); writeU32(r, 0);
                        writeZeros(r, 12);
                        sendRaw(r.toByteArray());
                    } else {
                        int pad = pad4(prop.data.length) - prop.data.length;
                        int items = prop.data.length / Math.max(1, prop.format / 8);
                        ByteArrayOutputStream r = new ByteArrayOutputStream(32 + prop.data.length + pad);
                        r.write(1); r.write(prop.format);
                        writeU16(r, sequenceNumber);
                        writeU32(r, (prop.data.length + pad) / 4);
                        writeU32(r, prop.type);
                        writeU32(r, 0); // bytes after
                        writeU32(r, items);
                        writeZeros(r, 12);
                        r.write(prop.data);
                        writeZeros(r, pad);
                        sendRaw(r.toByteArray());
                    }
                    break;
                }
                case 21: { // ListProperties
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU16(r, 0);
                    writeZeros(r, 22);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 23: { // GetSelectionOwner
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU32(r, 0);
                    writeZeros(r, 20);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 26: // GrabPointer
                case 31: { // GrabKeyboard
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0); // Success
                    writeU16(r, sequenceNumber);
                    writeZeros(r, 28);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 38: { // QueryPointer
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(1); // sameScreen = true
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU32(r, ROOT_WINDOW_ID);
                    writeU32(r, 0);
                    writeU16(r, mScreenWidth / 2); writeU16(r, mScreenHeight / 2);
                    writeU16(r, mScreenWidth / 2); writeU16(r, mScreenHeight / 2);
                    writeU16(r, 0);
                    writeZeros(r, 6);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 40: { // TranslateCoordinates
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(1);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU32(r, 0);
                    writeU16(r, getI16(p, 8));
                    writeU16(r, getI16(p, 10));
                    writeZeros(r, 16);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 42: { // SetInputFocus
                    int wid = getU32(p, 0);
                    if (wid != 0 && wid != 1) mFocusedWindowId = wid;
                    break;
                }
                case 43: { // GetInputFocus
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(1); // revertTo PointerRoot
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU32(r, mFocusedWindowId);
                    writeZeros(r, 20);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 44: { // QueryKeymap
                    ByteArrayOutputStream r = new ByteArrayOutputStream(40);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 2);
                    writeZeros(r, 32);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 53: { // CreatePixmap
                    int pid = getU32(p, 0);
                    int w = getU16(p, 8);
                    int h = getU16(p, 10);
                    synchronized (mStateLock) {
                        XDrawable pm = new XDrawable(pid, false, 0, 0, 0, w, h, dataByte, this);
                        mDrawables.put(pid, pm);
                    }
                    break;
                }
                case 54: { // FreePixmap
                    int pid = getU32(p, 0);
                    synchronized (mStateLock) { mDrawables.remove(pid); }
                    break;
                }
                case 55: { // CreateGC
                    int gid = getU32(p, 0);
                    int mask = getU32(p, 8);
                    synchronized (mStateLock) {
                        XGC gc = new XGC(gid);
                        applyGcValues(gc, mask, p, 12);
                        mGCs.put(gid, gc);
                    }
                    break;
                }
                case 56: { // ChangeGC
                    int gid = getU32(p, 0);
                    int mask = getU32(p, 4);
                    synchronized (mStateLock) {
                        XGC gc = mGCs.get(gid);
                        if (gc != null) applyGcValues(gc, mask, p, 8);
                    }
                    break;
                }
                case 60: { // FreeGC
                    int gid = getU32(p, 0);
                    synchronized (mStateLock) { mGCs.remove(gid); }
                    break;
                }
                case 70: { // PolyFillRectangle（仅更新离屏缓冲，不把纯色清屏当有效游戏帧推上屏）
                    int did = getU32(p, 0);
                    int gid = getU32(p, 4);
                    synchronized (mStateLock) {
                        XDrawable dst = mDrawables.get(did);
                        XGC gc = mGCs.get(gid);
                        int color = (gc != null) ? gc.foreground : 0xFF000000;
                        if (dst != null) {
                            dst.ensureBuffer();
                            for (int off = 8; off + 8 <= p.length; off += 8) {
                                int rx = getI16(p, off);
                                int ry = getI16(p, off + 2);
                                int rw = getU16(p, off + 4);
                                int rh = getU16(p, off + 6);
                                int x0 = Math.max(0, rx);
                                int y0 = Math.max(0, ry);
                                int x1 = Math.min(dst.width, rx + rw);
                                int y1 = Math.min(dst.height, ry + rh);
                                if (x0 < x1 && y0 < y1) {
                                    for (int row = y0; row < y1; row++) {
                                        Arrays.fill(dst.pixels, row * dst.width + x0, row * dst.width + x1, color);
                                    }
                                }
                            }
                        }
                    }
                    break;
                }
                case 62: { // CopyArea
                    mCopyAreaCount++;
                    int srcId = getU32(p, 0);
                    int dstId = getU32(p, 4);
                    int srcX = getI16(p, 12);
                    int srcY = getI16(p, 14);
                    int dstX = getI16(p, 16);
                    int dstY = getI16(p, 18);
                    int w = getU16(p, 20);
                    int h = getU16(p, 22);
                    int[] notifyPixels = null;
                    int notifyW = 0, notifyH = 0;
                    synchronized (mStateLock) {
                        XDrawable src = mDrawables.get(srcId);
                        XDrawable dst = mDrawables.get(dstId);
                        if (src != null && dst != null && src.pixels != null) {
                            dst.ensureBuffer();
                            for (int row = 0; row < h; row++) {
                                int sy = srcY + row;
                                int dy = dstY + row;
                                if (sy < 0 || sy >= src.height || dy < 0 || dy >= dst.height) continue;
                                int sx0 = Math.max(0, srcX);
                                int dx0 = Math.max(0, dstX);
                                int copyW = Math.min(w, Math.min(src.width - sx0, dst.width - dx0));
                                if (copyW > 0) {
                                    System.arraycopy(src.pixels, sy * src.width + sx0,
                                            dst.pixels, dy * dst.width + dx0, copyW);
                                }
                            }
                            if (dst.isWindow && dst.width >= 64 && dst.height >= 64) {
                                notifyPixels = dst.pixels;
                                notifyW = dst.width;
                                notifyH = dst.height;
                            }
                        }
                    }
                    if (notifyPixels != null) notifyFrame(notifyPixels, notifyW, notifyH);
                    break;
                }
                case 72: { // PutImage
                    mPutImageCount++;
                    int format = dataByte; // 2 = ZPixmap
                    int did = getU32(p, 0);
                    int w = getU16(p, 8);
                    int h = getU16(p, 10);
                    int dstX = getI16(p, 12);
                    int dstY = getI16(p, 14);
                    int depth = (p.length > 17) ? (p[17] & 0xFF) : 0;
                    if (format == 2 && (depth == 24 || depth == 32) && p.length >= 20) {
                        int[] notifyPixels = null;
                        int notifyW = 0, notifyH = 0;
                        synchronized (mStateLock) {
                            XDrawable dst = mDrawables.get(did);
                            mLastPutInfo = "did=0x" + Integer.toHexString(did)
                                    + " win=" + (dst != null && dst.isWindow)
                                    + " " + w + "x" + h + " d=" + depth
                                    + (dst != null ? (" dst=" + dst.width + "x" + dst.height) : " dst=null");
                            if (mPutImageCount == 1) logDiag("First PutImage: " + mLastPutInfo);
                            if (dst != null) {
                                dst.ensureBuffer();
                                int dataOff = 20;
                                int strideBytes = w * 4;
                                for (int row = 0; row < h; row++) {
                                    int dy = dstY + row;
                                    if (dy < 0 || dy >= dst.height) continue;
                                    int rowByteOff = dataOff + row * strideBytes;
                                    if (rowByteOff + strideBytes > p.length) break;
                                    int dstRowOff = dy * dst.width;
                                    for (int col = 0; col < w; col++) {
                                        int dx = dstX + col;
                                        if (dx < 0 || dx >= dst.width) continue;
                                        int bo = rowByteOff + (col << 2);
                                        int b = p[bo] & 0xFF;
                                        int g = p[bo + 1] & 0xFF;
                                        int r = p[bo + 2] & 0xFF;
                                        dst.pixels[dstRowOff + dx] = 0xFF000000 | (r << 16) | (g << 8) | b;
                                    }
                                }
                                if (dst.isWindow && dst.width >= 64 && dst.height >= 64) {
                                    notifyPixels = dst.pixels;
                                    notifyW = dst.width;
                                    notifyH = dst.height;
                                }
                            }
                        }
                        if (notifyPixels != null) notifyFrame(notifyPixels, notifyW, notifyH);
                    } else {
                        mLastPutInfo = "skip fmt=" + format + " d=" + depth + " " + w + "x" + h + " len=" + p.length;
                    }
                    break;
                }
                case 73: { // GetImage
                    int w = Math.max(1, getU16(p, 8));
                    int h = Math.max(1, getU16(p, 10));
                    int dataBytes = w * h * 4;
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32 + dataBytes);
                    r.write(1); r.write(24);
                    writeU16(r, sequenceNumber);
                    writeU32(r, dataBytes / 4);
                    writeU32(r, DEFAULT_VISUAL_ID);
                    writeZeros(r, 20);
                    writeZeros(r, dataBytes);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 84: { // AllocColor
                    int r16 = getU16(p, 4);
                    int g16 = getU16(p, 6);
                    int b16 = getU16(p, 8);
                    int pixel = ((r16 >>> 8) << 16) | ((g16 >>> 8) << 8) | (b16 >>> 8);
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU16(r, r16); writeU16(r, g16); writeU16(r, b16);
                    writeU16(r, 0);
                    writeU32(r, pixel);
                    writeZeros(r, 12);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 98: { // QueryExtension
                    int nlen = getU16(p, 0);
                    String ext = (4 + nlen <= p.length)
                            ? new String(p, 4, nlen, StandardCharsets.US_ASCII) : "";
                    boolean present = "BIG-REQUESTS".equals(ext);
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    r.write(present ? 1 : 0);
                    r.write(present ? BIG_REQUESTS_OPCODE : 0);
                    r.write(0); r.write(0);
                    writeZeros(r, 20);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 99: { // ListExtensions
                    byte[] name = "BIG-REQUESTS".getBytes(StandardCharsets.US_ASCII);
                    int total = 1 + name.length;
                    int pad = pad4(total) - total;
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32 + total + pad);
                    r.write(1); r.write(1);
                    writeU16(r, sequenceNumber);
                    writeU32(r, (total + pad) / 4);
                    writeZeros(r, 24);
                    r.write(name.length);
                    r.write(name);
                    writeZeros(r, pad);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 101: { // GetKeyboardMapping
                    int first = p[0] & 0xFF;
                    int count = p[1] & 0xFF;
                    int symsPerCode = 2;
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32 + count * symsPerCode * 4);
                    r.write(1); r.write(symsPerCode);
                    writeU16(r, sequenceNumber);
                    writeU32(r, count * symsPerCode);
                    writeZeros(r, 24);
                    for (int i = 0; i < count; i++) {
                        int kc = first + i;
                        int sym = (kc >= 0 && kc < 256) ? mKeycodeToKeysym[kc] : 0;
                        int upper = (sym >= 'a' && sym <= 'z') ? (sym - 32) : sym;
                        writeU32(r, sym);
                        writeU32(r, upper);
                    }
                    sendRaw(r.toByteArray());
                    break;
                }
                case 103: { // GetKeyboardControl
                    ByteArrayOutputStream r = new ByteArrayOutputStream(52);
                    r.write(1); r.write(1);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 5);
                    writeZeros(r, 44);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 117: { // GetPointerMapping
                    ByteArrayOutputStream r = new ByteArrayOutputStream(36);
                    r.write(1); r.write(3);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 1);
                    writeZeros(r, 24);
                    r.write(1); r.write(2); r.write(3); r.write(0);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 119: { // GetModifierMapping
                    ByteArrayOutputStream r = new ByteArrayOutputStream(48);
                    r.write(1); r.write(2); // 2 keycodes per modifier
                    writeU16(r, sequenceNumber);
                    writeU32(r, 4);
                    writeZeros(r, 24);
                    // Shift, Lock, Control, Mod1(Alt), Mod2..Mod5
                    byte[] mods = { 50, 62, 0, 0, 37, 105, 64, 108, 0, 0, 0, 0, 0, 0, 0, 0 };
                    r.write(mods);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 47: { // QueryFont（返回合法空字体度量，防止 _XReply 死等）
                    ByteArrayOutputStream r = new ByteArrayOutputStream(60);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 7); // (60 - 32) / 4
                    writeZeros(r, 52);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 49: // ListFonts
                case 52: { // GetFontPath
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU16(r, 0);
                    writeZeros(r, 22);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 85: { // AllocNamedColor
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU32(r, 0x00FFFFFF); // pixel
                    writeU16(r, 0xFFFF); writeU16(r, 0xFFFF); writeU16(r, 0xFFFF);
                    writeU16(r, 0xFFFF); writeU16(r, 0xFFFF); writeU16(r, 0xFFFF);
                    writeZeros(r, 8);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 91: { // QueryColors
                    int count = (p.length >= 4) ? ((p.length - 4) / 4) : 0;
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32 + count * 8);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, count * 2);
                    writeU16(r, count);
                    writeZeros(r, 22);
                    for (int i = 0; i < count; i++) {
                        int px = getU32(p, 4 + i * 4);
                        int r8 = (px >>> 16) & 0xFF;
                        int g8 = (px >>> 8) & 0xFF;
                        int b8 = px & 0xFF;
                        writeU16(r, r8 | (r8 << 8));
                        writeU16(r, g8 | (g8 << 8));
                        writeU16(r, b8 | (b8 << 8));
                        writeU16(r, 0);
                    }
                    sendRaw(r.toByteArray());
                    break;
                }
                case 92: { // LookupColor
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU16(r, 0xFFFF); writeU16(r, 0xFFFF); writeU16(r, 0xFFFF);
                    writeU16(r, 0xFFFF); writeU16(r, 0xFFFF); writeU16(r, 0xFFFF);
                    writeZeros(r, 12);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 97: { // QueryBestSize（winex11 光标初始化必调）
                    int rw = Math.max(1, getU16(p, 4));
                    int rh = Math.max(1, getU16(p, 6));
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU16(r, rw);
                    writeU16(r, rh);
                    writeZeros(r, 20);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 108: { // GetScreenSaver
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeZeros(r, 24);
                    sendRaw(r.toByteArray());
                    break;
                }
                case 110: { // ListHosts
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0); // Disabled
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU16(r, 0);
                    writeZeros(r, 22);
                    sendRaw(r.toByteArray());
                    break;
                }
                case BIG_REQUESTS_OPCODE: { // BigReqEnable
                    bigRequestsEnabled = true;
                    ByteArrayOutputStream r = new ByteArrayOutputStream(32);
                    r.write(1); r.write(0);
                    writeU16(r, sequenceNumber);
                    writeU32(r, 0);
                    writeU32(r, 0x003FFFFF); // ~16 MB single request
                    writeZeros(r, 20);
                    sendRaw(r.toByteArray());
                    break;
                }
                default:
                    mLastUnhandledOpcode = opcode;
                    break;
            }
        }

        private void applyGcValues(XGC gc, int mask, byte[] p, int off) {
            for (int bit = 0; bit < 23 && off + 4 <= p.length; bit++) {
                if ((mask & (1 << bit)) != 0) {
                    int val = getU32(p, off);
                    off += 4;
                    if (bit == 2) gc.foreground = 0xFF000000 | (val & 0x00FFFFFF);
                    else if (bit == 3) gc.background = 0xFF000000 | (val & 0x00FFFFFF);
                }
            }
        }

        private void notifyFrame(int[] pixels, int w, int h) {
            mTotalFrames++;
            if (mTotalFrames == 1) {
                logDiag("First MUGEN frame received (" + w + "x" + h + ")");
            }
            FrameListener fl = mFrameListener;
            if (fl != null) fl.onFrameUpdated(pixels, w, h);
        }

        private void sendMapAndExposeEvents(int wid, int w, int h) {
            // MapNotify (type 19)
            ByteArrayOutputStream ev1 = new ByteArrayOutputStream(32);
            ev1.write(19); ev1.write(0);
            writeU16(ev1, sequenceNumber);
            writeU32(ev1, wid);
            writeU32(ev1, wid);
            ev1.write(0);
            writeZeros(ev1, 19);

            // VisibilityNotify (type 15, state=0 VisibilityUnobscured)
            ByteArrayOutputStream evVis = new ByteArrayOutputStream(32);
            evVis.write(15); evVis.write(0);
            writeU16(evVis, sequenceNumber);
            writeU32(evVis, wid);
            evVis.write(0); // VisibilityUnobscured
            writeZeros(evVis, 23);

            // Expose (type 12)
            ByteArrayOutputStream ev2 = new ByteArrayOutputStream(32);
            ev2.write(12); ev2.write(0);
            writeU16(ev2, sequenceNumber);
            writeU32(ev2, wid);
            writeU16(ev2, 0); writeU16(ev2, 0);
            writeU16(ev2, w); writeU16(ev2, h);
            writeU16(ev2, 0);
            writeZeros(ev2, 14);
            try {
                sendRaw(ev1.toByteArray());
                sendRaw(evVis.toByteArray());
                sendRaw(ev2.toByteArray());
            } catch (Throwable ignored) {}
        }

        private void sendConfigureNotify(int wid, int x, int y, int w, int h) {
            if (closed || out == null) return;
            ByteArrayOutputStream ev = new ByteArrayOutputStream(32);
            ev.write(22); ev.write(0); // ConfigureNotify
            writeU16(ev, sequenceNumber);
            writeU32(ev, wid);
            writeU32(ev, wid);
            writeU32(ev, 0); // above-sibling
            writeU16(ev, x);
            writeU16(ev, y);
            writeU16(ev, w);
            writeU16(ev, h);
            writeU16(ev, 0); // border-width
            ev.write(0); // override-redirect
            writeZeros(ev, 5);
            try {
                sendRaw(ev.toByteArray());
            } catch (Throwable ignored) {}
        }

        void sendKeyEvent(int type, int keycode, int timestamp, int targetWin) {
            if (closed || out == null) return;
            ByteArrayOutputStream ev = new ByteArrayOutputStream(32);
            ev.write(type); // 2 = KeyPress, 3 = KeyRelease
            ev.write(keycode & 0xFF);
            writeU16(ev, sequenceNumber);
            writeU32(ev, timestamp);
            writeU32(ev, ROOT_WINDOW_ID);
            writeU32(ev, targetWin);
            writeU32(ev, 0); // child
            writeU16(ev, mScreenWidth / 2);
            writeU16(ev, mScreenHeight / 2);
            writeU16(ev, mScreenWidth / 2);
            writeU16(ev, mScreenHeight / 2);
            writeU16(ev, 0); // state
            ev.write(1); // sameScreen
            ev.write(0);
            try {
                sendRaw(ev.toByteArray());
            } catch (Throwable ignored) {}
        }

        private void sendRaw(byte[] data) throws IOException {
            synchronized (writeLock) {
                if (closed || out == null) return;
                out.write(data);
                out.flush();
            }
        }

        void closeQuietly() {
            closed = true;
            try { socket.close(); } catch (Throwable ignored) {}
        }

        private int readU16() throws IOException {
            int b0 = in.readUnsignedByte();
            int b1 = in.readUnsignedByte();
            return littleEndian ? (b0 | (b1 << 8)) : ((b0 << 8) | b1);
        }

        private int readU32() throws IOException {
            int b0 = in.readUnsignedByte();
            int b1 = in.readUnsignedByte();
            int b2 = in.readUnsignedByte();
            int b3 = in.readUnsignedByte();
            return littleEndian
                    ? (b0 | (b1 << 8) | (b2 << 16) | (b3 << 24))
                    : ((b0 << 24) | (b1 << 16) | (b2 << 8) | b3);
        }

        private int getU16(byte[] b, int o) {
            if (o + 2 > b.length) return 0;
            int b0 = b[o] & 0xFF, b1 = b[o + 1] & 0xFF;
            return littleEndian ? (b0 | (b1 << 8)) : ((b0 << 8) | b1);
        }

        private int getI16(byte[] b, int o) {
            return (short) getU16(b, o);
        }

        private int getU32(byte[] b, int o) {
            if (o + 4 > b.length) return 0;
            int b0 = b[o] & 0xFF, b1 = b[o + 1] & 0xFF, b2 = b[o + 2] & 0xFF, b3 = b[o + 3] & 0xFF;
            return littleEndian
                    ? (b0 | (b1 << 8) | (b2 << 16) | (b3 << 24))
                    : ((b0 << 24) | (b1 << 16) | (b2 << 8) | b3);
        }

        private void writeU16(ByteArrayOutputStream s, int v) {
            if (littleEndian) {
                s.write(v & 0xFF);
                s.write((v >>> 8) & 0xFF);
            } else {
                s.write((v >>> 8) & 0xFF);
                s.write(v & 0xFF);
            }
        }

        private void writeU32(ByteArrayOutputStream s, int v) {
            if (littleEndian) {
                s.write(v & 0xFF);
                s.write((v >>> 8) & 0xFF);
                s.write((v >>> 16) & 0xFF);
                s.write((v >>> 24) & 0xFF);
            } else {
                s.write((v >>> 24) & 0xFF);
                s.write((v >>> 16) & 0xFF);
                s.write((v >>> 8) & 0xFF);
                s.write(v & 0xFF);
            }
        }

        private void writeZeros(ByteArrayOutputStream s, int count) {
            for (int i = 0; i < count; i++) s.write(0);
        }

        private int pad4(int n) {
            return (n + 3) & ~3;
        }
    }
}