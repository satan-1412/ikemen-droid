package org.libsdl.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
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
        FrameLayout.LayoutParams banLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        banLp.topMargin = 18;
        mRootLayout.addView(mStatusBanner, banLp);

        setContentView(mRootLayout);

        // 同步用户已保存的亮度与 HUD 偏好
        setDebugHudEnabled(mGamepadView.isDebugHudEnabled);
        applyCustomBrightness(mGamepadView.customBrightnessPercent);

        // 注册 MUGEN 活跃会话桥接
        MugenCoreEngine.KeyBridge.registerActiveSession(mSurfaceView, mGameRoot, new MugenCoreEngine.KeyBridge.MugenKeyListener() {
            @Override
            public void onKeyEvent(int androidKeyCode, int x11KeySym, int winScanCode, boolean pressed) {
                forwardKeyToContainer(androidKeyCode, x11KeySym, winScanCode, pressed);
            }
        });

        // 2. 挂载 v7 三级无损虚拟显存代理到 OpenGL 渲染器 (Gladio / VirGL)
        attachVramProxyIfNeeded();

        // 3. 启动后台 MUGEN 模拟容器进程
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

    private void startMugenContainerProcess() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                File rtDir = MugenCoreEngine.RuntimeManager.getRuntimeDir(MugenContainerActivity.this);
                File launcher = new File(rtDir, "bin/launch_mugen.sh");
                File winePrefix = MugenCoreEngine.RuntimeManager.getWinePrefixDir(MugenContainerActivity.this);
                if (!winePrefix.exists()) winePrefix.mkdirs();

                List<String> cmd = new ArrayList<>();
                if (launcher.exists()) {
                    cmd.add("/system/bin/sh");
                    cmd.add(launcher.getAbsolutePath());
                    cmd.add(mExePath);
                } else {
                    boolean is64 = MugenCoreEngine.RuntimeManager.isDevice64Bit();
                    File boxBin = new File(rtDir, is64 ? "bin/box64" : "bin/box86");
                    File wineBin = new File(rtDir, is64 ? "wine/bin/wine64" : "wine/bin/wine");
                    if (!boxBin.exists() || !wineBin.exists()) {
                        showBannerAndToast(MugenCoreEngine.L("运行环境不完整，请重新从仓库拉取或导入 .tar.xz 扩展包"));
                        return;
                    }
                    cmd.add(boxBin.getAbsolutePath());
                    cmd.add(wineBin.getAbsolutePath());
                    cmd.add(mExePath);
                }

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
                            if (mStatusBanner != null) mStatusBanner.setVisibility(View.GONE);
                        }
                    }, 3500L);

                    File logFile = new File(getCacheDir(), "mugen_runtime.log");
                    FileOutputStream logFos = new FileOutputStream(logFile, false);
                    BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
                    String line;
                    while ((line = br.readLine()) != null) {
                        logFos.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                    logFos.flush();
                    logFos.close();

                    int exitCode = proc.waitFor();
                    Log.i(TAG, "MUGEN container exited with code " + exitCode);
                    if (!mShuttingDown) {
                        mUiHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                finish();
                            }
                        });
                    }
                } catch (final Exception e) {
                    Log.e(TAG, "Failed to launch MUGEN container", e);
                    showBannerAndToast(MugenCoreEngine.L("启动 MUGEN 容器失败: ") + e.getMessage());
                }
            }
        }, "MugenContainerProc").start();
    }

    private void configureContainerEnv(Map<String, String> env, File rtDir, File winePrefix) {
        String rt = rtDir.getAbsolutePath();
        env.put("HOME", rt);
        env.put("TMPDIR", getCacheDir().getAbsolutePath());
        env.put("WINEPREFIX", winePrefix.getAbsolutePath());
        env.put("WINEESYNC", "1");
        env.put("WINEDEBUG", "-all");
        env.put("LC_ALL", mCjkLocale != null ? mCjkLocale : "zh_CN.UTF-8");
        env.put("LANG", mCjkLocale != null ? mCjkLocale : "zh_CN.UTF-8");
        env.put("LD_LIBRARY_PATH", rt + "/lib:" + getApplicationInfo().nativeLibraryDir);
        env.put("PATH", rt + "/bin:" + rt + "/wine/bin:/system/bin");
        env.put("MUGEN_RENDERER", mRendererMode != null ? mRendererMode : "gladio_vram");
        env.put("MUGEN_GAME_ROOT", mGameRoot != null ? mGameRoot : "");

        // Box64 / Box86 格斗游戏 60FPS 低延迟专属调优
        boolean perf = !"compatibility".equals(mBoxPreset);
        env.put("BOX64_DYNAREC", "1");
        env.put("BOX64_DYNAREC_BIGBLOCK", perf ? "2" : "1");
        env.put("BOX64_DYNAREC_STRONGMEM", perf ? "0" : "1");
        env.put("BOX64_DYNAREC_FASTNAN", "1");
        env.put("BOX64_DYNAREC_FASTROUND", "1");
        env.put("BOX64_DYNAREC_SAFEFLAGS", "1");
        env.put("BOX86_DYNAREC", "1");
        env.put("BOX86_DYNAREC_FASTNAN", "1");
        env.put("BOX86_DYNAREC_FASTROUND", "1");

        if ("vortek_vk".equals(mRendererMode)) {
            env.put("VK_ICD_FILENAMES", rt + "/share/vulkan/icd.d/vortek_icd.json");
        } else {
            env.put("MESA_GL_VERSION_OVERRIDE", "3.3");
            env.put("GALLIUM_DRIVER", "virpipe");
        }
    }

    private void forwardKeyToContainer(int androidKeyCode, int x11KeySym, int winScanCode, boolean pressed) {
        OutputStream out = mKeyPipeOut;
        if (out == null || x11KeySym == 0) return;
        try {
            String pkt = (pressed ? "KD " : "KU ") + x11KeySym + " " + winScanCode + "\n";
            out.write(pkt.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (Throwable ignored) {}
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
            String head = String.format(Locale.US, "MUGEN (%s) | %s",
                    MugenCoreEngine.RuntimeManager.isDevice64Bit() ? "ARM64" : "ARM32",
                    "vortek_vk".equals(mRendererMode) ? "Vortek" : "Gladio+VRAM");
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
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {}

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
        mKeyPipeOut = null;
        super.onDestroy();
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