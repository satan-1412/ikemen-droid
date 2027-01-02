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
import java.io.FileInputStream;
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
    private static volatile MugenContainerActivity sActiveInstance = null;
    private static final Object sProcessLifecycleLock = new Object();
    private static volatile int sGlobalSessionGen = 0;
    private volatile int mMySessionGen = 0;
    private volatile long mLaunchTimestampMs = 0L;
    private volatile File mLiveLogFile = null;
    private volatile boolean mUserRequestedClose = false;
    private volatile long mLastExitKeyMs = 0L;
    private int mConsecutiveFastCrashes = 0;
    private int mSessionSeq = 0;
    private TextView mLogBtnView = null;
    private volatile Process mPulseProcess = null;
    private volatile Thread mAudioBridgeThread = null;
    private volatile android.media.AudioTrack mAudioTrack = null;
    private volatile int mPulseNativePort = 4713;
    private volatile int mPulseSimplePort = 4712;
    private volatile String mAudioDiagStatus = "not_started";
    private volatile String mPulseErrTail = "";
    private volatile String mRenderCfgStatus = "not_checked";
    private volatile String mLogMode = MugenCoreEngine.RuntimeManager.LOG_MODE_NONE;

    public static boolean isAliveInstance() {
        MugenContainerActivity act = sActiveInstance;
        return act != null && !act.isFinishing() && !act.mShuttingDown;
    }

    public static void bringToFront(Context ctx) {
        Intent it = new Intent(ctx, MugenContainerActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        if (!(ctx instanceof Activity)) it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(it);
    }

    public static void closeSilently() {
        final MugenContainerActivity act = sActiveInstance;
        if (act != null) {
            act.mUserRequestedClose = true;
            act.mShuttingDown = true;
            act.runOnUiThread(new Runnable() {
                @Override public void run() { act.finish(); }
            });
        }
    }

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
        mLogMode = MugenCoreEngine.RuntimeManager.getLogMode(this);
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            try { getWindow().setSustainedPerformanceMode(true); } catch (Throwable ignored) {}
        }
        boolean allowLogUi = !MugenCoreEngine.RuntimeManager.LOG_MODE_NONE.equals(mLogMode);
        mStatusBanner.setClickable(allowLogUi);
        if (allowLogUi) {
            mStatusBanner.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showLiveDiagnosticDialog();
                }
            });
        }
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

        MugenContainerActivity prevInst = sActiveInstance;
        if (prevInst != null && prevInst != this) {
            prevInst.mShuttingDown = true;
            try {
                if (prevInst.mContainerProcess != null) prevInst.mContainerProcess.destroy();
            } catch (Throwable ignored) {}
            try {
                if (prevInst.mXServer != null) prevInst.mXServer.stop();
            } catch (Throwable ignored) {}
        }
        mMySessionGen = ++sGlobalSessionGen;
        sActiveInstance = this;
        if (!MugenCoreEngine.RuntimeManager.LOG_MODE_NONE.equals(mLogMode)) {
            setupFloatingLogButton();
        }

        File initRtDir = MugenCoreEngine.RuntimeManager.getRuntimeDir(this);
        String initShortRt = initRtDir.getAbsolutePath();
        File initDataDataRt = new File("/data/data/" + getPackageName() + "/files/mugen_runtime");
        if (initDataDataRt.exists()) {
            initShortRt = initDataDataRt.getAbsolutePath();
        }

        mXRenderer = new MugenXRenderer(false);
        mXRenderer.attachContext(getApplicationContext());
        mXRenderer.setTargetFps(mTargetFps);
        mXServer = new MugenXServer(xW, xH);
        mXServer.setTargetFps(mTargetFps);
        mXServer.setFullLoggingEnabled(MugenCoreEngine.RuntimeManager.LOG_MODE_FULL.equals(mLogMode));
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
        // Xvfb + MugenXRenderer 直传架构仅维护单张帧缓冲纹理，改由 MugenXRenderer 内置 ADPF 性能提示接管调频
        Log.i(TAG, "Xvfb direct-frame pipeline active; skipping unused Gladio/VirGL VRAM proxy hook.");
    }

    private File findFirstExistingFile(File... candidates) {
        for (File f : candidates) {
            if (f != null && f.exists() && f.isFile()) return f;
        }
        return null;
    }

    private boolean isDirectxDdrawMode() {
        return "directx_ddraw".equals(mRendererMode) || "gladio_vram".equals(mRendererMode)
                || mRendererMode == null || mRendererMode.isEmpty();
    }

    private void injectCncDdrawIfNeeded(File rtDir) {
        if (mGameRoot == null || mGameRoot.isEmpty()) return;
        boolean useDdraw = isDirectxDdrawMode();
        boolean useSystem = "system_gdi".equals(mRendererMode);
        boolean useOpenGL = "opengl_11".equals(mRendererMode) || "vortek_vk".equals(mRendererMode);
        boolean keepCfg = "keep_cfg".equals(mRendererMode);

        if (keepCfg) {
            mRenderCfgStatus = "keep_cfg";
        } else {
            String targetRender = useDdraw ? "DirectX" : (useOpenGL ? "OpenGL" : "System");
            try {
                File cfg = new File(mGameRoot, "data/mugen.cfg");
                if (cfg.exists() && cfg.isFile()) {
                    byte[] rawBytes = new byte[(int) Math.min(cfg.length(), 1024 * 1024)];
                    java.io.FileInputStream fis = new java.io.FileInputStream(cfg);
                    int read = fis.read(rawBytes);
                    fis.close();
                    if (read > 0) {
                        String text = new String(rawBytes, 0, read, StandardCharsets.UTF_8);
                        String patched = text.replaceAll("(?im)^\\s*RenderMode\\s*=\\s*[^\\r\\n]*$", "RenderMode = " + targetRender);
                        patched = patched.replaceAll("(?im)^\\s*FullScreen\\s*=\\s*0\\b[^\\r\\n]*$", "FullScreen = 1");
                        if (!patched.equals(text)) {
                            FileOutputStream fos = new FileOutputStream(cfg, false);
                            fos.write(patched.getBytes(StandardCharsets.UTF_8));
                            fos.close();
                            mRenderCfgStatus = targetRender + "(patched)";
                        } else {
                            mRenderCfgStatus = targetRender + "(already_set)";
                        }
                    } else {
                        mRenderCfgStatus = targetRender + "(cfg_empty)";
                    }
                } else {
                    mRenderCfgStatus = targetRender + "(cfg_missing)";
                }
            } catch (Throwable t) {
                mRenderCfgStatus = targetRender + "(err:" + t.getMessage() + ")";
            }
        }

        File src = new File(rtDir, "ddraw/ddraw.dll");
        File ini = new File(mGameRoot, "ddraw.ini");
        File dst = new File(mGameRoot, "ddraw.dll");
        if (useDdraw) {
            int maxFps = (mTargetFps <= 0) ? 0 : Math.max(60, mTargetFps);
            String iniContent = "[ddraw]\r\nrenderer=gdi\r\nwindowed=true\r\nfullscreen=false\r\n"
                    + "border=false\r\nwidth=" + mXServerWidth + "\r\nheight=" + mXServerHeight + "\r\n"
                    + "maintas=true\r\nvsync=false\r\nmaxfps=" + maxFps + "\r\nvhack=false\r\n";
            try {
                FileOutputStream fos = new FileOutputStream(ini, false);
                fos.write(iniContent.getBytes(StandardCharsets.UTF_8));
                fos.close();
            } catch (Throwable ignored) {}
        }
        if (!src.exists() || (!useDdraw && !ini.exists()) || dst.exists()) return;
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
                    boolean is64Prefix = MugenCoreEngine.RuntimeManager.isDevice64Bit();
                    File activePrefix = new File(rtDir, "home/xuser/.wine");
                    // 检测并自动清理残缺的旧 .wine 前缀（避免残留脏前缀引发 kernel32.dll status c0000135）
                    File sysReg = new File(activePrefix, "system.reg");
                    File usrReg = new File(activePrefix, "user.reg");
                    File coreKernel = is64Prefix
                            ? new File(activePrefix, "drive_c/windows/syswow64/kernel32.dll")
                            : new File(activePrefix, "drive_c/windows/system32/kernel32.dll");
                    if ((sysReg.exists() || usrReg.exists()) && (!coreKernel.isFile() || coreKernel.length() < 4096)) {
                        List<File> stack = new ArrayList<>();
                        List<File> toDel = new ArrayList<>();
                        stack.add(activePrefix);
                        while (!stack.isEmpty()) {
                            File cur = stack.remove(stack.size() - 1);
                            toDel.add(cur);
                            try {
                                File canon = (cur.getParent() == null) ? cur : new File(cur.getParentFile().getCanonicalFile(), cur.getName());
                                boolean sym = !canon.getCanonicalFile().equals(canon.getAbsoluteFile());
                                if (!sym && cur.isDirectory()) {
                                    File[] kids = cur.listFiles();
                                    if (kids != null) {
                                        for (File k : kids) stack.add(k);
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                        for (int di = toDel.size() - 1; di >= 0; di--) {
                            toDel.get(di).delete();
                        }
                    }
                    File driveC = new File(activePrefix, "drive_c");
                    File dosDevices = new File(activePrefix, "dosdevices");
                    driveC.mkdirs();
                    dosDevices.mkdirs();
                    // 仅在 Wine 完成首次前缀初始化后修改 user.reg，避免抢先生成残缺注册表干扰 wineboot
                    if (new File(activePrefix, "system.reg").isFile()) {
                        ensureWineX11UnmanagedRegistry(activePrefix);
                    }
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
                File wineBin = null;
                if (is64) {
                    File[] wineCands = new File[]{
                            new File(rtDir, "opt/wine/bin/wine"),
                            new File(rtDir, "opt/wine/bin/wine64"),
                            new File(rtDir, "wine/bin/wine64"),
                            new File(rtDir, "wine/bin/wine")
                    };
                    for (File cand : wineCands) {
                        if (cand.exists() && cand.isFile() && cand.length() >= 64) {
                            try {
                                java.io.FileInputStream efis = new java.io.FileInputStream(cand);
                                byte[] eh = new byte[5];
                                int er = efis.read(eh);
                                efis.close();
                                if (er == 5 && eh[0] == 0x7F && eh[1] == 'E' && eh[2] == 'L' && eh[3] == 'F' && eh[4] == 2) {
                                    wineBin = cand;
                                    break;
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                    if (wineBin == null) wineBin = findFirstExistingFile(wineCands);
                } else {
                    wineBin = findFirstExistingFile(new File(rtDir, "wine/bin/wine"));
                }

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
                        new File(rtDir, "lib/x86_64-linux-gnu"),
                        new File(rtDir, "lib/i386-linux-gnu"),
                        new File(rtDir, "usr"),
                        new File(rtDir, "usr/lib"),
                        new File(rtDir, "usr/lib/xvfb"),
                        new File(rtDir, "usr/lib/dri"),
                        new File(rtDir, "usr/lib/pulse-modules"),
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
                // 若 64 位环境下 opt/wine/bin/wine 是 #!/bin/sh 脚本而非 ELF，自动用同目录真实 ELF wine64 覆盖修复
                if (is64) {
                    File optWine = new File(rtDir, "opt/wine/bin/wine");
                    File optWine64 = new File(rtDir, "opt/wine/bin/wine64");
                    if (optWine64.isFile() && optWine64.length() > 4096) {
                        boolean needRepair = !optWine.isFile() || optWine.length() != optWine64.length();
                        if (!needRepair) {
                            try (FileInputStream fis = new FileInputStream(optWine)) {
                                byte[] m = new byte[4];
                                if (fis.read(m) < 4 || m[0] != 0x7f || m[1] != 'E' || m[2] != 'L' || m[3] != 'F') {
                                    needRepair = true;
                                }
                            } catch (Throwable ignored) {
                                needRepair = true;
                            }
                        }
                        if (needRepair) {
                            try {
                                optWine.delete();
                                try (FileInputStream in = new FileInputStream(optWine64);
                                     FileOutputStream out = new FileOutputStream(optWine)) {
                                    byte[] buf = new byte[16384];
                                    int n;
                                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                                }
                                optWine.setExecutable(true, false);
                                optWine.setReadable(true, false);
                                wineBin = optWine;
                            } catch (Throwable t) {
                                Log.w(TAG, "Auto-repair opt/wine/bin/wine failed: " + t.getMessage());
                            }
                        }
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
                        : findFirstExistingFile(
                                new File(rtDir, "lib/ld-linux-armhf.so.3"),
                                new File(rtDir, "usr/lib/ld-linux-armhf.so.3"));
                if (ldLinux != null) {
                    ldLinux.setExecutable(true, false);
                    ldLinux.setReadable(true, false);
                    cmd.add(ldLinux.getAbsolutePath());
                    cmd.add("--library-path");
                    cmd.add(rtDir.getAbsolutePath() + "/lib:" + rtDir.getAbsolutePath() + "/usr/lib:" + rtDir.getAbsolutePath() + "/usr/lib/xvfb");
                }
                // 在全局锁下同步清理上次残留的 wineserver，彻底避免重启撞车或第 2 次打开直接 ExitCode: 0
                synchronized (sProcessLifecycleLock) {
                    if (mShuttingDown || mMySessionGen != sGlobalSessionGen) return;
                    killLingeringWineServer(rtDir, winePrefix);
                }
                if (mShuttingDown || mMySessionGen != sGlobalSessionGen) return;

                // 启动原生 PulseAudio 音频服务与 Android AudioTrack 低延迟直出桥（64/32位通用）
                startPulseAudioAndBridge(rtDir);

                cmd.add(boxBin.getAbsolutePath());
                cmd.add(wineBin.getAbsolutePath());
                cmd.add(wineLaunchTarget);

                try {
                    mLaunchTimestampMs = System.currentTimeMillis();
                    final int curSession = ++mSessionSeq;
                    appendHistoryLog("\n==============================\n[Session #" + curSession + " | "
                            + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new java.util.Date())
                            + "] Launch: " + mExePath + " (" + mRendererMode + ")\n==============================\n");

                    StringBuilder binDiag = new StringBuilder();
                    binDiag.append("[FULL_DIAG] runtimeDir=").append(rtDir.getAbsolutePath())
                            .append(" freeMB=").append(freeMB).append("\n");
                    File readyMk = new File(rtDir, ".runtime_ready");
                    if (readyMk.exists()) {
                        binDiag.append("  .runtime_ready mtime=")
                                .append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new java.util.Date(readyMk.lastModified())))
                                .append(" content=").append(readFullTextFile(readyMk, 128).trim()).append("\n");
                    } else {
                        binDiag.append("  .runtime_ready MISSING\n");
                    }
                    File[] chkFiles = is64
                            ? new File[]{
                                    boxBin, wineBin,
                                    new File(rtDir, "opt/wine/bin/wine"),
                                    new File(rtDir, "opt/wine/bin/wine64"),
                                    new File(rtDir, "opt/wine/bin/wine64-preloader"),
                                    new File(rtDir, "opt/wine/bin/wineserver"),
                                    new File(rtDir, "lib/ld-linux-aarch64.so.1"),
                                    new File(rtDir, "usr/lib/libmugen_path_redirect.so"),
                                    new File(rtDir, "usr/lib/libc.so.6"),
                                    new File(rtDir, "usr/bin/Xvfb"),
                                    new File(rtDir, "usr/lib/dri/swrast_dri.so"),
                                    new File(rtDir, "usr/lib/xvfb/libGL.so.1"),
                                    new File(rtDir, "usr/lib/xvfb/libpulse.so.0"),
                                    new File(rtDir, "opt/wine/lib/wine/x86_64-unix/ntdll.so"),
                                    new File(rtDir, "opt/wine/lib/wine/x86_64-unix/winex11.so"),
                                    new File(rtDir, "opt/wine/lib/wine/x86_64-unix/winepulse.so"),
                                    new File(rtDir, "opt/wine/lib/wine/x86_64-windows/winepulse.drv"),
                                    new File(rtDir, "opt/wine/lib/wine/i386-windows/winepulse.drv"),
                                    new File(rtDir, "opt/wine/lib/wine/x86_64-windows/wow64.dll"),
                                    new File(rtDir, "opt/wine/lib/wine/x86_64-windows/kernel32.dll"),
                                    new File(rtDir, "opt/wine/lib/wine/i386-windows/kernel32.dll"),
                                    new File(rtDir, "home/xuser/.wine/drive_c/windows/syswow64/kernel32.dll")
                            }
                            : new File[]{
                                    boxBin, wineBin,
                                    new File(rtDir, "wine/bin/wine"),
                                    new File(rtDir, "wine/bin/wineserver"),
                                    new File(rtDir, "lib/ld-linux-armhf.so.3"),
                                    new File(rtDir, "usr/lib/libmugen_path_redirect.so"),
                                    new File(rtDir, "usr/lib/libc.so.6"),
                                    new File(rtDir, "usr/bin/Xvfb"),
                                    new File(rtDir, "usr/lib/dri/swrast_dri.so"),
                                    new File(rtDir, "usr/lib/xvfb/libGL.so.1"),
                                    new File(rtDir, "usr/lib/xvfb/libpulse.so.0"),
                                    new File(rtDir, "wine/lib/wine/i386-unix/ntdll.so"),
                                    new File(rtDir, "wine/lib/wine/i386-unix/winex11.so"),
                                    new File(rtDir, "wine/lib/wine/i386-unix/winepulse.so"),
                                    new File(rtDir, "wine/lib/wine/i386-windows/winepulse.drv"),
                                    new File(rtDir, "wine/lib/wine/i386-windows/kernel32.dll"),
                                    new File(rtDir, "home/xuser/.wine/drive_c/windows/system32/kernel32.dll")
                            };
                    for (File cf : chkFiles) {
                        binDiag.append("  ").append(cf.getAbsolutePath().replace(rtDir.getAbsolutePath(), "$RT"));
                        if (!cf.exists()) {
                            binDiag.append(" [MISSING]\n");
                        } else {
                            binDiag.append(" size=").append(cf.length()).append(" head=");
                            try {
                                java.io.FileInputStream hfis = new java.io.FileInputStream(cf);
                                byte[] hdr = new byte[12];
                                int hread = hfis.read(hdr);
                                hfis.close();
                                for (int hi = 0; hi < hread; hi++) {
                                    binDiag.append(String.format(Locale.US, "%02x", hdr[hi] & 0xFF));
                                    if (hi < hread - 1) binDiag.append(' ');
                                }
                            } catch (Throwable ht) {
                                binDiag.append("ERR:").append(ht.getMessage());
                            }
                            binDiag.append("\n");
                        }
                    }
                    File wbDir = new File(rtDir, "opt/wine/bin");
                    if (wbDir.isDirectory()) {
                        File[] list = wbDir.listFiles();
                        binDiag.append("  opt/wine/bin count=").append(list == null ? 0 : list.length).append(": ");
                        if (list != null) {
                            for (File f : list) {
                                binDiag.append(f.getName()).append("(").append(f.length()).append(") ");
                            }
                        }
                        binDiag.append("\n");
                    }
                    try {
                        File ur = new File(rtDir, "home/xuser/.wine/user.reg");
                        if (ur.isFile()) {
                            binDiag.append("  --- user.reg [X11 Driver / Drivers] ---\n");
                            try (BufferedReader urBr = new BufferedReader(new InputStreamReader(new FileInputStream(ur), StandardCharsets.UTF_8))) {
                                String ul;
                                boolean inTarget = false;
                                int dumped = 0;
                                while ((ul = urBr.readLine()) != null && dumped < 30) {
                                    String t = ul.trim();
                                    if (t.startsWith("[")) {
                                        inTarget = t.contains("Software\\\\Wine\\\\X11 Driver")
                                                || t.contains("Software\\\\Wine\\\\Drivers");
                                    }
                                    if (inTarget && !t.isEmpty()) {
                                        binDiag.append("    ").append(t).append("\n");
                                        dumped++;
                                    }
                                }
                                if (dumped == 0) binDiag.append("    (no matching sections)\n");
                            }
                        } else {
                            binDiag.append("  user.reg [MISSING]\n");
                        }
                    } catch (Throwable t) {
                        binDiag.append("  user.reg dump err: ").append(t.getMessage()).append("\n");
                    }
                    try {
                        File mcfg = (mGameRoot != null && !mGameRoot.isEmpty()) ? new File(mGameRoot, "data/mugen.cfg") : null;
                        if (mcfg != null && mcfg.isFile()) {
                            binDiag.append("  --- mugen.cfg key lines ---\n");
                            try (BufferedReader cfgBr = new BufferedReader(new InputStreamReader(new FileInputStream(mcfg), StandardCharsets.UTF_8))) {
                                String cl;
                                int dumped = 0;
                                while ((cl = cfgBr.readLine()) != null && dumped < 25) {
                                    String t = cl.trim();
                                    if (t.isEmpty() || t.startsWith(";")) continue;
                                    String low = t.toLowerCase(Locale.US);
                                    if (low.startsWith("rendermode") || low.startsWith("fullscreen")
                                            || low.startsWith("gamewidth") || low.startsWith("gameheight")
                                            || low.startsWith("width") || low.startsWith("height")
                                            || low.startsWith("sound") || low.startsWith("masterwavvolume")
                                            || low.startsWith("masterbgmvolume") || low.startsWith("wavchannels")) {
                                        binDiag.append("    ").append(t).append("\n");
                                        dumped++;
                                    }
                                }
                            }
                        } else {
                            binDiag.append("  mugen.cfg [MISSING]\n");
                        }
                    } catch (Throwable t) {
                        binDiag.append("  mugen.cfg dump err: ").append(t.getMessage()).append("\n");
                    }
                    try {
                        File gDir = (mGameRoot != null && !mGameRoot.isEmpty()) ? new File(mGameRoot) : null;
                        if (gDir != null && gDir.isDirectory()) {
                            File[] gFiles = gDir.listFiles();
                            binDiag.append("  --- gameRoot DLLs ---\n    ");
                            int dc = 0;
                            if (gFiles != null) {
                                for (File gf : gFiles) {
                                    if (gf.isFile() && gf.getName().toLowerCase(Locale.US).endsWith(".dll")) {
                                        binDiag.append(gf.getName()).append("(").append(gf.length()).append(") ");
                                        dc++;
                                    }
                                }
                            }
                            if (dc == 0) binDiag.append("(none)");
                            binDiag.append("\n");
                        }
                    } catch (Throwable t) {
                        binDiag.append("  gameRoot DLLs err: ").append(t.getMessage()).append("\n");
                    }
                    binDiag.append("  CMD=").append(cmd.toString()).append("\n");
                    appendHistoryLog(binDiag.toString());

                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    pb.directory(new File(mGameRoot));
                    pb.redirectErrorStream(true);
                    Map<String, String> env = pb.environment();
                    configureContainerEnv(env, rtDir, winePrefix);

                    // 首次运行无 user.reg 时，移除 DISPLAY 静默完成 wineboot --init，避免弹出红酒杯初始化窗口
                    if (!new File(winePrefix, "user.reg").exists()) {
                        try {
                            List<String> bootCmd = new ArrayList<>();
                            for (int ci = 0; ci < cmd.size() - 1; ci++) {
                                bootCmd.add(cmd.get(ci));
                            }
                            bootCmd.add("wineboot");
                            bootCmd.add("--init");
                            ProcessBuilder bootPb = new ProcessBuilder(bootCmd);
                            bootPb.directory(new File(mGameRoot));
                            bootPb.redirectErrorStream(true);
                            Map<String, String> bootEnv = bootPb.environment();
                            bootEnv.putAll(env);
                            bootEnv.remove("DISPLAY");
                            bootEnv.put("WINEDEBUG", "-all");
                            Process bootProc = bootPb.start();
                            try {
                                java.io.InputStream bis = bootProc.getInputStream();
                                byte[] sink = new byte[2048];
                                while (bis.read(sink) != -1) { /* discard */ }
                            } catch (Throwable ignored) {}
                            if (android.os.Build.VERSION.SDK_INT >= 26) {
                                bootProc.waitFor(15, java.util.concurrent.TimeUnit.SECONDS);
                            } else {
                                bootProc.waitFor();
                            }
                        } catch (Throwable ignored) {}
                    }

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
                            String bannerPrefix = MugenCoreEngine.RuntimeManager.LOG_MODE_NONE.equals(mLogMode)
                                    ? MugenCoreEngine.L("🚀 MUGEN 启动中... ")
                                    : MugenCoreEngine.L("🚀 MUGEN 初始化中(点此看日志)... ");
                            mStatusBanner.setText(bannerPrefix + mXServer.getLiveStatusText());
                            mUiHandler.postDelayed(this, 1000L);
                        }
                    }, 1000L);

                    File logFile = new File(getCacheDir(), "mugen_runtime.log");
                    mLiveLogFile = logFile;
                    if (MugenCoreEngine.RuntimeManager.LOG_MODE_FULL.equals(mLogMode)) {
                        java.io.BufferedOutputStream logBos = new java.io.BufferedOutputStream(
                                new FileOutputStream(logFile, false), 16384);
                        BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
                        String line;
                        int pendingLines = 0;
                        long lastFlushMs = System.currentTimeMillis();
                        while ((line = br.readLine()) != null) {
                            logBos.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                            pendingLines++;
                            long nowMs = System.currentTimeMillis();
                            if (pendingLines >= 64 || nowMs - lastFlushMs >= 500L) {
                                logBos.flush();
                                pendingLines = 0;
                                lastFlushMs = nowMs;
                            }
                        }
                        logBos.flush();
                        logBos.close();
                    } else {
                        // 无日志 / 引擎日志模式：原始字节流直接丢弃，零字符串分配、零磁盘写入
                        java.io.InputStream is = proc.getInputStream();
                        byte[] discardBuf = new byte[4096];
                        while (is.read(discardBuf) != -1) { /* discard */ }
                    }

                    final int exitCode = proc.waitFor();
                    Log.i(TAG, "MUGEN container exited with code " + exitCode);
                    final long elapsedMs = System.currentTimeMillis() - mLaunchTimestampMs;
                    final int frames = (mXServer != null) ? mXServer.getTotalFrames() : 0;
                    if (!mShuttingDown && !mUserRequestedClose) {
                        File mLog = (mGameRoot != null && !mGameRoot.isEmpty()) ? new File(mGameRoot, "mugen.log") : null;
                        boolean normalExit = isNormalManualExit(exitCode, elapsedMs, frames, mLog);
                        appendHistoryLog(buildFullSessionSnapshot(exitCode, elapsedMs, normalExit ? "MANUAL_EXIT" : "CRASH_AUTO_RESTART", logFile));
                        if (normalExit) {
                            mConsecutiveFastCrashes = 0;
                            mUiHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    returnToDesktopAndFinish();
                                }
                            });
                        } else {
                            if (elapsedMs < 8000L) mConsecutiveFastCrashes++;
                            else mConsecutiveFastCrashes = 0;
                            if (mConsecutiveFastCrashes >= 3) {
                                final String fullLog = buildFullHistoryReport(exitCode);
                                mUiHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        showExitDiagnosticDialog(exitCode, fullLog);
                                    }
                                });
                            } else {
                                showBannerAndToast(MugenCoreEngine.L("⚠️ 检测到 MUGEN 闪退 (code=") + exitCode
                                        + MugenCoreEngine.L(")，2 秒后自动重启（闪退日志已保留）"));
                                mUiHandler.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!mShuttingDown && !mUserRequestedClose && !isFinishing()) {
                                            startMugenContainerProcess();
                                        }
                                    }
                                }, 2000L);
                            }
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

    private File getHistoryLogFile() {
        return new File(getFilesDir(), "mugen_full_history.log");
    }

    private synchronized void appendHistoryLog(String text) {
        if (text == null || text.isEmpty()) return;
        try {
            File hf = getHistoryLogFile();
            if (hf.exists() && hf.length() > 2 * 1024 * 1024) {
                byte[] all = new byte[(int) hf.length()];
                java.io.FileInputStream fis = new java.io.FileInputStream(hf);
                int r = fis.read(all);
                fis.close();
                int keepOff = Math.max(0, r / 2);
                FileOutputStream fos = new FileOutputStream(hf, false);
                fos.write(all, keepOff, Math.max(0, r - keepOff));
                fos.close();
            }
            FileOutputStream fos = new FileOutputStream(hf, true);
            fos.write(text.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            fos.close();
        } catch (Throwable ignored) {}
    }

    private String readFullTextFile(File f, int maxBytes) {
        if (f == null || !f.exists() || !f.isFile()) return "(file not found)\n";
        try {
            long len = f.length();
            if (len <= 0) return "(empty)\n";
            long skip = Math.max(0L, len - maxBytes);
            java.io.FileInputStream fis = new java.io.FileInputStream(f);
            if (skip > 0) fis.skip(skip);
            byte[] buf = new byte[(int) Math.min(len - skip, maxBytes)];
            int n = fis.read(buf);
            fis.close();
            String s = new String(buf, 0, Math.max(0, n), StandardCharsets.UTF_8);
            return skip > 0 ? ("...(older bytes trimmed)...\n" + s) : s;
        } catch (Throwable t) {
            return "(read error: " + t.getMessage() + ")\n";
        }
    }

    private boolean isNormalManualExit(int exitCode, long elapsedMs, int frames, File mugenLogFile) {
        if (exitCode != 0 || elapsedMs < 5000L || frames <= 0) return false;
        boolean recentExitKey = (System.currentTimeMillis() - mLastExitKeyMs) <= 6000L;
        String tail = "";
        if (mugenLogFile != null && mugenLogFile.exists()) {
            tail = readFullTextFile(mugenLogFile, 4096).toLowerCase(Locale.US);
        }
        boolean hasError = tail.contains("error message:") || tail.contains("can't load")
                || tail.contains("assert") || tail.contains("out of memory")
                || tail.contains("exception") || tail.contains("crash");
        if (hasError) return false;
        boolean hasCleanEnd = tail.contains("freeing") || tail.contains("closing")
                || tail.contains("shutting down") || tail.contains("end of");
        return hasCleanEnd || recentExitKey;
    }

    private String buildFullSessionSnapshot(int exitCode, long elapsedMs, String tag, File runtimeLog) {
        StringBuilder sb = new StringBuilder();
        sb.append("[").append(tag).append("] ExitCode=").append(exitCode)
          .append(" | Elapsed=").append(elapsedMs).append("ms\n");
        if (mXServer != null) sb.append(mXServer.getDiagnosticSummary());
        sb.append("--- mugen_runtime.log (FULL) ---\n").append(readFullTextFile(runtimeLog, 256 * 1024));
        if (mGameRoot != null && !mGameRoot.isEmpty()) {
            sb.append("--- mugen.log (FULL) ---\n").append(readFullTextFile(new File(mGameRoot, "mugen.log"), 256 * 1024));
        }
        return sb.toString();
    }

    private String buildFullHistoryReport(int curExitCode) {
        if (MugenCoreEngine.RuntimeManager.LOG_MODE_NONE.equals(mLogMode)) {
            return MugenCoreEngine.L("当前为无日志模式（已关闭日志采集以获得最高帧率）。\n");
        }
        StringBuilder sb = new StringBuilder();
        if (MugenCoreEngine.RuntimeManager.LOG_MODE_ENGINE.equals(mLogMode)) {
            sb.append("=== MUGEN ENGINE LOG (mugen.log) ===\n");
            sb.append("EXE: ").append(mExePath).append(" | Renderer: ").append(mRendererMode)
              .append(" [").append(mRenderCfgStatus).append("] | ExitCode: ").append(curExitCode).append("\n\n");
            if (mGameRoot != null && !mGameRoot.isEmpty()) {
                sb.append(readFullTextFile(new File(mGameRoot, "mugen.log"), 512 * 1024));
            } else {
                sb.append("(mugen.log not found)\n");
            }
            return sb.toString();
        }
        sb.append("=== CURRENT LIVE STATE ===\n");
        sb.append("EXE: ").append(mExePath).append(" | Renderer: ").append(mRendererMode)
          .append(" [").append(mRenderCfgStatus).append("]")
          .append(" | ExitCode: ").append(curExitCode)
          .append(" | Audio: ").append(mAudioDiagStatus).append("\n");
        if (mPulseErrTail != null && !mPulseErrTail.isEmpty()) {
            sb.append("  PulseLog: ").append(mPulseErrTail).append("\n");
        }
        if (mXServer != null) sb.append(mXServer.getDiagnosticSummary());
        sb.append("--- Current mugen_runtime.log ---\n").append(readFullTextFile(mLiveLogFile, 256 * 1024));
        if (mGameRoot != null && !mGameRoot.isEmpty()) {
            sb.append("--- Current mugen.log ---\n").append(readFullTextFile(new File(mGameRoot, "mugen.log"), 256 * 1024));
        }
        File hf = getHistoryLogFile();
        if (hf.exists() && hf.length() > 0) {
            sb.append("\n=== HISTORY & CRASH LOGS ===\n").append(readFullTextFile(hf, 512 * 1024));
        }
        return sb.toString();
    }

    private AlertDialog mLiveLogDialog;
    private boolean mLoadingLogDialog = false;

    private void showLiveDiagnosticDialog() {
        if (isFinishing() || mLoadingLogDialog) return;
        if (mLiveLogDialog != null && mLiveLogDialog.isShowing()) return;
        mLoadingLogDialog = true;

        new Thread(() -> {
            final String fullText = buildFullHistoryReport(0);
            final int maxPreview = 64 * 1024;
            final String previewText = fullText.length() > maxPreview
                    ? "...(预览仅显示末尾 64KB，点击「复制全部/导出」获取完整日志)...\n"
                            + fullText.substring(fullText.length() - maxPreview)
                    : fullText;

            runOnUiThread(() -> {
                mLoadingLogDialog = false;
                if (isFinishing()) return;
                if (mLiveLogDialog != null && mLiveLogDialog.isShowing()) return;

                ScrollView sv = new ScrollView(this);
                TextView tv = new TextView(this);
                tv.setText(previewText);
                tv.setTextColor(0xFFE2E8F0);
                tv.setTextSize(10f);
                tv.setTypeface(Typeface.MONOSPACE);
                tv.setBackgroundColor(0xFF0F172A);
                tv.setPadding(24, 20, 24, 20);
                tv.setTextIsSelectable(false);
                sv.addView(tv);

                AlertDialog dlg = new AlertDialog.Builder(this)
                        .setTitle(MugenCoreEngine.L("🔍 MUGEN 全量日志（含闪退历史）"))
                        .setView(sv)
                        .setNeutralButton(MugenCoreEngine.L("📋 复制全部"), (d, w) -> {
                            try {
                                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("mugen_full_log", fullText));
                                Toast.makeText(this, MugenCoreEngine.L("全量日志已复制到剪贴板"), Toast.LENGTH_SHORT).show();
                            } catch (Throwable ignored) {}
                        })
                        .setNegativeButton(MugenCoreEngine.L("💾 导出/清空"), (d, w) -> {
                            new AlertDialog.Builder(this)
                                    .setTitle(MugenCoreEngine.L("日志管理"))
                                    .setItems(new String[]{
                                            MugenCoreEngine.L("💾 导出到 Download/ikemen_mugen_full.log"),
                                            MugenCoreEngine.L("🗑️ 手动清空历史日志")
                                    }, (d2, which) -> {
                                        if (which == 0) {
                                            new Thread(() -> {
                                                try {
                                                    File dl = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
                                                    if (!dl.exists()) dl.mkdirs();
                                                    File out = new File(dl, "ikemen_mugen_full.log");
                                                    FileOutputStream fos = new FileOutputStream(out, false);
                                                    fos.write(fullText.getBytes(StandardCharsets.UTF_8));
                                                    fos.close();
                                                    runOnUiThread(() -> Toast.makeText(this, MugenCoreEngine.L("已导出至 ") + out.getAbsolutePath(), Toast.LENGTH_LONG).show());
                                                } catch (Throwable t) {
                                                    runOnUiThread(() -> Toast.makeText(this, MugenCoreEngine.L("导出失败: ") + t.getMessage(), Toast.LENGTH_LONG).show());
                                                }
                                            }).start();
                                        } else {
                                            getHistoryLogFile().delete();
                                            Toast.makeText(this, MugenCoreEngine.L("历史日志已清空"), Toast.LENGTH_SHORT).show();
                                        }
                                    }).show();
                        })
                        .setPositiveButton(MugenCoreEngine.L("继续运行"), null)
                        .create();
                dlg.setOnDismissListener(d -> mLiveLogDialog = null);
                mLiveLogDialog = dlg;
                dlg.show();
            });
        }, "mugen-log-loader").start();
    }

    private void setupFloatingLogButton() {
        final android.content.SharedPreferences sp = getSharedPreferences("mugen_log_btn_prefs", MODE_PRIVATE);
        final float[] scaleRef = new float[]{ sp.getFloat("scale", 1.0f) };
        final float[] alphaRef = new float[]{ sp.getFloat("alpha", 0.75f) };

        final TextView btn = new TextView(this);
        mLogBtnView = btn;
        btn.setText(MugenCoreEngine.L("日志"));
        btn.setTextColor(0xFFE0F2FE);
        btn.setTextSize(11f * scaleRef[0]);
        btn.setAlpha(alphaRef[0]);
        int pH = (int) (16 * scaleRef[0]);
        int pV = (int) (8 * scaleRef[0]);
        btn.setPadding(pH, pV, pH, pV);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xAA0F172A);
        bg.setCornerRadius(12f);
        bg.setStroke(1, 0x8838BDF8);
        btn.setBackground(bg);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        lp.topMargin = 18;
        lp.rightMargin = 18;
        mRootLayout.addView(btn, lp);

        final float savedX = sp.getFloat("x", -1f);
        final float savedY = sp.getFloat("y", -1f);
        if (savedX >= 0f && savedY >= 0f) {
            btn.post(new Runnable() {
                @Override public void run() {
                    btn.setX(savedX);
                    btn.setY(savedY);
                }
            });
        }

        btn.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY, startX, startY;
            boolean dragging = false;
            long downTime = 0L;
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = e.getRawX(); downRawY = e.getRawY();
                        startX = v.getX(); startY = v.getY();
                        downTime = System.currentTimeMillis();
                        dragging = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downRawX;
                        float dy = e.getRawY() - downRawY;
                        if (!dragging && (Math.abs(dx) > 14f || Math.abs(dy) > 14f)) dragging = true;
                        if (dragging) {
                            v.setX(Math.max(0f, Math.min(mRootLayout.getWidth() - v.getWidth(), startX + dx)));
                            v.setY(Math.max(0f, Math.min(mRootLayout.getHeight() - v.getHeight(), startY + dy)));
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (dragging) {
                            sp.edit().putFloat("x", v.getX()).putFloat("y", v.getY()).apply();
                        } else if (System.currentTimeMillis() - downTime >= 500L) {
                            showLogBtnStyleDialog(btn, sp, scaleRef, alphaRef);
                        } else {
                            showLiveDiagnosticDialog();
                        }
                        return true;
                }
                return false;
            }
        });
    }

    private void showLogBtnStyleDialog(final TextView btn, final android.content.SharedPreferences sp,
                                       final float[] scaleRef, final float[] alphaRef) {
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(36, 24, 36, 16);

        final TextView tvSize = new TextView(this);
        tvSize.setText(MugenCoreEngine.L("按键大小: ") + Math.round(scaleRef[0] * 100) + "%");
        android.widget.SeekBar sbSize = new android.widget.SeekBar(this);
        sbSize.setMax(130);
        sbSize.setProgress(Math.max(0, Math.min(130, Math.round((scaleRef[0] - 0.7f) * 100f))));
        sbSize.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar s, int p, boolean u) {
                scaleRef[0] = 0.7f + p / 100f;
                tvSize.setText(MugenCoreEngine.L("按键大小: ") + Math.round(scaleRef[0] * 100) + "%");
                btn.setTextSize(11f * scaleRef[0]);
                btn.setPadding((int) (16 * scaleRef[0]), (int) (8 * scaleRef[0]), (int) (16 * scaleRef[0]), (int) (8 * scaleRef[0]));
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) {}
        });

        final TextView tvAlpha = new TextView(this);
        tvAlpha.setText(MugenCoreEngine.L("透明度: ") + Math.round(alphaRef[0] * 100) + "%");
        android.widget.SeekBar sbAlpha = new android.widget.SeekBar(this);
        sbAlpha.setMax(85);
        sbAlpha.setProgress(Math.max(0, Math.min(85, Math.round((alphaRef[0] - 0.15f) * 100f))));
        sbAlpha.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar s, int p, boolean u) {
                alphaRef[0] = 0.15f + p / 100f;
                tvAlpha.setText(MugenCoreEngine.L("透明度: ") + Math.round(alphaRef[0] * 100) + "%");
                btn.setAlpha(alphaRef[0]);
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar s) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar s) {}
        });

        box.addView(tvSize); box.addView(sbSize);
        box.addView(tvAlpha); box.addView(sbAlpha);
        new AlertDialog.Builder(this)
                .setTitle(MugenCoreEngine.L("⚙️ MUGEN 专属日志键设置（拖动可移位）"))
                .setView(box)
                .setPositiveButton(MugenCoreEngine.L("保存"), (d, w) ->
                        sp.edit().putFloat("scale", scaleRef[0]).putFloat("alpha", alphaRef[0]).apply())
                .show();
    }

    private void returnToDesktopAndFinish() {
        mShuttingDown = true;
        Intent it = new Intent(this, SDLActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        it.putExtra("mugen_open_desktop", true);
        startActivity(it);
        finish();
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
        if ("system_gdi".equals(mRendererMode)) {
            env.put("SDL_VIDEODRIVER", "windib");
        } else {
            env.remove("SDL_VIDEODRIVER");
        }
        boolean is64 = MugenCoreEngine.RuntimeManager.isDevice64Bit();
        File wineLoaderElf = is64
                ? findFirstExistingFile(new File(rtDir, "opt/wine/bin/wine"), new File(rtDir, "opt/wine/bin/wine64"))
                : findFirstExistingFile(new File(rtDir, "wine/bin/wine"));
        if (wineLoaderElf != null && wineLoaderElf.length() > 4096) {
            env.put("WINELOADER", wineLoaderElf.getAbsolutePath());
        }
        File wineServerElf = is64
                ? findFirstExistingFile(new File(rtDir, "opt/wine/bin/wineserver"))
                : findFirstExistingFile(new File(rtDir, "wine/bin/wineserver"));
        if (wineServerElf != null && wineServerElf.length() > 4096) {
            env.put("WINESERVER", wineServerElf.getAbsolutePath());
        }
        env.put("WINEDLLPATH", is64 ? (rt + "/opt/wine/lib/wine") : (rt + "/wine/lib/wine"));
        boolean fullLog = MugenCoreEngine.RuntimeManager.LOG_MODE_FULL.equals(mLogMode);
        env.put("WINEDEBUG", fullLog
                ? "-all,err+module,err+process,err+exec,err+wow,err+ntdll,+x11drv,+bitblt,+win,err+ddraw,err+d3d,err+wgl,err+gdi,warn+gdi,warn+pulse,err+pulse,fixme+pulse,err+mmdevapi,warn+mmdevapi,err+dsound,err+winmm"
                : "-all");
        env.put("WINEDLLOVERRIDES", isDirectxDdrawMode()
                ? "mscoree,mshtml=;winemenubuilder.exe=d;ddraw=n,b"
                : "mscoree,mshtml=;winemenubuilder.exe=d");
        env.put("SDL_AUDIODRIVER", "dsound");
        env.put("PULSE_SERVER", "tcp:127.0.0.1:" + mPulseNativePort);
        env.put("PULSE_LATENCY_MSEC", "90");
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
        env.put("LD_LIBRARY_PATH", rt + "/lib:" + rt + "/usr/lib:" + rt + "/usr/lib/xvfb");
        if (is64) {
            env.put("BOX64_LD_LIBRARY_PATH", rt + "/opt/wine/lib/wine/x86_64-unix:" + rt + "/lib/x86_64-linux-gnu:" + rt + "/usr/lib/x86_64-linux-gnu");
            env.put("BOX64_LD_PRELOAD", "");
        } else {
            env.put("GLIBC_TUNABLES", "glibc.pthread.rseq=0");
            env.put("BOX86_LD_LIBRARY_PATH", rt + "/wine/lib/wine/i386-unix:" + rt + "/lib/i386-linux-gnu:" + rt + "/usr/lib/i386-linux-gnu");
            env.put("BOX86_LD_PRELOAD", "");
        }
        env.put("LIBGL_DRIVERS_PATH", rt + "/usr/lib/dri");
        env.put("LIBGL_ALWAYS_SOFTWARE", "1");
        env.put("LIBGL_ALWAYS_INDIRECT", "0");
        env.put("GALLIUM_DRIVER", "llvmpipe");
        env.put("__GLX_VENDOR_LIBRARY_NAME", "mesa");
        env.put("LP_NUM_THREADS", "4");
        env.put("MESA_NO_ERROR", "1");
        env.put("LP_PERF", "no_mipmap,no_brilinear");
        env.put("PATH", (is64 ? (rt + "/opt/wine/bin:") : (rt + "/wine/bin:"))
                + rt + "/usr/local/bin:" + rt + "/usr/bin:" + rt + "/bin:/system/bin");
        env.put("MUGEN_RENDERER", mRendererMode != null ? mRendererMode : "gladio_vram");
        env.put("MUGEN_GAME_ROOT", mGameRoot != null ? mGameRoot : "");

        // Box64 / Box86 高性能转译调优（兼容模式自动回退 STRONGMEM=1 + BIGBLOCK=0）
        boolean perf = !"compatibility".equals(mBoxPreset);
        env.put("BOX64_DYNAREC", "1");
        env.put("BOX64_DYNACACHE", "0");
        env.put("BOX64_DYNAREC_NOHOSTEXT", "lrcpc2");
        env.put("BOX64_DYNAREC_BIGBLOCK", perf ? "3" : "0");
        env.put("BOX64_DYNAREC_STRONGMEM", perf ? "0" : "1");
        env.put("BOX64_DYNAREC_FASTNAN", "1");
        env.put("BOX64_DYNAREC_FASTROUND", "1");
        env.put("BOX64_DYNAREC_SAFEFLAGS", "1");
        env.put("BOX64_DYNAREC_CALLRET", "1");
        env.put("BOX64_DYNAREC_WAIT", perf ? "0" : "1");
        env.put("BOX64_NOBANNER", fullLog ? "0" : "1");
        env.put("BOX64_LOG", fullLog ? "1" : "0");
        env.put("BOX64_DLSYM_ERROR", fullLog ? "1" : "0");
        env.put("BOX64_SHOWSEGV", fullLog ? "1" : "0");
        env.put("BOX86_DYNAREC", "1");
        env.put("BOX86_DYNAREC_STRONGMEM", perf ? "0" : "1");
        env.put("BOX86_DYNAREC_FASTNAN", "1");
        env.put("BOX86_DYNAREC_FASTROUND", "1");
        env.put("BOX86_NOBANNER", fullLog ? "0" : "1");
        env.put("BOX86_LOG", fullLog ? "1" : "0");
        env.put("vblank_mode", "0");
    }

    private void ensureWineX11UnmanagedRegistry(File prefixDir) {
        try {
            File userReg = new File(prefixDir, "user.reg");
            String text = "";
            if (userReg.exists() && userReg.isFile() && userReg.length() > 0 && userReg.length() < 4 * 1024 * 1024) {
                byte[] buf = new byte[(int) userReg.length()];
                java.io.FileInputStream fis = new java.io.FileInputStream(userReg);
                int r = fis.read(buf);
                fis.close();
                if (r > 0) text = new String(buf, 0, r, StandardCharsets.UTF_8);
            }
            if (text.isEmpty()) {
                text = "WINE REGISTRY Version 2\n;; All keys relative to \\\\User\\\\S-1-5-21-0-0-0-1000\n\n";
            }
            String updated = text;
            if (updated.contains("[Software\\\\Wine\\\\X11 Driver]")) {
                updated = updated.replace("\"Managed\"=\"Y\"", "\"Managed\"=\"N\"")
                        .replace("\"Decorated\"=\"Y\"", "\"Decorated\"=\"N\"");
            } else {
                updated = updated + "\n[Software\\\\Wine\\\\X11 Driver]\n"
                        + "\"Decorated\"=\"N\"\n"
                        + "\"Managed\"=\"N\"\n"
                        + "\"UseTakeFocus\"=\"N\"\n";
            }
            if (updated.contains("[Software\\\\Wine\\\\Drivers]")) {
                if (updated.matches("(?s).*\\[Software\\\\\\\\Wine\\\\\\\\Drivers\\][^\\[]*\"Audio\"=\"[^\"]*\".*")) {
                    updated = updated.replaceAll("(?m)^\"Audio\"=\"[^\"]*\"[^\\r\\n]*$", "\"Audio\"=\"pulse\"");
                } else {
                    updated = updated.replaceFirst("(?m)^(\\[Software\\\\\\\\Wine\\\\\\\\Drivers\\][^\\r\\n]*)$", "$1\n\"Audio\"=\"pulse\"");
                }
            } else {
                updated = updated + "\n[Software\\\\Wine\\\\Drivers]\n"
                        + "\"Audio\"=\"pulse\"\n";
            }
            if (!updated.equals(text)) {
                FileOutputStream fos = new FileOutputStream(userReg, false);
                fos.write(updated.getBytes(StandardCharsets.UTF_8));
                fos.close();
            }
        } catch (Throwable ignored) {}
    }

    private void forwardKeyToContainer(int androidKeyCode, int x11KeySym, int winScanCode, boolean pressed) {
        if (pressed && (androidKeyCode == KeyEvent.KEYCODE_ESCAPE || androidKeyCode == KeyEvent.KEYCODE_BACK
                || androidKeyCode == KeyEvent.KEYCODE_ENTER || androidKeyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || x11KeySym == 0xFF1B || x11KeySym == 0xFF0D)) {
            mLastExitKeyMs = System.currentTimeMillis();
        }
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
            // 保持 MUGEN 在同栈后台存活，调起 SDLActivity 桌面模式
            Intent it = new Intent(this, SDLActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            it.putExtra("mugen_open_desktop", true);
            startActivity(it);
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
        final boolean isCurrentActive = (sActiveInstance == this);
        final int myGen = mMySessionGen;
        if (isCurrentActive) {
            sActiveInstance = null;
            MugenCoreEngine.KeyBridge.unregisterActiveSession();
        }
        mShuttingDown = true;
        mUiHandler.removeCallbacksAndMessages(null);
        Process procToKill = mContainerProcess;
        mContainerProcess = null;
        if (procToKill != null) {
            try { procToKill.destroy(); } catch (Throwable ignored) {}
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try { procToKill.destroyForcibly(); } catch (Throwable ignored) {}
            }
        }
        stopPulseAudioAndBridge();
        if (mXServer != null) {
            mXServer.stop();
            mXServer = null;
        }
        if (mXRenderer != null) {
            mXRenderer.shutdown();
            mXRenderer = null;
        }
        final File rtDirForKill = MugenCoreEngine.RuntimeManager.getRuntimeDir(this);
        final File prefixForKill = MugenCoreEngine.RuntimeManager.getWinePrefixDir(this);
        new Thread(new Runnable() {
            @Override
            public void run() {
                synchronized (sProcessLifecycleLock) {
                    // 若已有新会话启动，交由新会话启动前同步清理，绝不误杀新 wineserver
                    if (myGen != sGlobalSessionGen) return;
                    killLingeringWineServer(rtDirForKill, prefixForKill);
                }
            }
        }, "MugenWineCleanup").start();
        mKeyPipeOut = null;
        super.onDestroy();
    }

    private int findFreeLocalPort(int preferred) {
        for (int p = preferred; p < preferred + 20; p++) {
            java.net.ServerSocket ss = null;
            try {
                ss = new java.net.ServerSocket(p, 1, java.net.InetAddress.getByName("127.0.0.1"));
                return p;
            } catch (Throwable ignored) {
            } finally {
                if (ss != null) { try { ss.close(); } catch (Throwable ignored) {} }
            }
        }
        return preferred;
    }

    private void startPulseAudioAndBridge(File rtDir) {
        stopPulseAudioAndBridge();
        try {
            File paBin = new File(rtDir, "usr/bin/pulseaudio");
            File paModDir = new File(rtDir, "usr/lib/pulse-modules");
            if (!paBin.isFile() || !paModDir.isDirectory()) {
                mAudioDiagStatus = "pulse_missing_in_runtime";
                return;
            }
            boolean is64 = MugenCoreEngine.RuntimeManager.isDevice64Bit();
            File ldLinux = is64
                    ? findFirstExistingFile(new File(rtDir, "lib/ld-linux-aarch64.so.1"), new File(rtDir, "usr/lib/ld-linux-aarch64.so.1"))
                    : findFirstExistingFile(new File(rtDir, "lib/ld-linux-armhf.so.3"), new File(rtDir, "usr/lib/ld-linux-armhf.so.3"));
            if (ldLinux == null) {
                mAudioDiagStatus = "ld_missing";
                return;
            }
            paBin.setExecutable(true, false);
            paBin.setReadable(true, false);

            int nativePort = findFreeLocalPort(4713);
            int simplePort = findFreeLocalPort(nativePort == 4712 ? 4714 : 4712);
            if (simplePort == nativePort) simplePort = nativePort + 1;
            mPulseNativePort = nativePort;
            mPulseSimplePort = simplePort;

            String rt = rtDir.getAbsolutePath();
            String shortRt = rt;
            File dataDataRt = new File("/data/data/" + getPackageName() + "/files/mugen_runtime");
            if (dataDataRt.exists()) shortRt = dataDataRt.getAbsolutePath();

            File paRuntimeDir = new File(rtDir, "tmp/pulse_rt");
            paRuntimeDir.mkdirs();

            String libPath = rt + "/lib:" + rt + "/usr/lib/xvfb:" + rt + "/usr/lib/pulse-modules:" + rt + "/usr/lib";
            List<String> pCmd = new ArrayList<>();
            pCmd.add(ldLinux.getAbsolutePath());
            pCmd.add("--library-path");
            pCmd.add(libPath);
            pCmd.add(paBin.getAbsolutePath());
            pCmd.add("--daemonize=no");
            pCmd.add("--exit-idle-time=-1");
            pCmd.add("--disallow-exit");
            pCmd.add("--log-target=stderr");
            pCmd.add("-n");
            pCmd.add("-p");
            pCmd.add(paModDir.getAbsolutePath());
            pCmd.add("-L");
            pCmd.add("module-null-sink sink_name=mugen_sink rate=44100 channels=2 format=s16le");
            pCmd.add("-L");
            pCmd.add("module-native-protocol-tcp auth-anonymous=1 auth-ip-acl=127.0.0.1 listen=127.0.0.1 port=" + nativePort);
            pCmd.add("-L");
            pCmd.add("module-simple-protocol-tcp rate=44100 format=s16le channels=2 source=mugen_sink.monitor record=true playback=false listen=127.0.0.1 port=" + simplePort);

            ProcessBuilder pb = new ProcessBuilder(pCmd);
            pb.redirectErrorStream(true);
            Map<String, String> env = pb.environment();
            env.put("MUGEN_ROOTFS", shortRt);
            env.put("HOME", paRuntimeDir.getAbsolutePath());
            env.put("TMPDIR", paRuntimeDir.getAbsolutePath());
            env.put("XDG_RUNTIME_DIR", paRuntimeDir.getAbsolutePath());
            env.put("PULSE_RUNTIME_PATH", paRuntimeDir.getAbsolutePath());
            env.put("PULSE_STATE_PATH", paRuntimeDir.getAbsolutePath());
            env.put("LD_LIBRARY_PATH", libPath);
            if (!is64) {
                env.put("GLIBC_TUNABLES", "glibc.pthread.rseq=0");
            }
            File redirectSo = new File(rtDir, "usr/lib/libmugen_path_redirect.so");
            if (redirectSo.isFile()) {
                env.put("LD_PRELOAD", redirectSo.getAbsolutePath());
            }

            mPulseErrTail = "";
            final Process paProc = pb.start();
            mPulseProcess = paProc;
            Thread paLogDrain = new Thread(new Runnable() {
                @Override
                public void run() {
                    StringBuilder sb = new StringBuilder();
                    int lines = 0;
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(paProc.getInputStream(), StandardCharsets.UTF_8))) {
                        String l;
                        while ((l = r.readLine()) != null) {
                            Log.d(TAG, "[PulseAudio] " + l);
                            if (lines < 12) {
                                if (sb.length() > 0) sb.append(" | ");
                                sb.append(l);
                                mPulseErrTail = sb.toString();
                                lines++;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }, "MugenPulseLog");
            paLogDrain.setDaemon(true);
            paLogDrain.start();

            boolean ready = false;
            long deadline = System.currentTimeMillis() + 4000L;
            while (System.currentTimeMillis() < deadline && !mShuttingDown) {
                try {
                    paProc.exitValue();
                    break;
                } catch (IllegalThreadStateException stillRunning) {}
                java.net.Socket ts = null;
                try {
                    ts = new java.net.Socket("127.0.0.1", nativePort);
                    ready = true;
                    break;
                } catch (Throwable ignored) {
                    try { Thread.sleep(50L); } catch (InterruptedException ie) { break; }
                } finally {
                    if (ts != null) { try { ts.close(); } catch (Throwable ignored) {} }
                }
            }
            if (!ready) {
                mAudioDiagStatus = "pulse_start_timeout(" + nativePort + ")";
                return;
            }

            mAudioDiagStatus = "pulse_ready(native=" + nativePort + ",pcm=" + simplePort + ")";
            final int pcmPort = simplePort;
            Thread bridge = new Thread(new Runnable() {
                @Override
                public void run() {
                    int sampleRate = 44100;
                    int minBuf = android.media.AudioTrack.getMinBufferSize(
                            sampleRate,
                            android.media.AudioFormat.CHANNEL_OUT_STEREO,
                            android.media.AudioFormat.ENCODING_PCM_16BIT);
                    int trackBuf = Math.max(minBuf * 2, 16384);
                    android.media.AudioTrack track = null;
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            track = new android.media.AudioTrack.Builder()
                                    .setAudioAttributes(new android.media.AudioAttributes.Builder()
                                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                                            .build())
                                    .setAudioFormat(new android.media.AudioFormat.Builder()
                                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                                            .setSampleRate(sampleRate)
                                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO)
                                            .build())
                                    .setBufferSizeInBytes(trackBuf)
                                    .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                                    .setPerformanceMode(android.media.AudioTrack.PERFORMANCE_MODE_NONE)
                                    .build();
                        } else {
                            track = new android.media.AudioTrack(
                                    android.media.AudioManager.STREAM_MUSIC,
                                    sampleRate,
                                    android.media.AudioFormat.CHANNEL_OUT_STEREO,
                                    android.media.AudioFormat.ENCODING_PCM_16BIT,
                                    trackBuf,
                                    android.media.AudioTrack.MODE_STREAM);
                        }
                        mAudioTrack = track;
                        track.play();
                        byte[] buf = new byte[4096];
                        long rxBytes = 0L;
                        int maxPeak = 0;
                        int lastWrite = 0;
                        long lastStatMs = 0L;
                        while (!mShuttingDown && !Thread.currentThread().isInterrupted()) {
                            java.net.Socket s = null;
                            try {
                                s = new java.net.Socket("127.0.0.1", pcmPort);
                                s.setTcpNoDelay(true);
                                mAudioDiagStatus = "connected(native=" + nativePort + ",pcm=" + pcmPort + ",rx=" + rxBytes + ")";
                                java.io.InputStream is = s.getInputStream();
                                int n;
                                while (!mShuttingDown && (n = is.read(buf)) > 0) {
                                    rxBytes += n;
                                    for (int i = 0; i + 1 < n; i += 2) {
                                        int sample = (buf[i] & 0xFF) | (buf[i + 1] << 8);
                                        int abs = sample < 0 ? -sample : sample;
                                        if (abs > maxPeak) maxPeak = abs;
                                    }
                                    lastWrite = track.write(buf, 0, n);
                                    long nowMs = System.currentTimeMillis();
                                    if (nowMs - lastStatMs >= 1000L) {
                                        lastStatMs = nowMs;
                                        mAudioDiagStatus = "streaming(rx=" + rxBytes + ",peak=" + maxPeak + ",w=" + lastWrite + ")";
                                    }
                                }
                            } catch (Throwable ignored) {
                                try { Thread.sleep(200L); } catch (InterruptedException ie) { break; }
                            } finally {
                                if (s != null) { try { s.close(); } catch (Throwable ignored) {} }
                            }
                        }
                    } catch (Throwable t) {
                        mAudioDiagStatus = "audiotrack_err:" + t.getMessage();
                    } finally {
                        if (track != null) {
                            try { track.stop(); } catch (Throwable ignored) {}
                            try { track.release(); } catch (Throwable ignored) {}
                        }
                        if (mAudioTrack == track) mAudioTrack = null;
                    }
                }
            }, "MugenAudioBridge");
            bridge.setPriority(Thread.MAX_PRIORITY);
            bridge.setDaemon(true);
            mAudioBridgeThread = bridge;
            bridge.start();
        } catch (Throwable t) {
            mAudioDiagStatus = "pulse_exc:" + t.getMessage();
        }
    }

    private void stopPulseAudioAndBridge() {
        Thread bt = mAudioBridgeThread;
        mAudioBridgeThread = null;
        if (bt != null) {
            try { bt.interrupt(); } catch (Throwable ignored) {}
        }
        android.media.AudioTrack tr = mAudioTrack;
        mAudioTrack = null;
        if (tr != null) {
            try { tr.stop(); } catch (Throwable ignored) {}
            try { tr.release(); } catch (Throwable ignored) {}
        }
        Process pa = mPulseProcess;
        mPulseProcess = null;
        if (pa != null) {
            try { pa.destroy(); } catch (Throwable ignored) {}
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try { pa.destroyForcibly(); } catch (Throwable ignored) {}
            }
        }
    }

    private void killLingeringWineServer(File rtDir, File winePrefix) {
        try {
            boolean is64 = MugenCoreEngine.RuntimeManager.isDevice64Bit();
            File boxBin = is64
                    ? findFirstExistingFile(new File(rtDir, "usr/local/bin/box64"), new File(rtDir, "bin/box64"))
                    : findFirstExistingFile(new File(rtDir, "bin/box86"));
            File wsBin = is64
                    ? findFirstExistingFile(new File(rtDir, "opt/wine/bin/wineserver"), new File(rtDir, "wine/bin/wineserver"))
                    : findFirstExistingFile(new File(rtDir, "wine/bin/wineserver"));
            if (boxBin == null || wsBin == null) return;
            wsBin.setExecutable(true, false);
            wsBin.setReadable(true, false);

            List<String> kcmd = new ArrayList<>();
            File ldLinux = is64
                    ? findFirstExistingFile(
                            new File(rtDir, "lib/ld-linux-aarch64.so.1"),
                            new File(rtDir, "usr/lib/ld-linux-aarch64.so.1"))
                    : findFirstExistingFile(
                            new File(rtDir, "lib/ld-linux-armhf.so.3"),
                            new File(rtDir, "usr/lib/ld-linux-armhf.so.3"));
            if (ldLinux != null) {
                kcmd.add(ldLinux.getAbsolutePath());
                kcmd.add("--library-path");
                kcmd.add(rtDir.getAbsolutePath() + "/lib:" + rtDir.getAbsolutePath() + "/usr/lib:" + rtDir.getAbsolutePath() + "/usr/lib/xvfb");
            }
            kcmd.add(boxBin.getAbsolutePath());
            kcmd.add(wsBin.getAbsolutePath());
            kcmd.add("-k");

            ProcessBuilder kpb = new ProcessBuilder(kcmd);
            kpb.redirectErrorStream(true);
            configureContainerEnv(kpb.environment(), rtDir, winePrefix);
            Process kp = kpb.start();
            for (int i = 0; i < 40; i++) {
                try {
                    kp.exitValue();
                    break;
                } catch (IllegalThreadStateException running) {
                    try { Thread.sleep(100L); } catch (InterruptedException ignored) { break; }
                }
            }
            try { kp.destroy(); } catch (Throwable ignored) {}
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try { kp.destroyForcibly(); } catch (Throwable ignored) {}
            }
            try { Thread.sleep(250L); } catch (InterruptedException ignored) {}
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