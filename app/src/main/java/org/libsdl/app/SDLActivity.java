package org.libsdl.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.ProgressDialog;
import android.app.UiModeManager;
import android.content.ClipboardManager;
import android.content.ClipData;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.hardware.Sensor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Message;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.Log;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.List;
import android.util.SparseArray;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.ikemen_engine.ikemen_go.R;

import java.io.File;
import java.util.Hashtable;
import java.util.Locale;

/**
    SDL Activity
*/
public class SDLActivity extends Activity implements View.OnSystemUiVisibilityChangeListener, MugenCoreEngine.Host {

    // --- 自动配置修复机制开始 ---
    private List<String> foundSystemDefs = new ArrayList<>();

    /**
     * 深度扫描所有的 system.def (支持多主题)，并过滤官方默认 UI
     */
    private void scanForSystemDefAll(File dir, String rootPath) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                if (!file.getName().equalsIgnoreCase("chars") && !file.getName().equalsIgnoreCase("sound") && !file.getName().equalsIgnoreCase("font")) {
                    scanForSystemDefAll(file, rootPath);
                }
            } else if (file.getName().equalsIgnoreCase("system.def")) {
                String absolute = file.getAbsolutePath();
                String relPath = absolute.substring(rootPath.length());
                if (relPath.startsWith("/")) relPath = relPath.substring(1);
                // 屏蔽默认主题
                if (!relPath.equalsIgnoreCase("data/ikemen1/system.def") && !relPath.equalsIgnoreCase("data/system.base.def")) {
                    foundSystemDefs.add(relPath);
                }
            }
        }
    }

    /**
     * 强制重写 config.ini 里的 motif 路径
     */
    private void fixIkemenConfig(String gamePath) {
        // 【无弹窗静默主题解析】：不再在启动时弹出“发现多个 UI 主题”阻塞弹窗
        // 如需切换 .def 主题，可直接在桌面模式「整合包兼容中心」卡片上手动切换后再启动
        String targetMotifFromList = mSharedPrefs.getString("TargetMotif", "").trim().replace("\\", "/");
        String activePackMotif = mSharedPrefs.getString("ActivePackMotif", "").trim().replace("\\", "/");
        if (!targetMotifFromList.isEmpty()) {
            mSharedPrefs.edit().putString("TargetMotif", "").apply();
        }

        File root = new File(gamePath);
        String finalMotif = null;

        // 优先级 1：显式指定的 TargetMotif
        if (!targetMotifFromList.isEmpty() && new File(root, targetMotifFromList).exists()) {
            finalMotif = targetMotifFromList;
        }
        // 优先级 2：当前主程序已记忆的 ActivePackMotif
        if (finalMotif == null && !activePackMotif.isEmpty() && new File(root, activePackMotif).exists()) {
            finalMotif = activePackMotif;
        }
        // 优先级 3：save/config.ini 中已配置的现有 motif（若文件存在则直接沿用）
        if (finalMotif == null) {
            File existingCfg = new File(new File(root, "save"), "config.ini");
            if (existingCfg.exists() && existingCfg.isFile()) {
                try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(existingCfg))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String t = line.trim();
                        if (t.toLowerCase(java.util.Locale.US).startsWith("motif")) {
                            int eq = t.indexOf('=');
                            if (eq > 0) {
                                String cand = t.substring(eq + 1).trim();
                                int sc = cand.indexOf(';');
                                if (sc >= 0) cand = cand.substring(0, sc).trim();
                                cand = cand.replace("\"", "").replace("\\", "/");
                                if (!cand.isEmpty() && new File(root, cand).exists()) {
                                    finalMotif = cand;
                                    break;
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }
        }
        // 优先级 4：静默扫描目录，优先 data/system.def，否则取首个有效 system.def（绝不弹窗）
        if (finalMotif == null) {
            foundSystemDefs.clear();
            scanForSystemDefAll(root, gamePath);
            if (foundSystemDefs.isEmpty()) {
                Log.e("SDL", L("未能在文件夹中找到任何有效的 system.def"));
                return;
            }
            for (String cand : foundSystemDefs) {
                if ("data/system.def".equalsIgnoreCase(cand)) {
                    finalMotif = cand;
                    break;
                }
            }
            if (finalMotif == null) {
                finalMotif = foundSystemDefs.get(0);
            }
        }
        // 同步记忆当前选用的 Motif，确保下次启动保持一致
        mSharedPrefs.edit().putString("ActivePackMotif", finalMotif).apply();

        if (finalMotif == null) return;
        Log.d("SDL", L("最终写入 config.ini 的 Motif 路径: ") + finalMotif);

        // 写回 config.ini
        File saveDir = new File(root, "save");
        if (!saveDir.exists()) saveDir.mkdirs();
        File configFile = new File(saveDir, "config.ini");
        List<String> lines = new ArrayList<>();
        boolean foundMotif = false;
        boolean needRewrite = false; // 【优化】是否真的需要重写文件

        try {
            if (configFile.exists()) {
                // 【修复1】强制使用 UTF-8 读取，防止玩家添加中文被错误编码导致文件损坏
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(configFile), "UTF-8"));
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.trim().toLowerCase().startsWith("motif") && line.contains("=")) {
                        String expected = "motif = " + finalMotif;
                        if (!line.trim().equalsIgnoreCase(expected)) {
                            lines.add(expected);
                            needRewrite = true; // 只有当 motif 路径真的发生改变时，才允许修改文件
                        } else {
                            lines.add(line);
                        }
                        foundMotif = true;
                    } else {
                        lines.add(line);
                    }
                }
                br.close();
            }
            if (!foundMotif) {
                if (lines.isEmpty()) lines.add("[Options]");
                lines.add("motif = " + finalMotif);
                needRewrite = true;
            }
            
            if (needRewrite) {
                // 【修复2】强制使用 UTF-8 写入
                BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(configFile), "UTF-8"));
                for (String l : lines) { 
                    bw.write(l); 
                    bw.write("\r\n"); // 【修复3】强制写入 Windows 标准的 CRLF 换行符，防止底层引擎解析 \n 失败崩溃重置
                }
                bw.flush(); bw.close();
                Log.d("SDL", L("config.ini 修复成功！已指向: ") + finalMotif);
            } else {
                Log.d("SDL", L("config.ini motif路径一致，已跳过重写，保护玩家自定义参数不变。"));
            }
        } catch (Exception e) {
            Log.e("SDL", L("修复 config.ini 失败: " + e.getMessage()));
        }
    }
    // --- 自动配置修复机制结束 ---


    static {
        try {
            System.loadLibrary("main");
        } catch (UnsatisfiedLinkError ignored) {}
    }
    public static native void nativeOnSDLReady(String path);
    public static native void nativeInitVramProxy(boolean is64Bit, long totalMemMB, String cacheDir);
    public static native void nativeAttachRendererLib(String libName);
    public static native void nativeOnTrimMemory(int level);
    public static native String nativeGetVramStats();
    private static final String TAG = "SDL";
    private static final int SDL_MAJOR_VERSION = 2;
    private static final int SDL_MINOR_VERSION = 32;
    private static final int SDL_MICRO_VERSION = 10;

    public static boolean mIsResumedCalled, mHasFocus;
    public static final boolean mHasMultiWindow = (Build.VERSION.SDK_INT >= 24  /* Android 7.0 (N) */);
    public static boolean mHasPromptedFolderThisSession = false; 
    public static boolean mIsPickerActive = false; // 【终极修复】防止 onResume 触发双重弹窗的绝对物理锁


    // Cursor types
    private static final int SDL_SYSTEM_CURSOR_ARROW = 0;
    private static final int SDL_SYSTEM_CURSOR_IBEAM = 1;
    private static final int SDL_SYSTEM_CURSOR_WAIT = 2;
    private static final int SDL_SYSTEM_CURSOR_CROSSHAIR = 3;
    private static final int SDL_SYSTEM_CURSOR_WAITARROW = 4;
    private static final int SDL_SYSTEM_CURSOR_SIZENWSE = 5;
    private static final int SDL_SYSTEM_CURSOR_SIZENESW = 6;
    private static final int SDL_SYSTEM_CURSOR_SIZEWE = 7;
    private static final int SDL_SYSTEM_CURSOR_SIZENS = 8;
    private static final int SDL_SYSTEM_CURSOR_SIZEALL = 9;
    private static final int SDL_SYSTEM_CURSOR_NO = 10;
    private static final int SDL_SYSTEM_CURSOR_HAND = 11;

    protected static final int SDL_ORIENTATION_UNKNOWN = 0;
    protected static final int SDL_ORIENTATION_LANDSCAPE = 1;
    protected static final int SDL_ORIENTATION_LANDSCAPE_FLIPPED = 2;
    protected static final int SDL_ORIENTATION_PORTRAIT = 3;
    protected static final int SDL_ORIENTATION_PORTRAIT_FLIPPED = 4;

    protected static int mCurrentOrientation;
    protected static Locale mCurrentLocale;

    // Handle the state of the native layer
    public enum NativeState {
           INIT, RESUMED, PAUSED
    }

    public static NativeState mNextNativeState;
    public static NativeState mCurrentNativeState;

    /** If shared libraries (e.g. SDL or the native application) could not be loaded. */
    public static boolean mBrokenLibraries = true;

    // Main components
    protected static SDLActivity mSingleton;
    protected static SDLSurface mSurface;
    protected static DummyEdit mTextEdit;
    protected static boolean mScreenKeyboardShown;
    protected static ViewGroup mLayout;
    private DesktopSystemView mDesktopSystemView; // 桌面模式的主视图
    private DynamicGamepadView mOwnGamepadView;
    private ArenaLiveEngineView mOwnArenaLiveView;
    private boolean isDesktopModeActive = false;
    private boolean mPendingPackSwitch = false; // 桌面模式后台挂载新主程序标记（切回游戏时无缝生效）
    private boolean mPendingLandscapeResume = false;
    private final android.os.Handler mDesktopResumeHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable mPendingResumeRunnable = null;
    protected static SDLClipboardHandler mClipboardHandler;
    protected static Hashtable<Integer, PointerIcon> mCursors;
    protected static int mLastCursorID;
    protected static SDLGenericMotionListener_API12 mMotionListener;
    protected static HIDDeviceManager mHIDDeviceManager;

    // This is what SDL runs in. It invokes SDL_main(), eventually
    protected static Thread mSDLThread;

    protected static SDLGenericMotionListener_API12 getMotionListener() {
        if (mMotionListener == null) {
            if (Build.VERSION.SDK_INT >= 26 /* Android 8.0 (O) */) {
                mMotionListener = new SDLGenericMotionListener_API26();
            } else if (Build.VERSION.SDK_INT >= 24 /* Android 7.0 (N) */) {
                mMotionListener = new SDLGenericMotionListener_API24();
            } else {
                mMotionListener = new SDLGenericMotionListener_API12();
            }
        }

        return mMotionListener;
    }

    protected String getMainSharedObject() {
        String library;
        String[] libraries = SDLActivity.mSingleton.getLibraries();
        if (libraries.length > 0) {
            library = "lib" + libraries[libraries.length - 1] + ".so";
        } else {
            library = "libmain.so";
        }
        return getContext().getApplicationInfo().nativeLibraryDir + "/" + library;
    }

    protected String getMainFunction() {
        return "SDL_main";
    }

    protected String[] getLibraries() {
        return new String[] {
            "SDL2",
            "main"
        };
    }

    public void loadLibraries() {
       for (String lib : getLibraries()) {
          SDL.loadLibrary(lib, this);
       }
       try {
          System.loadLibrary("gles_vram_proxy");
          long totalMB = 4096L;
          try {
             android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
             if (am != null) {
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                totalMB = mi.totalMem / (1024L * 1024L);
             }
          } catch (Throwable ignored) {}
          String cachePath = (getCacheDir() != null) ? getCacheDir().getAbsolutePath() : "";
          nativeInitVramProxy(mIs64BitRuntime, totalMB, cachePath);
       } catch (Throwable t) {
          Log.w(TAG, "GLES VRAM proxy skipped: " + t.getMessage());
       }
    }

    protected String[] getArguments() {
        // 【十德ik汉化加强版】：优先消费一次性外部启动参数（快速VS / 连续对战 / 配置启动）
        try {
            SharedPreferences desktopPrefs = getSharedPreferences("IkemenDesktopPrefs", Context.MODE_PRIVATE);
            String pendingShide = desktopPrefs.getString("shide_pending_args", "");
            if (pendingShide != null && !pendingShide.trim().isEmpty()) {
                desktopPrefs.edit().remove("shide_pending_args").apply();
                org.json.JSONArray arr = new org.json.JSONArray(pendingShide);
                if (arr.length() > 0) {
                    String[] customArgs = new String[arr.length()];
                    for (int i = 0; i < arr.length(); i++) {
                        customArgs[i] = arr.optString(i, "");
                    }
                    Log.i("SDL", "ShideIK launch args count=" + customArgs.length);
                    return customArgs;
                }
            }
        } catch (Exception e) {
            Log.e("SDL", "ShideIK args parse error: " + e.getMessage());
        }

        // 【王者归来】：全自动智能嗅探整合包的真实 UI 路径 
        SharedPreferences gamepadPrefs = getSharedPreferences("IkemenGamepad_Pro_V5", Context.MODE_PRIVATE);
        if (gamepadPrefs.getBoolean("IntegrationMode", false)) {
            String basePath = mBasePath;
            if (basePath == null || basePath.isEmpty()) basePath = getExternalFilesDir(null).getAbsolutePath();
            File baseDir = new File(basePath);
            
            String motifPath = ""; 

            // 1. 优先读取由「整合包兼容中心 / 主程序列表」绑定的专属 Motif
            String activeMotif = mSharedPrefs.getString("ActivePackMotif", "");
            if (activeMotif != null && !activeMotif.trim().isEmpty()) {
                String norm = activeMotif.trim().replace("\\", "/");
                if (new File(baseDir, norm).exists()) {
                    motifPath = norm;
                }
            }

            // 2. 其次读取现代 Ikemen GO 配置文件 save/config.ini
            if (motifPath.isEmpty()) {
                File iniCfg = new File(baseDir, "save/config.ini");
                if (iniCfg.exists()) {
                    try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(iniCfg), "UTF-8"))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            String trimmed = line.trim();
                            if (trimmed.toLowerCase().startsWith("motif") && trimmed.contains("=")) {
                                String[] parts = trimmed.split("=", 2);
                                if (parts.length > 1) {
                                    String cand = parts[1].trim().replace("\\", "/").replace("\"", "");
                                    if (!cand.isEmpty() && new File(baseDir, cand).exists()) {
                                        motifPath = cand;
                                        break;
                                    }
                                }
                            }
                        }
                    } catch (Exception e) {}
                }
            }

            // 3. 兼容旧版 Ikemen GO save/config.json（大小写键名双兼容）
            File ikemenCfg = new File(baseDir, "save/config.json");
            if (motifPath.isEmpty() && ikemenCfg.exists()) {
                try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(ikemenCfg))) {
                    StringBuilder sb = new StringBuilder(); String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    org.json.JSONObject json = new org.json.JSONObject(sb.toString());
                    if (json.has("Motif")) {
                        motifPath = json.getString("Motif").replace("\\", "/");
                    } else if (json.has("motif")) {
                        motifPath = json.getString("motif").replace("\\", "/");
                    }
                } catch (Exception e) {}
            }

            if (motifPath.isEmpty()) {
                File mugenCfg = new File(baseDir, "data/mugen.cfg");
                if (mugenCfg.exists()) {
                    try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(mugenCfg))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            String trimmed = line.trim();
                            if (trimmed.toLowerCase().startsWith("motif")) {
                                String[] parts = trimmed.split("=");
                                if (parts.length > 1) {
                                    motifPath = parts[1].trim().replace("\\", "/").replace("\"", "");
                                    break;
                                }
                            }
                        }
                    } catch (Exception e) {}
                }
            }

            if (motifPath.isEmpty()) {
                File dataDir = new File(baseDir, "data");
                if (dataDir.exists() && dataDir.isDirectory()) {
                    if (new File(dataDir, "system.def").exists()) {
                        motifPath = "data/system.def";
                    } else if (new File(dataDir, "mugen1/system.def").exists()) {
                        motifPath = "data/mugen1/system.def";
                    } else {
                        File[] subDirs = dataDir.listFiles();
                        if (subDirs != null) {
                            for (File sub : subDirs) {
                                if (sub.isDirectory() && new File(sub, "system.def").exists()) {
                                    motifPath = "data/" + sub.getName() + "/system.def";
                                    break;
                                }
                            }
                        }
                    }
                }
            }

            // 【新增】：物理文件存在性校验与终极保底机制
            if (!motifPath.isEmpty()) {
                File motifFile = new File(baseDir, motifPath);
                if (!motifFile.exists()) {
                    android.util.Log.w("SDLActivity", L("检测到目标 UI 文件不存在，触发保底拦截：") + motifPath);
                    motifPath = ""; // 清空失效路径，强制进入下方的保底逻辑
                } else {
                    android.util.Log.i("SDLActivity", L("兼容模式：成功嗅探到真实 UI -> ") + motifPath);
                    // 直接通过命令行 -m 强制传给底层，最安全最直接！
                    return new String[] {"-m", motifPath};
                }
            }

            // 保底阶段 1：尝试强制读取 config.ini 作为第一替补
            if (motifPath.isEmpty()) {
                File fallbackIni = new File(baseDir, "save/config.ini");
                if (fallbackIni.exists()) {
                    try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(fallbackIni), "UTF-8"))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (line.trim().toLowerCase().startsWith("motif") && line.contains("=")) {
                                String[] parts = line.split("=");
                                if (parts.length > 1) {
                                    String iniMotif = parts[1].trim().replace("\\", "/").replace("\"", "");
                                    if (new File(baseDir, iniMotif).exists()) {
                                        android.util.Log.i("SDLActivity", L("保底成功：截获 config.ini 中的可用 UI -> ") + iniMotif);
                                        return new String[] {"-m", iniMotif};
                                    }
                                }
                            }
                        }
                    } catch (Exception e) {}
                }
                
                // 保底阶段 2：如果连 config.ini 里的都不存在，强行续命，指向引擎自带 UI 防闪退
                File officialMotif = new File(baseDir, "data/ikemen1/system.def");
                if (officialMotif.exists()) {
                    android.util.Log.i("SDLActivity", L("终极保底：强制回退到引擎自带 UI"));
                    return new String[] {"-m", "data/ikemen1/system.def"};
                }
            }
        }
        return new String[0];
    }

    public static void initialize() {
        mSingleton = null;
        mSurface = null;
        mTextEdit = null;
        mLayout = null;
        mClipboardHandler = null;
        mCursors = new Hashtable<Integer, PointerIcon>();
        mLastCursorID = 0;
        mSDLThread = null;
        mIsResumedCalled = false;
        mHasFocus = true;
        mNextNativeState = NativeState.INIT;
        mCurrentNativeState = NativeState.INIT;
    }

    protected SDLSurface createSDLSurface(Context context) {
        return new SDLSurface(context);
    }
    private static final int FOLDER_PICKER_CODE = 42;
    public static final int FOLDER_PICKER_PRESET_CODE = 46; // 【新增】：预设文件夹专属的选择码
    private SharedPreferences mSharedPrefs;
    private static String mBasePath;
    private boolean mIs64BitRuntime = false;
    protected float mTargetRefreshHz = 60.0f;

    // 【新增】供桌面模式工具读取当前实际加载的游戏根目录
    public static String getCurrentGamePath() {
        if (mBasePath != null && !mBasePath.isEmpty()) return mBasePath;
        if (mSingleton != null) {
            try {
                if (mSingleton.mSharedPrefs != null) {
                    String saved = mSingleton.mSharedPrefs.getString(mSingleton.getString(R.string.game_folder_key), "");
                    if (saved != null && !saved.isEmpty()) return saved;
                }
                File ext = mSingleton.getExternalFilesDir(null);
                if (ext != null) return ext.getAbsolutePath();
            } catch (Exception ignored) {}
        }
        return "";
    }

    // 【新增】供赛场氛围/观战电视读取当前整合包专属 Motif 路径
    public static String getActivePackMotif() {
        if (mSingleton != null && mSingleton.mSharedPrefs != null) {
            try {
                String m = mSingleton.mSharedPrefs.getString("ActivePackMotif", "");
                if (m != null) return m.trim().replace("\\", "/");
            } catch (Exception ignored) {}
        }
        return "";
    }
    private Button mSDButton;
    private ControllerOverlay mControllerOverlay;
    private final Runnable hideRunnable = new Runnable() {
    @Override
    public void run() {
            if (DynamicGamepadView.instance != null && DynamicGamepadView.instance.isEditMode) {
                mUIHandler.postDelayed(this, 2000);
                return;
            }
           
            if (mLayout != null) mLayout.setVisibility(View.INVISIBLE);
        }
    };
    
    private Handler mUIHandler = new Handler(android.os.Looper.getMainLooper());

    private final String[] UPDATE_FILE_CHECK_DIRS = new String[] {
        "external/script"
    };

    private final boolean USE_FOLDER_SELECT = true;

    // Setup
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // 【机制注入】确保在所有 UI 创建前，先加载语言包
        DynamicGamepadView.loadLanguagePack(this);
        
        try {
            boolean is64Bit = (Build.VERSION.SDK_INT >= 23)
                    ? android.os.Process.is64Bit()
                    : (System.getProperty("os.arch") != null && (System.getProperty("os.arch").contains("aarch64") || System.getProperty("os.arch").contains("arm64")));
            mIs64BitRuntime = is64Bit;

            long totalMB = 4096L;
            try {
                android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    totalMB = mi.totalMem / (1024L * 1024L);
                }
            } catch (Throwable ignored) {}

            int cpuCores = Math.max(1, Runtime.getRuntime().availableProcessors());
            if (is64Bit) {
                // 限制 Go 调度器 P 数量在 4 个以内，避免 8 核大小核芯片上 GC 标记线程掉到能效小核拖慢 STW 与污染 L3 缓存
                int procs64 = (cpuCores >= 6) ? 4 : cpuCores;
                String gogcVal;
                long limitMB;
                if (totalMB >= 15360L) {
                    gogcVal = "off";
                    limitMB = Math.min(4608L, (totalMB * 30L) / 100L);
                } else if (totalMB >= 10240L) {
                    gogcVal = "off";
                    limitMB = Math.min(3584L, (totalMB * 30L) / 100L);
                } else if (totalMB >= 7168L) {
                    gogcVal = "600";
                    limitMB = Math.min(2304L, (totalMB * 28L) / 100L);
                } else {
                    gogcVal = "300";
                    limitMB = Math.min(1408L, Math.max(1024L, (totalMB * 25L) / 100L));
                }
                android.system.Os.setenv("GODEBUG", "asyncpreemptoff=1,cgocheck=0,madvdontneed=1,updatemaxprocs=0,gctrace=0", true);
                android.system.Os.setenv("GOMAXPROCS", String.valueOf(procs64), true);
                android.system.Os.setenv("GOGC", gogcVal, true);
                android.system.Os.setenv("GOMEMLIMIT", limitMB + "MiB", true);
                System.setProperty("SDL_THREAD_STACK_SIZE", "8388608");
                Log.i(TAG, "IkemenGO 64-bit Tuned: cores=" + cpuCores + " procs=" + procs64 + " total=" + totalMB + "MB -> GOMEMLIMIT=" + limitMB + "MiB GOGC=" + gogcVal);
            } else {
                long limitMB = Math.min(768L, Math.max(512L, (totalMB * 28L) / 100L));
                int procs32 = Math.min(cpuCores, 4);
                android.system.Os.setenv("GODEBUG", "asyncpreemptoff=1,madvdontneed=1,updatemaxprocs=0", true);
                android.system.Os.setenv("GOMAXPROCS", String.valueOf(procs32), true);
                android.system.Os.setenv("GOGC", "60", true);
                android.system.Os.setenv("GOMEMLIMIT", limitMB + "MiB", true);
                System.setProperty("SDL_THREAD_STACK_SIZE", "4194304");
                Log.i(TAG, "IkemenGO 32-bit Stable: cores=" + procs32 + " total=" + totalMB + "MB -> GOMEMLIMIT=" + limitMB + "MiB GOGC=60");
            }
            // 优先启用原生低延迟音频后端（AAudio / OpenSL ES），异常自动回退 Java AudioTrack
            String audioDrivers = (Build.VERSION.SDK_INT >= 27) ? "aaudio,openslES,android" : "openslES,android";
            android.system.Os.setenv("SDL_AUDIODRIVER", audioDrivers, true);
        } catch (Exception e) {
            Log.e(TAG, "Failed to set Go/SDL environment: " + e.getMessage());
        }

        Log.v(TAG, "Device: " + Build.DEVICE);
        Log.v(TAG, "Model: " + Build.MODEL);
        Log.v(TAG, "onCreate()");
        super.onCreate(savedInstanceState);
        // 防止竖屏桌面模式被系统杀后台重建后，游戏画面误以竖屏启动导致按键错位
        try {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } catch (Exception ignored) {}

        mSharedPrefs = this.getSharedPreferences(getString(R.string.prefs_key), MODE_PRIVATE);

        try {
            Thread.currentThread().setName("SDLActivity");
        } catch (Exception e) {
            Log.v(TAG, "modify thread properties failed " + e.toString());
        }

        // Load shared libraries
        String errorMsgBrokenLib = "";
        try {
            loadLibraries();
            mBrokenLibraries = false; /* success */
        } catch(UnsatisfiedLinkError e) {
            System.err.println(e.getMessage());
            mBrokenLibraries = true;
            errorMsgBrokenLib = e.getMessage();
        } catch(Exception e) {
            System.err.println(e.getMessage());
            mBrokenLibraries = true;
            errorMsgBrokenLib = e.getMessage();
        }

        if (!mBrokenLibraries) {
            String expected_version = String.valueOf(SDL_MAJOR_VERSION) + "." +
                                      String.valueOf(SDL_MINOR_VERSION) + "." +
                                      String.valueOf(SDL_MICRO_VERSION);
            String version = nativeGetVersion();
            if (!version.equals(expected_version)) {
                mBrokenLibraries = true;
                errorMsgBrokenLib = "SDL C/Java version mismatch (expected " + expected_version + ", got " + version + ")";
            }
        }

        if (mBrokenLibraries) {
            mSingleton = this;
            AlertDialog.Builder dlgAlert  = new AlertDialog.Builder(this);
            dlgAlert.setMessage("An error occurred while trying to start the application. Please try again and/or reinstall."
                  + System.getProperty("line.separator")
                  + System.getProperty("line.separator")
                  + "Error: " + errorMsgBrokenLib);
            dlgAlert.setTitle("SDL Error");
            dlgAlert.setPositiveButton("Exit",
                new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog,int id) {
                        SDLActivity.mSingleton.finish();
                    }
                });
           dlgAlert.setCancelable(false);
           dlgAlert.create().show();

           return;
        }

        // Set up JNI
        SDL.setupJNI();

        // Initialize state
        SDL.initialize();

        mSingleton = this;
        SDL.setContext(this);

        mClipboardHandler = new SDLClipboardHandler();

        mHIDDeviceManager = HIDDeviceManager.acquire(this);

        mSurface = createSDLSurface(this);
        mSurface.setZOrderOnTop(false);
        mSurface.setZOrderMediaOverlay(true);
        float targetHz = 60.0f;
        final boolean is64BitDisplay = (Build.VERSION.SDK_INT >= 23) && android.os.Process.is64Bit();
        if (is64BitDisplay && Build.VERSION.SDK_INT >= 23) {
            try {
                Display display = getWindowManager().getDefaultDisplay();
                Display.Mode curMode = display.getMode();
                Display.Mode bestMode = curMode;
                Display.Mode[] modes = display.getSupportedModes();
                if (curMode != null && modes != null) {
                    for (Display.Mode m : modes) {
                        if (m.getPhysicalWidth() == curMode.getPhysicalWidth()
                                && m.getPhysicalHeight() == curMode.getPhysicalHeight()
                                && m.getRefreshRate() > bestMode.getRefreshRate()) {
                            bestMode = m;
                        }
                    }
                }
                if (bestMode != null) {
                    targetHz = bestMode.getRefreshRate();
                    if (curMode == null || bestMode.getModeId() != curMode.getModeId()) {
                        WindowManager.LayoutParams lp = getWindow().getAttributes();
                        lp.preferredDisplayModeId = bestMode.getModeId();
                        getWindow().setAttributes(lp);
                    }
                }
            } catch (Throwable ignored) {}
        }

        final float finalTargetHz = is64BitDisplay ? targetHz : 60.0f;
        mTargetRefreshHz = finalTargetHz;
        if (mSurface.getHolder() != null) {
            mSurface.getHolder().setFormat(android.graphics.PixelFormat.RGBA_8888);
            if (Build.VERSION.SDK_INT >= 30) {
                mSurface.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
                    @Override
                    public void surfaceCreated(android.view.SurfaceHolder holder) {
                        try {
                            holder.getSurface().setFrameRate(finalTargetHz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                        } catch (Throwable ignored) {}
                    }
                    @Override public void surfaceChanged(android.view.SurfaceHolder holder, int format, int width, int height) {}
                    @Override public void surfaceDestroyed(android.view.SurfaceHolder holder) {}
                });
            }
        }

        FrameLayout rootLayout = new FrameLayout(this);
        rootLayout.addView(mSurface, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        mLayout = new RelativeLayout(this);
        mLayout.setClickable(false);
        mLayout.setFocusable(false);
        ArenaLiveEngineView arenaLiveView = new ArenaLiveEngineView(this);
        mOwnArenaLiveView = arenaLiveView;
        rootLayout.addView(arenaLiveView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));
        rootLayout.addView(mLayout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));
        arenaLiveView.attachToRoot(rootLayout, mLayout);

        mSDButton = new Button(this);
        mSDButton.setText(R.string.game_folder_str);
        mSDButton.setAlpha(0.5f);

        RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        params.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        params.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);

        if (USE_FOLDER_SELECT) {
            mSDButton.setOnClickListener(v -> checkAndPickFolder());
        }
        
        mCurrentOrientation = SDLActivity.getCurrentOrientation();
        SDLActivity.onNativeOrientationChanged(mCurrentOrientation);

        try {
            if (Build.VERSION.SDK_INT < 24 /* Android 7.0 (N) */) {
                mCurrentLocale = getContext().getResources().getConfiguration().locale;
            } else {
                mCurrentLocale = getContext().getResources().getConfiguration().getLocales().get(0);
            }
        } catch(Exception ignored) {
        }

        mSDButton.setZ(100f); 

        DynamicGamepadView dynamicGamepad = new DynamicGamepadView(this);
        mOwnGamepadView = dynamicGamepad;
        android.widget.RelativeLayout.LayoutParams lp = new android.widget.RelativeLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, 
                android.view.ViewGroup.LayoutParams.MATCH_PARENT);
        mLayout.addView(dynamicGamepad, lp);

        mDebugHudView = new TextView(this);
        mDebugHudView.setClickable(true);
        mDebugHudView.setFocusable(false);
        mDebugHudView.setTextColor(Color.parseColor("#E2F8FF"));
        mDebugHudView.setTextSize(10.5f);
        mDebugHudView.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
        mDebugHudView.setPadding(16, 8, 16, 8);
        android.graphics.drawable.GradientDrawable hudBg = new android.graphics.drawable.GradientDrawable();
        hudBg.setColor(Color.argb(165, 8, 14, 24));
        hudBg.setCornerRadius(12f);
        hudBg.setStroke(2, Color.argb(120, 0, 229, 255));
        mDebugHudView.setBackground(hudBg);
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            mDebugHudView.setElevation(200f);
        }
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hudLp.gravity = Gravity.TOP | Gravity.START;
        hudLp.leftMargin = 16;
        hudLp.topMargin = 16;
        mDebugHudView.setVisibility(View.GONE);
        rootLayout.addView(mDebugHudView, hudLp);
        final float savedHudX = mSharedPrefs.getFloat("DebugHudX", -1f);
        final float savedHudY = mSharedPrefs.getFloat("DebugHudY", -1f);
        if (savedHudX >= 0f && savedHudY >= 0f) {
            mDebugHudView.post(() -> {
                float maxX = Math.max(0f, rootLayout.getWidth() - mDebugHudView.getWidth());
                float maxY = Math.max(0f, rootLayout.getHeight() - mDebugHudView.getHeight());
                mDebugHudView.setX(Math.max(0f, Math.min(savedHudX, maxX)));
                mDebugHudView.setY(Math.max(0f, Math.min(savedHudY, maxY)));
            });
        }
        mDebugHudView.setOnTouchListener(new View.OnTouchListener() {
            private float dX, dY;
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        dX = v.getX() - event.getRawX();
                        dY = v.getY() - event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float maxX = Math.max(0f, rootLayout.getWidth() - v.getWidth());
                        float maxY = Math.max(0f, rootLayout.getHeight() - v.getHeight());
                        float newX = Math.max(0f, Math.min(event.getRawX() + dX, maxX));
                        float newY = Math.max(0f, Math.min(event.getRawY() + dY, maxY));
                        v.setX(newX);
                        v.setY(newY);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        mSharedPrefs.edit()
                                .putFloat("DebugHudX", v.getX())
                                .putFloat("DebugHudY", v.getY())
                                .apply();
                        return true;
                }
                return false;
            }
        });
        setDebugHudEnabled(dynamicGamepad.isDebugHudEnabled);
        applyCustomBrightness(dynamicGamepad.customBrightnessPercent);

        if (dynamicGamepad.isAutoHideEnabled) {
            mUIHandler.postDelayed(hideRunnable, dynamicGamepad.autoHideSeconds * 1000L);
        }

        try {
            Window w = getWindow();
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams wlp = w.getAttributes();
                wlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(wlp);
            }
        } catch (Throwable ignored) {}

        setContentView(rootLayout);

        setWindowStyle(true);

        View dv = getWindow().getDecorView();
        dv.setOnSystemUiVisibilityChangeListener(this);

        Intent intent = getIntent();
        if (intent != null && intent.getData() != null) {
            String filename = intent.getData().getPath();
            if (filename != null) {
                Log.v(TAG, "Got filename: " + filename);
                SDLActivity.onNativeDropFile(filename);
            }
        }

        if (USE_FOLDER_SELECT) {
            mBasePath = mSharedPrefs.getString(getString(R.string.game_folder_key), "");
            boolean alwaysAsk = this.getSharedPreferences("IkemenGamepad_Pro_V5", Context.MODE_PRIVATE).getBoolean("AlwaysAskFolder", true);
            
            // 【完美闭环】：如果是玩家刚才在菜单里点“重选目录”引发的重启，强制跳过开局询问
            boolean skipNextAsk = mSharedPrefs.getBoolean("SkipNextAsk", false);
            if (skipNextAsk) {
                alwaysAsk = false;
                mSharedPrefs.edit().putBoolean("SkipNextAsk", false).commit(); // 阅后即焚
            }

            // 【究极修复】：只有在游戏底层引擎尚未启动且本回合未弹窗时，才清空路径强制重选
            if (alwaysAsk && mSDLThread == null && !mHasPromptedFolderThisSession) {
                mBasePath = ""; 
                mHasPromptedFolderThisSession = true; 
            }
        } else {




            mBasePath = getExternalFilesDir(null).getAbsolutePath();
        }

        if (mBasePath.isEmpty()) {
            checkAndPickFolder();
        } else {
            setupContent();
        }
    }

    private TextView mDebugHudView;
    private boolean mDebugHudEnabled = false;
    private final Runnable mDebugHudRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mDebugHudEnabled || mDebugHudView == null || isFinishing()) return;
            long rssMB = readProcessRssMB();
            long availMB = 0L, totalMB = 0L;
            try {
                android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    availMB = mi.availMem / (1024L * 1024L);
                    totalMB = mi.totalMem / (1024L * 1024L);
                }
            } catch (Throwable ignored) {}
            String fpsStr = "0";
            String vramLine;
            try {
                String raw = nativeGetVramStats();
                String[] p = raw != null ? raw.split(",") : new String[0];
                if (p.length >= 8) {
                    fpsStr = p[0];
                    vramLine = L("贴图") + ":" + p[1] + "(+" + p[2] + ") | "
                            + L("显存") + ":" + p[3] + "M+" + L("常驻") + p[4] + "M | "
                            + L("缓存") + ":" + p[5] + "M | "
                            + L("磁盘") + ":" + p[6] + "M | "
                            + L("透明空帧") + ":" + p[7];
                } else {
                    vramLine = L("显存代理: 未启用");
                }
            } catch (Throwable t) {
                vramLine = L("显存代理: 未启用");
            }
            String archTag = L(mIs64BitRuntime ? "64位" : "32位");
            String line1 = "[" + archTag + " " + L("帧率") + ":" + fpsStr + "] "
                    + L("内存") + ":" + rssMB + "M | "
                    + L("空闲") + ":" + availMB + "/" + totalMB + "M";
            mDebugHudView.setText(line1 + "\n" + vramLine);
            mUIHandler.postDelayed(this, 500L);
        }
    };

    private long readProcessRssMB() {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/self/status"), "UTF-8"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("VmRSS:")) {
                    String num = line.replaceAll("[^0-9]", "");
                    if (!num.isEmpty()) return Long.parseLong(num) / 1024L;
                }
            }
        } catch (Throwable ignored) {}
        return 0L;
    }

    public void setDebugHudEnabled(final boolean enabled) {
        mDebugHudEnabled = enabled;
        runOnUiThread(() -> {
            if (mDebugHudView == null) return;
            mUIHandler.removeCallbacks(mDebugHudRunnable);
            if (enabled) {
                mDebugHudView.setVisibility(View.VISIBLE);
                mDebugHudView.bringToFront();
                mUIHandler.post(mDebugHudRunnable);
            } else {
                mDebugHudView.setVisibility(View.GONE);
            }
        });
    }

    public void applyCustomBrightness(final int percent) {
        runOnUiThread(() -> {
            try {
                Window w = getWindow();
                if (w == null) return;
                WindowManager.LayoutParams lp = w.getAttributes();
                if (percent <= 0) {
                    lp.screenBrightness = -1.0f;
                } else {
                    lp.screenBrightness = Math.max(0.01f, Math.min(1.0f, percent / 100.0f));
                }
                w.setAttributes(lp);
            } catch (Throwable ignored) {}
        });
    }

    // === 把方法放在这里 ===
    public void cancelAutoHide() {
        if (mUIHandler != null) {
            mUIHandler.removeCallbacks(hideRunnable);
        }
        if (mLayout != null) {
            mLayout.setVisibility(View.VISIBLE);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean arenaIntercept = (ArenaLiveEngineView.instance != null
                    && ArenaLiveEngineView.instance.isOverlayInterceptingTouch());
            if (action == MotionEvent.ACTION_DOWN && mLayout != null && !arenaIntercept) {
                ViewGroup root = (ViewGroup) mLayout.getParent();
                if (root != null) {
                    boolean hudVisible = (mDebugHudView != null && mDebugHudView.getVisibility() == View.VISIBLE);
                    View expectedTop = hudVisible ? mDebugHudView : mLayout;
                    int lastChildIndex = root.getChildCount() - 1;
                    if (mLayout.getVisibility() != View.VISIBLE || root.getChildAt(lastChildIndex) != expectedTop) {
                        mLayout.setVisibility(View.VISIBLE);
                        mLayout.bringToFront();
                        if (hudVisible) {
                            mDebugHudView.bringToFront();
                        }
                        root.requestLayout();
                    }
                }
            }
            mUIHandler.removeCallbacks(hideRunnable);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (DynamicGamepadView.instance != null) {
                    if (DynamicGamepadView.instance.isAutoHideEnabled) {
                        mUIHandler.postDelayed(hideRunnable, DynamicGamepadView.instance.autoHideSeconds * 1000L);
                    }
                } else {
                    mUIHandler.postDelayed(hideRunnable, 5000);
                }
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    // ================= 【新增：预设文件夹专属的拾取与重启逻辑】 =================
    public void pickFolderForPreset() {
        if (mIsPickerActive) return; 
        mIsPickerActive = true;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(intent, FOLDER_PICKER_PRESET_CODE);
    }

    public void saveAndRestartWithPresetUri(String uri, String motifPath) {
        // 1. 同步持久化新主程序路径与专属 .def 主题
        String cleanMotif = motifPath != null ? motifPath.trim().replace("\\", "/") : "";
        mSharedPrefs.edit()
            .putString(getString(R.string.game_folder_key), uri)
            .putBoolean("SkipNextAsk", true)
            .putString("TargetMotif", cleanMotif)
            .putString("ActivePackMotif", cleanMotif)
            .commit();
        mBasePath = uri;
        mPendingPackSwitch = false;

        // 2. 先清理桌面覆盖层，避免跨进程无缝重载时残留窗口
        try {
            if (DesktopSystemView.mSingleton != null) {
                DesktopSystemView.mSingleton.forceDestroy();
            }
        } catch (Throwable ignored) {}

        // 3. 通过 ProcessPhoenix 独立 :phoenix 进程无缝重置 Go/SDL 引擎并直接拉回游戏，不退回桌面、不闪退
        try {
            Intent relaunch = new Intent(this, SDLActivity.class);
            relaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            com.jakewharton.processphoenix.ProcessPhoenix.triggerRebirth(this, relaunch);
        } catch (Throwable t) {
            Intent fallback = getBaseContext().getPackageManager().getLaunchIntentForPackage(getBaseContext().getPackageName());
            if (fallback != null) {
                Intent restart = Intent.makeRestartActivityTask(fallback.getComponent());
                startActivity(restart);
                Runtime.getRuntime().exit(0);
            }
        }
    }

    // 【新增】供桌面模式「📦 整合包兼容中心」立即重启并启动已兼容主程序
    public void saveAndRestartWithCompatPack(String folderPath, String motifPath) {
        SharedPreferences gamepadPrefs = getSharedPreferences("IkemenGamepad_Pro_V5", Context.MODE_PRIVATE);
        gamepadPrefs.edit().putBoolean("IntegrationMode", true).commit();
        DynamicGamepadView.isIntegrationModeEnabled = true;
        saveAndRestartWithPresetUri(folderPath, motifPath);
    }

    // 【新增】桌面模式后台无感切换主程序：直接更新配置与运行目录，不关闭桌面模式、不闪退，切回游戏或重启时自动生效
    public void stageCompatPackInBackground(String folderPath, String motifPath) {
        SharedPreferences gamepadPrefs = getSharedPreferences("IkemenGamepad_Pro_V5", Context.MODE_PRIVATE);
        gamepadPrefs.edit().putBoolean("IntegrationMode", true).commit();
        DynamicGamepadView.isIntegrationModeEnabled = true;

        String cleanMotif = motifPath != null ? motifPath.trim().replace("\\", "/") : "";
        mSharedPrefs.edit()
            .putString(getString(R.string.game_folder_key), folderPath)
            .putBoolean("SkipNextAsk", true)
            .putString("TargetMotif", cleanMotif)
            .putString("ActivePackMotif", cleanMotif)
            .commit();
        mBasePath = folderPath;
        mPendingPackSwitch = true;
    }

    public String getActiveCompatPackPath() {
        try {
            if (mSharedPrefs != null) {
                String p = mSharedPrefs.getString(getString(R.string.game_folder_key), "");
                if (p != null && !p.trim().isEmpty()) return p.trim();
            }
        } catch (Exception ignored) {}
        return mBasePath != null ? mBasePath : "";
    }

    public boolean isPendingPackSwitch() {
        return mPendingPackSwitch;
    }
    // =========================================================================

    public void checkAndPickFolder() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                try {
                    Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                    intent.addCategory("android.intent.category.DEFAULT");
                    intent.setData(Uri.parse(String.format("package:%s", getPackageName())));
                    startActivity(intent);
                } catch (Exception e) {
                    Intent intent = new Intent();
                    intent.setAction(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                    startActivity(intent);
                }
            } else {
                openDirectoryPicker();
            }
        } else {
            openDirectoryPicker();
        }
    }

    public String getFullPathFromTreeUri(Uri treeUri) {
        if (treeUri == null) return null;
        String treeId = DocumentsContract.getTreeDocumentId(treeUri);
        String[] split = treeId.split(":");
        String type = split[0];
        String path = (split.length > 1) ? split[1] : "";

        if ("primary".equalsIgnoreCase(type)) {
            return Environment.getExternalStorageDirectory() + "/" + path;
        } else {
            File[] externalDirs = getExternalFilesDirs(null);
            for (File f : externalDirs) {
                if (f != null) {
                    String absPath = f.getAbsolutePath();
                    if (absPath.contains(type)) {
                        return absPath.split("/Android/")[0] + "/" + path;
                    }
                }
            }
        }
        return null;
    }

    // 【新增工具方法：专供列表扫描使用的深度检索】 (已经移到正确的外部位置)
    private void scanForSystemDefAllForList(File dir, String rootPath, List<String> list) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                if (!file.getName().equalsIgnoreCase("chars") && !file.getName().equalsIgnoreCase("sound") && !file.getName().equalsIgnoreCase("font")) {
                    scanForSystemDefAllForList(file, rootPath, list);
                }
            } else if (file.getName().equalsIgnoreCase("system.def")) {
                String absolute = file.getAbsolutePath();
                String relPath = absolute.substring(rootPath.length());
                if (relPath.startsWith("/")) relPath = relPath.substring(1);
                // 屏蔽引擎默认的无用 UI
                if (!relPath.equalsIgnoreCase("data/ikemen1/system.def") && !relPath.equalsIgnoreCase("data/system.base.def")) {
                    list.add(relPath);
                }
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        
        // === 【新增：拦截并处理主程序列表的选择结果】 ===
    if (requestCode == FOLDER_PICKER_PRESET_CODE) {
        mIsPickerActive = false;
        if (resultCode == RESULT_OK && data != null) {
            Uri treeUri = data.getData();
            getContentResolver().takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            String selectedPath = getFullPathFromTreeUri(treeUri);
            if (selectedPath != null && !selectedPath.isEmpty()) {
                if (org.libsdl.app.DynamicGamepadView.instance != null) {
                    String baseName = L("新主程序");
                    try {
                        String[] parts = selectedPath.split("/");
                        baseName = parts[parts.length - 1]; 
                    } catch (Exception e) {}

                    // 1. 瞬间深度扫描选中的文件夹
                    List<String> foundDefs = new ArrayList<>();
                    scanForSystemDefAllForList(new File(selectedPath), selectedPath, foundDefs);

                    // 2. 遍历添加，并自动排重
                    int addedCount = 0;
                    if (foundDefs.isEmpty()) {
                        // 没扫出 system.def (例如原版官方包)，直接添加一个空模板
                        boolean exists = false;
                        for (org.libsdl.app.DynamicGamepadView.FolderPreset p : org.libsdl.app.DynamicGamepadView.instance.folderPresets) {
                            if (p.uri.equals(selectedPath)) { exists = true; break; }
                        }
                        if (!exists) {
                            org.libsdl.app.DynamicGamepadView.instance.folderPresets.add(
                                new org.libsdl.app.DynamicGamepadView.FolderPreset(baseName, selectedPath, android.graphics.Color.WHITE, ""));
                            addedCount++;
                        }
                    } else {
                        // 扫出了多个主题，全部分开生成卡片！
                        for (String defPath : foundDefs) {
                            boolean exists = false;
                            for (org.libsdl.app.DynamicGamepadView.FolderPreset p : org.libsdl.app.DynamicGamepadView.instance.folderPresets) {
                                if (p.uri.equals(selectedPath) && p.motifPath != null && p.motifPath.equals(defPath)) { 
                                    exists = true; break; // 查重拦截：列表中已存在绝对不加！
                                }
                            }
                            if (!exists) {
                                String themeName = baseName + " [" + new File(defPath).getParentFile().getName() + "]";
                                org.libsdl.app.DynamicGamepadView.instance.folderPresets.add(
                                    new org.libsdl.app.DynamicGamepadView.FolderPreset(themeName, selectedPath, android.graphics.Color.parseColor("#4CAF50"), defPath));
                                addedCount++;
                            }
                        }
                    }
                    org.libsdl.app.DynamicGamepadView.instance.saveConfig();
                    Toast.makeText(this, L("✅ 扫描完毕！成功去重并添加了 ") + addedCount + L(" 个主程序卡片"), Toast.LENGTH_LONG).show();
                }
            }
        }
        return; 
    }
        // =================================================

        if (requestCode == FOLDER_PICKER_CODE) {
            mIsPickerActive = false; // 解除防连弹物理锁
            
            // 【究极防死循环判定】：不要管路径空不空，直接看底层引擎有没有在跑！没跑就是开局，绝对不准重启！
            boolean isFreshRun = (mSDLThread == null);
            
            if (resultCode == RESULT_OK && data != null) {
                Uri treeUri = data.getData();
                getContentResolver().takePersistableUriPermission(treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                String selectedPath = getFullPathFromTreeUri(treeUri);
                if (selectedPath != null && !selectedPath.isEmpty()) {
                    mBasePath = selectedPath;
                } else {
                    mBasePath = getExternalFilesDir(null).getAbsolutePath();
                }
            } else {
                if (mBasePath == null || mBasePath.isEmpty()) {
                    mBasePath = getExternalFilesDir(null).getAbsolutePath();
                }
            }
            
            mSharedPrefs.edit().putString(getString(R.string.game_folder_key), mBasePath).commit();

            if (isFreshRun) {
                // 如果是冷启动，选完目录直接放行进入游戏！
                setupContent(); 
            } else {
                // 【完美闭环】：写入免打扰标记，告诉下一次启动“这是我主动重启的，别再弹框烦我”
                mSharedPrefs.edit().putBoolean("SkipNextAsk", true).commit();

                // 只有游戏已经在运行（玩家在菜单里点了“重选目录”），此时才必须杀进程重启App
                Intent intent = getBaseContext().getPackageManager().getLaunchIntentForPackage(getBaseContext().getPackageName());
                intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                android.os.Process.killProcess(android.os.Process.myPid());
                Runtime.getRuntime().exit(0);
            }
        }
    }



    public void openDirectoryPicker() {
        if (mIsPickerActive) return; 
        mIsPickerActive = true;

        if (Build.VERSION.SDK_INT < 24) {
            Log.i(TAG, L("检测到旧版安卓(API < 24)，自动指定根目录 IkemenGO 文件夹"));
            mIsPickerActive = false; 
            File defaultGameDir = new File(Environment.getExternalStorageDirectory(), "IkemenGO");
            if (!defaultGameDir.exists()) {
                defaultGameDir.mkdirs();
            }
            mBasePath = defaultGameDir.getAbsolutePath();
            // 【修复你代码里的中文逗号报错】
            mSharedPrefs.edit().putString(getString(R.string.game_folder_key), mBasePath).commit();
            setupContent();
        } else {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            startActivityForResult(intent, FOLDER_PICKER_CODE);
        }
    }


    private boolean filesNeedUpdate(File baseDir, String[] dirsToCheck) {
        try {
            for (String checkDir : dirsToCheck) {
                String[] files = getAssets().list(checkDir);
                if (files == null || files.length == 0) return false;

                for (String fileName : files) {
                    String relativePath = checkDir + "/" + fileName;
                    File localFile = new File(baseDir, relativePath);

                    if (!localFile.exists()) {
                        return true; 
                    }
                }
            }
        } catch (java.io.IOException e) {
            Log.e("AssetExtractor", "Error checking scripts", e);
            return true;
        }
        return false;
    }

    private void setupContent() {
        File baseDir = new File(mBasePath);

        new Thread(() -> {
            SharedPreferences gamepadPrefs = getSharedPreferences("IkemenGamepad_Pro_V5", Context.MODE_PRIVATE);
            boolean isIntegrationMode = gamepadPrefs.getBoolean("IntegrationMode", false);
            
            initDefaultConfigIfMissing(mBasePath);
            // 【完全尊重原版】：只有玩家手动开启兼容模式，才会执行路径嗅探。否则什么都不做。
            if (isIntegrationMode) {
                Log.i("SDL", L("兼容模式已开启，准备执行配置扫描与路径兜底..."));
                fixIkemenConfig(mBasePath);
            }

            boolean isIntegrationValid = false;

            if (isIntegrationMode && baseDir.exists() && baseDir.isDirectory()) {
                if (new File(baseDir, "data/system.def").exists() || 
                    new File(baseDir, "save/config.ini").exists() || 
                    (new File(baseDir, "chars").exists() && new File(baseDir, "data").exists())) {
                    isIntegrationValid = true;
                } else {
                    File[] files = baseDir.listFiles();
                    if (files != null) {
                        for (File f : files) {
                            if (f.isFile() && f.getName().toLowerCase().endsWith(".exe")) {
                                isIntegrationValid = true;
                                break;
                            }
                        }
                    }
                }
            }

            if (isIntegrationValid) {
                File externalDir = new File(baseDir, "external");
                File engineBrain = new File(baseDir, "external/script/main.lua");
                File systemFont = new File(baseDir, "font/debug.def");
                File gofxDef = new File(baseDir, "data/gofx/gofx.def"); // 【新增】把特效文件也加进安检名单
                
                boolean needInject = false;
                
                // 【修改】只要大脑、字体、或者特效有任何一个没到位，就强制触发你的查漏补缺！
                if (!engineBrain.exists() || !systemFont.exists() || !gofxDef.exists()) {
                    Log.i("SDLActivity", L("兼容模式：引擎核心或特效文件(gofx)缺失，触发智能补全..."));
                    needInject = true;
                } else {
                    long localCRC = AssetExtractor.getFileCRC(engineBrain);
                    long apkCRC = AssetExtractor.getAssetCRC(getAssets(), "external/script/main.lua");
                    
                    if (localCRC != apkCRC && localCRC != -2 && apkCRC != -1) {
                        Log.i("SDLActivity", L("兼容模式：检测到旧版核心，准备备份并升级..."));
                        needInject = true;
                        File backupDir = new File(baseDir, "external_old_backup_" + System.currentTimeMillis());
                        externalDir.renameTo(backupDir);
                    }
                }

                if (needInject) {
                    runOnUiThread(() -> {
                        ProgressDialog progress = new ProgressDialog(SDLActivity.this);
                        progress.setTitle(L("⚙️ 智能兼容处理"));
                        progress.setMessage(L("正在为整合包注入最新引擎核心...\n(原有核心已安全备份，画面与人物不受影响)"));
                        progress.setCancelable(false);
                        progress.show();

                        new Thread(() -> {
                            try {
                                AssetExtractor.extractEngineCoreOnly(getAssets(), baseDir);
                                runOnUiThread(() -> {
                                    progress.dismiss();
                                    onSDLReady();
                                });
                            } catch (Exception e) {
                                runOnUiThread(() -> {
                                    progress.dismiss();
                                    onSDLReady(); 
                                });
                            }
                        }).start();
                    });
                    return; 
                }
                
                Log.i("SDLActivity", L("兼容模式：环境完好，直接拉起引擎！"));
                runOnUiThread(this::onSDLReady);
                return; 
            }

            // =======================================================
            // 没开兼容模式的普通官方校验流程
            // =======================================================
            boolean updateRequired = filesNeedUpdate(baseDir, UPDATE_FILE_CHECK_DIRS);

            if (!updateRequired) {
                Log.i("SDLActivity", "官方校验：Scripts match APK. Skipping extraction.");
                runOnUiThread(this::onSDLReady);
            } else {
                Log.i("SDLActivity", "官方校验：Specified files are outdated or missing. Beginning extraction...");

                runOnUiThread(() -> {
                    ProgressDialog progress = new ProgressDialog(SDLActivity.this);
                    progress.setTitle(R.string.updating_files_title);
                    progress.setMessage(getString(R.string.updating_files_msg));
                    progress.setCancelable(false);
                    progress.show();

                    new Thread(() -> {
                        try {
                            AssetExtractor.extractAll(getAssets(), baseDir);
                            runOnUiThread(() -> {
                                progress.dismiss();
                                onSDLReady();
                            });
                        } catch (Exception e) {
                            runOnUiThread(() -> {
                                progress.dismiss();
                                new AlertDialog.Builder(SDLActivity.this)
                                        .setTitle(R.string.update_error_title)
                                        .setMessage(e.getMessage())
                                        .setPositiveButton(R.string.exit_str, (d, w) -> finish())
                                        .show();
                            });
                        }
                    }).start();
                });
            }
        }).start();
    }


    private void onSDLReady() {
        mBasePath = mSharedPrefs.getString(getString(R.string.game_folder_key), "");

        if (mBasePath.isEmpty()) {
            mBasePath = getExternalFilesDir(null).getAbsolutePath();
        }
        initDefaultConfigIfMissing(mBasePath);
        if (ArenaLiveEngineView.instance != null) {
            ArenaLiveEngineView.instance.onGameReady(mBasePath);
        }
        SDLActivity.nativeOnSDLReady(mBasePath);
    }

    private void initDefaultConfigIfMissing(String basePath) {
        if (basePath == null || basePath.isEmpty()) return;
        File saveDir = new File(basePath, "save");
        File configFile = new File(saveDir, "config.ini");
        if (configFile.exists()) return;
        try {
            if (!saveDir.exists()) saveDir.mkdirs();
            int targetFps = mIs64BitRuntime
                    ? Math.max(60, Math.min(240, Math.round(mTargetRefreshHz)))
                    : 60;
            StringBuilder sb = new StringBuilder();
            sb.append("[Video]\r\n");
            sb.append("Framerate = ").append(targetFps).append("\r\n");
            sb.append("VSync = 0\r\n");
            sb.append("RGBSpriteSupersample = 0\r\n");
            sb.append("EnableModelShadow = 0\r\n");
            if (mIs64BitRuntime) {
                sb.append("LifeBarTextureAtlasSize = 2048\r\n");
                sb.append("StageTextureAtlasSize = 2048\r\n");
                sb.append("CharacterTextureAtlasSize = 0\r\n");
                sb.append("TextureAtlasSize = 2048\r\n");
            } else {
                sb.append("CharacterTextureAtlasSize = 0\r\n");
            }
            String[] keys = {"up", "down", "left", "right", "a", "b", "c", "x", "y", "z", "start", "d", "w", "menu"};
            java.util.Map<String, String> p1Map = DynamicGamepadView.getCurrentVirtualKeyMappings();
            sb.append("\r\n[Keys_P1]\r\nJoystick = -1\r\nGUID = \r\n");
            for (String k : keys) {
                String v = p1Map.get(k);
                sb.append(k).append(" = ").append((v != null && !v.isEmpty()) ? v : "Not used").append("\r\n");
            }
            for (int p = 2; p <= 4; p++) {
                sb.append("\r\n[Keys_P").append(p).append("]\r\nJoystick = -1\r\nGUID = \r\n");
                for (String k : keys) {
                    sb.append(k).append(" = Not used\r\n");
                }
            }
            sb.append("\r\n[Config]\r\nFirstRun = 0\r\n");
            try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(configFile), "UTF-8"))) {
                bw.write(sb.toString());
            }
            Log.i(TAG, "Initialized minimal save/config.ini (fps=" + targetFps + ", 64bit=" + mIs64BitRuntime + ")");
        } catch (Throwable t) {
            Log.w(TAG, "initDefaultConfigIfMissing failed: " + t.getMessage());
        }
    }

    protected void pauseNativeThread() {
        mNextNativeState = NativeState.PAUSED;
        mIsResumedCalled = false;

        if (SDLActivity.mBrokenLibraries) {
            return;
        }

        SDLActivity.handleNativeState();
    }

    protected void resumeNativeThread() {
        mNextNativeState = NativeState.RESUMED;
        mIsResumedCalled = true;

        if (SDLActivity.mBrokenLibraries) {
           return;
        }

        SDLActivity.handleNativeState();
    }

    @Override
    protected void onPause() {
        Log.v(TAG, "onPause()");
        super.onPause();

        if (ArenaLiveEngineView.instance != null) {
            ArenaLiveEngineView.instance.onHostPause();
        }
        if (mHIDDeviceManager != null) {
            mHIDDeviceManager.setFrozen(true);
        }
        if (!mHasMultiWindow) {
            pauseNativeThread();
        }
    }

    @Override
    protected void onResume() {
        Log.v(TAG, "onResume()");
        super.onResume();
        if (mOwnGamepadView != null) DynamicGamepadView.instance = mOwnGamepadView;
        if (mOwnArenaLiveView != null) ArenaLiveEngineView.instance = mOwnArenaLiveView;

        if (ArenaLiveEngineView.instance != null && !this.isDesktopModeActive) {
            ArenaLiveEngineView.instance.onHostResume();
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Environment.isExternalStorageManager()) {
                if (mBasePath == null || mBasePath.isEmpty()) {
                    openDirectoryPicker();
                }
            }
        }

        if (mHIDDeviceManager != null) {
            mHIDDeviceManager.setFrozen(false);
        }
        if (this.isDesktopModeActive) {
            // 桌面模式激活期间（含切后台回来）：严禁恢复游戏线程，保持游戏严格暂停并维持桌面界面与竖/横屏状态
            pauseNativeThread();
            try {
                if (SDLAudioManager.mAudioTrack != null &&
                    SDLAudioManager.mAudioTrack.getState() == android.media.AudioTrack.STATE_INITIALIZED) {
                    SDLAudioManager.mAudioTrack.pause();
                }
            } catch (Exception ignored) {}
            if (org.libsdl.app.DesktopSystemView.mSingleton != null) {
                if (!org.libsdl.app.DesktopSystemView.mSingleton.isShowing()) {
                    org.libsdl.app.DesktopSystemView.mSingleton.show();
                }
                org.libsdl.app.DesktopSystemView.mSingleton.applySavedDesktopOrientation();
            }
            return;
        }
        if (!mHasMultiWindow && !mPendingLandscapeResume) {
            resumeNativeThread();
        }
    }

    @Override
    protected void onStop() {
        Log.v(TAG, "onStop()");
        super.onStop();
        if (mHasMultiWindow) {
            pauseNativeThread();
        }
    }

    @Override
    protected void onStart() {
        Log.v(TAG, "onStart()");
        super.onStart();
        if (this.isDesktopModeActive) {
            pauseNativeThread();
            return;
        }
        if (mHasMultiWindow && !mPendingLandscapeResume) {
            resumeNativeThread();
        }
    }

    public static int getCurrentOrientation() {
        int result = SDL_ORIENTATION_UNKNOWN;

        Activity activity = (Activity)getContext();
        if (activity == null) {
            return result;
        }
        Display display = activity.getWindowManager().getDefaultDisplay();

        switch (display.getRotation()) {
            case Surface.ROTATION_0:
                result = SDL_ORIENTATION_PORTRAIT;
                break;
            case Surface.ROTATION_90:
                result = SDL_ORIENTATION_LANDSCAPE;
                break;
            case Surface.ROTATION_180:
                result = SDL_ORIENTATION_PORTRAIT_FLIPPED;
                break;
            case Surface.ROTATION_270:
                result = SDL_ORIENTATION_LANDSCAPE_FLIPPED;
                break;
        }

        return result;
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        Log.v(TAG, "onWindowFocusChanged(): " + hasFocus);

        if (SDLActivity.mBrokenLibraries) {
           return;
        }

        if (this.isDesktopModeActive) {
            // 桌面模式中任何弹窗开关引起的焦点变化，绝不唤醒游戏引擎，保证进出桌面进度完全一致
            mHasFocus = false;
            nativeFocusChanged(false);
            mNextNativeState = NativeState.PAUSED;
            SDLActivity.handleNativeState();
            return;
        }
        mHasFocus = hasFocus;
        if (hasFocus) {
           if (mPendingLandscapeResume) {
               return;
           }
           mNextNativeState = NativeState.RESUMED;
           SDLActivity.getMotionListener().reclaimRelativeMouseModeIfNeeded();

           SDLActivity.handleNativeState();
           nativeFocusChanged(true);
           setWindowStyle(true);

        } else {
           nativeFocusChanged(false);
           if (!mHasMultiWindow) {
               mNextNativeState = NativeState.PAUSED;
               SDLActivity.handleNativeState();
           }
        }
    }

    @Override
    public void onLowMemory() {
        Log.v(TAG, "onLowMemory()");
        super.onLowMemory();

        if (SDLActivity.mBrokenLibraries) {
           return;
        }

        try {
            SDLActivity.nativeOnTrimMemory(TRIM_MEMORY_COMPLETE);
        } catch (Throwable ignored) {}

        SDLActivity.nativeLowMemory();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (!SDLActivity.mBrokenLibraries) {
            if (level >= TRIM_MEMORY_RUNNING_LOW) {
                try {
                    SDLActivity.nativeOnTrimMemory(level);
                } catch (Throwable ignored) {}
            }
            if (level == TRIM_MEMORY_RUNNING_CRITICAL || level == TRIM_MEMORY_COMPLETE) {
                SDLActivity.nativeLowMemory();
            }
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        Log.v(TAG, "onConfigurationChanged()");
        super.onConfigurationChanged(newConfig);

        if (SDLActivity.mBrokenLibraries) {
           return;
        }

        if (mCurrentLocale == null || !mCurrentLocale.equals(newConfig.locale)) {
            mCurrentLocale = newConfig.locale;
            SDLActivity.onNativeLocaleChanged();
        }

        // 【新增】：屏幕横竖屏切换时通知桌面系统重排窗口与任务栏
        if (this.isDesktopModeActive && org.libsdl.app.DesktopSystemView.mSingleton != null) {
            org.libsdl.app.DesktopSystemView.mSingleton.onScreenOrientationChanged();
        } else if (!this.isDesktopModeActive && this.mPendingLandscapeResume
                && newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            // 竖屏桌面退回横屏游戏：等系统真正完成横屏旋转并重建完 EGL Surface 后再唤醒引擎，彻底根治黑屏
            scheduleSafeGameResume(160);
        }
    }

    @Override
    protected void onDestroy() {
        Log.v(TAG, "onDestroy()");

        if (mHIDDeviceManager != null) {
            HIDDeviceManager.release(mHIDDeviceManager);
            mHIDDeviceManager = null;
        }

        if (ArenaLiveEngineView.instance != null) {
            ArenaLiveEngineView.instance.onHostDestroy();
        }
        SDLAudioManager.release(this);

        if (SDLActivity.mBrokenLibraries) {
           super.onDestroy();
           return;
        }

        if (SDLActivity.mSDLThread != null) {
            SDLActivity.nativeSendQuit();
            try {
                SDLActivity.mSDLThread.join();
            } catch(Exception e) {
                Log.v(TAG, "Problem stopping SDLThread: " + e);
            }
        }

        SDLActivity.nativeQuit();
        super.onDestroy();
        System.exit(0);
    }

    @Override
    public void onBackPressed() {
        boolean trapBack = SDLActivity.nativeGetHintBoolean("SDL_ANDROID_TRAP_BACK_BUTTON", false);
        if (trapBack) {
            return;
        }
        if (!isFinishing()) {
            super.onBackPressed();
        }
    }

    public static void manualBackButton() {
        mSingleton.pressBackButton();
    }

    public void pressBackButton() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!SDLActivity.this.isFinishing()) {
                    SDLActivity.this.superOnBackPressed();
                }
            }
        });
    }

    public void superOnBackPressed() {
        super.onBackPressed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // [全手柄兼容拦截]：覆盖标准手柄、摇杆及 PS2 转接器等非标外设 (BUTTON_1~16 及外置 DPAD)
        if (org.libsdl.app.DynamicGamepadView.instance != null) {
            int source = event.getSource();
            int keyCode = event.getKeyCode();
            boolean isExternalDpad = ((source & android.view.InputDevice.SOURCE_DPAD) == android.view.InputDevice.SOURCE_DPAD) && (event.getDeviceId() > 0);
            if ((source & android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD ||
                (source & android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK ||
                KeyEvent.isGamepadButton(keyCode) || isExternalDpad) {
                
                boolean handled = org.libsdl.app.DynamicGamepadView.instance.onPhysicalGamepadKeyEvent(event);
                if (handled) {
                    return true;
                }
            }
        }

        if (SDLActivity.mBrokenLibraries) {
           return false;
        }

        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_CAMERA ||
            keyCode == KeyEvent.KEYCODE_ZOOM_IN || 
            keyCode == KeyEvent.KEYCODE_ZOOM_OUT 
            ) {
            return false;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        // [新增逻辑]：最高优先级拦截物理摇杆的轴向移动与线性扳机，交由自定义键位系统接管
        if (org.libsdl.app.DynamicGamepadView.instance != null) {
            int source = event.getSource();
            // 判断来源是否为物理摇杆或手柄
            if ((source & android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK ||
                (source & android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD) {
                
                // 将事件抛给动态手柄面板
                boolean handled = org.libsdl.app.DynamicGamepadView.instance.onPhysicalGamepadMotionEvent(event);
                // 如果自定义面板接管了该动作，直接返回 true 销毁事件，禁止原版 SDL 处理
                if (handled) {
                    return true;
                }
            }
        }
        
        // 如果自定义面板没有接管，或者没有外设接入，则放行给原版逻辑
        return super.dispatchGenericMotionEvent(event);
    }

    public static void handleNativeState() {
        if (mNextNativeState == mCurrentNativeState) {
            return;
        }

        if (mNextNativeState == NativeState.INIT) {
            mCurrentNativeState = mNextNativeState;
            return;
        }

        if (mNextNativeState == NativeState.PAUSED) {
            if (mSDLThread != null) {
                nativePause();
            }
            if (mSurface != null) {
                mSurface.handlePause();
            }
            mCurrentNativeState = mNextNativeState;
            return;
        }

        if (mNextNativeState == NativeState.RESUMED) {
            if (mSingleton != null && (mSingleton.isDesktopModeActive || mSingleton.mPendingLandscapeResume)) {
                return;
            }
            if (mSurface != null && mSurface.mIsSurfaceReady && mHasFocus && mIsResumedCalled) {
                if (mSDLThread == null) {
                    mSDLThread = new Thread(new SDLMain(), "SDLThread");
                    mSDLThread.start();
                } else {
                    nativeResume();
                }
                mSurface.handleResume();
                mCurrentNativeState = mNextNativeState;
            }
        }
    }

    static final int COMMAND_CHANGE_TITLE = 1;
    static final int COMMAND_CHANGE_WINDOW_STYLE = 2;
    static final int COMMAND_TEXTEDIT_HIDE = 3;
    static final int COMMAND_SET_KEEP_SCREEN_ON = 5;

    protected static final int COMMAND_USER = 0x8000;

    protected static boolean mFullscreenModeActive;

    protected boolean onUnhandledMessage(int command, Object param) {
        return false;
    }

    protected static class SDLCommandHandler extends Handler {
        @Override
        public void handleMessage(Message msg) {
            Context context = SDL.getContext();
            if (context == null) {
                Log.e(TAG, "error handling message, getContext() returned null");
                return;
            }
            switch (msg.arg1) {
            case COMMAND_CHANGE_TITLE:
                if (context instanceof Activity) {
                    ((Activity) context).setTitle((String)msg.obj);
                } else {
                    Log.e(TAG, "error handling message, getContext() returned no Activity");
                }
                break;
            case COMMAND_CHANGE_WINDOW_STYLE:
                if (Build.VERSION.SDK_INT >= 19) {
                    if (context instanceof Activity) {
                        Window window = ((Activity) context).getWindow();
                        if (window != null) {
                            int flags = View.SYSTEM_UI_FLAG_FULLSCREEN |
                                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
                            window.getDecorView().setSystemUiVisibility(flags);
                            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                            window.clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN);
                            window.setStatusBarColor(Color.TRANSPARENT);
                            window.setNavigationBarColor(Color.TRANSPARENT);
                            if (Build.VERSION.SDK_INT >= 30) {
                                try {
                                    window.setDecorFitsSystemWindows(false);
                                    android.view.WindowInsetsController ic = window.getInsetsController();
                                    if (ic != null) {
                                        ic.hide(android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.navigationBars());
                                        ic.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                                    }
                                } catch (Throwable ignored) {}
                            }
                            SDLActivity.mFullscreenModeActive = true;
                        }
                    }
                }
                break;
            case COMMAND_TEXTEDIT_HIDE:
                if (mTextEdit != null) {
                    mTextEdit.setLayoutParams(new RelativeLayout.LayoutParams(0, 0));
                    InputMethodManager imm = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
                    imm.hideSoftInputFromWindow(mTextEdit.getWindowToken(), 0);
                    mScreenKeyboardShown = false;
                    mSurface.requestFocus();
                }
                break;
            case COMMAND_SET_KEEP_SCREEN_ON:
            {
                if (context instanceof Activity) {
                    Window window = ((Activity) context).getWindow();
                    if (window != null) {
                        if ((msg.obj instanceof Integer) && ((Integer) msg.obj != 0)) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        }
                    }
                }
                break;
            }
            default:
                if ((context instanceof SDLActivity) && !((SDLActivity) context).onUnhandledMessage(msg.arg1, msg.obj)) {
                    Log.e(TAG, "error handling message, command is " + msg.arg1);
                }
            }
        }
    }

    Handler commandHandler = new SDLCommandHandler();

    boolean sendCommand(int command, Object data) {
        Message msg = commandHandler.obtainMessage();
        msg.arg1 = command;
        msg.obj = data;
        boolean result = commandHandler.sendMessage(msg);

        if (Build.VERSION.SDK_INT >= 19 /* Android 4.4 (KITKAT) */) {
            if (command == COMMAND_CHANGE_WINDOW_STYLE) {
                boolean bShouldWait = false;
                if (data instanceof Integer) {
                    Display display = ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay();
                    DisplayMetrics realMetrics = new DisplayMetrics();
                    display.getRealMetrics(realMetrics);

                    boolean bFullscreenLayout = ((realMetrics.widthPixels == mSurface.getWidth()) &&
                            (realMetrics.heightPixels == mSurface.getHeight()));

                    if ((Integer) data == 1) {
                        bShouldWait = !bFullscreenLayout;
                    } else {
                        bShouldWait = bFullscreenLayout;
                    }
                }

                if (bShouldWait && (SDLActivity.getContext() != null)) {
                    synchronized (SDLActivity.getContext()) {
                        try {
                            SDLActivity.getContext().wait(500);
                        } catch (InterruptedException ie) {
                            ie.printStackTrace();
                        }
                    }
                }
            }
        }

        return result;
    }

    public static native String nativeGetVersion();
    public static native int nativeSetupJNI();
    public static native int nativeRunMain(String library, String function, Object arguments);
    public static native void nativeLowMemory();
    public static native void nativeSendQuit();
    public static native void nativeQuit();
    public static native void nativePause();
    public static native void nativeResume();
    public static native void nativeFocusChanged(boolean hasFocus);
    public static native void onNativeDropFile(String filename);
    public static native void nativeSetScreenResolution(int surfaceWidth, int surfaceHeight, int deviceWidth, int deviceHeight, float rate);
    public static native void onNativeResize();
    public static native void onNativeKeyDown(int keycode);
    public static native void onNativeKeyUp(int keycode);
    public static native boolean onNativeSoftReturnKey();
    public static native void onNativeKeyboardFocusLost();
    public static native void onNativeMouse(int button, int action, float x, float y, boolean relative);
    public static native void onNativeTouch(int touchDevId, int pointerFingerId,
                                            int action, float x,
                                            float y, float p);
    public static native void onNativeAccel(float x, float y, float z);
    public static native void onNativeClipboardChanged();
    public static native void onNativeSurfaceCreated();
    public static native void onNativeSurfaceChanged();
    public static native void onNativeSurfaceDestroyed();
    public static native String nativeGetHint(String name);
    public static native boolean nativeGetHintBoolean(String name, boolean default_value);
    public static native void nativeSetenv(String name, String value);
    public static native void onNativeOrientationChanged(int orientation);
    public static native void nativeAddTouch(int touchId, String name);
    public static native void nativePermissionResult(int requestCode, boolean result);
    public static native void onNativeLocaleChanged();

    public static boolean setActivityTitle(String title) {
        return mSingleton.sendCommand(COMMAND_CHANGE_TITLE, title);
    }

    public static void setWindowStyle(boolean fullscreen) {
        mSingleton.sendCommand(COMMAND_CHANGE_WINDOW_STYLE, fullscreen ? 1 : 0);
    }

    public static void setOrientation(int w, int h, boolean resizable, String hint)
    {
        if (mSingleton != null) {
            mSingleton.setOrientationBis(w, h, resizable, hint);
        }
    }

    public void setOrientationBis(int w, int h, boolean resizable, String hint)
    {
        int orientation_landscape = -1;
        int orientation_portrait = -1;

        if (hint.contains("LandscapeRight") && hint.contains("LandscapeLeft")) {
            orientation_landscape = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
        } else if (hint.contains("LandscapeLeft")) {
            orientation_landscape = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
        } else if (hint.contains("LandscapeRight")) {
            orientation_landscape = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
        }

        boolean contains_Portrait = hint.contains("Portrait ") || hint.endsWith("Portrait");

        if (contains_Portrait && hint.contains("PortraitUpsideDown")) {
            orientation_portrait = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
        } else if (contains_Portrait) {
            orientation_portrait = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        } else if (hint.contains("PortraitUpsideDown")) {
            orientation_portrait = ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT;
        }

        boolean is_landscape_allowed = (orientation_landscape != -1);
        boolean is_portrait_allowed = (orientation_portrait != -1);
        int req;

        if (!is_portrait_allowed && !is_landscape_allowed) {
            if (resizable) {
                req = ActivityInfo.SCREEN_ORIENTATION_FULL_USER;
            } else {
                req = (w > h ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
            }
        } else {
            if (resizable) {
                if (is_portrait_allowed && is_landscape_allowed) {
                    req = ActivityInfo.SCREEN_ORIENTATION_FULL_USER;
                } else {
                    req = (is_landscape_allowed ? orientation_landscape : orientation_portrait);
                }
            } else {
                if (is_portrait_allowed && is_landscape_allowed) {
                    req = (w > h ? orientation_landscape : orientation_portrait);
                } else {
                    req = (is_landscape_allowed ? orientation_landscape : orientation_portrait);
                }
            }
        }

        Log.v(TAG, "setOrientation() requestedOrientation=" + req + " width=" + w +" height="+ h +" resizable=" + resizable + " hint=" + hint);
        mSingleton.setRequestedOrientation(req);
    }

    public static void minimizeWindow() {
        if (mSingleton == null) {
            return;
        }
        Intent startMain = new Intent(Intent.ACTION_MAIN);
        startMain.addCategory(Intent.CATEGORY_HOME);
        startMain.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        mSingleton.startActivity(startMain);
    }

    public static boolean shouldMinimizeOnFocusLoss() {
        return false;
    }

    public static boolean isScreenKeyboardShown()
    {
        if (mTextEdit == null) {
            return false;
        }
        if (!mScreenKeyboardShown) {
            return false;
        }
        InputMethodManager imm = (InputMethodManager) SDL.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        return imm.isAcceptingText();
    }

    public static boolean supportsRelativeMouse()
    {
        if (Build.VERSION.SDK_INT < 27 /* Android 8.1 (O_MR1) */ && isDeXMode()) {
            return false;
        }
        return SDLActivity.getMotionListener().supportsRelativeMouse();
    }

    public static boolean setRelativeMouseEnabled(boolean enabled)
    {
        if (enabled && !supportsRelativeMouse()) {
            return false;
        }
        return SDLActivity.getMotionListener().setRelativeMouseEnabled(enabled);
    }

    public static boolean sendMessage(int command, int param) {
        if (mSingleton == null) {
            return false;
        }
        return mSingleton.sendCommand(command, param);
    }

    public static Context getContext() {
        return SDL.getContext();
    }

    public static boolean isAndroidTV() {
        UiModeManager uiModeManager = (UiModeManager) getContext().getSystemService(UI_MODE_SERVICE);
        if (uiModeManager.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) {
            return true;
        }
        if (Build.MANUFACTURER.equals("MINIX") && Build.MODEL.equals("NEO-U1")) {
            return true;
        }
        if (Build.MANUFACTURER.equals("Amlogic") && Build.MODEL.equals("X96-W")) {
            return true;
        }
        return Build.MANUFACTURER.equals("Amlogic") && Build.MODEL.startsWith("TV");
    }

    public static double getDiagonal()
    {
        DisplayMetrics metrics = new DisplayMetrics();
        Activity activity = (Activity)getContext();
        if (activity == null) {
            return 0.0;
        }
        activity.getWindowManager().getDefaultDisplay().getMetrics(metrics);

        double dWidthInches = metrics.widthPixels / (double)metrics.xdpi;
        double dHeightInches = metrics.heightPixels / (double)metrics.ydpi;

        return Math.sqrt((dWidthInches * dWidthInches) + (dHeightInches * dHeightInches));
    }

    public static boolean isTablet() {
        return (getDiagonal() >= 7.0);
    }

    public static boolean isChromebook() {
        if (getContext() == null) {
            return false;
        }
        return getContext().getPackageManager().hasSystemFeature("org.chromium.arc.device_management");
    }

    public static boolean isDeXMode() {
        if (Build.VERSION.SDK_INT < 24 /* Android 7.0 (N) */) {
            return false;
        }
        try {
            final Configuration config = getContext().getResources().getConfiguration();
            final Class<?> configClass = config.getClass();
            return configClass.getField("SEM_DESKTOP_MODE_ENABLED").getInt(configClass)
                    == configClass.getField("semDesktopModeEnabled").getInt(config);
        } catch(Exception ignored) {
            return false;
        }
    }

    public static DisplayMetrics getDisplayDPI() {
        return getContext().getResources().getDisplayMetrics();
    }

    public static boolean getManifestEnvironmentVariables() {
        try {
            if (getContext() == null) {
                return false;
            }

            ApplicationInfo applicationInfo = getContext().getPackageManager().getApplicationInfo(getContext().getPackageName(), PackageManager.GET_META_DATA);
            Bundle bundle = applicationInfo.metaData;
            if (bundle == null) {
                return false;
            }
            String prefix = "SDL_ENV.";
            final int trimLength = prefix.length();
            for (String key : bundle.keySet()) {
                if (key.startsWith(prefix)) {
                    String name = key.substring(trimLength);
                    String value = bundle.get(key).toString();
                    nativeSetenv(name, value);
                }
            }
            return true;
        } catch (Exception e) {
           Log.v(TAG, "exception " + e.toString());
        }
        return false;
    }

    public static View getContentView() {
        return mLayout;
    }

    static class ShowTextInputTask implements Runnable {
        static final int HEIGHT_PADDING = 15;
        public int x, y, w, h;

        public ShowTextInputTask(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;

            if (this.w <= 0) {
                this.w = 1;
            }
            if (this.h + HEIGHT_PADDING <= 0) {
                this.h = 1 - HEIGHT_PADDING;
            }
        }

        @Override
        public void run() {
            RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(w, h + HEIGHT_PADDING);
            params.leftMargin = x;
            params.topMargin = y;

            if (mTextEdit == null) {
                mTextEdit = new DummyEdit(SDL.getContext());
                mLayout.addView(mTextEdit, params);
            } else {
                mTextEdit.setLayoutParams(params);
            }

            mTextEdit.setVisibility(View.VISIBLE);
            mTextEdit.requestFocus();

            InputMethodManager imm = (InputMethodManager) SDL.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.showSoftInput(mTextEdit, 0);

            mScreenKeyboardShown = true;
        }
    }

    public static boolean showTextInput(int x, int y, int w, int h) {
        return mSingleton.commandHandler.post(new ShowTextInputTask(x, y, w, h));
    }

    public static boolean isTextInputEvent(KeyEvent event) {
        if (event.isCtrlPressed()) {
            return false;
        }
        return event.isPrintingKey() || event.getKeyCode() == KeyEvent.KEYCODE_SPACE;
    }

    public static boolean handleKeyEvent(View v, int keyCode, KeyEvent event, InputConnection ic) {
        int deviceId = event.getDeviceId();
        int source = event.getSource();

        if (source == InputDevice.SOURCE_UNKNOWN) {
            InputDevice device = InputDevice.getDevice(deviceId);
            if (device != null) {
                source = device.getSources();
            }
        }

        if (SDLControllerManager.isDeviceSDLJoystick(deviceId)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (SDLControllerManager.onNativePadDown(deviceId, keyCode) == 0) {
                    return true;
                }
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                if (SDLControllerManager.onNativePadUp(deviceId, keyCode) == 0) {
                    return true;
                }
            }
        }

        if ((source & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) {
            if ((keyCode == KeyEvent.KEYCODE_BACK) || (keyCode == KeyEvent.KEYCODE_FORWARD)) {
                switch (event.getAction()) {
                case KeyEvent.ACTION_DOWN:
                case KeyEvent.ACTION_UP:
                    return true;
                }
            }
        }

        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (isTextInputEvent(event)) {
                if (ic != null) {
                    ic.commitText(String.valueOf((char) event.getUnicodeChar()), 1);
                } else {
                    SDLInputConnection.nativeCommitText(String.valueOf((char) event.getUnicodeChar()), 1);
                }
            }
            onNativeKeyDown(keyCode);
            return true;
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            onNativeKeyUp(keyCode);
            return true;
        }

        return false;
    }

    public static Surface getNativeSurface() {
        if (SDLActivity.mSurface == null) {
            return null;
        }
        return SDLActivity.mSurface.getNativeSurface();
    }

    public static void initTouch() {
        int[] ids = InputDevice.getDeviceIds();

        for (int id : ids) {
            InputDevice device = InputDevice.getDevice(id);
            if (device != null && ((device.getSources() & InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN
                    || device.isVirtual())) {

                int touchDevId = device.getId();
                if (touchDevId < 0) {
                    touchDevId -= 1;
                }
                nativeAddTouch(touchDevId, device.getName());
            }
        }
    }

    protected final int[] messageboxSelection = new int[1];

    public int messageboxShowMessageBox(
            final int flags,
            final String title,
            final String message,
            final int[] buttonFlags,
            final int[] buttonIds,
            final String[] buttonTexts,
            final int[] colors) {

        messageboxSelection[0] = -1;

        if ((buttonFlags.length != buttonIds.length) && (buttonIds.length != buttonTexts.length)) {
            return -1;
        }

        final Bundle args = new Bundle();
        args.putInt("flags", flags);
        args.putString("title", title);
        args.putString("message", message);
        args.putIntArray("buttonFlags", buttonFlags);
        args.putIntArray("buttonIds", buttonIds);
        args.putStringArray("buttonTexts", buttonTexts);
        args.putIntArray("colors", colors);

        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                messageboxCreateAndShow(args);
            }
        });

        synchronized (messageboxSelection) {
            try {
                messageboxSelection.wait();
            } catch (InterruptedException ex) {
                ex.printStackTrace();
                return -1;
            }
        }

        return messageboxSelection[0];
    }

    protected void messageboxCreateAndShow(Bundle args) {
        int[] colors = args.getIntArray("colors");
        int backgroundColor;
        int textColor;
        int buttonBorderColor;
        int buttonBackgroundColor;
        int buttonSelectedColor;
        if (colors != null) {
            int i = -1;
            backgroundColor = colors[++i];
            textColor = colors[++i];
            buttonBorderColor = colors[++i];
            buttonBackgroundColor = colors[++i];
            buttonSelectedColor = colors[++i];
        } else {
            backgroundColor = Color.TRANSPARENT;
            textColor = Color.TRANSPARENT;
            buttonBorderColor = Color.TRANSPARENT;
            buttonBackgroundColor = Color.TRANSPARENT;
            buttonSelectedColor = Color.TRANSPARENT;
        }

        final AlertDialog dialog = new AlertDialog.Builder(this).create();
        dialog.setTitle(args.getString("title"));
        dialog.setCancelable(false);
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface unused) {
                synchronized (messageboxSelection) {
                    messageboxSelection.notify();
                }
            }
        });

        TextView message = new TextView(this);
        message.setGravity(Gravity.CENTER);
        message.setText(args.getString("message"));
        if (textColor != Color.TRANSPARENT) {
            message.setTextColor(textColor);
        }

        int[] buttonFlags = args.getIntArray("buttonFlags");
        int[] buttonIds = args.getIntArray("buttonIds");
        String[] buttonTexts = args.getStringArray("buttonTexts");

        final SparseArray<Button> mapping = new SparseArray<Button>();

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        for (int i = 0; i < buttonTexts.length; ++i) {
            Button button = new Button(this);
            final int id = buttonIds[i];
            button.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    messageboxSelection[0] = id;
                    dialog.dismiss();
                }
            });
            if (buttonFlags[i] != 0) {
                if ((buttonFlags[i] & 0x00000001) != 0) {
                    mapping.put(KeyEvent.KEYCODE_ENTER, button);
                }
                if ((buttonFlags[i] & 0x00000002) != 0) {
                    mapping.put(KeyEvent.KEYCODE_ESCAPE, button); 
                }
            }
            button.setText(buttonTexts[i]);
            if (textColor != Color.TRANSPARENT) {
                button.setTextColor(textColor);
            }
            if (buttonBackgroundColor != Color.TRANSPARENT) {
                Drawable drawable = button.getBackground();
                if (drawable == null) {
                    button.setBackgroundColor(buttonBackgroundColor);
                } else {
                    drawable.setColorFilter(buttonBackgroundColor, PorterDuff.Mode.MULTIPLY);
                }
            }
            buttons.addView(button);
        }

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(message);
        content.addView(buttons);
        if (backgroundColor != Color.TRANSPARENT) {
            content.setBackgroundColor(backgroundColor);
        }

        dialog.setView(content);
        dialog.setOnKeyListener(new Dialog.OnKeyListener() {
            @Override
            public boolean onKey(DialogInterface d, int keyCode, KeyEvent event) {
                Button button = mapping.get(keyCode);
                if (button != null) {
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        button.performClick();
                    }
                    return true; 
                }
                return false;
            }
        });

        dialog.show();
    }

    private final Runnable rehideSystemUi = new Runnable() {
        @Override
        public void run() {
            if (Build.VERSION.SDK_INT >= 19) {
                Window w = SDLActivity.this.getWindow();
                int flags = View.SYSTEM_UI_FLAG_FULLSCREEN |
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
                w.getDecorView().setSystemUiVisibility(flags);
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        android.view.WindowInsetsController ic = w.getInsetsController();
                        if (ic != null) {
                            ic.hide(android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.navigationBars());
                            ic.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
    };

    public void onSystemUiVisibilityChange(int visibility) {
        if (SDLActivity.mFullscreenModeActive && ((visibility & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0 || (visibility & View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) == 0)) {
            Handler handler = getWindow().getDecorView().getHandler();
            if (handler != null) {
                handler.removeCallbacks(rehideSystemUi); 
                handler.postDelayed(rehideSystemUi, 2000);
            }
        }
    }

    public static boolean clipboardHasText() {
        return mClipboardHandler.clipboardHasText();
    }

    public static String clipboardGetText() {
        return mClipboardHandler.clipboardGetText();
    }

    public static void clipboardSetText(String string) {
        mClipboardHandler.clipboardSetText(string);
    }

    public static int createCustomCursor(int[] colors, int width, int height, int hotSpotX, int hotSpotY) {
        Bitmap bitmap = Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888);
        ++mLastCursorID;

        if (Build.VERSION.SDK_INT >= 24 /* Android 7.0 (N) */) {
            try {
                mCursors.put(mLastCursorID, PointerIcon.create(bitmap, hotSpotX, hotSpotY));
            } catch (Exception e) {
                return 0;
            }
        } else {
            return 0;
        }
        return mLastCursorID;
    }

    public static void destroyCustomCursor(int cursorID) {
        if (Build.VERSION.SDK_INT >= 24 /* Android 7.0 (N) */) {
            try {
                mCursors.remove(cursorID);
            } catch (Exception e) {
            }
        }
        return;
    }

    public static boolean setCustomCursor(int cursorID) {
        if (Build.VERSION.SDK_INT >= 24 /* Android 7.0 (N) */) {
            try {
                mSurface.setPointerIcon(mCursors.get(cursorID));
            } catch (Exception e) {
                return false;
            }
        } else {
            return false;
        }
        return true;
    }

    public static boolean setSystemCursor(int cursorID) {
        int cursor_type = 0; 
        switch (cursorID) {
        case SDL_SYSTEM_CURSOR_ARROW:
            cursor_type = 1000; 
            break;
        case SDL_SYSTEM_CURSOR_IBEAM:
            cursor_type = 1008; 
            break;
        case SDL_SYSTEM_CURSOR_WAIT:
            cursor_type = 1004; 
            break;
        case SDL_SYSTEM_CURSOR_CROSSHAIR:
            cursor_type = 1007; 
            break;
        case SDL_SYSTEM_CURSOR_WAITARROW:
            cursor_type = 1004; 
            break;
        case SDL_SYSTEM_CURSOR_SIZENWSE:
            cursor_type = 1017; 
            break;
        case SDL_SYSTEM_CURSOR_SIZENESW:
            cursor_type = 1016; 
            break;
        case SDL_SYSTEM_CURSOR_SIZEWE:
            cursor_type = 1014; 
            break;
        case SDL_SYSTEM_CURSOR_SIZENS:
            cursor_type = 1015; 
            break;
        case SDL_SYSTEM_CURSOR_SIZEALL:
            cursor_type = 1020; 
            break;
        case SDL_SYSTEM_CURSOR_NO:
            cursor_type = 1012; 
            break;
        case SDL_SYSTEM_CURSOR_HAND:
            cursor_type = 1002; 
            break;
        }
        if (Build.VERSION.SDK_INT >= 24 /* Android 7.0 (N) */) {
            try {
                mSurface.setPointerIcon(PointerIcon.getSystemIcon(SDL.getContext(), cursor_type));
            } catch (Exception e) {
                return false;
            }
        }
        return true;
    }

    public static void requestPermission(String permission, int requestCode) {
        if (Build.VERSION.SDK_INT < 23 /* Android 6.0 (M) */) {
            nativePermissionResult(requestCode, true);
            return;
        }

        Activity activity = (Activity)getContext();
        if (activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{permission}, requestCode);
        } else {
            nativePermissionResult(requestCode, true);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        boolean result = (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED);
        nativePermissionResult(requestCode, result);
    }

    public static int openURL(String url)
    {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setData(Uri.parse(url));

            int flags = Intent.FLAG_ACTIVITY_NO_HISTORY | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
            if (Build.VERSION.SDK_INT >= 21 /* Android 5.0 (LOLLIPOP) */) {
                flags |= Intent.FLAG_ACTIVITY_NEW_DOCUMENT;
            } else {
                flags |= Intent.FLAG_ACTIVITY_CLEAR_WHEN_TASK_RESET;
            }
            i.addFlags(flags);

            mSingleton.startActivity(i);
        } catch (Exception ex) {
            return -1;
        }
        return 0;
    }

    public static int showToast(String message, int duration, int gravity, int xOffset, int yOffset)
    {
        if(null == mSingleton) {
            return - 1;
        }

        try
        {
            class OneShotTask implements Runnable {
                String mMessage;
                int mDuration;
                int mGravity;
                int mXOffset;
                int mYOffset;

                OneShotTask(String message, int duration, int gravity, int xOffset, int yOffset) {
                    mMessage  = message;
                    mDuration = duration;
                    mGravity  = gravity;
                    mXOffset  = xOffset;
                    mYOffset  = yOffset;
                }

                public void run() {
                    try
                    {
                        Toast toast = Toast.makeText(mSingleton, mMessage, mDuration);
                        if (mGravity >= 0) {
                            toast.setGravity(mGravity, mXOffset, mYOffset);
                        }
                        toast.show();
                    } catch(Exception ex) {
                        Log.e(TAG, ex.getMessage());
                    }
                }
            }
            mSingleton.runOnUiThread(new OneShotTask(message, duration, gravity, xOffset, yOffset));
        } catch(Exception ex) {
            return -1;
        }
        return 0;
    }

    // === 桌面系统模式新增方法 开始 ===
    public boolean isDesktopModeActive() {
        return this.isDesktopModeActive;
    }

    public void setDesktopOrientation(final boolean portrait) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isDesktopModeActive) return;
                try {
                    setRequestedOrientation(portrait
                        ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                } catch (Exception e) {
                    Log.e(TAG, "setDesktopOrientation error: " + e.getMessage());
                }
            }
        });
    }

    private void scheduleSafeGameResume(long delayMs) {
        if (mPendingResumeRunnable != null) {
            mDesktopResumeHandler.removeCallbacks(mPendingResumeRunnable);
        }
        mPendingResumeRunnable = new Runnable() {
            @Override
            public void run() {
                if (isDesktopModeActive || isFinishing()) return;
                mPendingLandscapeResume = false;
                if (mOwnGamepadView != null) DynamicGamepadView.instance = mOwnGamepadView;
                if (mOwnArenaLiveView != null) ArenaLiveEngineView.instance = mOwnArenaLiveView;
                if (mSurface != null) {
                    mSurface.setVisibility(View.VISIBLE);
                    mSurface.requestFocus();
                }
                SDLActivity.mIsResumedCalled = true;
                SDLActivity.mHasFocus = true;
                if (SDLActivity.mCurrentNativeState == NativeState.RESUMED) {
                    SDLActivity.mCurrentNativeState = NativeState.PAUSED;
                }
                SDLActivity.mNextNativeState = NativeState.RESUMED;
                SDLActivity.handleNativeState();
                try {
                    if (mSurface != null && mSurface.mIsSurfaceReady) {
                        onNativeSurfaceChanged();
                        onNativeResize();
                    }
                    nativeFocusChanged(true);
                } catch (Throwable ignored) {}
                if (ArenaLiveEngineView.instance != null) ArenaLiveEngineView.instance.onHostResume();
                try {
                    if (SDLAudioManager.mAudioTrack != null &&
                        SDLAudioManager.mAudioTrack.getState() == android.media.AudioTrack.STATE_INITIALIZED) {
                        SDLAudioManager.mAudioTrack.play();
                    }
                } catch (Exception ignored) {}
                // 二次防黑屏保险：若 Surface 重建稍慢，260ms 后补触发一次状态同步
                mDesktopResumeHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (!isDesktopModeActive && !mPendingLandscapeResume && !isFinishing()) {
                            SDLActivity.mIsResumedCalled = true;
                            SDLActivity.mHasFocus = true;
                            SDLActivity.mNextNativeState = NativeState.RESUMED;
                            SDLActivity.handleNativeState();
                            try { nativeFocusChanged(true); } catch (Throwable ignored) {}
                        }
                    }
                }, 260);
            }
        };
        mDesktopResumeHandler.postDelayed(mPendingResumeRunnable, delayMs);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("mugen_open_desktop", false)) {
            intent.removeExtra("mugen_open_desktop");
            toggleDesktopMode(true);
        }
    }

    public void closeMugenAndReturnToIk() {
        MugenContainerActivity.closeSilently();
        toggleDesktopMode(false);
    }

    public void launchMugenContainer(final String exePath, final String gameRoot,
                                     final String rendererMode, final String boxPreset,
                                     final String cjkLocale) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                isDesktopModeActive = true;
                if (org.libsdl.app.DesktopSystemView.mSingleton != null) {
                    org.libsdl.app.DesktopSystemView.mSingleton.dismiss();
                }
                SDLActivity.mHasFocus = false;
                SDLActivity.mIsResumedCalled = false;
                try { nativeFocusChanged(false); } catch (Throwable ignored) {}
                SDLActivity.mNextNativeState = NativeState.PAUSED;
                SDLActivity.handleNativeState();
                if (ArenaLiveEngineView.instance != null) ArenaLiveEngineView.instance.onHostPause();
                try {
                    if (SDLAudioManager.mAudioTrack != null &&
                        SDLAudioManager.mAudioTrack.getState() == android.media.AudioTrack.STATE_INITIALIZED) {
                        SDLAudioManager.mAudioTrack.pause();
                    }
                } catch (Exception ignored) {}
                MugenContainerActivity.start(SDLActivity.this, exePath, gameRoot, rendererMode, boxPreset, cjkLocale);
            }
        });
    }

    public void toggleDesktopMode(final boolean active) {
        this.isDesktopModeActive = active;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (active) {
                    mPendingLandscapeResume = false;
                    if (mPendingResumeRunnable != null) {
                        mDesktopResumeHandler.removeCallbacks(mPendingResumeRunnable);
                    }
                    // 1. 彻底冻结游戏与音频，确保进出桌面进度完全一致
                    SDLActivity.mHasFocus = false;
                    SDLActivity.mIsResumedCalled = false;
                    try { nativeFocusChanged(false); } catch (Throwable ignored) {}
                    SDLActivity.mNextNativeState = NativeState.PAUSED;
                    SDLActivity.handleNativeState();
                    if (ArenaLiveEngineView.instance != null) ArenaLiveEngineView.instance.onHostPause();

                    try {
                        if (SDLAudioManager.mAudioTrack != null && 
                            SDLAudioManager.mAudioTrack.getState() == android.media.AudioTrack.STATE_INITIALIZED) {
                            SDLAudioManager.mAudioTrack.pause();
                        }
                    } catch (Exception e) {}

                    // 2. 如果桌面是第一次打开，就创建它；如果已经存在，就直接唤醒旧的！
                    if (org.libsdl.app.DesktopSystemView.mSingleton == null) {
                        org.libsdl.app.DesktopSystemView.mSingleton = new DesktopSystemView(SDLActivity.this);
                    }
                    org.libsdl.app.DesktopSystemView.mSingleton.show();
                    org.libsdl.app.DesktopSystemView.mSingleton.applySavedDesktopOrientation();

                } else {
                    // 若 MUGEN 正在同栈后台运行，点「返回游戏」直接拉回 MUGEN
                    if (MugenContainerActivity.isAliveInstance()) {
                        if (org.libsdl.app.DesktopSystemView.mSingleton != null) {
                            org.libsdl.app.DesktopSystemView.mSingleton.dismiss();
                        }
                        try {
                            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                        } catch (Exception ignored) {}
                        MugenContainerActivity.bringToFront(SDLActivity.this);
                        return;
                    }
                    // 若玩家在桌面模式已通过「后台切换」挂载了新主程序，切回游戏时自动无缝加载新主程序
                    if (mPendingPackSwitch) {
                        mPendingPackSwitch = false;
                        String stagedPath = mSharedPrefs != null
                                ? mSharedPrefs.getString(getString(R.string.game_folder_key), "") : "";
                        String stagedMotif = mSharedPrefs != null
                                ? mSharedPrefs.getString("ActivePackMotif", "") : "";
                        if (stagedPath != null && !stagedPath.trim().isEmpty()) {
                            if (org.libsdl.app.DesktopSystemView.mSingleton != null) {
                                org.libsdl.app.DesktopSystemView.mSingleton.dismiss();
                            }
                            saveAndRestartWithCompatPack(stagedPath, stagedMotif);
                            return;
                        }
                    }

                    boolean wasPortrait = false;
                    try {
                        wasPortrait = (getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT);
                    } catch (Exception ignored) {}

                    // 1. 隐身桌面弹窗，保留窗口和状态，不销毁实例
                    if (org.libsdl.app.DesktopSystemView.mSingleton != null) {
                        org.libsdl.app.DesktopSystemView.mSingleton.dismiss();
                    }

                    // 2. 【强制横屏】：无论桌面处于横屏还是竖屏，回到游戏内一律恢复横屏！
                    mPendingLandscapeResume = true;
                    try {
                        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                    } catch (Exception e) {
                        Log.e(TAG, "restore landscape error: " + e.getMessage());
                    }

                    // 3. 若从竖屏切回横屏，等待 onConfigurationChanged 触发安全唤醒（并设 550ms 兜底防黑屏）；若本就是横屏，短暂稳定后唤醒
                    scheduleSafeGameResume(wasPortrait ? 550 : 90);
                }
            }
        });
    }
    // === 桌面系统模式新增方法 结束 ===

    // ================= 【机制注入】多语言补丁快捷助手 =================
    // 自动连接到 DynamicGamepadView 的翻译引擎
    private String L(String text) {
        return DynamicGamepadView.L(text);
    }

}

class SDLMain implements Runnable {
    @Override
    public void run() {
        String library = SDLActivity.mSingleton.getMainSharedObject();
        String function = SDLActivity.mSingleton.getMainFunction();
        String[] arguments = SDLActivity.mSingleton.getArguments();

        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
        } catch (Exception e) {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
            } catch (Exception e2) {
                Log.v("SDL", "modify thread properties failed " + e2.toString());
            }
        }

        // ADPF 闭环已统一由 gles_vram_proxy.cpp 在每帧 SwapBuffers 上报真实帧耗时，避免重复创建无上报的空 Session
        Log.v("SDL", "Running main function " + function + " from library " + library);

        SDLActivity.nativeRunMain(library, function, arguments);

        Log.v("SDL", "Finished main function");

        if (SDLActivity.mSingleton != null && !SDLActivity.mSingleton.isFinishing()) {
            SDLActivity.mSDLThread = null;
            SDLActivity.mSingleton.finish();
        } 

    }
}

class DummyEdit extends View implements View.OnKeyListener {
    InputConnection ic;

    public DummyEdit(Context context) {
        super(context);
        setFocusableInTouchMode(true);
        setFocusable(true);
        setOnKeyListener(this);
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public boolean onKey(View v, int keyCode, KeyEvent event) {
        return SDLActivity.handleKeyEvent(v, keyCode, event, ic);
    }

    @Override
    public boolean onKeyPreIme (int keyCode, KeyEvent event) {
        if (event.getAction()==KeyEvent.ACTION_UP && keyCode == KeyEvent.KEYCODE_BACK) {
            if (SDLActivity.mTextEdit != null && SDLActivity.mTextEdit.getVisibility() == View.VISIBLE) {
                SDLActivity.onNativeKeyboardFocusLost();
            }
        }
        return super.onKeyPreIme(keyCode, event);
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        ic = new SDLInputConnection(this, true);

        outAttrs.inputType = InputType.TYPE_CLASS_TEXT |
                             InputType.TYPE_TEXT_FLAG_MULTI_LINE;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI |
                              EditorInfo.IME_FLAG_NO_FULLSCREEN /* API 11 */;

        return ic;
    }
}

class SDLInputConnection extends BaseInputConnection {

    protected EditText mEditText;
    protected String mCommittedText = "";

    public SDLInputConnection(View targetView, boolean fullEditor) {
        super(targetView, fullEditor);
        mEditText = new EditText(SDL.getContext());
    }

    @Override
    public Editable getEditable() {
        return mEditText.getEditableText();
    }

    @Override
    public boolean sendKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
            if (SDLActivity.onNativeSoftReturnKey()) {
                return true;
            }
        }

        return super.sendKeyEvent(event);
    }

    @Override
    public boolean commitText(CharSequence text, int newCursorPosition) {
        if (!super.commitText(text, newCursorPosition)) {
            return false;
        }
        updateText();
        return true;
    }

    @Override
    public boolean setComposingText(CharSequence text, int newCursorPosition) {
        if (!super.setComposingText(text, newCursorPosition)) {
            return false;
        }
        updateText();
        return true;
    }

    @Override
    public boolean deleteSurroundingText(int beforeLength, int afterLength) {
        if (Build.VERSION.SDK_INT <= 29 /* Android 10.0 (Q) */) {
            if (beforeLength > 0 && afterLength == 0) {
                while (beforeLength-- > 0) {
                    nativeGenerateScancodeForUnichar('\b');
                }
                return true;
           }
        }

        if (!super.deleteSurroundingText(beforeLength, afterLength)) {
            return false;
        }
        updateText();
        return true;
    }

    protected void updateText() {
        final Editable content = getEditable();
        if (content == null) {
            return;
        }

        String text = content.toString();
        int compareLength = Math.min(text.length(), mCommittedText.length());
        int matchLength, offset;

        for (matchLength = 0; matchLength < compareLength; ) {
            int codePoint = mCommittedText.codePointAt(matchLength);
            if (codePoint != text.codePointAt(matchLength)) {
                break;
            }
            matchLength += Character.charCount(codePoint);
        }
        for (offset = matchLength; offset < mCommittedText.length(); ) {
            int codePoint = mCommittedText.codePointAt(offset);
            nativeGenerateScancodeForUnichar('\b');
            offset += Character.charCount(codePoint);
        }

        if (matchLength < text.length()) {
            String pendingText = text.subSequence(matchLength, text.length()).toString();
            for (offset = 0; offset < pendingText.length(); ) {
                int codePoint = pendingText.codePointAt(offset);
                if (codePoint == '\n') {
                    if (SDLActivity.onNativeSoftReturnKey()) {
                        return;
                    }
                }
                if (codePoint < 128) {
                    nativeGenerateScancodeForUnichar((char)codePoint);
                }
                offset += Character.charCount(codePoint);
            }
            SDLInputConnection.nativeCommitText(pendingText, 0);
        }
        mCommittedText = text;
    }

    public static native void nativeCommitText(String text, int newCursorPosition);

    public static native void nativeGenerateScancodeForUnichar(char c);
}

class SDLClipboardHandler implements
    ClipboardManager.OnPrimaryClipChangedListener {

    protected ClipboardManager mClipMgr;

    SDLClipboardHandler() {
       mClipMgr = (ClipboardManager) SDL.getContext().getSystemService(Context.CLIPBOARD_SERVICE);
       mClipMgr.addPrimaryClipChangedListener(this);
    }

    public boolean clipboardHasText() {
       return mClipMgr.hasPrimaryClip();
    }

    public String clipboardGetText() {
        ClipData clip = mClipMgr.getPrimaryClip();
        if (clip != null) {
            ClipData.Item item = clip.getItemAt(0);
            if (item != null) {
                CharSequence text = item.getText();
                if (text != null) {
                    return text.toString();
                }
            }
        }
        return null;
    }

    public void clipboardSetText(String string) {
       mClipMgr.removePrimaryClipChangedListener(this);
       ClipData clip = ClipData.newPlainText(null, string);
       mClipMgr.setPrimaryClip(clip);
       mClipMgr.addPrimaryClipChangedListener(this);
    }

    @Override
    public void onPrimaryClipChanged() {
        SDLActivity.onNativeClipboardChanged();
    }
    
} // <--- 这是文件原本自带的最后一个大括号

