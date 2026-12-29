package org.libsdl.app;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * ArenaLiveEngineView — 单文件赛场氛围与直播引擎 (v2 全量加固版)
 * 放置位置: app/src/main/java/org/libsdl/app/ArenaLiveEngineView.java
 * (与 DynamicGamepadView.java / SDLActivity.java 同目录)
 *
 * 兼容性: Android 5.0 (API 21) ~ 最新安卓，32位/64位全兼容，横屏专用
 *
 * 包含模块（全部支持独立开关、自定义渲染帧率、可视化拖框对齐）:
 * 1. 物理边缘氛围灯 (支持零脚本画面边缘实时取色 + Lua 状态联动双轨，API < 26 自动回退状态联动)
 * 2. 4D 分级触觉震动 (兼容 Android 5~7 时长分级 & Android 8+ 振幅波形)
 * 3. 实时弹幕 & 直播间壳层 (顶部悬浮 / 黑边竖版聊天室 / 人气 / 胜率条 / 打赏 / 金色置顶)
 * 4. 本地 Android TTS 实时解说 (零 AI / 零 API / 异步预热自动续播 / 高光抢占)
 * 5. 本地 & GitHub 云端词库 + DFA 前缀树敏感词过滤 + 安全 Issue 投稿 (线程安全)
 * 6. 挂机观战电视 Attract Mode (标准 CLI 参数轮播，整场结算不切半局，连胜持久化)
 * 7. 可视化对齐编辑器 (直接覆盖在游戏画面上拖框、一键吸附手机全屏/主程序画面、现场试播)
 * 8. 极简装甲只读 Lua 探针 (external/mods/ikemen_droid_live.lua，自动防呆重建 + 原子写盘)
 */
public class ArenaLiveEngineView extends View {

    private static final String TAG = "ArenaLiveEngine";
    private static final String PREFS_NAME = "IkemenArenaLive_V1";
    private static final String KEY_CONFIG = "arena_cfg_json";
    private static final String KEY_CLOUD_DICT = "arena_cloud_dict_json";
    private static final String KEY_USER_DICT = "arena_user_dict_json";
    private static final String KEY_PROBE_OVERRIDE = "arena_probe_lua_override";
    private static final String KEY_ATTRACT_STATS = "arena_attract_stats_json";
    private static final String PROBE_FILE_REL = "external/mods/ikemen_droid_live.lua";
    private static final String PROBE_VERSION_MARKER = "-- arena_probe_v2";
    private static final String TELEMETRY_FILE_REL = "save/arena_live.json";

    // GitHub 云端词库同步与投稿地址
    public static final String DEFAULT_DICT_RAW_URL =
            "https://raw.githubusercontent.com/satan-1412/ikemen-droid/main/danmaku_dict.json";
    public static final String DEFAULT_DICT_MIRROR_URL =
            "https://cdn.jsdelivr.net/gh/satan-1412/ikemen-droid@main/danmaku_dict.json";
    public static final String DEFAULT_ISSUE_URL_BASE =
            "https://github.com/satan-1412/ikemen-droid/issues/new";

    public static ArenaLiveEngineView instance;

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Random rng = new Random();

    public final ArenaConfig cfg = new ArenaConfig();
    private final DictManager dictMgr;
    private final FeedbackController feedback;
    private final TelemetryBridge telemetry;

    // 视图与层级管理
    private ViewGroup hostRoot;
    private View anchorAboveSurface; // mLayout，常规模式下确保位于 mSurface 上方、mLayout 下方
    private boolean isEditMode = false;
    private View editPanelBar = null;
    private boolean isEditPanelCollapsed = false;
    private int selectedEditTarget = EDIT_AMBILIGHT;
    private static final int EDIT_AMBILIGHT = 0;
    private static final int EDIT_DANMAKU = 1;
    private static final int EDIT_HEADER = 2;
    private static final int EDIT_WINBAR = 3;
    private static final int EDIT_TICKER = 4;

    // 拖拽与观战长按退出状态
    private int dragMode = -1; // 0=move, 1=left, 2=top, 3=right, 4=bottom
    private float dragStartX, dragStartY;
    private final RectF dragOrigNorm = new RectF();
    private boolean attractHoldTriggered = false;
    private final Runnable attractExitRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isEditMode && cfg.attractEnabled && cfg.attractLockExit && !attractHoldTriggered) {
                attractHoldTriggered = true;
                cfg.attractEnabled = false;
                nextAttractLaunchAt = 0L;
                cfg.save(prefs);
                setClickable(false);
                syncLayerOrder();
                updateKeepScreenOnFlag();
                Toast.makeText(ctx, L("已退出挂机观战电视模式"), Toast.LENGTH_SHORT).show();
                invalidate();
            }
        }
    };

    // 渲染画笔与复用矩形/Shader 缓存（避免 onDraw 频繁 GC）
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pEdit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();
    private final RectF tmpAmbBox = new RectF();
    private final RectF tmpDmBox = new RectF();
    private final RectF tmpHdrBox = new RectF();
    private final RectF tmpWinBox = new RectF();
    private final RectF tmpTkrBox = new RectF();
    private final RectF tmpEditBox = new RectF();

    // 氛围灯 Shader 缓存
    private LinearGradient shTop, shBot, shLeft, shRight;
    private int cachedATop, cachedABot, cachedALeft, cachedARight;
    private float cachedAmbL, cachedAmbT, cachedAmbR, cachedAmbB, cachedAmbBw;

    // 实时战局状态
    private String p1Name = "P1", p2Name = "P2";
    private int p1Life = 1000, p1LifeMax = 1000, p2Life = 1000, p2LifeMax = 1000;
    private int p1Power = 0, p2Power = 0;
    private int p1Alive = 1, p2Alive = 1;
    private int roundState = 0;
    private int gameLogicW = 0, gameLogicH = 0;
    private int currentCombo = 0;
    private int lastHitDmg = 0;
    private long lastHitAt = 0L;
    private long roundStartAt = 0L;
    private boolean matchFinishedHandled = false;
    private boolean p1LowTriggered = false, p2LowTriggered = false;
    private boolean p1FullPowTriggered = false, p2FullPowTriggered = false;
    private boolean p1WasLowInRound = false, p2WasLowInRound = false;
    private long lastIdleChatAt = 0L;

    // 氛围灯动画与零脚本屏幕取色状态
    private long superFlashUntil = 0L;
    private long koFlashUntil = 0L;
    private boolean koInvertMode = false;
    private int sampledLeftColor = Color.parseColor("#00E5FF");
    private int sampledRightColor = Color.parseColor("#FF2E63");
    private int sampledTopColor = Color.parseColor("#00E5FF");
    private int sampledBottomColor = Color.parseColor("#FF2E63");
    private long lastColorSampleAt = 0L;
    private volatile boolean colorSampleInFlight = false;
    private Bitmap sampleBmp = null;

    // 弹幕 & 直播间状态
    private static class DanmakuItem {
        String text;
        int color;
        float x;
        int row;
        float speedFactor;
        long birthAt;
        boolean highlight;
    }
    private final List<DanmakuItem> activeDanmaku = new ArrayList<>();
    private final List<String> chatRoomLines = new ArrayList<>();
    private int viewerCount = 1280;
    private long lastViewerTickAt = 0L;
    private String giftBannerText = "";
    private long giftBannerUntil = 0L;
    private String pinnedMvpText = "";
    private long pinnedMvpUntil = 0L;

    // 观战电视状态与电量/时钟缓存（避免 onDraw 每帧 Binder IPC）
    private int winStreakCount = 0;
    private String winStreakChar = "";
    private String lastMatchReport = "等待首场对决...";
    private float tickerOffset = 0f;
    private int cachedBatteryPct = 100;
    private String cachedClockStr = "00:00";
    private long lastStatusCacheAt = 0L;
    private long lastRenderTickMs = 0L;
    private boolean renderLoopScheduled = false;
    private boolean isPaused = false;
    private long nextAttractLaunchAt = 0L;
    private final SimpleDateFormat clockFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());

    // 主渲染调度器（严格按玩家自定义 FPS 调度）
    private final Runnable renderTick = new Runnable() {
        @Override
        public void run() {
            renderLoopScheduled = false;
            if (isPaused) return;
            if (!cfg.hasAnyVisualEnabled() && !isEditMode) return;

            long now = SystemClock.uptimeMillis();
            float dtSec = lastRenderTickMs > 0 ? Math.min(0.25f, (now - lastRenderTickMs) / 1000f) : 0.016f;
            lastRenderTickMs = now;

            updateAnimations(now, dtSec);
            invalidate();

            int targetFps = cfg.getEffectiveRenderFps(isEditMode);
            long delayMs = Math.max(1L, Math.round(1000.0 / Math.max(1, targetFps)));
            mainHandler.postDelayed(this, delayMs);
            renderLoopScheduled = true;
        }
    };

    // =========================================================================
    // 构造与生命周期挂载
    // =========================================================================

    public ArenaLiveEngineView(Context context) {
        super(context);
        this.ctx = context;
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.cfg.load(prefs);
        loadAttractStats();
        this.dictMgr = new DictManager(prefs);
        this.feedback = new FeedbackController(context, cfg, mainHandler);
        this.telemetry = new TelemetryBridge(this);

        pText.setTypeface(Typeface.DEFAULT_BOLD);
        pStroke.setStyle(Paint.Style.STROKE);
        pEdit.setStyle(Paint.Style.STROKE);
        pEdit.setStrokeWidth(4f);

        setClickable(isOverlayInterceptingTouch());
        setFocusable(false);
        instance = this;
    }

    /**
     * 供 SDLActivity.dispatchTouchEvent 查询：当前是否需要本层独占触摸（可视化编辑或观战锁屏）
     */
    public boolean isOverlayInterceptingTouch() {
        return isEditMode || (cfg.attractEnabled && cfg.attractLockExit);
    }

    private boolean isEffectivePixelCopyMode() {
        return cfg.ambilightSourceMode == 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O;
    }

    public void attachToRoot(ViewGroup root, View layerAbove) {
        this.hostRoot = root;
        this.anchorAboveSurface = layerAbove;
        setClickable(isOverlayInterceptingTouch());
        syncLayerOrder();
        ensureProbeIfNeeded();
        if (cfg.ttsEnabled) feedback.warmupTts();
        if (cfg.hasAnyProbeEnabled()) telemetry.start();
        scheduleRenderIfNeeded();
        updateKeepScreenOnFlag();
    }

    public void syncLayerOrder() {
        if (hostRoot == null) return;
        mainHandler.post(() -> {
            if (hostRoot == null) return;
            if (isOverlayInterceptingTouch()) {
                bringToFront();
                if (isEditMode && editPanelBar != null) editPanelBar.bringToFront();
            } else {
                // 保持位于 mSurface 之上、mLayout (虚拟手柄) 之下，绝不挡按键
                int targetIdx = hostRoot.indexOfChild(anchorAboveSurface);
                int myIdx = hostRoot.indexOfChild(this);
                if (targetIdx >= 0 && myIdx >= 0 && myIdx > targetIdx) {
                    hostRoot.removeView(this);
                    hostRoot.addView(this, targetIdx);
                }
            }
            hostRoot.requestLayout();
        });
    }

    public void onGameReady(String gameBasePath) {
        if (gameBasePath != null && !gameBasePath.isEmpty()) {
            ensureProbeIfNeeded(gameBasePath);
        }
        setClickable(isOverlayInterceptingTouch());
        syncLayerOrder();
        if (cfg.ttsEnabled) feedback.warmupTts();
        if (cfg.hasAnyProbeEnabled()) telemetry.start();
        scheduleRenderIfNeeded();
        updateKeepScreenOnFlag();
    }

    public void onHostResume() {
        isPaused = false;
        ensureProbeIfNeeded();
        if (cfg.hasAnyProbeEnabled()) telemetry.start();
        scheduleRenderIfNeeded();
        updateKeepScreenOnFlag();
    }

    public void onHostPause() {
        isPaused = true;
        renderLoopScheduled = false;
        mainHandler.removeCallbacks(renderTick);
        mainHandler.removeCallbacks(attractExitRunnable);
        telemetry.stop();
        feedback.stopTts();
    }

    public void onHostDestroy() {
        isPaused = true;
        renderLoopScheduled = false;
        mainHandler.removeCallbacks(renderTick);
        mainHandler.removeCallbacks(attractExitRunnable);
        telemetry.stop();
        feedback.release();
        if (!colorSampleInFlight && sampleBmp != null && !sampleBmp.isRecycled()) {
            sampleBmp.recycle();
        }
        sampleBmp = null;
        if (instance == this) instance = null;
    }

    public void scheduleRenderIfNeeded() {
        if (isPaused || renderLoopScheduled) return;
        if (cfg.hasAnyVisualEnabled() || isEditMode) {
            lastRenderTickMs = SystemClock.uptimeMillis();
            renderLoopScheduled = true;
            mainHandler.post(renderTick);
        }
    }

    private void updateKeepScreenOnFlag() {
        if (!(ctx instanceof SDLActivity)) return;
        SDLActivity act = (SDLActivity) ctx;
        act.runOnUiThread(() -> {
            try {
                Window w = act.getWindow();
                if (w == null) return;
                if (cfg.attractEnabled && cfg.attractKeepScreenOn) {
                    w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } else {
                    w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            } catch (Throwable ignored) {}
        });
    }

    private void loadAttractStats() {
        String raw = prefs.getString(KEY_ATTRACT_STATS, "");
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONObject o = new JSONObject(raw);
            winStreakCount = o.optInt("cnt", 0);
            winStreakChar = o.optString("chr", "");
            lastMatchReport = o.optString("rep", "等待首场对决...");
        } catch (Exception ignored) {}
    }

    private void saveAttractStats() {
        try {
            JSONObject o = new JSONObject();
            o.put("cnt", winStreakCount);
            o.put("chr", winStreakChar);
            o.put("rep", lastMatchReport);
            prefs.edit().putString(KEY_ATTRACT_STATS, o.toString()).commit();
        } catch (Exception ignored) {}
    }

    public static void openSettingsFromMenu(Context context) {
        if (instance != null) {
            instance.showSettingsDialog();
        } else {
            Toast.makeText(context, L("赛场氛围引擎未挂载，请检查 SDLActivity 注入"), Toast.LENGTH_SHORT).show();
        }
    }

    private static String L(String text) {
        return DynamicGamepadView.L(text);
    }

    // =========================================================================
    // 动画与状态更新
    // =========================================================================

    private void updateAnimations(long now, float dtSec) {
        // 1. 零脚本屏幕边缘取色（仅在开启取色模式且处于安卓 8.0+ 时执行，每 150ms 异步采样一次）
        if (cfg.ambilightEnabled && isEffectivePixelCopyMode() && now - lastColorSampleAt >= 150L) {
            lastColorSampleAt = now;
            requestEdgeColorSample();
        }

        // 2. 更新弹幕位置
        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW > 0 && viewH > 0 && !activeDanmaku.isEmpty()) {
            cfg.fillPixelRect(cfg.getActiveBucket(gameLogicW, gameLogicH).danmakuRect, viewW, viewH, tmpDmBox);
            float basePxPerSec = Math.max(40f, cfg.danmakuSpeed * 42f * (viewW / 1920f));
            pText.setTextSize(spToPx(cfg.danmakuTextSizeSp));
            Iterator<DanmakuItem> it = activeDanmaku.iterator();
            while (it.hasNext()) {
                DanmakuItem d = it.next();
                d.x -= basePxPerSec * d.speedFactor * dtSec;
                float tw = pText.measureText(d.text);
                if (d.x + tw < tmpDmBox.left - 40f || now - d.birthAt > 18000L) {
                    it.remove();
                }
            }
        }

        // 3. 动态人气值波动
        if (cfg.danmakuEnabled && cfg.liveShowHeader && now - lastViewerTickAt > 1800L) {
            lastViewerTickAt = now;
            int drift = (currentCombo >= 5 || p1LowTriggered || p2LowTriggered)
                    ? (30 + rng.nextInt(120))
                    : (rng.nextInt(41) - 18);
            viewerCount = Math.max(300, Math.min(999999, viewerCount + drift));
        }

        // 4. 冷场闲聊弹幕（仅真实开打中 roundState == 2 且已接收到角色）
        if (cfg.danmakuEnabled && cfg.evtIdle && roundState == 2 && now - lastIdleChatAt > 9000L) {
            lastIdleChatAt = now;
            emitEvent("idle", null, false);
        }

        // 5. 观战电视滚动条位移 + 电量/时钟缓存刷新 + 自动换场触发（解耦新闻条开关）
        if (cfg.attractEnabled) {
            if (cfg.attractShowTicker) {
                tickerOffset += 70f * dtSec;
                if (tickerOffset > 2800f) tickerOffset = 0f;
                if (now - lastStatusCacheAt >= 15000L || lastStatusCacheAt == 0L) {
                    lastStatusCacheAt = now;
                    cachedBatteryPct = getBatteryPercent();
                    cachedClockStr = clockFmt.format(new Date());
                }
            }
            if (nextAttractLaunchAt > 0 && now >= nextAttractLaunchAt) {
                nextAttractLaunchAt = 0L;
                launchNextAttractMatch();
            }
        }
    }

    private void requestEdgeColorSample() {
        if (colorSampleInFlight || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        SurfaceView sv = SDLActivity.mSurface;
        if (sv == null || sv.getWidth() <= 0 || sv.getHeight() <= 0) return;
        SurfaceHolder holder = sv.getHolder();
        if (holder == null) return;
        Surface surface = holder.getSurface();
        if (surface == null || !surface.isValid()) return;

        if (sampleBmp == null || sampleBmp.isRecycled()) {
            sampleBmp = Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888);
        }
        final Bitmap targetBmp = sampleBmp;
        colorSampleInFlight = true;
        try {
            PixelCopy.request(sv, targetBmp, result -> {
                colorSampleInFlight = false;
                if (result == PixelCopy.SUCCESS && targetBmp != null && !targetBmp.isRecycled() && !isPaused) {
                    sampledLeftColor = averageEdgeColor(targetBmp, 0, 2, 1, 8);
                    sampledRightColor = averageEdgeColor(targetBmp, 13, 15, 1, 8);
                    sampledTopColor = averageEdgeColor(targetBmp, 3, 12, 0, 1);
                    sampledBottomColor = averageEdgeColor(targetBmp, 3, 12, 7, 8);
                }
            }, mainHandler);
        } catch (Throwable t) {
            colorSampleInFlight = false;
        }
    }

    private int averageEdgeColor(Bitmap b, int x0, int x1, int y0, int y1) {
        long r = 0, g = 0, bl = 0;
        int cnt = 0;
        int maxX = b.getWidth() - 1;
        int maxY = b.getHeight() - 1;
        for (int y = y0; y <= y1; y++) {
            int cy = Math.min(maxY, y);
            for (int x = x0; x <= x1; x++) {
                int c = b.getPixel(Math.min(maxX, x), cy);
                r += Color.red(c);
                g += Color.green(c);
                bl += Color.blue(c);
                cnt++;
            }
        }
        if (cnt == 0) return Color.BLACK;
        return Color.rgb((int) (r / cnt), (int) (g / cnt), (int) (bl / cnt));
    }

    // =========================================================================
    // 核心渲染 (onDraw)
    // =========================================================================

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        long now = SystemClock.uptimeMillis();
        ArenaConfig.LayoutBucket bucket = cfg.getActiveBucket(gameLogicW, gameLogicH);

        // 防烧屏微位移（仅观战电视开启且非编辑态时）
        float driftX = 0f, driftY = 0f;
        if (cfg.attractEnabled && cfg.attractAntiBurnIn && !isEditMode) {
            driftX = (float) Math.sin(now / 15000.0) * 3f;
            driftY = (float) Math.cos(now / 19000.0) * 2f;
        }

        // 1. 物理边缘氛围灯
        if (cfg.ambilightEnabled || isEditMode) {
            drawAmbilight(canvas, w, h, now, bucket);
        }

        canvas.save();
        canvas.translate(driftX, driftY);

        // 2. 实时弹幕 / 黑边竖版聊天室（编辑模式下也允许预览试播效果）
        if (cfg.danmakuEnabled || isEditMode) {
            cfg.fillPixelRect(bucket.danmakuRect, w, h, tmpDmBox);
            if (cfg.danmakuLayoutMode == 1) {
                drawVerticalChatRoom(canvas, tmpDmBox);
            } else {
                drawHorizontalDanmaku(canvas, tmpDmBox);
            }
            if (cfg.liveShowHeader && (cfg.danmakuEnabled || isEditMode)) {
                cfg.fillPixelRect(bucket.headerRect, w, h, tmpHdrBox);
                drawLiveHeader(canvas, tmpHdrBox);
            }
            if (cfg.liveShowWinBar && (cfg.danmakuEnabled || isEditMode)) {
                cfg.fillPixelRect(bucket.winBarRect, w, h, tmpWinBox);
                drawWinRateBar(canvas, tmpWinBox);
            }
            if (cfg.liveShowGift && now < giftBannerUntil && !giftBannerText.isEmpty()) {
                drawGiftBanner(canvas, w, h);
            }
            if (cfg.liveShowMvp && now < pinnedMvpUntil && !pinnedMvpText.isEmpty()) {
                drawPinnedMvp(canvas, w, h);
            }
        }

        // 3. 观战电视底部滚动条
        if ((cfg.attractEnabled && cfg.attractShowTicker) || (isEditMode && selectedEditTarget == EDIT_TICKER)) {
            cfg.fillPixelRect(bucket.tickerRect, w, h, tmpTkrBox);
            drawAttractTicker(canvas, tmpTkrBox);
        }

        canvas.restore();

        // 4. 可视化对齐编辑框
        if (isEditMode) {
            drawEditGuides(canvas, w, h, bucket);
        }
    }

    private void drawAmbilight(Canvas canvas, int w, int h, long now, ArenaConfig.LayoutBucket bucket) {
        cfg.fillPixelRect(bucket.ambilightRect, w, h, tmpAmbBox);
        RectF box = tmpAmbBox;
        float bw = Math.max(2f, dpToPx(cfg.ambilightEdgeWidthDp));
        int baseAlpha = Math.max(0, Math.min(255, Math.round(255f * (cfg.ambilightAlpha / 100f))));

        int leftC, rightC, topC, bottomC;
        boolean usePixelCopy = isEffectivePixelCopyMode();
        if (usePixelCopy) {
            leftC = sampledLeftColor;
            rightC = sampledRightColor;
            topC = sampledTopColor;
            bottomC = sampledBottomColor;
        } else {
            leftC = cfg.p1Color;
            rightC = cfg.p2Color;
            topC = blendColor(leftC, rightC, 0.5f);
            bottomC = blendColor(rightC, leftC, 0.5f);
        }

        // 状态联动叠加：Lua 模式下常驻生效，可视化编辑模式下无论哪种源都允许试播预览
        if (!usePixelCopy || isEditMode) {
            if (cfg.ambComboHeat && currentCombo >= 5) {
                float heat = Math.min(1f, (currentCombo - 4) / 20f);
                int hot = Color.rgb(255, (int) (180 * (1f - heat) + 40 * heat), 0);
                leftC = blendColor(leftC, hot, heat * 0.75f);
                rightC = blendColor(rightC, hot, heat * 0.75f);
                topC = blendColor(topC, hot, heat * 0.85f);
            }
            if (cfg.ambFullPower && (p1Power >= 3000 || p2Power >= 3000)) {
                float wave = 0.5f + 0.5f * (float) Math.sin(now / 180.0);
                if (p1Power >= 3000) leftC = blendColor(leftC, Color.parseColor("#FFD54F"), 0.55f * wave + 0.25f);
                if (p2Power >= 3000) rightC = blendColor(rightC, Color.parseColor("#FFD54F"), 0.55f * wave + 0.25f);
            }
            if (cfg.ambLowHpPulse) {
                float p1Ratio = p1LifeMax > 0 ? (float) p1Life / p1LifeMax : 1f;
                float p2Ratio = p2LifeMax > 0 ? (float) p2Life / p2LifeMax : 1f;
                float thr = cfg.lowHpThresholdPercent / 100f;
                boolean low = (p1Alive > 0 && p1Ratio <= thr) || (p2Alive > 0 && p2Ratio <= thr);
                if (low) {
                    float minR = Math.min(p1Ratio, p2Ratio);
                    double period = Math.max(120.0, 420.0 * (minR / Math.max(0.05f, thr)));
                    float pulse = 0.35f + 0.65f * Math.abs((float) Math.sin(now / period * Math.PI));
                    int red = Color.rgb(255, 24, 48);
                    leftC = blendColor(leftC, red, pulse * 0.9f);
                    rightC = blendColor(rightC, red, pulse * 0.9f);
                    topC = blendColor(topC, red, pulse * 0.9f);
                    bottomC = blendColor(bottomC, red, pulse * 0.9f);
                    baseAlpha = Math.min(255, Math.round(baseAlpha * (0.65f + 0.35f * pulse)));
                }
            }
        }

        // 超杀冻结爆闪
        if (cfg.ambSuperFlash && now < superFlashUntil) {
            float t = (superFlashUntil - now) / 480f;
            int flash = Color.rgb(220, 245, 255);
            leftC = blendColor(leftC, flash, t);
            rightC = blendColor(rightC, flash, t);
            topC = blendColor(topC, flash, t);
            bottomC = blendColor(bottomC, flash, t);
            baseAlpha = 255;
        }
        // KO 强闪/黑闪
        if (cfg.ambKoFlash && now < koFlashUntil) {
            float t = (koFlashUntil - now) / 700f;
            int koCol = koInvertMode ? Color.BLACK : Color.WHITE;
            leftC = blendColor(leftC, koCol, t);
            rightC = blendColor(rightC, koCol, t);
            topC = blendColor(topC, koCol, t);
            bottomC = blendColor(bottomC, koCol, t);
            baseAlpha = 255;
        }

        int aTop = Color.argb(baseAlpha, Color.red(topC), Color.green(topC), Color.blue(topC));
        int aBot = Color.argb(baseAlpha, Color.red(bottomC), Color.green(bottomC), Color.blue(bottomC));
        int aLeft = Color.argb(baseAlpha, Color.red(leftC), Color.green(leftC), Color.blue(leftC));
        int aRight = Color.argb(baseAlpha, Color.red(rightC), Color.green(rightC), Color.blue(rightC));

        boolean needRebuild = (shTop == null)
                || aTop != cachedATop || aBot != cachedABot || aLeft != cachedALeft || aRight != cachedARight
                || box.left != cachedAmbL || box.top != cachedAmbT || box.right != cachedAmbR || box.bottom != cachedAmbB
                || bw != cachedAmbBw;
        if (needRebuild) {
            shTop = new LinearGradient(box.left, box.top, box.left, box.top + bw, aTop, Color.TRANSPARENT, Shader.TileMode.CLAMP);
            shBot = new LinearGradient(box.left, box.bottom, box.left, box.bottom - bw, aBot, Color.TRANSPARENT, Shader.TileMode.CLAMP);
            shLeft = new LinearGradient(box.left, box.top, box.left + bw, box.top, aLeft, Color.TRANSPARENT, Shader.TileMode.CLAMP);
            shRight = new LinearGradient(box.right, box.top, box.right - bw, box.top, aRight, Color.TRANSPARENT, Shader.TileMode.CLAMP);
            cachedATop = aTop; cachedABot = aBot; cachedALeft = aLeft; cachedARight = aRight;
            cachedAmbL = box.left; cachedAmbT = box.top; cachedAmbR = box.right; cachedAmbB = box.bottom;
            cachedAmbBw = bw;
        }

        pFill.setShader(shTop);
        canvas.drawRect(box.left, box.top, box.right, box.top + bw, pFill);
        pFill.setShader(shBot);
        canvas.drawRect(box.left, box.bottom - bw, box.right, box.bottom, pFill);
        pFill.setShader(shLeft);
        canvas.drawRect(box.left, box.top, box.left + bw, box.bottom, pFill);
        pFill.setShader(shRight);
        canvas.drawRect(box.right - bw, box.top, box.right, box.bottom, pFill);
        pFill.setShader(null);
    }

    private void drawHorizontalDanmaku(Canvas canvas, RectF box) {
        if (activeDanmaku.isEmpty()) return;
        canvas.save();
        canvas.clipRect(box);
        float textSize = spToPx(cfg.danmakuTextSizeSp);
        pText.setTextSize(textSize);
        pText.setTextAlign(Paint.Align.LEFT);
        int rows = Math.max(2, Math.min(8, cfg.danmakuRows));
        float rowH = box.height() / rows;
        int alpha = Math.max(30, Math.min(255, Math.round(255f * (cfg.danmakuAlpha / 100f))));

        for (int i = 0; i < activeDanmaku.size(); i++) {
            DanmakuItem d = activeDanmaku.get(i);
            float y = box.top + (d.row % rows + 0.72f) * rowH;
            int col = Color.argb(alpha, Color.red(d.color), Color.green(d.color), Color.blue(d.color));
            pText.setColor(col);
            pText.setShadowLayer(4f, 1.5f, 1.5f, Color.argb(alpha, 0, 0, 0));
            if (d.highlight) {
                float tw = pText.measureText(d.text);
                tmpRect.set(d.x - 10, y - textSize * 0.9f, d.x + tw + 10, y + textSize * 0.25f);
                pFill.setShader(null);
                pFill.setColor(Color.argb(Math.min(180, alpha), 255, 193, 7));
                canvas.drawRoundRect(tmpRect, 10f, 10f, pFill);
                pText.setColor(Color.argb(alpha, 20, 20, 20));
                pText.clearShadowLayer();
            }
            canvas.drawText(d.text, d.x, y, pText);
        }
        pText.clearShadowLayer();
        canvas.restore();
    }

    private void drawVerticalChatRoom(Canvas canvas, RectF box) {
        int alpha = Math.max(30, Math.min(255, Math.round(255f * (cfg.danmakuAlpha / 100f))));
        pFill.setShader(null);
        pFill.setColor(Color.argb(Math.min(165, (int) (alpha * 0.65f)), 8, 12, 22));
        canvas.drawRoundRect(box, 12f, 12f, pFill);
        pStroke.setColor(Color.argb(90, 0, 229, 255));
        pStroke.setStrokeWidth(2f);
        canvas.drawRoundRect(box, 12f, 12f, pStroke);

        canvas.save();
        canvas.clipRect(box);
        float textSize = spToPx(Math.max(10f, cfg.danmakuTextSizeSp - 2f));
        pText.setTextSize(textSize);
        pText.setTextAlign(Paint.Align.LEFT);
        float lineH = textSize * 1.45f;
        int maxLines = Math.max(1, (int) ((box.height() - 16f) / lineH));
        int start = Math.max(0, chatRoomLines.size() - maxLines);
        float y = box.top + lineH + 4f;
        for (int i = start; i < chatRoomLines.size(); i++) {
            pText.setColor(Color.argb(alpha, 235, 245, 255));
            String line = chatRoomLines.get(i);
            int maxChars = Math.max(6, (int) ((box.width() - 18f) / (textSize * 0.9f)));
            if (line.length() > maxChars) line = line.substring(0, maxChars) + "…";
            canvas.drawText(line, box.left + 10f, y, pText);
            y += lineH;
        }
        canvas.restore();
    }

    private void drawLiveHeader(Canvas canvas, RectF box) {
        pFill.setShader(null);
        pFill.setColor(Color.argb(165, 10, 14, 24));
        canvas.drawRoundRect(box, 16f, 16f, pFill);
        pStroke.setColor(Color.argb(130, 255, 64, 129));
        pStroke.setStrokeWidth(2f);
        canvas.drawRoundRect(box, 16f, 16f, pStroke);

        float dotR = Math.max(5f, box.height() * 0.16f);
        pFill.setColor(Color.parseColor("#FF2E63"));
        canvas.drawCircle(box.left + dotR * 2.2f, box.centerY(), dotR, pFill);

        canvas.save();
        canvas.clipRect(box);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(Math.max(16f, box.height() * 0.42f));
        pText.setColor(Color.WHITE);
        String txt = "LIVE · " + viewerCount + " 人气  |  " + p1Name + " VS " + p2Name;
        canvas.drawText(txt, box.left + dotR * 4.2f, box.centerY() + pText.getTextSize() * 0.34f, pText);
        canvas.restore();
    }

    private void drawWinRateBar(Canvas canvas, RectF box) {
        float r1 = p1LifeMax > 0 ? Math.max(0.05f, (float) p1Life / p1LifeMax) : 0.5f;
        float r2 = p2LifeMax > 0 ? Math.max(0.05f, (float) p2Life / p2LifeMax) : 0.5f;
        float p1Share = r1 / (r1 + r2);
        float splitX = box.left + box.width() * p1Share;

        pFill.setShader(null);
        pFill.setColor(Color.argb(200, Color.red(cfg.p1Color), Color.green(cfg.p1Color), Color.blue(cfg.p1Color)));
        canvas.drawRoundRect(box.left, box.top, splitX, box.bottom, 8f, 8f, pFill);
        pFill.setColor(Color.argb(200, Color.red(cfg.p2Color), Color.green(cfg.p2Color), Color.blue(cfg.p2Color)));
        canvas.drawRoundRect(splitX, box.top, box.right, box.bottom, 8f, 8f, pFill);

        pText.setTextSize(Math.max(14f, box.height() * 0.58f));
        pText.setColor(Color.WHITE);
        pText.setShadowLayer(2f, 1f, 1f, Color.BLACK);
        pText.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(Math.round(p1Share * 100) + "%", box.left + 8f, box.centerY() + pText.getTextSize() * 0.34f, pText);
        pText.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(Math.round((1f - p1Share) * 100) + "%", box.right - 8f, box.centerY() + pText.getTextSize() * 0.34f, pText);
        pText.clearShadowLayer();
    }

    private void drawGiftBanner(Canvas canvas, int w, int h) {
        float wBar = w * 0.48f;
        float hBar = dpToPx(34f);
        tmpRect.set((w - wBar) / 2f, h * 0.19f, (w + wBar) / 2f, h * 0.19f + hBar);
        pFill.setShader(new LinearGradient(tmpRect.left, tmpRect.top, tmpRect.right, tmpRect.top,
                Color.argb(220, 255, 87, 34), Color.argb(220, 255, 193, 7), Shader.TileMode.CLAMP));
        canvas.drawRoundRect(tmpRect, hBar / 2f, hBar / 2f, pFill);
        pFill.setShader(null);
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setColor(Color.WHITE);
        pText.setTextSize(spToPx(13f));
        canvas.drawText(giftBannerText, tmpRect.centerX(), tmpRect.centerY() + pText.getTextSize() * 0.35f, pText);
    }

    private void drawPinnedMvp(Canvas canvas, int w, int h) {
        float wBar = w * 0.62f;
        float hBar = dpToPx(36f);
        tmpRect.set((w - wBar) / 2f, h * 0.11f, (w + wBar) / 2f, h * 0.11f + hBar);
        pFill.setShader(null);
        pFill.setColor(Color.argb(220, 38, 28, 8));
        canvas.drawRoundRect(tmpRect, 12f, 12f, pFill);
        pStroke.setColor(Color.parseColor("#FFD54F"));
        pStroke.setStrokeWidth(3f);
        canvas.drawRoundRect(tmpRect, 12f, 12f, pStroke);
        pText.setTextAlign(Paint.Align.CENTER);
        pText.setColor(Color.parseColor("#FFE082"));
        pText.setTextSize(spToPx(13f));
        canvas.drawText("★ " + pinnedMvpText, tmpRect.centerX(), tmpRect.centerY() + pText.getTextSize() * 0.35f, pText);
    }

    private void drawAttractTicker(Canvas canvas, RectF box) {
        pFill.setShader(null);
        pFill.setColor(Color.argb(190, 6, 10, 18));
        canvas.drawRect(box, pFill);
        pStroke.setColor(Color.argb(160, 0, 229, 255));
        pStroke.setStrokeWidth(2f);
        canvas.drawLine(box.left, box.top, box.right, box.top, pStroke);

        String streak = winStreakCount > 0 ? ("连胜王: " + winStreakChar + " (" + winStreakCount + "连胜)") : "连胜王: 虚位以待";
        String msg = "📺 观战电视  |  " + streak + "  |  上场战报: " + lastMatchReport
                + "  |  " + cachedClockStr + "  电量" + cachedBatteryPct + "%   •   ";

        canvas.save();
        canvas.clipRect(box);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(Math.max(16f, box.height() * 0.52f));
        pText.setColor(Color.parseColor("#E2F8FF"));
        float tw = Math.max(1f, pText.measureText(msg));
        float x = box.left - (tickerOffset % tw);
        float y = box.centerY() + pText.getTextSize() * 0.35f;
        canvas.drawText(msg, x, y, pText);
        canvas.drawText(msg, x + tw, y, pText);
        canvas.restore();
    }

    private void drawEditGuides(Canvas canvas, int w, int h, ArenaConfig.LayoutBucket b) {
        pFill.setShader(null);
        pFill.setColor(Color.argb(55, 0, 0, 0));
        canvas.drawRect(0, 0, w, h, pFill);

        cfg.fillPixelRect(b.ambilightRect, w, h, tmpEditBox);
        drawOneGuide(canvas, tmpEditBox, "✨ 氛围灯框体", Color.parseColor("#00E5FF"), selectedEditTarget == EDIT_AMBILIGHT);
        cfg.fillPixelRect(b.danmakuRect, w, h, tmpEditBox);
        drawOneGuide(canvas, tmpEditBox, "💬 弹幕/聊天区", Color.parseColor("#FFEB3B"), selectedEditTarget == EDIT_DANMAKU);
        cfg.fillPixelRect(b.headerRect, w, h, tmpEditBox);
        drawOneGuide(canvas, tmpEditBox, "📺 人气标题栏", Color.parseColor("#FF4081"), selectedEditTarget == EDIT_HEADER);
        cfg.fillPixelRect(b.winBarRect, w, h, tmpEditBox);
        drawOneGuide(canvas, tmpEditBox, "⚖️ 胜率对比条", Color.parseColor("#4CAF50"), selectedEditTarget == EDIT_WINBAR);
        cfg.fillPixelRect(b.tickerRect, w, h, tmpEditBox);
        drawOneGuide(canvas, tmpEditBox, "📰 观战新闻条", Color.parseColor("#FF9800"), selectedEditTarget == EDIT_TICKER);
    }

    private void drawOneGuide(Canvas canvas, RectF r, String label, int color, boolean selected) {
        pEdit.setColor(color);
        pEdit.setStrokeWidth(selected ? 6f : 3f);
        canvas.drawRect(r, pEdit);
        if (selected) {
            float hr = 14f;
            pFill.setShader(null);
            pFill.setColor(color);
            canvas.drawCircle(r.left, r.centerY(), hr, pFill);
            canvas.drawCircle(r.right, r.centerY(), hr, pFill);
            canvas.drawCircle(r.centerX(), r.top, hr, pFill);
            canvas.drawCircle(r.centerX(), r.bottom, hr, pFill);
        }
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(spToPx(11f));
        pText.setColor(color);
        pText.setShadowLayer(3f, 1f, 1f, Color.BLACK);
        canvas.drawText(label, r.left + 8f, Math.max(24f, r.top + 24f), pText);
        pText.clearShadowLayer();
    }

    // =========================================================================
    // 可视化对齐编辑器 (直接覆盖在实时游戏画面上)
    // =========================================================================

    public void enterVisualEditMode() {
        isEditMode = true;
        setClickable(true);
        setFocusable(true);
        syncLayerOrder();
        showEditControlBar();
        scheduleRenderIfNeeded();
        invalidate();
    }

    public void exitVisualEditMode() {
        isEditMode = false;
        setClickable(cfg.attractEnabled && cfg.attractLockExit);
        setFocusable(false);
        cfg.save(prefs);
        if (editPanelBar != null && hostRoot != null) {
            hostRoot.removeView(editPanelBar);
            editPanelBar = null;
        }
        syncLayerOrder();
        invalidate();
    }

    private void showEditControlBar() {
        if (hostRoot == null) return;
        if (editPanelBar != null) hostRoot.removeView(editPanelBar);

        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(215, 12, 18, 30));
        bg.setCornerRadius(dpToPx(14f));
        bg.setStroke(2, Color.parseColor("#00E5FF"));
        bar.setBackground(bg);
        int pad = (int) dpToPx(8f);
        bar.setPadding(pad, pad, pad, pad);

        // 第一行（带横向滚动防小屏截断）：目标框切换 + 折叠 + 完成
        HorizontalScrollView hsv1 = new HorizontalScrollView(ctx);
        hsv1.setHorizontalScrollBarEnabled(false);
        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        String[] targets = {"氛围灯", "弹幕区", "标题栏", "胜率条", "新闻条"};
        for (int i = 0; i < targets.length; i++) {
            final int idx = i;
            Button b = makeMiniBtn(targets[i], selectedEditTarget == idx ? "#0288D1" : "#37474F");
            b.setOnClickListener(v -> { selectedEditTarget = idx; showEditControlBar(); invalidate(); });
            row1.addView(b);
        }
        Button collapseBtn = makeMiniBtn(isEditPanelCollapsed ? "展开" : "收起", "#607D8B");
        collapseBtn.setOnClickListener(v -> { isEditPanelCollapsed = !isEditPanelCollapsed; showEditControlBar(); });
        row1.addView(collapseBtn);
        Button doneBtn = makeMiniBtn("✓ 保存退出", "#2E7D32");
        doneBtn.setOnClickListener(v -> exitVisualEditMode());
        row1.addView(doneBtn);
        hsv1.addView(row1);
        bar.addView(hsv1);

        if (!isEditPanelCollapsed) {
            // 第二行（带横向滚动防小屏截断）：一键吸附 + 现场试播
            HorizontalScrollView hsv2 = new HorizontalScrollView(ctx);
            hsv2.setHorizontalScrollBarEnabled(false);
            LinearLayout row2 = new LinearLayout(ctx);
            row2.setOrientation(LinearLayout.HORIZONTAL);
            row2.setPadding(0, (int) dpToPx(6f), 0, 0);

            Button snapFull = makeMiniBtn("📱 吸手机全屏", "#455A64");
            snapFull.setOnClickListener(v -> applySnapMode(0));
            row2.addView(snapFull);

            Button snapGame = makeMiniBtn("🖥️ 吸游戏边缘", "#455A64");
            snapGame.setOnClickListener(v -> applySnapMode(1));
            row2.addView(snapGame);

            Button testLow = makeMiniBtn("🩸 丝血", "#C62828");
            testLow.setOnClickListener(v -> {
                p1LowTriggered = !p1LowTriggered;
                p1Alive = 1;
                p1Life = p1LowTriggered ? Math.max(1, p1LifeMax / 8) : p1LifeMax;
                invalidate();
            });
            row2.addView(testLow);

            Button testPow = makeMiniBtn("⚡ 满气", "#F9A825");
            testPow.setOnClickListener(v -> {
                p1Power = (p1Power >= 3000) ? 0 : 3000;
                invalidate();
            });
            row2.addView(testPow);

            Button testSuper = makeMiniBtn("💥 超杀", "#6A1B9A");
            testSuper.setOnClickListener(v -> {
                superFlashUntil = SystemClock.uptimeMillis() + 500L;
                emitEvent("super", null, true);
                invalidate();
            });
            row2.addView(testSuper);

            Button testKo = makeMiniBtn("🏆 KO", "#AD1457");
            testKo.setOnClickListener(v -> {
                koFlashUntil = SystemClock.uptimeMillis() + 700L;
                emitEvent("ko_fast", null, true);
                invalidate();
            });
            row2.addView(testKo);

            Button testDm = makeMiniBtn("💬 试弹幕", "#00838F");
            testDm.setOnClickListener(v -> {
                emitEvent("combo", "12", false);
                invalidate();
            });
            row2.addView(testDm);

            hsv2.addView(row2);
            bar.addView(hsv2);
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = (int) dpToPx(10f);
        lp.leftMargin = (int) dpToPx(10f);
        lp.rightMargin = (int) dpToPx(10f);
        editPanelBar = bar;
        hostRoot.addView(bar, lp);
        bar.bringToFront();
    }

    private void applySnapMode(int mode) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        ArenaConfig.LayoutBucket bucket = cfg.getActiveBucket(gameLogicW, gameLogicH);
        if (mode == 0) {
            bucket.ambilightRect.set(0f, 0f, 1f, 1f);
            cfg.ambilightAlignMode = 0;
            Toast.makeText(ctx, L("已吸附到手机物理全屏边缘"), Toast.LENGTH_SHORT).show();
        } else {
            float gameAspect = (gameLogicW > 0 && gameLogicH > 0) ? (float) gameLogicW / gameLogicH : (4f / 3f);
            float screenAspect = (float) w / h;
            if (screenAspect > gameAspect) {
                float fracW = gameAspect / screenAspect;
                float margin = (1f - fracW) / 2f;
                bucket.ambilightRect.set(margin, 0f, 1f - margin, 1f);
            } else {
                float fracH = screenAspect / gameAspect;
                float margin = (1f - fracH) / 2f;
                bucket.ambilightRect.set(0f, margin, 1f, 1f - margin);
            }
            cfg.ambilightAlignMode = 1;
            Toast.makeText(ctx, L("已精准吸附到主程序画面边缘"), Toast.LENGTH_SHORT).show();
        }
        cfg.save(prefs);
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        // 观战电视锁屏：定时 Handler 长按 2 秒退出（静止按住即可触发）
        if (!isEditMode && cfg.attractEnabled && cfg.attractLockExit) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                attractHoldTriggered = false;
                mainHandler.removeCallbacks(attractExitRunnable);
                mainHandler.postDelayed(attractExitRunnable, 2000L);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                mainHandler.removeCallbacks(attractExitRunnable);
            }
            return true;
        }
        if (!isEditMode) return false;

        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return true;
        ArenaConfig.LayoutBucket bucket = cfg.getActiveBucket(gameLogicW, gameLogicH);
        RectF norm = getNormRectForTarget(bucket, selectedEditTarget);
        cfg.fillPixelRect(norm, w, h, tmpEditBox);
        RectF px = tmpEditBox;

        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragStartX = x;
                dragStartY = y;
                dragOrigNorm.set(norm);
                float hit = dpToPx(24f);
                if (Math.hypot(x - px.left, y - px.centerY()) < hit) dragMode = 1;
                else if (Math.hypot(x - px.right, y - px.centerY()) < hit) dragMode = 3;
                else if (Math.hypot(x - px.centerX(), y - px.top) < hit) dragMode = 2;
                else if (Math.hypot(x - px.centerX(), y - px.bottom) < hit) dragMode = 4;
                else if (px.contains(x, y)) dragMode = 0;
                else dragMode = -1;
                return true;

            case MotionEvent.ACTION_MOVE:
                if (dragMode < 0) return true;
                float dx = (x - dragStartX) / w;
                float dy = (y - dragStartY) / h;
                if (dragMode == 0) {
                    float rw = dragOrigNorm.width(), rh = dragOrigNorm.height();
                    float nl = clamp(dragOrigNorm.left + dx, 0f, 1f - rw);
                    float nt = clamp(dragOrigNorm.top + dy, 0f, 1f - rh);
                    norm.set(nl, nt, nl + rw, nt + rh);
                } else if (dragMode == 1) {
                    norm.left = clamp(dragOrigNorm.left + dx, 0f, norm.right - 0.05f);
                } else if (dragMode == 2) {
                    norm.top = clamp(dragOrigNorm.top + dy, 0f, norm.bottom - 0.04f);
                } else if (dragMode == 3) {
                    norm.right = clamp(dragOrigNorm.right + dx, norm.left + 0.05f, 1f);
                } else if (dragMode == 4) {
                    norm.bottom = clamp(dragOrigNorm.bottom + dy, norm.top + 0.04f, 1f);
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragMode = -1;
                cfg.save(prefs);
                return true;
        }
        return true;
    }

    private RectF getNormRectForTarget(ArenaConfig.LayoutBucket b, int target) {
        switch (target) {
            case EDIT_DANMAKU: return b.danmakuRect;
            case EDIT_HEADER: return b.headerRect;
            case EDIT_WINBAR: return b.winBarRect;
            case EDIT_TICKER: return b.tickerRect;
            default: return b.ambilightRect;
        }
    }

    // =========================================================================
    // 战局事件驱动（Java 端差分计算，抗官方 Lua 变动）
    // =========================================================================

    private void onTelemetryFrame(JSONObject obj) {
        int prevP1Life = p1Life, prevP2Life = p2Life;
        int prevP1LifeMax = p1LifeMax, prevP2LifeMax = p2LifeMax;
        String prevP1Name = p1Name, prevP2Name = p2Name;
        int prevP1Alive = p1Alive, prevP2Alive = p2Alive;
        int prevRoundState = roundState;

        int gw = obj.optInt("gw", 0);
        int gh = obj.optInt("gh", 0);
        if (gw > 0 && gh > 0) {
            gameLogicW = gw;
            gameLogicH = gh;
        }
        roundState = obj.optInt("rs", 0);
        int matchOver = obj.optInt("mo", -1);

        JSONArray ps = obj.optJSONArray("p");
        boolean hasFighters = (ps != null && ps.length() > 0);
        if (hasFighters) {
            for (int i = 0; i < ps.length(); i++) {
                JSONObject p = ps.optJSONObject(i);
                if (p == null) continue;
                int pn = p.optInt("pn", 0);
                if (pn == 1) {
                    p1Name = p.optString("n", p1Name);
                    p1Life = p.optInt("l", p1Life);
                    p1LifeMax = Math.max(1, p.optInt("m", p1LifeMax));
                    p1Power = p.optInt("pw", p1Power);
                    int a = p.optInt("a", p1Alive);
                    p1Alive = (roundState >= 2 && p1Life <= 0) ? 0 : a;
                } else if (pn == 2) {
                    p2Name = p.optString("n", p2Name);
                    p2Life = p.optInt("l", p2Life);
                    p2LifeMax = Math.max(1, p.optInt("m", p2LifeMax));
                    p2Power = p.optInt("pw", p2Power);
                    int a = p.optInt("a", p2Alive);
                    p2Alive = (roundState >= 2 && p2Life <= 0) ? 0 : a;
                }
            }
        }
        if (!hasFighters) {
            roundState = 0;
            return;
        }

        long now = SystemClock.uptimeMillis();
        boolean rosterOrMaxChanged = !p1Name.equals(prevP1Name) || !p2Name.equals(prevP2Name)
                || p1LifeMax != prevP1LifeMax || p2LifeMax != prevP2LifeMax;
        boolean justStartedRound = (prevRoundState != 2 && roundState == 2);

        // 开局重置（同时取消未到期的观战切场倒计时，防止多局制被中途切走）
        if (justStartedRound) {
            roundStartAt = now;
            matchFinishedHandled = false;
            nextAttractLaunchAt = 0L;
            currentCombo = 0;
            p1LowTriggered = p2LowTriggered = false;
            p1FullPowTriggered = p2FullPowTriggered = false;
            p1WasLowInRound = p2WasLowInRound = false;
            emitEvent("start", null, false);
        }

        // 扣血与连击推算（开局切换帧或换人帧跳过差分，杜绝误报大伤害）
        if (!justStartedRound && !rosterOrMaxChanged) {
            int dmg1 = Math.max(0, prevP1Life - p1Life);
            int dmg2 = Math.max(0, prevP2Life - p2Life);
            int dmg = Math.max(dmg1, dmg2);
            if (dmg > 0 && roundState == 2) {
                lastHitDmg = dmg;
                if (now - lastHitAt < 900L) currentCombo++;
                else currentCombo = 1;
                lastHitAt = now;

                boolean hitAffectsP1 = dmg1 > 0;
                if (cfg.vib4dEnabled && cfg.vibHit && (!cfg.vibOnlyP1 || hitAffectsP1) && !(cfg.vibMuteInAttract && cfg.attractEnabled)) {
                    int maxHp = hitAffectsP1 ? p1LifeMax : p2LifeMax;
                    float pct = (float) dmg / Math.max(1, maxHp);
                    feedback.vibrateHit(pct);
                }

                if (dmg >= 220 && cfg.evtBigDmg) {
                    emitEvent("big_dmg", String.valueOf(dmg), false);
                } else if (currentCombo >= 6 && cfg.evtCombo && currentCombo % 4 == 0) {
                    emitEvent("combo", String.valueOf(currentCombo), false);
                }
            } else if (now - lastHitAt > 1200L) {
                currentCombo = 0;
            }
        }

        // 丝血预警
        float thr = cfg.lowHpThresholdPercent / 100f;
        if (roundState == 2 && p1Alive > 0 && (float) p1Life / p1LifeMax <= thr && !p1LowTriggered) {
            p1LowTriggered = p1WasLowInRound = true;
            if (cfg.evtLowHp) emitEvent("low_hp", p1Name, false);
        }
        if (roundState == 2 && p2Alive > 0 && (float) p2Life / p2LifeMax <= thr && !p2LowTriggered) {
            p2LowTriggered = p2WasLowInRound = true;
            if (cfg.evtLowHp) emitEvent("low_hp", p2Name, false);
        }

        // 满气威慑
        if (roundState == 2 && p1Power >= 3000 && !p1FullPowTriggered) {
            p1FullPowTriggered = true;
            superFlashUntil = now + 480L;
            if (cfg.vib4dEnabled && cfg.vibSuper && !(cfg.vibMuteInAttract && cfg.attractEnabled)) feedback.vibrateSuper();
            if (cfg.evtFullPower) emitEvent("full_power", p1Name, true);
        }
        if (roundState == 2 && p2Power >= 3000 && !p2FullPowTriggered) {
            p2FullPowTriggered = true;
            superFlashUntil = now + 480L;
            if (cfg.vib4dEnabled && cfg.vibSuper && !(cfg.vibMuteInAttract && cfg.attractEnabled)) feedback.vibrateSuper();
            if (cfg.evtFullPower) emitEvent("full_power", p2Name, true);
        }

        // KO 结算
        if (!matchFinishedHandled && ((prevP1Alive > 0 && p1Alive == 0) || (prevP2Alive > 0 && p2Alive == 0))) {
            matchFinishedHandled = true;
            koFlashUntil = now + 700L;
            koInvertMode = cfg.ambKoInvertBlack;
            if (cfg.vib4dEnabled && cfg.vibKo && !(cfg.vibMuteInAttract && cfg.attractEnabled)) feedback.vibrateKo();

            String winner = (p1Alive > 0) ? p1Name : ((p2Alive > 0) ? p2Name : "平局");
            String loser = (p1Alive > 0) ? p2Name : p1Name;
            long durSec = roundStartAt > 0 ? (now - roundStartAt) / 1000L : 30L;

            if (matchOver != 0) {
                if (winner.equals(winStreakChar)) winStreakCount++;
                else if (!"平局".equals(winner)) { winStreakChar = winner; winStreakCount = 1; }
                lastMatchReport = winner + " 击败 " + loser + " (" + durSec + "s)";
                saveAttractStats();
            }

            String evt = "ko_fast";
            if (p1Alive == 0 && p2Alive == 0) evt = "double_ko";
            else if ((p1Alive > 0 && p1WasLowInRound) || (p2Alive > 0 && p2WasLowInRound)) evt = "comeback";
            else if ((p1Alive > 0 && p1Life >= p1LifeMax) || (p2Alive > 0 && p2Life >= p2LifeMax)) evt = "perfect";
            else if (durSec <= 12) evt = "ko_fast";

            emitEvent(evt, winner, true);

            if (cfg.liveShowGift) {
                giftBannerText = "🚀 观众打赏「超级火箭」庆祝 " + winner + " 精彩获胜！";
                giftBannerUntil = now + 3800L;
            }
            if (cfg.liveShowMvp) {
                pinnedMvpText = "本局 MVP: " + winner + "  |  用时 " + durSec + "s";
                pinnedMvpUntil = now + 5000L;
            }
            // 仅整场结束（或旧探针无 matchOver 时）才安排下一场轮播
            if (cfg.attractEnabled && matchOver != 0) {
                nextAttractLaunchAt = now + Math.max(3, cfg.attractSwitchDelaySec) * 1000L;
            }
        }

        // 时间耗尽等非 KO 整场结束兜底
        if (cfg.attractEnabled && matchOver == 1 && roundState >= 3 && nextAttractLaunchAt == 0L) {
            nextAttractLaunchAt = now + Math.max(3, cfg.attractSwitchDelaySec) * 1000L;
        }
    }

    private void emitEvent(String evtType, String extra, boolean highPriority) {
        if (!cfg.isEventEnabled(evtType)) return;
        String text = dictMgr.pickLine(evtType, cfg.enabledStyles, p1Name, p2Name, currentCombo, lastHitDmg, extra);
        if (text == null || text.isEmpty()) return;

        if (cfg.danmakuEnabled || isEditMode) {
            int burst = (cfg.danmakuDensity == 2) ? 3 : (cfg.danmakuDensity == 1 ? 2 : 1);
            for (int i = 0; i < burst; i++) {
                String line = (i == 0) ? text : dictMgr.pickLine(evtType, cfg.enabledStyles, p1Name, p2Name, currentCombo, lastHitDmg, extra);
                pushDanmaku(line != null ? line : text, highPriority && i == 0);
            }
        }
        if (cfg.ttsEnabled && !isEditMode) {
            if (highPriority || cfg.ttsDensity == 1) {
                feedback.speak(text, highPriority);
            }
        }
    }

    private void pushDanmaku(String text, boolean highlight) {
        if (cfg.danmakuLayoutMode == 1) {
            chatRoomLines.add(text);
            while (chatRoomLines.size() > 60) chatRoomLines.remove(0);
            return;
        }
        if (activeDanmaku.size() >= Math.max(5, cfg.danmakuMaxCount)) {
            activeDanmaku.remove(0);
        }
        DanmakuItem d = new DanmakuItem();
        d.text = text;
        d.highlight = highlight;
        int[] palette = {Color.WHITE, Color.parseColor("#7DF9FF"), Color.parseColor("#FFE082"), Color.parseColor("#FF80AB"), Color.parseColor("#B9F6CA")};
        d.color = highlight ? Color.parseColor("#FFD54F") : palette[rng.nextInt(palette.length)];
        d.row = rng.nextInt(Math.max(2, cfg.danmakuRows));
        d.speedFactor = 0.85f + rng.nextFloat() * 0.35f;
        int w = Math.max(800, getWidth());
        d.x = w + rng.nextInt(80);
        d.birthAt = SystemClock.uptimeMillis();
        activeDanmaku.add(d);
    }

    // =========================================================================
    // 挂机观战电视（标准 CLI 参数启动，零菜单 Lua 依赖）
    // =========================================================================

    private void launchNextAttractMatch() {
        String gamePath = SDLActivity.getCurrentGamePath();
        if (gamePath == null || gamePath.isEmpty()) return;
        List<String> chars = scanSelectDefChars(gamePath);
        if (chars.size() < 2) {
            Toast.makeText(ctx, L("观战电视: select.def 有效角色不足 2 个"), Toast.LENGTH_SHORT).show();
            return;
        }
        String c1 = chars.get(rng.nextInt(chars.size()));
        String c2 = chars.get(rng.nextInt(chars.size()));
        if (chars.size() >= 2) {
            int guard = 0;
            while (c2.equals(c1) && guard++ < 12) c2 = chars.get(rng.nextInt(chars.size()));
        }
        try {
            JSONArray args = new JSONArray();
            args.put("-p1"); args.put(c1);
            args.put("-p2"); args.put(c2);
            args.put("-p1.ai"); args.put(String.valueOf(cfg.attractAiLevel));
            args.put("-p2.ai"); args.put(String.valueOf(cfg.attractAiLevel));
            args.put("-rounds"); args.put(String.valueOf(cfg.attractRounds));
            SharedPreferences dp = ctx.getSharedPreferences("IkemenDesktopPrefs", Context.MODE_PRIVATE);
            dp.edit().putString("shide_pending_args", args.toString()).commit();
            if (ctx instanceof SDLActivity) {
                String motif = SDLActivity.getActivePackMotif();
                ((SDLActivity) ctx).saveAndRestartWithPresetUri(gamePath, motif);
            }
        } catch (Exception e) {
            Log.w(TAG, "Attract launch failed: " + e.getMessage());
        }
    }

    private List<String> scanSelectDefChars(String gamePath) {
        List<String> out = new ArrayList<>();
        File sel = resolveSelectDefFile(gamePath);
        if (sel == null || !sel.exists()) return out;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(sel), StandardCharsets.UTF_8))) {
            String line;
            boolean inChars = false;
            while ((line = br.readLine()) != null) {
                int semi = line.indexOf(';');
                if (semi >= 0) line = line.substring(0, semi);
                String t = line.trim();
                if (t.isEmpty()) continue;
                if (t.startsWith("[")) {
                    inChars = t.equalsIgnoreCase("[Characters]");
                    continue;
                }
                if (!inChars) continue;
                String name = t.split(",")[0].trim();
                String low = name.toLowerCase(Locale.ROOT);
                if (!name.isEmpty() && !low.equals("randomselect") && !low.startsWith("empty") && !low.equals("blank")) {
                    out.add(name);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private File resolveSelectDefFile(String gamePath) {
        // 1. 优先检查当前整合包专属 Motif 指定的 select.def
        String motif = SDLActivity.getActivePackMotif();
        if (motif != null && !motif.trim().isEmpty()) {
            File motifFile = new File(gamePath, motif.trim().replace("\\", "/"));
            File motifDir = motifFile.getParentFile();
            if (motifFile.exists() && motifFile.isFile()) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(motifFile), StandardCharsets.UTF_8))) {
                    String line;
                    boolean inFiles = false;
                    while ((line = br.readLine()) != null) {
                        int semi = line.indexOf(';');
                        if (semi >= 0) line = line.substring(0, semi);
                        String t = line.trim();
                        if (t.isEmpty()) continue;
                        if (t.startsWith("[")) {
                            inFiles = t.equalsIgnoreCase("[Files]");
                            continue;
                        }
                        if (inFiles && t.toLowerCase(Locale.ROOT).startsWith("select") && t.contains("=")) {
                            String val = t.split("=", 2)[1].trim().replace("\\", "/").replace("\"", "");
                            if (!val.isEmpty()) {
                                File f1 = (motifDir != null) ? new File(motifDir, val) : null;
                                if (f1 != null && f1.exists()) return f1;
                                File f2 = new File(gamePath, val);
                                if (f2.exists()) return f2;
                                File f3 = new File(gamePath, "data/" + val);
                                if (f3.exists()) return f3;
                            }
                            break;
                        }
                    }
                } catch (Exception ignored) {}
            }
            if (motifDir != null) {
                File sibling = new File(motifDir, "select.def");
                if (sibling.exists()) return sibling;
            }
        }
        // 2. 常规回退
        File fData = new File(gamePath, "data/select.def");
        if (fData.exists()) return fData;
        File fSave = new File(gamePath, "save/select.def");
        if (fSave.exists()) return fSave;
        return null;
    }

    // =========================================================================
    // 极简装甲 Lua 探针自动注入与防呆自愈（删除/旧版自动重建）
    // =========================================================================

    private void ensureProbeIfNeeded() {
        ensureProbeIfNeeded(SDLActivity.getCurrentGamePath());
    }

    private void ensureProbeIfNeeded(String gamePath) {
        if (!cfg.hasAnyProbeEnabled() || gamePath == null || gamePath.isEmpty()) return;
        try {
            File modsDir = new File(gamePath, "external/mods");
            if (!modsDir.exists()) modsDir.mkdirs();
            File luaFile = new File(modsDir, "ikemen_droid_live.lua");
            String override = prefs.getString(KEY_PROBE_OVERRIDE, "");
            String script = (override != null && override.trim().length() > 40) ? override : buildDefaultProbeLua();
            boolean needWrite = !luaFile.exists() || luaFile.length() < 80;
            if (!needWrite) {
                try {
                    String cur = TelemetryBridge.readTextFile(luaFile);
                    if (!cur.equals(script)) needWrite = true;
                } catch (Throwable t) {
                    needWrite = true;
                }
            }
            if (needWrite) {
                try (FileOutputStream fos = new FileOutputStream(luaFile, false)) {
                    fos.write(script.getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "ensureProbe failed: " + e.getMessage());
        }
    }

    private static String buildDefaultProbeLua() {
        return ""
            + PROBE_VERSION_MARKER + "\n"
            + "-- ikemen_droid_live.lua (极简装甲只读探针, 全 pcall 保护 + 驼峰/小写双兼容 + 原子写盘)\n"
            + "local _t = 0\n"
            + "local function _esc(s)\n"
            + "  s = tostring(s or '')\n"
            + "  return s:gsub('\\\\', '\\\\\\\\'):gsub('\"', '\\\\\"'):gsub('[\\r\\n]', ' ')\n"
            + "end\n"
            + "local function _safeNum(fn, def)\n"
            + "  if type(fn) ~= 'function' then return def end\n"
            + "  local ok, v = pcall(fn)\n"
            + "  if ok and tonumber(v) ~= nil then return tonumber(v) end\n"
            + "  return def\n"
            + "end\n"
            + "local function _safeBoolNum(fn, def)\n"
            + "  if type(fn) ~= 'function' then return def end\n"
            + "  local ok, v = pcall(fn)\n"
            + "  if not ok or v == nil then return def end\n"
            + "  if type(v) == 'boolean' then return v and 1 or 0 end\n"
            + "  if tonumber(v) ~= nil then return tonumber(v) ~= 0 and 1 or 0 end\n"
            + "  return def\n"
            + "end\n"
            + "local function _safeStr(fn, def)\n"
            + "  if type(fn) ~= 'function' then return def end\n"
            + "  local ok, v = pcall(fn)\n"
            + "  if ok and v ~= nil then return tostring(v) end\n"
            + "  return def\n"
            + "end\n"
            + "local function _safeOptNum(key, def)\n"
            + "  if type(gameOption) ~= 'function' then return def end\n"
            + "  local ok, v = pcall(gameOption, key)\n"
            + "  if ok and tonumber(v) ~= nil then return tonumber(v) end\n"
            + "  return def\n"
            + "end\n"
            + "local function _dump()\n"
            + "  if type(player) ~= 'function' then return end\n"
            + "  local oldid = _safeNum(id, -1)\n"
            + "  local ps = {}\n"
            + "  local fnLifeMax = lifeMax or lifemax\n"
            + "  for pn = 1, 2 do\n"
            + "    local ok, exists = pcall(player, pn)\n"
            + "    if ok and exists then\n"
            + "      local n = _esc(_safeStr(name, 'P' .. pn))\n"
            + "      local l = math.floor(_safeNum(life, 1000))\n"
            + "      local m = math.floor(_safeNum(fnLifeMax, 1000))\n"
            + "      local pw = math.floor(_safeNum(power, 0))\n"
            + "      local a = _safeBoolNum(alive, 1)\n"
            + "      ps[#ps + 1] = string.format('{\"pn\":%d,\"n\":\"%s\",\"l\":%d,\"m\":%d,\"pw\":%d,\"a\":%d}', pn, n, l, m, pw, a)\n"
            + "    end\n"
            + "  end\n"
            + "  if oldid >= 0 and type(playerId) == 'function' then pcall(playerId, oldid) end\n"
            + "  local rs = (#ps > 0) and math.floor(_safeNum(roundState or roundstate, 0)) or 0\n"
            + "  local mo = (#ps > 0) and _safeBoolNum(matchOver or matchover, 0) or 0\n"
            + "  local gw = math.floor(_safeNum(gameWidth, 0))\n"
            + "  local gh = math.floor(_safeNum(gameHeight, 0))\n"
            + "  if gw <= 0 then gw = math.floor(_safeOptNum('Config.GameWidth', 0)) end\n"
            + "  if gh <= 0 then gh = math.floor(_safeOptNum('Config.GameHeight', 0)) end\n"
            + "  local js = string.format('{\"t\":%d,\"rs\":%d,\"mo\":%d,\"gw\":%d,\"gh\":%d,\"p\":[%s]}', _t, rs, mo, gw, gh, table.concat(ps, ','))\n"
            + "  local f = io.open('save/arena_live.tmp', 'w')\n"
            + "  if f then\n"
            + "    f:write(js); f:close()\n"
            + "    local rok = os.rename('save/arena_live.tmp', 'save/arena_live.json')\n"
            + "    if not rok then\n"
            + "      local f2 = io.open('save/arena_live.json', 'w')\n"
            + "      if f2 then f2:write(js); f2:close() end\n"
            + "    end\n"
            + "  else\n"
            + "    local f2 = io.open('save/arena_live.json', 'w')\n"
            + "    if f2 then f2:write(js); f2:close() end\n"
            + "  end\n"
            + "end\n"
            + "if hook and type(hook.add) == 'function' then\n"
            + "  hook.add('loop', 'ikemen_droid_live_loop', function()\n"
            + "    _t = _t + 1\n"
            + "    if _t % 6 == 0 then pcall(_dump) end\n"
            + "  end)\n"
            + "end\n";
    }

    // =========================================================================
    // 高级设置二级面板 UI (快捷预设 + 6 个独立模块 + 自定义 FPS + 词库/投稿)
    // =========================================================================

    public void showSettingsDialog() {
        ensureProbeIfNeeded();
        final Dialog dialog = new Dialog(ctx, android.R.style.Theme_DeviceDefault_Dialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final boolean[] committed = {false};

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(240, 14, 20, 32));
        bg.setCornerRadius(dpToPx(14f));
        bg.setStroke(3, Color.parseColor("#00E5FF"));
        root.setBackground(bg);

        // 标题栏
        TextView title = new TextView(ctx);
        title.setText(L("📺 赛场氛围与直播引擎 (横屏专用 · 纯本地零API)"));
        title.setTextColor(Color.WHITE);
        title.setTextSize(16f);
        title.setTypeface(null, Typeface.BOLD);
        int p = (int) dpToPx(12f);
        title.setPadding(p, p, p, p / 2);
        root.addView(title);

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(p, 0, p, p);

        // 快捷预设行
        body.addView(makeSectionLabel(L("⚡ 一键搭配预设（点击后仍可任意微调）")));
        HorizontalScrollView presetScroll = new HorizontalScrollView(ctx);
        presetScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout presetRow = new LinearLayout(ctx);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        Button p1 = makeMiniBtn("🎮 手打沉浸", "#1565C0");
        p1.setOnClickListener(v -> { committed[0] = true; cfg.applyPreset(0); applyConfigAndRefresh(dialog); });
        Button p2 = makeMiniBtn("🎙️ 纯整活解说", "#6A1B9A");
        p2.setOnClickListener(v -> { committed[0] = true; cfg.applyPreset(1); applyConfigAndRefresh(dialog); });
        Button p3 = makeMiniBtn("📺 完整直播间", "#C2185B");
        p3.setOnClickListener(v -> { committed[0] = true; cfg.applyPreset(2); applyConfigAndRefresh(dialog); });
        Button p4 = makeMiniBtn("🖥️ 挂机电竞台", "#2E7D32");
        p4.setOnClickListener(v -> { committed[0] = true; cfg.applyPreset(3); applyConfigAndRefresh(dialog); });
        presetRow.addView(p1); presetRow.addView(p2); presetRow.addView(p3); presetRow.addView(p4);
        presetScroll.addView(presetRow);
        body.addView(presetScroll);

        // 一键进入可视化对齐编辑
        Button visualBtn = new Button(ctx);
        visualBtn.setText(L("🎨 进入可视化对齐编辑器（直接在游戏画面上拖框/吸附/试灯）"));
        visualBtn.setTextColor(Color.WHITE);
        visualBtn.setBackgroundColor(Color.parseColor("#00838F"));
        visualBtn.setOnClickListener(v -> {
            committed[0] = true;
            cfg.save(prefs);
            applyRuntimeConfigChange();
            dialog.dismiss();
            enterVisualEditMode();
        });
        body.addView(visualBtn, makeMatchWrapMargins(0, 8, 0, 8));

        // 模块 1：物理边缘氛围灯
        body.addView(makeSectionLabel(L("1. ✨ 物理边缘氛围灯")));
        addSwitch(body, "开启物理边缘氛围灯", cfg.ambilightEnabled, b -> cfg.ambilightEnabled = b);
        addSwitch(body, "零脚本画面边缘实时取色（需 Android 8.0+，低版本自动回退状态联动）", cfg.ambilightSourceMode == 1, b -> cfg.ambilightSourceMode = b ? 1 : 0);
        addNumberInput(body, "氛围灯自定义渲染帧率 (FPS)", cfg.ambilightFps, val -> cfg.ambilightFps = Math.max(1, val));
        addNumberInput(body, "灯带边缘宽度 (dp)", cfg.ambilightEdgeWidthDp, val -> cfg.ambilightEdgeWidthDp = Math.max(4, Math.min(80, val)));
        addNumberInput(body, "灯带不透明度 (10~100)", cfg.ambilightAlpha, val -> cfg.ambilightAlpha = Math.max(10, Math.min(100, val)));
        addNumberInput(body, "丝血心跳触发血线 (%)", cfg.lowHpThresholdPercent, val -> cfg.lowHpThresholdPercent = Math.max(5, Math.min(50, val)));
        addSwitch(body, "丝血心跳红脉动", cfg.ambLowHpPulse, b -> cfg.ambLowHpPulse = b);
        addSwitch(body, "满气/爆气流光", cfg.ambFullPower, b -> cfg.ambFullPower = b);
        addSwitch(body, "高连击升温渐变", cfg.ambComboHeat, b -> cfg.ambComboHeat = b);
        addSwitch(body, "超杀冻结爆闪", cfg.ambSuperFlash, b -> cfg.ambSuperFlash = b);
        addSwitch(body, "KO 强闪 (开=亮白闪)", cfg.ambKoFlash, b -> cfg.ambKoFlash = b);
        addSwitch(body, "KO 改为黑闪反色", cfg.ambKoInvertBlack, b -> cfg.ambKoInvertBlack = b);

        // 模块 2：4D 触觉震动
        body.addView(makeSectionLabel(L("2. 📳 4D 触觉震动反馈")));
        addSwitch(body, "开启 4D 触觉震动", cfg.vib4dEnabled, b -> cfg.vib4dEnabled = b);
        addSwitch(body, "仅 P1 受击触发", cfg.vibOnlyP1, b -> cfg.vibOnlyP1 = b);
        addSwitch(body, "观战电视时自动静音震动", cfg.vibMuteInAttract, b -> cfg.vibMuteInAttract = b);
        addSwitch(body, "命中/受击分级震动", cfg.vibHit, b -> cfg.vibHit = b);
        addSwitch(body, "超杀蓄力渐强震", cfg.vibSuper, b -> cfg.vibSuper = b);
        addSwitch(body, "KO 终结长震", cfg.vibKo, b -> cfg.vibKo = b);
        addNumberInput(body, "震动强度 (0轻柔 / 1标准 / 2街机重拳)", cfg.vibStrength, val -> cfg.vibStrength = Math.max(0, Math.min(2, val)));
        addNumberInput(body, "防手麻最小间隔 (ms)", cfg.vibMinIntervalMs, val -> cfg.vibMinIntervalMs = Math.max(30, val));

        // 模块 3：实时弹幕 & 直播间壳层
        body.addView(makeSectionLabel(L("3. 💬 实时弹幕 & 直播间壳层")));
        addSwitch(body, "开启实时弹幕", cfg.danmakuEnabled, b -> cfg.danmakuEnabled = b);
        addSwitch(body, "竖版黑边聊天室模式 (关=顶部横飘)", cfg.danmakuLayoutMode == 1, b -> cfg.danmakuLayoutMode = b ? 1 : 0);
        addNumberInput(body, "弹幕自定义渲染帧率 (FPS)", cfg.danmakuFps, val -> cfg.danmakuFps = Math.max(1, val));
        addNumberInput(body, "弹幕字号 (sp)", cfg.danmakuTextSizeSp, val -> cfg.danmakuTextSizeSp = Math.max(8, Math.min(36, val)));
        addNumberInput(body, "弹幕不透明度 (10~100)", cfg.danmakuAlpha, val -> cfg.danmakuAlpha = Math.max(10, Math.min(100, val)));
        addNumberInput(body, "弹幕速度倍率 (1~10)", cfg.danmakuSpeed, val -> cfg.danmakuSpeed = Math.max(1, Math.min(10, val)));
        addNumberInput(body, "弹幕轨道行数 (2~8)", cfg.danmakuRows, val -> cfg.danmakuRows = Math.max(2, Math.min(8, val)));
        addNumberInput(body, "同屏上限条数", cfg.danmakuMaxCount, val -> cfg.danmakuMaxCount = Math.max(5, val));
        addNumberInput(body, "刷屏密度 (0佛系 / 1标准 / 2狂欢)", cfg.danmakuDensity, val -> cfg.danmakuDensity = Math.max(0, Math.min(2, val)));
        addSwitch(body, "显示直播间顶部人气标题", cfg.liveShowHeader, b -> cfg.liveShowHeader = b);
        addSwitch(body, "显示实时胜率对比条", cfg.liveShowWinBar, b -> cfg.liveShowWinBar = b);
        addSwitch(body, "显示高光虚拟打赏飘条", cfg.liveShowGift, b -> cfg.liveShowGift = b);
        addSwitch(body, "显示金色 MVP 置顶条", cfg.liveShowMvp, b -> cfg.liveShowMvp = b);

        // 模块 4：本地 TTS 解说
        body.addView(makeSectionLabel(L("4. 🔊 本地 Android TTS 实时解说")));
        addSwitch(body, "开启本地 TTS 语音解说", cfg.ttsEnabled, b -> cfg.ttsEnabled = b);
        addSwitch(body, "高光事件抢占打断普通播报 (防排队)", cfg.ttsPreemptHigh, b -> cfg.ttsPreemptHigh = b);
        addNumberInput(body, "解说冷却 CD (ms)", cfg.ttsCooldownMs, val -> cfg.ttsCooldownMs = Math.max(1000, val));
        addNumberInput(body, "语速百分比 (80~180)", Math.round(cfg.ttsRate * 100), val -> cfg.ttsRate = Math.max(0.8f, Math.min(1.8f, val / 100f)));
        addNumberInput(body, "播报密度 (0仅关键节点 / 1全程高频)", cfg.ttsDensity, val -> cfg.ttsDensity = Math.max(0, Math.min(1, val)));
        Button ttsTestBtn = makeMiniBtn("🔊 试听本地 TTS", "#00695C");
        ttsTestBtn.setOnClickListener(v -> feedback.speak("欢迎来到赛场直播间，双方选手已就绪！", true));
        body.addView(ttsTestBtn, makeMatchWrapMargins(0, 4, 0, 4));

        // 模块 5：本地 & 云端词库管理 + 安全投稿
        body.addView(makeSectionLabel(L("5. 📚 词库同步 & 安全投稿（DFA 敏感词过滤）")));
        LinearLayout dictRow = new LinearLayout(ctx);
        dictRow.setOrientation(LinearLayout.HORIZONTAL);
        Button syncBtn = makeMiniBtn("☁️ 同步云端词库", "#1976D2");
        syncBtn.setOnClickListener(v -> syncCloudDict());
        Button addWordBtn = makeMiniBtn("➕ 新增/投稿词条", "#E65100");
        addWordBtn.setOnClickListener(v -> showContributeDictDialog());
        Button clearWordBtn = makeMiniBtn("🧹 清空自定义", "#455A64");
        clearWordBtn.setOnClickListener(v -> { dictMgr.clearUserDict(); Toast.makeText(ctx, L("已清空自定义词库"), Toast.LENGTH_SHORT).show(); });
        dictRow.addView(syncBtn); dictRow.addView(addWordBtn); dictRow.addView(clearWordBtn);
        body.addView(dictRow);

        // 模块 6：挂机观战电视
        body.addView(makeSectionLabel(L("6. 📺 挂机观战电视 (Attract Mode)")));
        addSwitch(body, "开启挂机观战电视模式", cfg.attractEnabled, b -> cfg.attractEnabled = b);
        addSwitch(body, "底部电竞新闻滚动条", cfg.attractShowTicker, b -> cfg.attractShowTicker = b);
        addSwitch(body, "保持屏幕常亮", cfg.attractKeepScreenOn, b -> cfg.attractKeepScreenOn = b);
        addSwitch(body, "防烧屏微位移", cfg.attractAntiBurnIn, b -> cfg.attractAntiBurnIn = b);
        addSwitch(body, "防误触锁屏 (长按 2 秒退出)", cfg.attractLockExit, b -> cfg.attractLockExit = b);
        addNumberInput(body, "AI 难度 (1~8)", cfg.attractAiLevel, val -> cfg.attractAiLevel = Math.max(1, Math.min(8, val)));
        addNumberInput(body, "局数 (1~3)", cfg.attractRounds, val -> cfg.attractRounds = Math.max(1, Math.min(3, val)));
        addNumberInput(body, "场间切换延迟 (秒)", cfg.attractSwitchDelaySec, val -> cfg.attractSwitchDelaySec = Math.max(3, Math.min(30, val)));
        Button startAttractNowBtn = makeMiniBtn("▶️ 立即开始观战轮播", "#2E7D32");
        startAttractNowBtn.setOnClickListener(v -> {
            committed[0] = true;
            cfg.attractEnabled = true;
            cfg.save(prefs);
            applyRuntimeConfigChange();
            dialog.dismiss();
            launchNextAttractMatch();
        });
        body.addView(startAttractNowBtn, makeMatchWrapMargins(0, 6, 0, 4));

        // 底部保存关闭
        LinearLayout foot = new LinearLayout(ctx);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setPadding(0, (int) dpToPx(12f), 0, 0);
        Button saveBtn = makeMiniBtn("💾 保存并立即生效", "#2E7D32");
        saveBtn.setOnClickListener(v -> {
            committed[0] = true;
            cfg.save(prefs);
            applyRuntimeConfigChange();
            dialog.dismiss();
            Toast.makeText(ctx, L("赛场氛围配置已保存生效"), Toast.LENGTH_SHORT).show();
        });
        Button closeBtn = makeMiniBtn("关闭", "#546E7A");
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        foot.addView(saveBtn);
        foot.addView(closeBtn);
        body.addView(foot);

        dialog.setOnDismissListener(d -> {
            if (!committed[0]) {
                cfg.load(prefs);
            }
        });

        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            int sw = Math.max(ctx.getResources().getDisplayMetrics().widthPixels, ctx.getResources().getDisplayMetrics().heightPixels);
            int sh = Math.min(ctx.getResources().getDisplayMetrics().widthPixels, ctx.getResources().getDisplayMetrics().heightPixels);
            w.setLayout((int) (sw * 0.86f), (int) (sh * 0.88f));
        }
        dialog.show();
    }

    private void applyConfigAndRefresh(Dialog old) {
        cfg.save(prefs);
        applyRuntimeConfigChange();
        old.dismiss();
        showSettingsDialog();
    }

    private void applyRuntimeConfigChange() {
        ensureProbeIfNeeded();
        if (cfg.hasAnyProbeEnabled()) telemetry.start();
        else telemetry.stop();
        if (cfg.ttsEnabled) feedback.warmupTts();
        else feedback.stopTts();
        setClickable(isOverlayInterceptingTouch());
        syncLayerOrder();
        updateKeepScreenOnFlag();
        scheduleRenderIfNeeded();
        invalidate();
    }

    private void syncCloudDict() {
        Toast.makeText(ctx, L("正在同步云端词库..."), Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean ok = dictMgr.syncFromCloud(DEFAULT_DICT_RAW_URL, DEFAULT_DICT_MIRROR_URL, prefs);
            mainHandler.post(() -> {
                if (ok) ensureProbeIfNeeded();
                Toast.makeText(ctx,
                        ok ? L("✅ 云端词库同步成功！") : L("⚠️ 同步失败，已保留本地离线词库"),
                        Toast.LENGTH_LONG).show();
            });
        }, "ArenaDictSync").start();
    }

    private void showContributeDictDialog() {
        LinearLayout lay = new LinearLayout(ctx);
        lay.setOrientation(LinearLayout.VERTICAL);
        int p = (int) dpToPx(14f);
        lay.setPadding(p, p, p, p);

        final Spinner evtSpinner = new Spinner(ctx);
        final String[] evts = {"combo", "big_dmg", "low_hp", "full_power", "super", "ko_fast", "comeback", "perfect", "start", "idle"};
        evtSpinner.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, evts));
        lay.addView(evtSpinner);

        final EditText input = new EditText(ctx);
        input.setHint("输入词条，支持 {p1} {p2} {combo} {dmg}");
        lay.addView(input);

        new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L("➕ 添加本地词条 / 安全投稿到 GitHub"))
            .setView(lay)
            .setPositiveButton(L("加入本地"), (d, w) -> {
                String txt = input.getText().toString().trim();
                String bad = dictMgr.checkSensitive(txt);
                if (bad != null) {
                    Toast.makeText(ctx, "拦截: 含违规或广告内容 (" + bad + ")", Toast.LENGTH_LONG).show();
                    return;
                }
                dictMgr.addUserLine(evts[evtSpinner.getSelectedItemPosition()], txt);
                Toast.makeText(ctx, L("✅ 已加入我的自定义词库"), Toast.LENGTH_SHORT).show();
            })
            .setNeutralButton(L("投稿到云端"), (d, w) -> {
                String txt = input.getText().toString().trim();
                String evt = evts[evtSpinner.getSelectedItemPosition()];
                String bad = dictMgr.checkSensitive(txt);
                if (bad != null) {
                    Toast.makeText(ctx, "拦截: 未通过敏感词风控 (" + bad + ")", Toast.LENGTH_LONG).show();
                    return;
                }
                try {
                    String title = URLEncoder.encode("[词库投稿] " + evt, "UTF-8");
                    String body = URLEncoder.encode("{\"event\":\"" + evt + "\",\"text\":\"" + txt.replace("\"", "'") + "\"}", "UTF-8");
                    String url = DEFAULT_ISSUE_URL_BASE + "?title=" + title + "&body=" + body;
                    ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    Toast.makeText(ctx, L("无法打开浏览器投稿"), Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton(L("取消"), null)
            .show();
    }

    // UI 辅助函数
    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#7DF9FF"));
        tv.setTextSize(13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, (int) dpToPx(10f), 0, (int) dpToPx(4f));
        return tv;
    }

    private interface BoolCb { void onChange(boolean v); }
    private interface IntCb { void onChange(int v); }

    private void addSwitch(LinearLayout parent, String label, boolean checked, BoolCb cb) {
        CheckBox box = new CheckBox(ctx);
        box.setText(label);
        box.setTextColor(Color.WHITE);
        box.setTextSize(12.5f);
        box.setChecked(checked);
        box.setOnCheckedChangeListener((b, isChecked) -> cb.onChange(isChecked));
        parent.addView(box);
    }

    private void addNumberInput(LinearLayout parent, String label, int initial, IntCb cb) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#CFD8DC"));
        tv.setTextSize(12f);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final EditText et = new EditText(ctx);
        et.setText(String.valueOf(initial));
        et.setTextColor(Color.WHITE);
        et.setTextSize(12.5f);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setGravity(Gravity.CENTER);
        et.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                try { cb.onChange(Integer.parseInt(s.toString().trim())); } catch (Exception ignored) {}
            }
        });
        row.addView(et, new LinearLayout.LayoutParams((int) dpToPx(86f), ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(row);
    }

    private Button makeMiniBtn(String text, String hexColor) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(11f);
        b.setAllCaps(false);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(hexColor));
        g.setCornerRadius(dpToPx(8f));
        b.setBackground(g);
        int ph = (int) dpToPx(8f);
        int pv = (int) dpToPx(4f);
        b.setPadding(ph, pv, ph, pv);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins((int) dpToPx(3f), 0, (int) dpToPx(3f), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout.LayoutParams makeMatchWrapMargins(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins((int) dpToPx(l), (int) dpToPx(t), (int) dpToPx(r), (int) dpToPx(b));
        return lp;
    }

    private int getBatteryPercent() {
        try {
            Intent i = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i != null) {
                int lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (lv >= 0 && sc > 0) return Math.round(lv * 100f / sc);
            }
        } catch (Throwable ignored) {}
        return 100;
    }

    private float dpToPx(float dp) { return dp * getResources().getDisplayMetrics().density; }
    private float spToPx(float sp) { return sp * getResources().getDisplayMetrics().scaledDensity; }
    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    private static int blendColor(int c1, int c2, float ratio) {
        float t = clamp(ratio, 0f, 1f);
        float inv = 1f - t;
        int r = Math.round(Color.red(c1) * inv + Color.red(c2) * t);
        int g = Math.round(Color.green(c1) * inv + Color.green(c2) * t);
        int b = Math.round(Color.blue(c1) * inv + Color.blue(c2) * t);
        return Color.rgb(r, g, b);
    }

    // =========================================================================
    // 内部类 1: 配置中心（按画面比例分档保存归一化坐标）
    // =========================================================================

    public static class ArenaConfig {
        public static class LayoutBucket {
            public final RectF ambilightRect = new RectF(0f, 0f, 1f, 1f);
            public final RectF danmakuRect = new RectF(0.08f, 0.14f, 0.92f, 0.36f);
            public final RectF headerRect = new RectF(0.02f, 0.02f, 0.38f, 0.075f);
            public final RectF winBarRect = new RectF(0.35f, 0.09f, 0.65f, 0.125f);
            public final RectF tickerRect = new RectF(0f, 0.935f, 1f, 1f);

            JSONObject toJson() throws Exception {
                JSONObject o = new JSONObject();
                o.put("amb", rectToArr(ambilightRect));
                o.put("dm", rectToArr(danmakuRect));
                o.put("hdr", rectToArr(headerRect));
                o.put("win", rectToArr(winBarRect));
                o.put("tkr", rectToArr(tickerRect));
                return o;
            }
            void fromJson(JSONObject o) {
                if (o == null) return;
                arrToRect(o.optJSONArray("amb"), ambilightRect);
                arrToRect(o.optJSONArray("dm"), danmakuRect);
                arrToRect(o.optJSONArray("hdr"), headerRect);
                arrToRect(o.optJSONArray("win"), winBarRect);
                arrToRect(o.optJSONArray("tkr"), tickerRect);
            }
            private static JSONArray rectToArr(RectF r) throws Exception {
                return new JSONArray().put(r.left).put(r.top).put(r.right).put(r.bottom);
            }
            private static void arrToRect(JSONArray a, RectF dst) {
                if (a != null && a.length() == 4) {
                    dst.set((float) a.optDouble(0), (float) a.optDouble(1),
                            (float) a.optDouble(2), (float) a.optDouble(3));
                }
            }
        }

        // 模块 1: 氛围灯
        public boolean ambilightEnabled = false;
        public int ambilightSourceMode = 1; // 0=Lua状态, 1=零脚本屏幕边缘取色 (API < 26 自动回退 0)
        public int ambilightAlignMode = 0;  // 0=全屏, 1=主程序画面, 2=自由框选
        public int ambilightFps = 60;
        public int ambilightEdgeWidthDp = 16;
        public int ambilightAlpha = 75;
        public int p1Color = Color.parseColor("#00E5FF");
        public int p2Color = Color.parseColor("#FF2E63");
        public int lowHpThresholdPercent = 20;
        public boolean ambLowHpPulse = true;
        public boolean ambFullPower = true;
        public boolean ambComboHeat = true;
        public boolean ambSuperFlash = true;
        public boolean ambKoFlash = true;
        public boolean ambKoInvertBlack = false;

        // 模块 2: 4D 震动
        public boolean vib4dEnabled = false;
        public int vibStrength = 1;
        public boolean vibOnlyP1 = true;
        public boolean vibMuteInAttract = true;
        public boolean vibHit = true;
        public boolean vibSuper = true;
        public boolean vibKo = true;
        public int vibMinIntervalMs = 80;

        // 模块 3: 弹幕 & 直播间
        public boolean danmakuEnabled = false;
        public int danmakuLayoutMode = 0; // 0=顶部横飘, 1=黑边竖版聊天室
        public int danmakuFps = 60;
        public int danmakuTextSizeSp = 14;
        public int danmakuAlpha = 90;
        public int danmakuSpeed = 4;
        public int danmakuRows = 4;
        public int danmakuMaxCount = 24;
        public int danmakuDensity = 1;
        public boolean liveShowHeader = true;
        public boolean liveShowWinBar = true;
        public boolean liveShowGift = true;
        public boolean liveShowMvp = true;

        // 事件白名单
        public boolean evtStart = true, evtCombo = true, evtBigDmg = true, evtLowHp = true;
        public boolean evtFullPower = true, evtSuper = true, evtFastKo = true, evtComeback = true;
        public boolean evtPerfect = true, evtIdle = true;

        // 模块 4: 本地 TTS
        public boolean ttsEnabled = false;
        public boolean ttsPreemptHigh = true;
        public int ttsCooldownMs = 5000;
        public float ttsRate = 1.2f;
        public int ttsDensity = 0;
        public String ttsEnginePkg = "";

        // 模块 5: 词库风格
        public Set<String> enabledStyles = new HashSet<>();

        // 模块 6: 观战电视
        public boolean attractEnabled = false;
        public int attractAiLevel = 6;
        public int attractRounds = 2;
        public int attractSwitchDelaySec = 5;
        public boolean attractShowTicker = true;
        public boolean attractKeepScreenOn = true;
        public boolean attractAntiBurnIn = true;
        public boolean attractLockExit = true;

        // 两档画面比例记忆 (4:3 vs 16:9+)
        public final LayoutBucket bucket4x3 = new LayoutBucket();
        public final LayoutBucket bucket16x9 = new LayoutBucket();

        public ArenaConfig() {
            enabledStyles.add("电竞解说");
            enabledStyles.add("B站玩梗");
            enabledStyles.add("中二热血");
        }

        public LayoutBucket getActiveBucket(int logicW, int logicH) {
            if (logicW > 0 && logicH > 0) {
                float r = (float) logicW / logicH;
                if (r < 1.55f) return bucket4x3;
            }
            return bucket16x9;
        }

        public void fillPixelRect(RectF norm, int w, int h, RectF out) {
            out.set(norm.left * w, norm.top * h, norm.right * w, norm.bottom * h);
        }

        public boolean hasAnyVisualEnabled() {
            return ambilightEnabled || danmakuEnabled || attractEnabled;
        }

        public boolean hasAnyProbeEnabled() {
            boolean ambNeedsProbe = ambilightEnabled && (ambilightSourceMode == 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.O);
            return danmakuEnabled || ttsEnabled || vib4dEnabled || attractEnabled || ambNeedsProbe;
        }

        public int getEffectiveRenderFps(boolean editMode) {
            if (editMode) return Math.max(60, Math.max(ambilightFps, danmakuFps));
            int f = 1;
            if (ambilightEnabled) f = Math.max(f, ambilightFps);
            if (danmakuEnabled) f = Math.max(f, danmakuFps);
            if (attractEnabled) f = Math.max(f, 30);
            return Math.max(1, f);
        }

        public boolean isEventEnabled(String evt) {
            switch (evt) {
                case "start": return evtStart;
                case "combo": return evtCombo;
                case "big_dmg": return evtBigDmg;
                case "low_hp": return evtLowHp;
                case "full_power": return evtFullPower;
                case "super": return evtSuper;
                case "ko_fast":
                case "double_ko": return evtFastKo;
                case "comeback": return evtComeback;
                case "perfect": return evtPerfect;
                case "idle": return evtIdle;
                default: return true;
            }
        }

        public void applyPreset(int preset) {
            if (preset == 0) { // 手打沉浸
                ambilightEnabled = true; vib4dEnabled = true;
                danmakuEnabled = false; ttsEnabled = false; attractEnabled = false;
            } else if (preset == 1) { // 纯整活解说
                ambilightEnabled = false; vib4dEnabled = false;
                danmakuEnabled = true; liveShowHeader = false; liveShowWinBar = false;
                ttsEnabled = true; attractEnabled = false;
            } else if (preset == 2) { // 完整直播间
                ambilightEnabled = true; vib4dEnabled = true;
                danmakuEnabled = true; liveShowHeader = true; liveShowWinBar = true;
                liveShowGift = true; liveShowMvp = true;
                ttsEnabled = true; attractEnabled = false;
            } else if (preset == 3) { // 挂机电竞台
                ambilightEnabled = true; vib4dEnabled = false;
                danmakuEnabled = true; liveShowHeader = true; liveShowWinBar = true;
                liveShowGift = true; liveShowMvp = true;
                ttsEnabled = true; attractEnabled = true;
            }
        }

        public void save(SharedPreferences p) {
            try {
                JSONObject o = new JSONObject();
                o.put("ambOn", ambilightEnabled); o.put("ambSrc", ambilightSourceMode);
                o.put("ambAlign", ambilightAlignMode); o.put("ambFps", ambilightFps);
                o.put("ambW", ambilightEdgeWidthDp); o.put("ambA", ambilightAlpha);
                o.put("p1c", p1Color); o.put("p2c", p2Color); o.put("lowThr", lowHpThresholdPercent);
                o.put("ambLow", ambLowHpPulse); o.put("ambPow", ambFullPower);
                o.put("ambCmb", ambComboHeat); o.put("ambSup", ambSuperFlash);
                o.put("ambKo", ambKoFlash); o.put("ambKoInv", ambKoInvertBlack);

                o.put("vibOn", vib4dEnabled); o.put("vibStr", vibStrength);
                o.put("vibP1", vibOnlyP1); o.put("vibMuteAt", vibMuteInAttract);
                o.put("vibHit", vibHit); o.put("vibSup", vibSuper); o.put("vibKo", vibKo);
                o.put("vibInt", vibMinIntervalMs);

                o.put("dmOn", danmakuEnabled); o.put("dmMode", danmakuLayoutMode);
                o.put("dmFps", danmakuFps); o.put("dmSz", danmakuTextSizeSp);
                o.put("dmA", danmakuAlpha); o.put("dmSpd", danmakuSpeed);
                o.put("dmRows", danmakuRows); o.put("dmMax", danmakuMaxCount);
                o.put("dmDen", danmakuDensity);
                o.put("lvHdr", liveShowHeader); o.put("lvWin", liveShowWinBar);
                o.put("lvGft", liveShowGift); o.put("lvMvp", liveShowMvp);

                o.put("ttsOn", ttsEnabled); o.put("ttsPre", ttsPreemptHigh);
                o.put("ttsCd", ttsCooldownMs); o.put("ttsRate", ttsRate);
                o.put("ttsDen", ttsDensity); o.put("ttsPkg", ttsEnginePkg);

                o.put("atOn", attractEnabled); o.put("atAi", attractAiLevel);
                o.put("atRnd", attractRounds); o.put("atDly", attractSwitchDelaySec);
                o.put("atTkr", attractShowTicker); o.put("atKeep", attractKeepScreenOn);
                o.put("atBurn", attractAntiBurnIn); o.put("atLock", attractLockExit);

                o.put("b43", bucket4x3.toJson());
                o.put("b169", bucket16x9.toJson());
                p.edit().putString(KEY_CONFIG, o.toString()).apply();
            } catch (Exception ignored) {}
        }

        public void load(SharedPreferences p) {
            String raw = p.getString(KEY_CONFIG, "");
            if (raw == null || raw.isEmpty()) return;
            try {
                JSONObject o = new JSONObject(raw);
                ambilightEnabled = o.optBoolean("ambOn", false);
                ambilightSourceMode = o.optInt("ambSrc", 1);
                ambilightAlignMode = o.optInt("ambAlign", 0);
                ambilightFps = Math.max(1, o.optInt("ambFps", 60));
                ambilightEdgeWidthDp = o.optInt("ambW", 16);
                ambilightAlpha = o.optInt("ambA", 75);
                p1Color = o.optInt("p1c", p1Color);
                p2Color = o.optInt("p2c", p2Color);
                lowHpThresholdPercent = o.optInt("lowThr", 20);
                ambLowHpPulse = o.optBoolean("ambLow", true);
                ambFullPower = o.optBoolean("ambPow", true);
                ambComboHeat = o.optBoolean("ambCmb", true);
                ambSuperFlash = o.optBoolean("ambSup", true);
                ambKoFlash = o.optBoolean("ambKo", true);
                ambKoInvertBlack = o.optBoolean("ambKoInv", false);

                vib4dEnabled = o.optBoolean("vibOn", false);
                vibStrength = o.optInt("vibStr", 1);
                vibOnlyP1 = o.optBoolean("vibP1", true);
                vibMuteInAttract = o.optBoolean("vibMuteAt", true);
                vibHit = o.optBoolean("vibHit", true);
                vibSuper = o.optBoolean("vibSup", true);
                vibKo = o.optBoolean("vibKo", true);
                vibMinIntervalMs = o.optInt("vibInt", 80);

                danmakuEnabled = o.optBoolean("dmOn", false);
                danmakuLayoutMode = o.optInt("dmMode", 0);
                danmakuFps = Math.max(1, o.optInt("dmFps", 60));
                danmakuTextSizeSp = o.optInt("dmSz", 14);
                danmakuAlpha = o.optInt("dmA", 90);
                danmakuSpeed = o.optInt("dmSpd", 4);
                danmakuRows = o.optInt("dmRows", 4);
                danmakuMaxCount = o.optInt("dmMax", 24);
                danmakuDensity = o.optInt("dmDen", 1);
                liveShowHeader = o.optBoolean("lvHdr", true);
                liveShowWinBar = o.optBoolean("lvWin", true);
                liveShowGift = o.optBoolean("lvGft", true);
                liveShowMvp = o.optBoolean("lvMvp", true);

                ttsEnabled = o.optBoolean("ttsOn", false);
                ttsPreemptHigh = o.optBoolean("ttsPre", true);
                ttsCooldownMs = o.optInt("ttsCd", 5000);
                ttsRate = (float) o.optDouble("ttsRate", 1.2);
                ttsDensity = o.optInt("ttsDen", 0);
                ttsEnginePkg = o.optString("ttsPkg", "");

                attractEnabled = o.optBoolean("atOn", false);
                attractAiLevel = o.optInt("atAi", 6);
                attractRounds = o.optInt("atRnd", 2);
                attractSwitchDelaySec = o.optInt("atDly", 5);
                attractShowTicker = o.optBoolean("atTkr", true);
                attractKeepScreenOn = o.optBoolean("atKeep", true);
                attractAntiBurnIn = o.optBoolean("atBurn", true);
                attractLockExit = o.optBoolean("atLock", true);

                bucket4x3.fromJson(o.optJSONObject("b43"));
                bucket16x9.fromJson(o.optJSONObject("b169"));
            } catch (Exception ignored) {}
        }
    }

    // =========================================================================
    // 内部类 2: 战局探针轮询器 (后台守护线程，含每 3 秒防呆自愈看门狗)
    // =========================================================================

    private static class TelemetryBridge {
        private final ArenaLiveEngineView owner;
        private volatile boolean running = false;
        private Thread worker;
        private int lastTick = -1;
        private long lastProbeWatchAt = 0L;

        TelemetryBridge(ArenaLiveEngineView owner) { this.owner = owner; }

        synchronized void start() {
            if (running) return;
            running = true;
            worker = new Thread(() -> {
                while (running) {
                    try {
                        String gp = SDLActivity.getCurrentGamePath();
                        if (gp != null && !gp.isEmpty()) {
                            long now = SystemClock.uptimeMillis();
                            if (now - lastProbeWatchAt >= 3000L) {
                                lastProbeWatchAt = now;
                                File probe = new File(gp, PROBE_FILE_REL);
                                if (!probe.exists() || probe.length() < 80) {
                                    owner.ensureProbeIfNeeded(gp);
                                }
                            }
                            File f = new File(gp, TELEMETRY_FILE_REL);
                            if (f.exists() && f.length() > 4 && f.length() < 8192) {
                                String raw = readTextFile(f);
                                JSONObject obj = new JSONObject(raw);
                                int tick = obj.optInt("t", -1);
                                if (tick != lastTick) {
                                    lastTick = tick;
                                    owner.mainHandler.post(() -> owner.onTelemetryFrame(obj));
                                }
                            }
                        }
                        Thread.sleep(60L);
                    } catch (InterruptedException e) {
                        break;
                    } catch (Throwable ignored) {
                        try { Thread.sleep(150L); } catch (InterruptedException ignored2) { break; }
                    }
                }
            }, "ArenaTelemetryPoller");
            worker.setDaemon(true);
            worker.start();
        }

        synchronized void stop() {
            running = false;
            if (worker != null) {
                worker.interrupt();
                worker = null;
            }
        }

        static String readTextFile(File f) throws Exception {
            try (FileInputStream fis = new FileInputStream(f);
                 InputStreamReader r = new InputStreamReader(fis, StandardCharsets.UTF_8)) {
                char[] buf = new char[2048];
                StringBuilder sb = new StringBuilder();
                int n;
                while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
                return sb.toString();
            }
        }
    }

    // =========================================================================
    // 内部类 3: 4D 触觉震动 + 本地 Android TTS 控制器
    // =========================================================================

    private static class FeedbackController {
        private final Context ctx;
        private final ArenaConfig cfg;
        private final Handler uiHandler;
        private Vibrator vibrator;
        private HandlerThread vibThread;
        private Handler vibHandler;
        private long lastVibAt = 0L;

        private TextToSpeech tts;
        private volatile boolean ttsReady = false;
        private volatile String pendingSpeech = null;
        private volatile boolean pendingHighPriority = false;
        private boolean missingLangWarned = false;
        private long lastSpeakAt = 0L;

        FeedbackController(Context ctx, ArenaConfig cfg, Handler uiHandler) {
            this.ctx = ctx;
            this.cfg = cfg;
            this.uiHandler = uiHandler;
        }

        private synchronized void ensureVib() {
            if (vibrator == null) vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibHandler == null) {
                vibThread = new HandlerThread("ArenaVib4D");
                vibThread.start();
                vibHandler = new Handler(vibThread.getLooper());
            }
        }

        void vibrateHit(float dmgRatio) {
            long now = SystemClock.uptimeMillis();
            if (now - lastVibAt < cfg.vibMinIntervalMs) return;
            lastVibAt = now;
            int mult = cfg.vibStrength == 2 ? 1 : (cfg.vibStrength == 0 ? -1 : 0);
            long ms = Math.max(12L, Math.min(90L, Math.round(18 + dmgRatio * 120) + mult * 10L));
            int amp = Math.max(40, Math.min(255, Math.round(90 + dmgRatio * 350) + mult * 40));
            doOneShot(ms, amp);
        }

        void vibrateSuper() {
            ensureVib();
            if (vibrator == null || !vibrator.hasVibrator() || vibHandler == null) return;
            vibHandler.post(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(VibrationEffect.createWaveform(
                                new long[]{0, 40, 30, 70, 20, 120},
                                new int[]{0, 90, 0, 170, 0, 255}, -1));
                    } else {
                        vibrator.vibrate(new long[]{0, 40, 30, 70, 20, 120}, -1);
                    }
                } catch (Throwable ignored) {}
            });
        }

        void vibrateKo() {
            doOneShot(cfg.vibStrength == 2 ? 320L : (cfg.vibStrength == 0 ? 150L : 220L), 255);
        }

        private void doOneShot(long ms, int amp) {
            ensureVib();
            if (vibrator == null || !vibrator.hasVibrator() || vibHandler == null) return;
            vibHandler.post(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(VibrationEffect.createOneShot(ms, amp));
                    } else {
                        vibrator.vibrate(ms);
                    }
                } catch (Throwable ignored) {}
            });
        }

        void warmupTts() {
            if (tts != null) return;
            try {
                TextToSpeech.OnInitListener listener = status -> {
                    if (status == TextToSpeech.SUCCESS && tts != null) {
                        try {
                            int res = tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
                            ttsReady = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED);
                            if (ttsReady) {
                                String toSpeak = pendingSpeech;
                                boolean hi = pendingHighPriority;
                                pendingSpeech = null;
                                if (toSpeak != null && !toSpeak.isEmpty()) {
                                    speak(toSpeak, hi);
                                }
                            } else if (!missingLangWarned) {
                                missingLangWarned = true;
                                pendingSpeech = null;
                                uiHandler.post(() -> Toast.makeText(ctx,
                                        L("本地 TTS 缺少中文语音包，请在系统设置-文字转语音中安装/切换中文引擎"),
                                        Toast.LENGTH_LONG).show());
                            }
                        } catch (Throwable t) {
                            ttsReady = false;
                        }
                    } else if (!missingLangWarned) {
                        missingLangWarned = true;
                        pendingSpeech = null;
                        uiHandler.post(() -> Toast.makeText(ctx,
                                L("系统本地 TTS 引擎初始化失败，请检查系统文字转语音设置"),
                                Toast.LENGTH_LONG).show());
                    }
                };
                if (cfg.ttsEnginePkg != null && !cfg.ttsEnginePkg.isEmpty()) {
                    tts = new TextToSpeech(ctx, listener, cfg.ttsEnginePkg);
                } else {
                    tts = new TextToSpeech(ctx, listener);
                }
            } catch (Throwable t) {
                ttsReady = false;
            }
        }

        void speak(String text, boolean highPriority) {
            if (text == null || text.isEmpty()) return;
            if (!ttsReady || tts == null) {
                pendingSpeech = text;
                pendingHighPriority = highPriority;
                missingLangWarned = false;
                warmupTts();
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (!highPriority && now - lastSpeakAt < cfg.ttsCooldownMs) return;
            lastSpeakAt = now;
            try {
                tts.setSpeechRate(cfg.ttsRate);
                int mode = (highPriority && cfg.ttsPreemptHigh) ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    tts.speak(text, mode, null, "arena_" + now);
                } else {
                    tts.speak(text, mode, null);
                }
            } catch (Throwable ignored) {}
        }

        void stopTts() {
            pendingSpeech = null;
            try { if (tts != null) tts.stop(); } catch (Throwable ignored) {}
        }

        synchronized void release() {
            pendingSpeech = null;
            try {
                if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
            } catch (Throwable ignored) {}
            ttsReady = false;
            if (vibThread != null) {
                try { vibThread.quitSafely(); } catch (Throwable ignored) {}
                vibThread = null;
                vibHandler = null;
            }
        }
    }

    // =========================================================================
    // 内部类 4: 本地 & GitHub 云端词库 + DFA 前缀树敏感词过滤（全线程安全）
    // =========================================================================

    private static class DictManager {
        private final Object lock = new Object();
        private final SharedPreferences prefs;
        private final Map<String, List<String>> builtin = new HashMap<>();
        private final Map<String, List<String>> cloud = new HashMap<>();
        private final Map<String, List<String>> user = new HashMap<>();
        private final Random rng = new Random();
        private final TrieNode dfaRoot = new TrieNode();
        private static final Pattern AD_PATTERN = Pattern.compile(
                "(https?://|www\\.|[a-zA-Z0-9-]+\\.(com|cn|net|org|top|vip)|微信|加v|vx|qq群?[:：]?\\d{5,}|\\d{8,})",
                Pattern.CASE_INSENSITIVE);

        // Base64 混淆的基础风控词表
        private static final String[] OBF_WORDS = {
                "5pS/5rK7", "5rOV6L2u5Yqf", "6LWM5Y2a", "5p2A5q+S", "6Imy5oOF", "5oKm5o6p", "5ouM5aW4"
        };

        private static class TrieNode {
            Map<Character, TrieNode> next = new HashMap<>();
            boolean end = false;
        }

        DictManager(SharedPreferences prefs) {
            this.prefs = prefs;
            initBuiltin();
            initDfa();
            synchronized (lock) {
                loadJsonIntoMap(prefs.getString(KEY_CLOUD_DICT, ""), cloud);
                loadJsonIntoMap(prefs.getString(KEY_USER_DICT, ""), user);
            }
        }

        private void initBuiltin() {
            putBuiltin("start", "{p1} 登场，对阵 {p2}！", "前排瓜子板凳备好！", "这把谁赢我押十包辣条");
            putBuiltin("combo", "哇！{combo} 连击！根本停不下来！", "66666 {combo} Hit！", "手速爆炸，屏幕都要搓冒烟了");
            putBuiltin("big_dmg", "一发 {dmg} 伤害！血条直接蒸发！", "核爆打击！裁判呢？", "这伤害是认真的吗？");
            putBuiltin("low_hp", "{p1} 丝血危险了！能不能翻盘？", "就差一下，稳住啊！", "心脏骤停的瞬间");
            putBuiltin("full_power", "{p1} 满气了！对面小心大招！", "终极奥义准备就绪！", "警告：高能反应");
            putBuiltin("super", "来了来了！超必杀技！", "全屏特效拉满！", "这帧数居然扛住了！");
            putBuiltin("ko_fast", "光速 KO！这把太快了！", "十秒结束战斗，下一个！", "帅爆了直接带走！");
            putBuiltin("comeback", "惊天丝血大翻盘！全场起立！", "这就是格斗游戏的魅力！", "逆风翻盘，封神之战！");
            putBuiltin("perfect", "完胜 Perfect！一滴血没掉！", "零封对手，降维打击！", "纯纯的实力碾压");
            putBuiltin("double_ko", "双双倒下！Double KO！", "世纪同归于尽！", "名场面打卡");
            putBuiltin("idle", "走位很细腻，都在找破绽", "这波立回有点东西", "主播多放点大招啊", "有没有懂哥说说谁稳？");
        }

        private void putBuiltin(String key, String... lines) {
            List<String> list = new ArrayList<>();
            Collections.addAll(list, lines);
            builtin.put(key, list);
        }

        private void initDfa() {
            for (String b64 : OBF_WORDS) {
                try {
                    String word = new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
                    insertWord(word);
                } catch (Throwable ignored) {}
            }
        }

        private void insertWord(String w) {
            if (w == null || w.isEmpty()) return;
            TrieNode cur = dfaRoot;
            for (int i = 0; i < w.length(); i++) {
                char c = w.charAt(i);
                TrieNode nxt = cur.next.get(c);
                if (nxt == null) {
                    nxt = new TrieNode();
                    cur.next.put(c, nxt);
                }
                cur = nxt;
            }
            cur.end = true;
        }

        String checkSensitive(String text) {
            if (text == null || text.trim().isEmpty()) return "内容为空";
            if (AD_PATTERN.matcher(text).find()) return "含网址或联系方式";
            String norm = normalize(text);
            for (int i = 0; i < norm.length(); i++) {
                TrieNode cur = dfaRoot;
                for (int j = i; j < norm.length(); j++) {
                    cur = cur.next.get(norm.charAt(j));
                    if (cur == null) break;
                    if (cur.end) return "命中敏感词";
                }
            }
            return null;
        }

        private static String normalize(String s) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c >= 0xFF01 && c <= 0xFF5E) c = (char) (c - 0xFEE0);
                if (Character.isWhitespace(c) || c == '\u200B' || c == '\u200C' || c == '\u200D'
                        || c == '*' || c == '_' || c == '-' || c == '.') continue;
                sb.append(Character.toLowerCase(c));
            }
            return sb.toString();
        }

        String pickLine(String evt, Set<String> styles, String p1, String p2, int combo, int dmg, String extra) {
            List<String> pool = new ArrayList<>();
            synchronized (lock) {
                List<String> u = user.get(evt);
                if (u != null) pool.addAll(u);
                List<String> c = cloud.get(evt);
                if (c != null) pool.addAll(c);
                List<String> b = builtin.get(evt);
                if (b != null) pool.addAll(b);
            }
            if (pool.isEmpty()) return null;
            String raw = pool.get(rng.nextInt(pool.size()));
            return raw.replace("{p1}", p1 != null ? p1 : "P1")
                    .replace("{p2}", p2 != null ? p2 : "P2")
                    .replace("{combo}", String.valueOf(combo))
                    .replace("{dmg}", String.valueOf(dmg))
                    .replace("{extra}", extra != null ? extra : "");
        }

        void addUserLine(String evt, String line) {
            synchronized (lock) {
                List<String> list = user.get(evt);
                if (list == null) {
                    list = new ArrayList<>();
                    user.put(evt, list);
                }
                list.add(line);
                saveMapToPrefs(KEY_USER_DICT, user);
            }
        }

        void clearUserDict() {
            synchronized (lock) {
                user.clear();
                prefs.edit().remove(KEY_USER_DICT).apply();
            }
        }

        boolean syncFromCloud(String primaryUrl, String mirrorUrl, SharedPreferences p) {
            String body = httpGet(primaryUrl);
            if (body == null || body.isEmpty()) body = httpGet(mirrorUrl);
            if (body == null || body.isEmpty()) return false;
            try {
                JSONObject o = new JSONObject(body);
                if (o.has("probe_lua_override")) {
                    p.edit().putString(KEY_PROBE_OVERRIDE, o.optString("probe_lua_override", "")).apply();
                }
                Map<String, List<String>> parsed = new HashMap<>();
                JSONObject dict = o.has("events") ? o.optJSONObject("events") : o;
                if (dict != null) {
                    Iterator<String> keys = dict.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        JSONArray arr = dict.optJSONArray(k);
                        if (arr == null) continue;
                        List<String> safe = new ArrayList<>();
                        for (int i = 0; i < arr.length(); i++) {
                            String s = arr.optString(i, "").trim();
                            if (!s.isEmpty() && checkSensitive(s) == null) safe.add(s);
                        }
                        if (!safe.isEmpty()) parsed.put(k, safe);
                    }
                }
                if (parsed.isEmpty()) return false;
                synchronized (lock) {
                    cloud.clear();
                    cloud.putAll(parsed);
                    saveMapToPrefs(KEY_CLOUD_DICT, cloud);
                }
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        private void saveMapToPrefs(String key, Map<String, List<String>> map) {
            try {
                JSONObject o = new JSONObject();
                for (Map.Entry<String, List<String>> e : map.entrySet()) {
                    JSONArray a = new JSONArray();
                    for (String s : e.getValue()) a.put(s);
                    o.put(e.getKey(), a);
                }
                prefs.edit().putString(key, o.toString()).apply();
            } catch (Exception ignored) {}
        }

        private void loadJsonIntoMap(String raw, Map<String, List<String>> dst) {
            dst.clear();
            if (raw == null || raw.isEmpty()) return;
            try {
                JSONObject o = new JSONObject(raw);
                Iterator<String> keys = o.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    JSONArray a = o.optJSONArray(k);
                    if (a == null) continue;
                    List<String> list = new ArrayList<>();
                    for (int i = 0; i < a.length(); i++) list.add(a.optString(i, ""));
                    if (!list.isEmpty()) dst.put(k, list);
                }
            } catch (Exception ignored) {}
        }

        private static String httpGet(String urlStr) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(8000);
                conn.setRequestMethod("GET");
                if (conn.getResponseCode() != 200) return null;
                try (InputStream is = conn.getInputStream();
                     BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    return sb.toString();
                }
            } catch (Throwable t) {
                return null;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
    }
}