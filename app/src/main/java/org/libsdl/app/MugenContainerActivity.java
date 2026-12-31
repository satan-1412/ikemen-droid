package org.libsdl.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.util.DisplayMetrics;
import android.widget.ScrollView;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MugenContainerActivity - MUGEN 独立模拟容器界面
 * 完整继承 Ikemen GO 安卓版的全套增强能力：
 *  - DynamicGamepadView (虚拟按键/连招/物理手柄/亮度锁定/定时休眠/语言补丁/性能监控/返回桌面)
 *  - ArenaLiveEngineView (PixelCopy 赛场氛围灯/4D震动/弹幕直播间/本地TTS/常亮)
 *  - libgles_vram_proxy.so v7 三级无损虚拟显存代理 + ADPF 120Hz 动态性能提升 (Gladio / VirGL)
 */
public class MugenContainerActivity extends Activity implements MugenCoreEngine.Host, SurfaceHolder.Callback {

    private static final String TAG = "MugenContainer";

    public static final String EXTRA_EXE_PATH = "mugen_exe_path";
    public static final String EXTRA_GAME_ROOT = "mugen_game_root";
    public static final String EXTRA_RENDERER = "mugen_renderer";
    public static final String EXTRA_BOX_PRESET = "mugen_box_preset";
    public static final String EXTRA_CJK_LOCALE = "mugen_cjk_locale";

    private String mExePath;
    private String mGameRoot;
    private String mRendererMode;
    private String mBoxPreset;
    private String mCjkLocale;

    private FrameLayout mRootLayout;
    private SurfaceView mSurfaceView;
    private RelativeLayout mOverlayLayout;
    private DynamicGamepadView mGamepadView;
    private ArenaLiveEngineView mArenaLiveView;
    private TextView mDebugHudView;
    private TextView mStatusBanner;

    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private boolean mDebugHudEnabled = false;
    private boolean mAutoHidePending = false;
    private volatile Process mContainerProcess = null;
    private volatile OutputStream mKeyPipeOut = null;
    private volatile boolean mShuttingDown = false;
    private int mTargetFps = 60;
    private MugenXServer mXServer = null;
    private MugenXRenderer mXRenderer = null;
    private int mXServerWidth = 1280;
    private int mXServerHeight = 720;
    private volatile long mLaunchTimestampMs = 0L;
    private volatile File mLiveLogFile = null;

    public static void start(Context ctx, String exePath, String gameRoot,
                             String rendererMode, String boxPreset, String cjkLocale) {
        Intent it = new Intent(ctx, MugenContainerActivity.class);
        it.putExtra(EXTRA_EXE_PATH, exePath);
        it.putExtra(EXTRA_GAME_ROOT, gameRoot);
        it.putExtra(EXTRA_RENDERER, rendererMode);
        it.putExtra(EXTRA_BOX_PRESET, boxPreset);
        it.putExtra(EXTRA_CJK_LOCALE, cjkLocale);
        if (!(ctx instanceof Activity)) {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        ctx.startActivity(it);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveFullscreen();
        requestHighRefreshRate();

        Intent it = getIntent();
        mExePath = it != null ? it.getStringExtra(EXTRA_EXE_PATH) : "";
        mGameRoot = it != null ? it.getStringExtra(EXTRA_GAME_ROOT) : "";
        mRendererMode = it != null ? it.getStringExtra(EXTRA_RENDERER) : "gladio_vram";
        mBoxPreset = it != null ? it.getStringExtra(EXTRA_BOX_PRESET) : "performance";
        mCjkLocale = it != null ? it.getStringExtra(EXTRA_CJK_LOCALE) : "zh_CN.UTF-8";

        // 1. 构建全屏三层视图栈：SurfaceView -> ArenaLiveEngineView -> DynamicGamepadView -> DebugHUD
        mRootLayout = new FrameLayout(this);
        mRootLayout.setBackgroundColor(Color.BLACK);

        mSurfaceView = new SurfaceView(this);
        mSurfaceView.getHolder().addCallback(this);
        mRootLayout.addView(mSurfaceView, new FrameLayout.LayoutParams(-1, -1));

        mOverlayLayout = new RelativeLayout(this);
        mOverlayLayout.setClickable(false);
        mOverlayLayout.setFocusable(false);
        mRootLayout.addView(mOverlayLayout, new FrameLayout.LayoutParams(-1, -1));

        // 挂载赛场氛围与直播引擎（MUGEN 模式自动启用 PixelCopy 氛围灯，不注入 Ikemen Lua）
        mArenaLiveView = new ArenaLiveEngineView(this);
        mArenaLiveView.attachToRoot(mRootLayout, mOverlayLayout);

        // 挂载完整动态手柄与高级设置引擎
        mGamepadView = new DynamicGamepadView(this);
        mOverlayLayout.addView(mGamepadView, new RelativeLayout.LayoutParams(-1, -1));

        // 挂载可拖动性能与显存监控 HUD
        setupDebugHud();

        // 顶部短暂启动横幅
        mStatusBanner = new TextView(this);
        mStatusBanner.setText(MugenCoreEngine.L("🚀 MUGEN 容器启动中... ") + new File(mExePath).getName());
        mStatusBanner.setTextColor(0xFFE0F2FE);
        mStatusBanner.setTextSize(12f);
        mStatusBanner.setPadding(24, 10, 24, 10);
        GradientDrawable banBg = new GradientDrawable();
        banBg.setColor(0xCC0F172A);
        banBg.setCornerRadius(16f);
        mStatusBanner.setBackground(banBg);
        mStatusBanner.setClickable(true);
        mStatusBanner.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLiveDiagnosticDialog();
            }
        });
        FrameLayout.LayoutParams banLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        banLp.topMargin = 18;
        mRootLayout.addView(mStatusBanner, banLp);

        setContentView(mRootLayout);

        // 同步用户已保存的亮度与 HUD 偏好
        setDebugHudEnabled(mGamepadView.isDebugHudEnabled);
        applyCustomBrightness(mGamepadView.customBrightnessPercent);

        // 读取玩家在整合包卡片中设置的帧率上限（默认 60 原速，0 为不限帧）
        mTargetFps = MugenCoreEngine.consumePendingTargetFps();

        // 启动内置 X11 R6 服务端与 EGL14 硬件直出渲染器（解除 VSync 锁帧以压低输入延迟）
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int screenW = Math.max(dm.widthPixels, dm.heightPixels);
        int screenH = Math.min(dm.widthPixels, dm.heightPixels);
        int xW = Math.min(1280, Math.max(640, screenW));
        int xH = Math.min(720, Math.max(480, screenH));
        mXServerWidth = xW;
        mXServerHeight = xH;

        // 右上角极小诊断入口（画面亮起隐藏顶部横幅后仍可随时查看日志）
        TextView logBtn = new TextView(this);
        logBtn.setText(MugenCoreEngine.L("日志"));
        logBtn.setTextColor(0x99E0F2FE);
        logBtn.setTextSize(10.5f);
        logBtn.setPadding(16, 8, 16, 8);
        GradientDrawable logBg = new GradientDrawable();
        logBg.setColor(0x660F172A);
        logBg.setCornerRadius(12f);
        logBtn.setBackground(logBg);
        logBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLiveDiagnosticDialog();
            }
        });
        FrameLayout.LayoutParams logLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        logLp.topMargin = 18;
        logLp.rightMargin = 18;
        mRootLayout.addView(logBtn, logLp);

        File initRtDir = MugenCoreEngine.RuntimeManager.getRuntimeDir(this);
        String initShortRt = initRtDir.getAbsolutePath();
        File initDataDataRt = new File("/data/data/" + getPackageName() + "/files/mugen_runtime");
        if (initDataDataRt.exists()) {
            initShortRt = initDataDataRt.getAbsolutePath();
        }

        mXRenderer = new MugenXRenderer(false);
        mXServer = new MugenXServer(xW, xH);
        mXServer.setRuntimeContext(initRtDir, initShortRt);
        mXServer.setDirectFrameListener(new MugenXServer.DirectFrameListener() {
            private boolean firstFrameHiddenBanner = false;
            @Override
            public void onDirectFrameUpdated(java.nio.ByteBuffer buffer, int width, int height) {
                if (mXRenderer != null) mXRenderer.submitDirectBuffer(buffer, width, height);
                if (!firstFrameHiddenBanner && mXServer != null && mXServer.getTotalFrames() > 0) {
                    firstFrameHiddenBanner = true;
                    mUiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (mStatusBanner != null) mStatusBanner.setVisibility(View.GONE);
                        }
                    });
                }
            }
        });
        mXServer.setFrameListener(new MugenXServer.FrameListener() {
            private boolean firstFrameHiddenBanner = false;
            @Override
            public void onFrameUpdated(int[] pixels, int width, int height) {
                if (mXRenderer != null) mXRenderer.submitFrame(pixels, width, height);
                if (!firstFrameHiddenBanner) {
                    firstFrameHiddenBanner = true;
                    mUiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (mStatusBanner != null) mStatusBanner.setVisibility(View.GONE);
                        }
                    });
                }
            }
        });
        if (!mXServer.start()) {
            showBannerAndToast(MugenCoreEngine.L("内置 X11 显示服务启动失败"));
        }

        // 注册 MUGEN 活跃会话桥接（直接注入 X11 KeyPress/KeyRelease）
        MugenCoreEngine.KeyBridge.registerActiveSession(mSurfaceView, mGameRoot, new MugenCoreEngine.KeyBridge.MugenKeyListener() {
            @Override
            public void onKeyEvent(int androidKeyCode, int x11KeySym, int winScanCode, boolean pressed) {
                forwardKeyToContainer(androidKeyCode, x11KeySym, winScanCode, pressed);
            }
        });

        // 2. 挂载 v7 三级无损虚拟显存代理到 OpenGL 渲染器 (Gladio / VirGL)
        attachVramProxyIfNeeded();

        // 3. 启动后台 MUGEN 模拟容器进程
        mLaunchTimestampMs = System.currentTimeMillis();
        startMugenContainerProcess();
    }

    private void attachVramProxyIfNeeded() {
        if ("vortek_vk".equals(mRendererMode)) {
            Log.i(TAG, "Renderer is Vortek Vulkan; skipping GLES VRAM proxy.");
            return;
        }
        try {
            boolean is64 = MugenCoreEngine.RuntimeManager.isDevice64Bit();
            long totalMB = MugenCoreEngine.getTotalMemoryMB(this);
            String cachePath = new File(getCacheDir(), "mugen_vram_swap").getAbsolutePath();
            new File(cachePath).mkdirs();
            SDLActivity.nativeInitVramProxy(is64, totalMB, cachePath);
            // 自动挂载到 Gladio / VirGL 渲染器动态库（若存在）
            SDLActivity.nativeAttachRendererLib("libgladiorenderer.so");
            SDLActivity.nativeAttachRendererLib("libvirglrenderer.so");
            Log.i(TAG, "Attached gles_vram_proxy v7 to Gladio/VirGL renderer libs.");
        } catch (Throwable t) {
            Log.w(TAG, "VRAM proxy attach skipped: " + t.getMessage());
        }
    }

    private File findFirstExistingFile(File... candidates) {
        for (File f : candidates) {
            if (f != null && f.exists() && f.isFile()) return f;
        }
        return null;
    }

    private void injectCncDdrawIfNeeded(File rtDir) {
        if (mGameRoot == null || mGameRoot.isEmpty()) return;
        // 自动修正旧版配置残留的 OpenGL 渲染模式，确保直出到内置 MugenXServer (PutImage -> EGL14)
        try {
            File cfg = new File(mGameRoot, "data/mugen.cfg");
            if (cfg.exists() && cfg.isFile()) {
                byte[] rawBytes = new byte[(int) Math.min(cfg.length(), 1024 * 1024)];
                java.io.FileInputStream fis = new java.io.FileInputStream(cfg);
                int read = fis.read(rawBytes);
                fis.close();
                if (read > 0) {
                    String text = new String(rawBytes, 0, read, StandardCharsets.UTF_8);
                    String patched = text.replaceAll("(?im)^\\s*RenderMode\\s*=\\s*(?!System\\b)[^\\r\\n]*$", "RenderMode = System");
                    patched = patched.replaceAll("(?im)^\\s*FullScreen\\s*=\\s*1\\b[^\\r\\n]*$", "FullScreen = 0");
                    if (!patched.equals(text)) {
                        FileOutputStream fos = new FileOutputStream(cfg, false);
                        fos.write(patched.getBytes(StandardCharsets.UTF_8));
                        fos.close();
                    }
                }
            }
        } catch (Throwable ignored) {}

        File src = new File(rtDir, "ddraw/ddraw.dll");
        File ini = new File(mGameRoot, "ddraw.ini");
        File dst = new File(mGameRoot, "ddraw.dll");
        if (ini.exists() && ini.isFile()) {
            try {
                byte[] rawBytes = new byte[(int) Math.min(ini.length(), 256 * 1024)];
                java.io.FileInputStream fis = new java.io.FileInputStream(ini);
                int read = fis.read(rawBytes);
                fis.close();
                if (read > 0) {
                    String text = new String(rawBytes, 0, read, StandardCharsets.UTF_8);
                    String patched = text.replaceAll("(?im)^\\s*renderer\\s*=\\s*(?!gdi\\b)[^\\r\\n]*$", "renderer=gdi");
                    if (!patched.equals(text)) {
                        FileOutputStream fos = new FileOutputStream(ini, false);
                        fos.write(patched.getBytes(StandardCharsets.UTF_8));
                        fos.close();
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (!src.exists() || !ini.exists() || dst.exists()) return;
        java.io.FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new java.io.FileInputStream(src);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } catch (Throwable ignored) {
        } finally {
            if (out != null) { try { out.close(); } catch (Throwable ignored) {} }
            if (in != null) { try { in.close(); } catch (Throwable ignored) {} }
        }
    }

    private void startMugenContainerProcess() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                File rtDir = MugenCoreEngine.RuntimeManager.getRuntimeDir(MugenContainerActivity.this);
                File winePrefix = MugenCoreEngine.RuntimeManager.getWinePrefixDir(MugenContainerActivity.this);
                if (!winePrefix.exists()) winePrefix.mkdirs();

                // 提前检测内部存储剩余空间，避免 Wine 初始化 system.reg 时报 No space left on device
                long freeMB = rtDir.getUsableSpace() / (1024L * 1024L);
                if (freeMB < 64L) {
                    final String lowSpaceMsg = MugenCoreEngine.L("手机内部存储剩余空间不足（当前仅剩 ")
                            + freeMB
                            + MugenCoreEngine.L(" MB），Wine 无法保存注册表 (system.reg)。\n请清理至少 500 MB 内部空间后重试。");
                    mUiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showExitDiagnosticDialog(28, lowSpaceMsg);
                        }
                    });
                    return;
                }

                // WinMUGEN / 1.0 自动注入 cnc-ddraw 与配置修正
                injectCncDdrawIfNeeded(rtDir);

                // 为 Wine 前缀建立标准盘符软链接：G: -> 当前游戏目录，彻底绕开 Android 根目录遍历限制
                String wineLaunchTarget = mExePath;
                try {
                    File activePrefix = new File(rtDir, "home/xuser/.wine");
                    File driveC = new File(activePrefix, "drive_c");
                    File dosDevices = new File(activePrefix, "dosdevices");
                    driveC.mkdirs();
                    dosDevices.mkdirs();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        File linkC = new File(dosDevices, "c:");
                        if (!linkC.exists()) {
                            try { android.system.Os.symlink("../drive_c", linkC.getAbsolutePath()); } catch (Throwable ignored) {}
                        }
                        File linkZ = new File(dosDevices, "z:");
                        if (!linkZ.exists()) {
                            try { android.system.Os.symlink("/", linkZ.getAbsolutePath()); } catch (Throwable ignored) {}
                        }
                        if (mGameRoot != null && !mGameRoot.isEmpty()) {
                            File linkG = new File(dosDevices, "g:");
                            linkG.delete();
                            android.system.Os.symlink(mGameRoot, linkG.getAbsolutePath());
                            String exeName = new File(mExePath).getName();
                            if (exeName != null && !exeName.isEmpty()) {
                                wineLaunchTarget = "G:\\" + exeName;
                            }
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "Setup Wine G: drive failed, fallback to raw path: " + t.getMessage());
                }

                // 完全对齐 Winlator 11.3：跳过 /system/bin/sh，直接拉起 box64/box86 + wine，避免 Bionic sh 撞 glibc libc.so
                boolean is64 = MugenCoreEngine.RuntimeManager.isDevice64Bit();
                File boxBin = is64
                        ? findFirstExistingFile(new File(rtDir, "usr/local/bin/box64"), new File(rtDir, "bin/box64"))
                        : findFirstExistingFile(new File(rtDir, "bin/box86"));
                File wineBin = is64
                        ? findFirstExistingFile(
                                new File(rtDir, "opt/wine/bin/wine"),
                                new File(rtDir, "opt/wine/bin/wine64"),
                                new File(rtDir, "wine/bin/wine64"),
                                new File(rtDir, "wine/bin/wine"))
                        : findFirstExistingFile(new File(rtDir, "wine/bin/wine"));

                if (boxBin == null || wineBin == null) {
                    final String missingMsg = MugenCoreEngine.L("运行环境不完整（缺少 Box 或 Wine 主程序），请重新拉取或导入 .tar.xz 扩展包\n")
                            + "box=" + boxBin + "\nwine=" + wineBin;
                    mUiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showExitDiagnosticDialog(127, missingMsg);
                        }
                    });
                    return;
                }
                File[] execDirs = new File[]{
                        rtDir,
                        new File(rtDir, "lib"),
                        new File(rtDir, "usr"),
                        new File(rtDir, "usr/lib"),
                        new File(rtDir, "usr/local"),
                        new File(rtDir, "usr/local/bin"),
                        new File(rtDir, "bin"),
                        new File(rtDir, "opt"),
                        new File(rtDir, "opt/wine"),
                        new File(rtDir, "opt/wine/bin"),
                        new File(rtDir, "wine"),
                        new File(rtDir, "wine/bin")
                };
                for (File d : execDirs) {
                    if (d.exists() && d.isDirectory()) {
                        d.setExecutable(true, false);
                        d.setReadable(true, false);
                    }
                }
                boxBin.setExecutable(true, false);
                boxBin.setReadable(true, false);
                wineBin.setExecutable(true, false);
                wineBin.setReadable(true, false);
                File wineDir = wineBin.getParentFile();
                if (wineDir != null && wineDir.isDirectory()) {
                    File[] wineTools = wineDir.listFiles();
                    if (wineTools != null) {
                        for (File wt : wineTools) {
                            if (wt.isFile()) {
                                wt.setExecutable(true, false);
                                wt.setReadable(true, false);
                            }
                        }
                    }
                }

                List<String> cmd = new ArrayList<>();
                File ldLinux = is64
                        ? findFirstExistingFile(
                                new File(rtDir, "lib/ld-linux-aarch64.so.1"),
                                new File(rtDir, "usr/lib/ld-linux-aarch64.so.1"))
                        : null;
                if (ldLinux != null) {
                    ldLinux.setExecutable(true, false);
                    ldLinux.setReadable(true, false);
                    cmd.add(ldLinux.getAbsolutePath());
                    cmd.add("--library-path");
                    cmd.add(rtDir.getAbsolutePath() + "/usr/lib:" + rtDir.getAbsolutePath() + "/lib");
                }
                // 启动前先清理上次残留的 wineserver / explorer，彻底避免第 2 次打开直接 ExitCode: 0
                killLingeringWineServer(rtDir, winePrefix);

                cmd.add(boxBin.getAbsolutePath());
                cmd.add(wineBin.getAbsolutePath());
                cmd.add("explorer");
                cmd.add("/desktop=shell," + mXServerWidth + "x" + mXServerHeight);
                cmd.add(wineLaunchTarget);

                try {
                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    pb.directory(new File(mGameRoot));
                    pb.redirectErrorStream(true);
                    Map<String, String> env = pb.environment();
                    configureContainerEnv(env, rtDir, winePrefix);

                    final Process proc = pb.start();
                    mContainerProcess = proc;
                    mKeyPipeOut = proc.getOutputStream();

                    mUiHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (mShuttingDown || isFinishing() || mStatusBanner == null || mXServer == null) return;
                            if (mXServer.getTotalFrames() > 0) {
                                mStatusBanner.setVisibility(View.GONE);
                                return;
                            }
                            mStatusBanner.setText(MugenCoreEngine.L("🚀 MUGEN 初始化中(点此看日志)... ") + mXServer.getLiveStatusText());
                            mUiHandler.postDelayed(this, 1000L);
                        }
                    }, 1000L);

                    File logFile = new File(getCacheDir(), "mugen_runtime.log");
                    mLiveLogFile = logFile;
                    FileOutputStream logFos = new FileOutputStream(logFile, false);
                    BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
                    String line;
                    while ((line = br.readLine()) != null) {
                        logFos.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                        logFos.flush();
                    }
                    logFos.flush();
                    logFos.close();

                    final int exitCode = proc.waitFor();
                    Log.i(TAG, "MUGEN container exited with code " + exitCode);
                    final long elapsedMs = System.currentTimeMillis() - mLaunchTimestampMs;
                    final int frames = (mXServer != null) ? mXServer.getTotalFrames() : 0;
                    if (!mShuttingDown) {
                        if (exitCode != 0 || (elapsedMs < 6000L && frames == 0)) {
                            final String diagText = buildCrashDiagnosticText(exitCode, logFile);
                            mUiHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    showExitDiagnosticDialog(exitCode, diagText);
                                }
                            });
                        } else {
                            mUiHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    finish();
                                }
                            });
                        }
                    }
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to launch MUGEN container", e);
                    final String errText = e.getClass().getName() + ": " + e.getMessage();
                    mUiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showExitDiagnosticDialog(-1, errText);
                        }
                    });
                }
            }
        }, "MugenContainerProc").start();
    }

    private String buildCrashDiagnosticText(int exitCode, File logFile) {
        StringBuilder sb = new StringBuilder();
        sb.append("ExitCode: ").append(exitCode).append("\n");
        sb.append("EXE: ").append(mExePath).append("\n");
        sb.append("Renderer: ").append(mRendererMode).append(" | TargetFPS: ")
          .append(mTargetFps <= 0 ? "Unlimited" : mTargetFps).append("\n");
        if (mXServer != null) {
            sb.append(mXServer.getDiagnosticSummary());
        }
        sb.append("--- mugen_runtime.log ---\n");
        try {
            if (logFile != null && logFile.exists()) {
                List<String> lines = new ArrayList<>();
                BufferedReader r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(logFile), StandardCharsets.UTF_8));
                String l;
                while ((l = r.readLine()) != null) lines.add(l);
                r.close();
                int start = Math.max(0, lines.size() - 40);
                for (int i = start; i < lines.size(); i++) {
                    sb.append(lines.get(i)).append("\n");
                }
                if (lines.isEmpty()) sb.append("(empty log)\n");
            } else {
                sb.append("(log file not created)\n");
            }
        } catch (Throwable t) {
            sb.append("(read log failed: ").append(t.getMessage()).append(")\n");
        }
        return sb.toString();
    }

    private void showExitDiagnosticDialog(int exitCode, final String diagText) {
        if (isFinishing()) return;
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(diagText);
        tv.setTextColor(0xFFE2E8F0);
        tv.setTextSize(11f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setBackgroundColor(0xFF0F172A);
        tv.setPadding(24, 20, 24, 20);
        tv.setTextIsSelectable(true);
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle(MugenCoreEngine.L("⚠️ MUGEN 容器异常退出 (code=") + exitCode + ")")
                .setView(sv)
                .setCancelable(false)
                .setNeutralButton(MugenCoreEngine.L("📋 一键复制日志"), (d, w) -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("mugen_log", diagText));
                        Toast.makeText(this, MugenCoreEngine.L("诊断日志已复制到剪贴板"), Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {}
                    finish();
                })
                .setPositiveButton(MugenCoreEngine.L("返回桌面"), (d, w) -> finish())
                .show();
    }

    private void showLiveDiagnosticDialog() {
        if (isFinishing()) return;
        StringBuilder sb = new StringBuilder();
        sb.append(buildCrashDiagnosticText(0, mLiveLogFile));
        if (mGameRoot != null && !mGameRoot.isEmpty()) {
            File cfgFile = new File(mGameRoot, "data/mugen.cfg");
            if (cfgFile.exists() && cfgFile.isFile()) {
                sb.append("--- mugen.cfg [Video] ---\n");
                try {
                    BufferedReader cr = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(cfgFile), StandardCharsets.UTF_8));
                    String cl;
                    while ((cl = cr.readLine()) != null) {
                        String low = cl.trim().toLowerCase(Locale.US);
                        if (low.startsWith("rendermode") || low.startsWith("fullscreen")
                                || low.startsWith("gamewidth") || low.startsWith("gameheight")) {
                            sb.append("  ").append(cl.trim()).append("\n");
                        }
                    }
                    cr.close();
                } catch (Throwable ignored) {}
            }
            File mugenLog = new File(mGameRoot, "mugen.log");
            sb.append("--- mugen.log ---\n");
            if (mugenLog.exists() && mugenLog.isFile()) {
                try {
                    List<String> lines = new ArrayList<>();
                    BufferedReader r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(mugenLog), StandardCharsets.UTF_8));
                    String l;
                    while ((l = r.readLine()) != null) lines.add(l);
                    r.close();
                    int start = Math.max(0, lines.size() - 30);
                    for (int i = start; i < lines.size(); i++) sb.append(lines.get(i)).append("\n");
                    if (lines.isEmpty()) sb.append("(empty)\n");
                } catch (Throwable t) {
                    sb.append("(read failed: ").append(t.getMessage()).append(")\n");
                }
            } else {
                sb.append("(not created yet)\n");
            }
        }
        final String diagText = sb.toString();
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(diagText);
        tv.setTextColor(0xFFE2E8F0);
        tv.setTextSize(10.5f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setBackgroundColor(0xFF0F172A);
        tv.setPadding(24, 20, 24, 20);
        tv.setTextIsSelectable(true);
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle(MugenCoreEngine.L("🔍 MUGEN 实时诊断日志"))
                .setView(sv)
                .setNeutralButton(MugenCoreEngine.L("📋 复制日志"), (d, w) -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("mugen_live_log", diagText));
                        Toast.makeText(this, MugenCoreEngine.L("诊断日志已复制到剪贴板"), Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {}
                })
                .setNegativeButton(MugenCoreEngine.L("返回桌面"), (d, w) -> finish())
                .setPositiveButton(MugenCoreEngine.L("继续运行"), null)
                .show();
    }

    private void configureContainerEnv(Map<String, String> env, File rtDir, File winePrefix) {
        String rt = rtDir.getAbsolutePath();
        File homeDir = new File(rtDir, "home/xuser");
        File tmpDir = new File(rtDir, "tmp");
        File winlatorPrefix = new File(homeDir, ".wine");
        homeDir.mkdirs();
        tmpDir.mkdirs();
        winlatorPrefix.mkdirs();

        // 100% 对齐 Winlator 11.3 官方 GuestProgramLauncherComponent & RootFS 环境变量
        env.put("USER", "xuser");
        env.put("HOME", homeDir.getAbsolutePath());
        env.put("TMPDIR", tmpDir.getAbsolutePath());
        env.put("DISPLAY", mXServer != null ? mXServer.getDisplayEnvValue() : "127.0.0.1:0");
        env.put("WINEPREFIX", winlatorPrefix.getAbsolutePath());
        env.put("WINEESYNC", "0");
        env.put("WINEFSYNC", "0");
        env.put("WINE_DO_NOT_CREATE_DXGI_DEVICE_MANAGER", "1");
        env.put("SDL_VIDEODRIVER", "windib");
        env.put("WINEDEBUG", "-all,err+module,err+x11drv,warn+x11drv,err+ddraw,err+d3d,err+wgl");
        env.put("WINEDLLOVERRIDES", "mscoree,mshtml=;winepulse.drv=d");
        env.put("LC_ALL", mCjkLocale != null ? mCjkLocale : "zh_CN.UTF-8");
        env.put("LANG", mCjkLocale != null ? mCjkLocale : "zh_CN.UTF-8");
        String shortRt = rt;
        File dataDataRt = new File("/data/data/" + getPackageName() + "/files/mugen_runtime");
        if (dataDataRt.exists()) {
            shortRt = dataDataRt.getAbsolutePath();
        }
        env.put("MUGEN_ROOTFS", shortRt);
        File redirectSo = new File(rtDir, "usr/lib/libmugen_path_redirect.so");
        if (redirectSo.exists() && redirectSo.isFile()) {
            redirectSo.setReadable(true, false);
            redirectSo.setExecutable(true, false);
            env.put("LD_PRELOAD", redirectSo.getAbsolutePath());
        } else {
            env.remove("LD_PRELOAD");
        }
        env.put("LD_LIBRARY_PATH", rt + "/usr/lib:" + rt + "/lib");
        env.put("BOX64_LD_LIBRARY_PATH", rt + "/lib/x86_64-linux-gnu");
        env.put("PATH", rt + "/opt/wine/bin:" + rt + "/usr/local/bin:" + rt + "/usr/bin:" + rt + "/bin:" + rt + "/wine/bin:/system/bin");
        env.put("MUGEN_RENDERER", mRendererMode != null ? mRendererMode : "gladio_vram");
        env.put("MUGEN_GAME_ROOT", mGameRoot != null ? mGameRoot : "");

        // Box64 / Box86 格斗游戏低延迟极致调优
        boolean perf = !"compatibility".equals(mBoxPreset);
        env.put("BOX64_DYNAREC", "1");
        env.put("BOX64_DYNACACHE", "0");
        env.put("BOX64_DYNAREC_NOHOSTEXT", "lrcpc2");
        env.put("BOX64_DYNAREC_BIGBLOCK", perf ? "2" : "1");
        env.put("BOX64_DYNAREC_STRONGMEM", perf ? "0" : "1");
        env.put("BOX64_DYNAREC_FASTNAN", "1");
        env.put("BOX64_DYNAREC_FASTROUND", "1");
        env.put("BOX64_DYNAREC_SAFEFLAGS", "1");
        env.put("BOX64_DYNAREC_CALLRET", "1");
        env.put("BOX64_DYNAREC_WAIT", "1");
        env.put("BOX64_NOBANNER", "1");
        env.put("BOX86_DYNAREC", "1");
        env.put("BOX86_DYNAREC_FASTNAN", "1");
        env.put("BOX86_DYNAREC_FASTROUND", "1");
        env.put("vblank_mode", "0");
    }

    private void forwardKeyToContainer(int androidKeyCode, int x11KeySym, int winScanCode, boolean pressed) {
        if (mXServer != null && x11KeySym != 0) {
            mXServer.injectKeyEvent(x11KeySym, winScanCode, pressed);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.dispatchKeyEvent(event);
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            MugenCoreEngine.KeyBridge.dispatchKeyDown(code);
            return true;
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            MugenCoreEngine.KeyBridge.dispatchKeyUp(code);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    // =========================================================================
    // Debug HUD (复用 SDLActivity.nativeGetVramStats)
    // =========================================================================
    private void setupDebugHud() {
        mDebugHudView = new TextView(this);
        mDebugHudView.setClickable(true);
        mDebugHudView.setFocusable(false);
        mDebugHudView.setTextColor(Color.parseColor("#E2F8FF"));
        mDebugHudView.setTextSize(10.5f);
        mDebugHudView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        mDebugHudView.setPadding(16, 8, 16, 8);
        GradientDrawable hudBg = new GradientDrawable();
        hudBg.setColor(0xB80B1220);
        hudBg.setCornerRadius(10f);
        hudBg.setStroke(1, 0x8038BDF8);
        mDebugHudView.setBackground(hudBg);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            mDebugHudView.setElevation(200f);
        }
        mDebugHudView.setVisibility(View.GONE);

        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(-2, -2);
        hudLp.leftMargin = 20;
        hudLp.topMargin = 20;
        mRootLayout.addView(mDebugHudView, hudLp);

        mDebugHudView.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    dx = v.getX() - e.getRawX();
                    dy = v.getY() - e.getRawY();
                    return true;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    v.setX(e.getRawX() + dx);
                    v.setY(e.getRawY() + dy);
                    return true;
                }
                return false;
            }
        });
    }

    private final Runnable mDebugHudRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mDebugHudEnabled || mDebugHudView == null || isFinishing()) return;
            String vramLine = "VRAM Proxy: Active";
            try {
                String raw = SDLActivity.nativeGetVramStats();
                if (raw != null && !raw.isEmpty()) {
                    String[] p = raw.split(",");
                    if (p.length >= 7) {
                        vramLine = String.format(Locale.US, "FPS:%s | Tex:%s | L1:%sM L2:%sM L3:%sM",
                                p[0], p[1], p[3], p[5], p[6]);
                    }
                }
            } catch (Throwable ignored) {}
            int xFps = (mXRenderer != null) ? mXRenderer.getCurrentFps() : 0;
            String head = String.format(Locale.US, "MUGEN (%s) | %s | X11:%d FPS",
                    MugenCoreEngine.RuntimeManager.isDevice64Bit() ? "ARM64" : "ARM32",
                    "vortek_vk".equals(mRendererMode) ? "GL1.1-MT" : "X11+VRAM",
                    xFps);
            mDebugHudView.setText(head + "\n" + vramLine);
            mUiHandler.postDelayed(this, 1000L);
        }
    };

    // =========================================================================
    // MugenCoreEngine.Host 接口实现 (100% 兼容 DynamicGamepadView 全套高级设置)
    // =========================================================================
    @Override
    public void cancelAutoHide() {
        mAutoHidePending = false;
    }

    @Override
    public void toggleDesktopMode(final boolean active) {
        if (active) {
            // 关闭当前 MUGEN 容器并退回 SDLActivity 桌面模式
            finish();
        }
    }

    @Override
    public void setDebugHudEnabled(final boolean enabled) {
        mDebugHudEnabled = enabled;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (mDebugHudView == null) return;
                mUiHandler.removeCallbacks(mDebugHudRunnable);
                if (enabled) {
                    mDebugHudView.setVisibility(View.VISIBLE);
                    mDebugHudView.bringToFront();
                    mUiHandler.post(mDebugHudRunnable);
                } else {
                    mDebugHudView.setVisibility(View.GONE);
                }
            }
        });
    }

    @Override
    public void applyCustomBrightness(final int percent) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = (percent <= 0)
                            ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                            : Math.max(0.01f, Math.min(1.0f, percent / 100f));
                    getWindow().setAttributes(lp);
                } catch (Throwable ignored) {}
            }
        });
    }

    @Override
    public void checkAndPickFolder() {
        Toast.makeText(this, MugenCoreEngine.L("请返回桌面【整合包兼容中心 -> MUGEN 引擎】切换整合包"), Toast.LENGTH_SHORT).show();
        finish();
    }

    @Override
    public void pickFolderForPreset() {
        checkAndPickFolder();
    }

    @Override
    public void saveAndRestartWithPresetUri(String uri, String motifPath) {
        finish();
    }

    // =========================================================================
    // SurfaceHolder.Callback & 生命周期
    // =========================================================================
    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        applyImmersiveFullscreen();
        if (mXRenderer != null && holder != null && holder.getSurface() != null) {
            mXRenderer.onSurfaceAvailable(holder.getSurface(), mSurfaceView.getWidth(), mSurfaceView.getHeight());
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (mXRenderer != null) mXRenderer.onSurfaceSizeChanged(width, height);
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (mXRenderer != null) mXRenderer.onSurfaceDestroyed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveFullscreen();
        if (mArenaLiveView != null) mArenaLiveView.onHostResume();
    }

    @Override
    protected void onPause() {
        if (mArenaLiveView != null) mArenaLiveView.onHostPause();
        super.onPause();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        try { SDLActivity.nativeOnTrimMemory(level); } catch (Throwable ignored) {}
    }

    @Override
    protected void onDestroy() {
        mShuttingDown = true;
        mUiHandler.removeCallbacksAndMessages(null);
        MugenCoreEngine.KeyBridge.unregisterActiveSession();
        if (mContainerProcess != null) {
            try { mContainerProcess.destroy(); } catch (Throwable ignored) {}
            mContainerProcess = null;
        }
        final File rtDirForKill = MugenCoreEngine.RuntimeManager.getRuntimeDir(this);
        final File prefixForKill = MugenCoreEngine.RuntimeManager.getWinePrefixDir(this);
        new Thread(new Runnable() {
            @Override
            public void run() {
                killLingeringWineServer(rtDirForKill, prefixForKill);
            }
        }, "MugenWineCleanup").start();
        if (mXServer != null) {
            mXServer.stop();
            mXServer = null;
        }
        if (mXRenderer != null) {
            mXRenderer.shutdown();
            mXRenderer = null;
        }
        mKeyPipeOut = null;
        super.onDestroy();
    }

    private void killLingeringWineServer(File rtDir, File winePrefix) {
        try {
            boolean is64 = MugenCoreEngine.RuntimeManager.isDevice64Bit();
            File boxBin = is64
                    ? findFirstExistingFile(new File(rtDir, "usr/local/bin/box64"), new File(rtDir, "bin/box64"))
                    : findFirstExistingFile(new File(rtDir, "bin/box86"));
            File wsBin = findFirstExistingFile(
                    new File(rtDir, "opt/wine/bin/wineserver"),
                    new File(rtDir, "wine/bin/wineserver"));
            if (boxBin == null || wsBin == null) return;
            wsBin.setExecutable(true, false);
            wsBin.setReadable(true, false);

            List<String> kcmd = new ArrayList<>();
            File ldLinux = is64
                    ? findFirstExistingFile(
                            new File(rtDir, "lib/ld-linux-aarch64.so.1"),
                            new File(rtDir, "usr/lib/ld-linux-aarch64.so.1"))
                    : null;
            if (ldLinux != null) {
                kcmd.add(ldLinux.getAbsolutePath());
                kcmd.add("--library-path");
                kcmd.add(rtDir.getAbsolutePath() + "/usr/lib:" + rtDir.getAbsolutePath() + "/lib");
            }
            kcmd.add(boxBin.getAbsolutePath());
            kcmd.add(wsBin.getAbsolutePath());
            kcmd.add("-k");

            ProcessBuilder kpb = new ProcessBuilder(kcmd);
            kpb.redirectErrorStream(true);
            configureContainerEnv(kpb.environment(), rtDir, winePrefix);
            Process kp = kpb.start();
            for (int i = 0; i < 15; i++) {
                try {
                    kp.exitValue();
                    break;
                } catch (IllegalThreadStateException running) {
                    try { Thread.sleep(100L); } catch (InterruptedException ignored) { break; }
                }
            }
            try { kp.destroy(); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private void showBannerAndToast(final String msg) {
        mUiHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mStatusBanner != null) mStatusBanner.setText(msg);
                Toast.makeText(MugenContainerActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void applyImmersiveFullscreen() {
        try {
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } catch (Throwable ignored) {}
    }

    private void requestHighRefreshRate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                Display display = getWindowManager().getDefaultDisplay();
                Display.Mode[] modes = display.getSupportedModes();
                Display.Mode best = null;
                for (Display.Mode m : modes) {
                    if (best == null || m.getRefreshRate() > best.getRefreshRate()) {
                        best = m;
                    }
                }
                if (best != null) {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.preferredDisplayModeId = best.getModeId();
                    getWindow().setAttributes(lp);
                }
            } catch (Throwable ignored) {}
        }
    }
}