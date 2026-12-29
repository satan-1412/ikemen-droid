package org.libsdl.app;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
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
import android.media.AudioAttributes;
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
import android.speech.tts.Voice;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * ArenaLiveEngineView — 单文件赛场氛围与直播引擎 (v3 真实数据 + 防重叠弹幕 + 全独立色彩开关 + 零重启无限观战版)
 * 放置位置: app/src/main/java/org/libsdl/app/ArenaLiveEngineView.java
 * (与 DynamicGamepadView.java / SDLActivity.java 同目录)
 *
 * 兼容性: Android 5.0 (API 21) ~ 最新安卓，32位/64位全兼容，横屏专用
 *
 * 核心特性:
 * 1. 物理边缘氛围灯：零脚本屏幕取色 + 受击变色 + 丝血心跳 + 满气流光 + 连击升温 + 超杀/KO 闪光，全部独立开关与自定义配色
 * 2. 4D 分级触觉震动：兼容 Android 5~7 时长分级 & Android 8+ 振幅波形
 * 3. 防重叠轨道弹幕 & 真实战局 HUD：仅战斗内显示（主菜单自动隐藏清屏）、真实模式/回合/血量/连击数据（零虚构数据）
 * 4. 本地 Android TTS 实时解说：零 AI / 零 API / 扩充高光关键节点 / 异步预热自动续播
 * 5. 400+ 条内置词库（10 倍扩充 + 近期防重复抽取）& GitHub 云端同步 + DFA 敏感词过滤
 * 6. 零重启无限观战轮播：通过官方主菜单 hook 触发内置 main.f_randomtest 完整局 AI 轮战，按 ESC 随时退出，绝不锁死按键
 * 7. 可视化对齐编辑器：仅编辑时临时置顶，日常永远位于虚拟手柄与「高级设置」按钮下方
 * 8. 极简装甲只读 Lua 探针 v3 (external/mods/ikemen_droid_live.lua，自动防呆重建 + 原子写盘)
 */
public class ArenaLiveEngineView extends View {

    private static final String TAG = "ArenaLiveEngine";
    private static final String PREFS_NAME = "IkemenArenaLive_V1";
    private static final String KEY_CONFIG = "arena_cfg_json";
    private static final String KEY_CLOUD_DICT = "arena_cloud_dict_json";
    private static final String KEY_USER_DICT = "arena_user_dict_json";
    private static final String KEY_EDITED_DICT = "arena_edited_dict_json";
    private static final String KEY_PROBE_OVERRIDE = "arena_probe_lua_override";
    private static final String KEY_ATTRACT_STATS = "arena_attract_stats_json";
    private static final String PROBE_FILE_REL = "external/mods/ikemen_droid_live.lua";
    private static final String PROBE_VERSION_MARKER = "-- arena_probe_v4";
    private static final String[] EVENT_KEYS = {
            "start", "combo", "big_dmg", "low_hp", "full_power",
            "super", "ko_fast", "comeback", "perfect", "double_ko", "idle"
    };
    private static final String TELEMETRY_FILE_REL = "save/arena_live.json";
    private static final String CMD_FILE_REL = "save/arena_cmd.txt";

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

    // 视图与层级管理（日常永远处于 mLayout 虚拟手柄与高级设置按钮之下，仅可视化编辑时临时置顶）
    private ViewGroup hostRoot;
    private View anchorAboveSurface;
    private boolean isEditMode = false;
    private View editPanelBar = null;
    private boolean isEditPanelCollapsed = false;
    private int selectedEditTarget = EDIT_AMBILIGHT;
    private static final int EDIT_AMBILIGHT = 0;
    private static final int EDIT_DANMAKU = 1;
    private static final int EDIT_HEADER = 2;
    private static final int EDIT_WINBAR = 3;
    private static final int EDIT_TICKER = 4;

    // 拖拽状态
    private int dragMode = -1; // 0=move, 1=left, 2=top, 3=right, 4=bottom
    private float dragStartX, dragStartY;
    private final RectF dragOrigNorm = new RectF();

    // 渲染画笔与复用对象（避免 onDraw 频繁 GC）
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

    // 真实战局状态（严格来自探针实时心跳，绝不虚构）
    private String p1Name = "P1", p2Name = "P2";
    private int p1Life = 1000, p1LifeMax = 1000, p2Life = 1000, p2LifeMax = 1000;
    private int p1Power = 0, p1PowerMax = 3000, p2Power = 0, p2PowerMax = 3000;
    private int p1Alive = 1, p2Alive = 1;
    private int roundState = 0;
    private int roundNo = 1;
    private String rawGameMode = "";
    private int gameLogicW = 0, gameLogicH = 0;
    private int currentCombo = 0;
    private int lastAnnouncedCombo = 0;
    private int lastHitDmg = 0;
    private long lastHitAt = 0L;
    private long roundStartAt = 0L;
    private boolean matchFinishedHandled = false;
    private boolean matchStreakRecorded = false;
    private String lastRoundWinner = "";
    private String lastRoundLoser = "";
    private boolean lastRoundDraw = false;
    private long lastRoundDurSec = 1L;
    private boolean p1LowTriggered = false, p2LowTriggered = false;
    private boolean p1FullPowTriggered = false, p2FullPowTriggered = false;
    private boolean p1WasLowInRound = false, p2WasLowInRound = false;
    private long lastIdleChatAt = 0L;

    // 战斗心跳活性检测（区分真实战斗中 vs 主菜单/选人）
    private long lastTelemetryAt = 0L;
    private boolean inMenuReported = true;
    private boolean wasInActiveFight = false;

    // 氛围灯动画与受击变色状态
    private long hitFlashP1Until = 0L;
    private long hitFlashP2Until = 0L;
    private long hitFlashAllUntil = 0L;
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

    // 弹幕 & 战局播报状态
    private static class DanmakuItem {
        String text;
        int color;
        float x;
        float width;
        int row;
        float speedPxPerSec;
        long birthAt;
        boolean highlight;
    }
    private final List<DanmakuItem> activeDanmaku = new ArrayList<>();
    private final List<String> chatRoomLines = new ArrayList<>();
    private String giftBannerText = "";
    private long giftBannerUntil = 0L;
    private String pinnedMvpText = "";
    private long pinnedMvpUntil = 0L;

    // 观战电视状态与电量/时钟缓存
    private int winStreakCount = 0;
    private String winStreakChar = "";
    private String lastMatchReport = L("等待首场对决...");
    private float tickerOffset = 0f;
    private float lastTickerWidth = 0f;
    private int cachedBatteryPct = 100;
    private String cachedClockStr = "00:00";
    private long lastStatusCacheAt = 0L;
    private long lastRenderTickMs = 0L;
    private boolean renderLoopScheduled = false;
    private boolean isPaused = false;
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

        // 绝不拦截日常游玩与观战时的按键/高级设置点击
        setClickable(false);
        setFocusable(false);
        instance = this;
    }

    /**
     * 供 SDLActivity.dispatchTouchEvent 查询：仅可视化拖框编辑模式时临时独占触摸，其余一切场景永不拦截
     */
    public boolean isOverlayInterceptingTouch() {
        return isEditMode;
    }

    private boolean isEffectivePixelCopyMode() {
        return cfg.ambilightSourceMode == 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O;
    }

    private boolean isInActiveFight(long now) {
        return !inMenuReported && lastTelemetryAt > 0L && (now - lastTelemetryAt <= 1500L) && roundState >= 1;
    }

    public void attachToRoot(ViewGroup root, View layerAbove) {
        this.hostRoot = root;
        this.anchorAboveSurface = layerAbove;
        setClickable(false);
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
            if (isEditMode) {
                bringToFront();
                if (editPanelBar != null) editPanelBar.bringToFront();
            } else {
                // 始终保持位于 mSurface 之上、mLayout (虚拟手柄与高级设置按钮) 之下，永不挡按键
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
        setClickable(isEditMode);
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
        telemetry.stop();
        feedback.stopTts();
    }

    public void onHostDestroy() {
        isPaused = true;
        renderLoopScheduled = false;
        mainHandler.removeCallbacks(renderTick);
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
        if (!(ctx instanceof android.app.Activity)) return;
        android.app.Activity act = (android.app.Activity) ctx;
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
            lastMatchReport = o.optString("rep", L("等待首场对决..."));
        } catch (Exception ignored) {}
    }

    private void saveAttractStats() {
        try {
            JSONObject o = new JSONObject();
            o.put("cnt", winStreakCount);
            o.put("chr", winStreakChar);
            o.put("rep", lastMatchReport);
            prefs.edit().putString(KEY_ATTRACT_STATS, o.toString()).apply();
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

    /**
     * 自动识别当前语言补丁的目标语言代码：
     * 1. 若未加载补丁或为空，默认简体中文 ("zh")；
     * 2. 优先读取补丁 JSON 中的 "_lang" / "_locale" / "lang" / "locale" 字段；
     * 3. 否则抽样检测补丁译文文字特征，自动识别 ja / ko / ru / zh-TW / pt / es / en。
     */
    static String detectActiveLangCode() {
        try {
            JSONObject pack = DynamicGamepadView.languagePack;
            if (pack == null || pack.length() == 0) return "zh";

            String[] metaKeys = {"_lang", "_locale", "lang", "locale"};
            for (int i = 0; i < metaKeys.length; i++) {
                String explicit = pack.optString(metaKeys[i], "").trim();
                if (!explicit.isEmpty()) {
                    return normalizeLangCode(explicit);
                }
            }

            int jaKana = 0, koHangul = 0, ruCyrillic = 0, cjkCount = 0, latinCount = 0;
            int tradHits = 0, simpHits = 0;
            int ptHits = 0, esHits = 0;
            int sampled = 0;
            Iterator<String> it = pack.keys();
            while (it.hasNext() && sampled < 48) {
                String k = it.next();
                if (k == null || k.startsWith("_")) continue;
                String v = pack.optString(k, "").trim();
                if (v.isEmpty() || v.equals(k)) continue;
                sampled++;
                String low = v.toLowerCase(Locale.ROOT);
                if (low.contains("configurações") || low.contains("salvar") || low.contains("botão")
                        || low.contains("idioma") || low.contains("opacidade") || low.contains("batalha")) ptHits += 2;
                if (low.contains("configuración") || low.contains("guardar") || low.contains("pantalla")
                        || low.contains("cancelar") || low.contains("combate") || low.contains("velocidad")) esHits += 2;
                for (int i = 0; i < v.length(); i++) {
                    char c = v.charAt(i);
                    if ((c >= 0x3040 && c <= 0x30FF) || (c >= 0x31F0 && c <= 0x31FF)) jaKana++;
                    else if (c >= 0xAC00 && c <= 0xD7AF) koHangul++;
                    else if (c >= 0x0400 && c <= 0x04FF) ruCyrillic++;
                    else if (c >= 0x4E00 && c <= 0x9FFF) {
                        cjkCount++;
                        if ("體設開關戰彈語圖檔輸鍵畫連勝氣血頻點閃線條".indexOf(c) >= 0) tradHits++;
                        if ("体设开关战弹语图档输键画连胜气血频点闪线条".indexOf(c) >= 0) simpHits++;
                    } else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
                        latinCount++;
                    } else if (c == 'ã' || c == 'õ' || c == 'ç' || c == 'ê' || c == 'â') {
                        ptHits++;
                    } else if (c == 'ñ' || c == '¿' || c == '¡') {
                        esHits += 2;
                    }
                }
            }
            if (sampled == 0) return "zh";
            if (jaKana >= 3) return "ja";
            if (koHangul >= 3) return "ko";
            if (ruCyrillic >= 3) return "ru";
            if (cjkCount > latinCount) {
                return (tradHits > simpHits) ? "zh-TW" : "zh";
            }
            if (ptHits > esHits && ptHits >= 2) return "pt";
            if (esHits > ptHits && esHits >= 2) return "es";
            return "en";
        } catch (Throwable ignored) {
            return "zh";
        }
    }

    private static String normalizeLangCode(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (s.startsWith("zh-tw") || s.startsWith("zh-hk") || s.startsWith("zh-mo") || s.contains("hant")) return "zh-TW";
        if (s.startsWith("zh")) return "zh";
        if (s.startsWith("ja") || s.startsWith("jp")) return "ja";
        if (s.startsWith("ko") || s.startsWith("kr")) return "ko";
        if (s.startsWith("es")) return "es";
        if (s.startsWith("pt")) return "pt";
        if (s.startsWith("ru")) return "ru";
        if (s.startsWith("en")) return "en";
        return "en";
    }

    static Locale resolveTtsLocale(String langCode) {
        if ("zh".equals(langCode)) return Locale.SIMPLIFIED_CHINESE;
        if ("zh-TW".equals(langCode)) return Locale.TRADITIONAL_CHINESE;
        if ("ja".equals(langCode)) return Locale.JAPANESE;
        if ("ko".equals(langCode)) return Locale.KOREAN;
        if ("es".equals(langCode)) return new Locale("es", "ES");
        if ("pt".equals(langCode)) return new Locale("pt", "BR");
        if ("ru".equals(langCode)) return new Locale("ru", "RU");
        return Locale.US;
    }

    // =========================================================================
    // 动画与状态更新
    // =========================================================================

    private void updateAnimations(long now, float dtSec) {
        boolean inFight = isInActiveFight(now);
        // 退出战斗回到主菜单时自动清屏，杜绝残余弹幕滞留
        if (wasInActiveFight && !inFight && !isEditMode) {
            activeDanmaku.clear();
            chatRoomLines.clear();
            giftBannerUntil = 0L;
            pinnedMvpUntil = 0L;
            currentCombo = 0;
            lastAnnouncedCombo = 0;
        }
        wasInActiveFight = inFight;

        // 1. 零脚本屏幕边缘取色（Android 8.0+，每 150ms 异步采样）
        if (cfg.ambilightEnabled && isEffectivePixelCopyMode() && now - lastColorSampleAt >= 150L) {
            lastColorSampleAt = now;
            requestEdgeColorSample();
        }

        // 2. 更新弹幕位置
        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW > 0 && viewH > 0 && !activeDanmaku.isEmpty()) {
            cfg.fillPixelRect(cfg.getActiveBucket(gameLogicW, gameLogicH).danmakuRect, viewW, viewH, tmpDmBox);
            Iterator<DanmakuItem> it = activeDanmaku.iterator();
            while (it.hasNext()) {
                DanmakuItem d = it.next();
                d.x -= d.speedPxPerSec * dtSec;
                if (d.x + d.width < tmpDmBox.left - 40f || now - d.birthAt > 22000L) {
                    it.remove();
                }
            }
        }

        // 3. 冷场闲聊弹幕（仅真实开打中 roundState == 2 且在战斗内）
        if (inFight && cfg.danmakuEnabled && cfg.evtIdle && roundState == 2 && now - lastIdleChatAt > 9000L) {
            lastIdleChatAt = now;
            emitEvent("idle", null, false);
        }

        // 4. 观战电视滚动条位移 + 电量/时钟缓存刷新（每 15 秒更新一次，零每帧 Binder IPC）
        if ((cfg.attractEnabled && cfg.attractShowTicker) || (isEditMode && selectedEditTarget == EDIT_TICKER)) {
            tickerOffset += 70f * dtSec;
            if (lastTickerWidth > 1f) {
                tickerOffset %= lastTickerWidth;
            } else if (tickerOffset > 100000f) {
                tickerOffset = 0f;
            }
            if (now - lastStatusCacheAt >= 15000L || lastStatusCacheAt == 0L) {
                lastStatusCacheAt = now;
                cachedBatteryPct = getBatteryPercent();
                cachedClockStr = clockFmt.format(new Date());
            }
        }
    }

    private void requestEdgeColorSample() {
        if (colorSampleInFlight || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        SurfaceView sv = MugenCoreEngine.KeyBridge.getActiveSurfaceView();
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
        boolean inFight = isInActiveFight(now);
        ArenaConfig.LayoutBucket bucket = cfg.getActiveBucket(gameLogicW, gameLogicH);

        // 防烧屏微位移（仅观战电视开启且非编辑态时）
        float driftX = 0f, driftY = 0f;
        if (cfg.attractEnabled && cfg.attractAntiBurnIn && !isEditMode) {
            driftX = (float) Math.sin(now / 15000.0) * 3f;
            driftY = (float) Math.cos(now / 19000.0) * 2f;
        }

        // 1. 物理边缘氛围灯（屏幕取色可全局生效，纯战局配色仅战斗内或编辑态生效）
        if (cfg.ambilightEnabled || isEditMode) {
            if (isEffectivePixelCopyMode() || inFight || isEditMode) {
                drawAmbilight(canvas, w, h, now, bucket, inFight);
            }
        }

        canvas.save();
        canvas.translate(driftX, driftY);

        // 2. 实时弹幕 & 真实战局信息栏（严格仅在战斗内显示，或可视化编辑态预览）
        if ((cfg.danmakuEnabled && inFight) || isEditMode) {
            cfg.fillPixelRect(bucket.danmakuRect, w, h, tmpDmBox);
            if (cfg.danmakuLayoutMode == 1) {
                drawVerticalChatRoom(canvas, tmpDmBox);
            } else {
                drawHorizontalDanmaku(canvas, tmpDmBox);
            }
            if (cfg.liveShowHeader) {
                cfg.fillPixelRect(bucket.headerRect, w, h, tmpHdrBox);
                drawLiveHeader(canvas, tmpHdrBox);
            }
            if (cfg.liveShowWinBar) {
                cfg.fillPixelRect(bucket.winBarRect, w, h, tmpWinBox);
                drawHpBalanceBar(canvas, tmpWinBox);
            }
            if (cfg.liveShowGift && now < giftBannerUntil && !giftBannerText.isEmpty()) {
                drawGiftBanner(canvas, w, h);
            }
            if (cfg.liveShowMvp && now < pinnedMvpUntil && !pinnedMvpText.isEmpty()) {
                drawPinnedMvp(canvas, w, h);
            }
        }

        // 3. 观战电视底部滚动条（仅战斗内或编辑选中新闻条时显示）
        if ((cfg.attractEnabled && cfg.attractShowTicker && inFight) || (isEditMode && selectedEditTarget == EDIT_TICKER)) {
            cfg.fillPixelRect(bucket.tickerRect, w, h, tmpTkrBox);
            drawAttractTicker(canvas, tmpTkrBox);
        }

        canvas.restore();

        // 4. 可视化对齐编辑框
        if (isEditMode) {
            drawEditGuides(canvas, w, h, bucket);
        }
    }

    private void drawAmbilight(Canvas canvas, int w, int h, long now, ArenaConfig.LayoutBucket bucket, boolean inFight) {
        cfg.fillPixelRect(bucket.ambilightRect, w, h, tmpAmbBox);
        RectF box = tmpAmbBox;
        float bw = Math.max(2f, dpToPx(cfg.ambilightEdgeWidthDp));
        int baseAlpha = Math.max(0, Math.min(255, Math.round(255f * (cfg.ambilightAlpha / 100f))));

        boolean usePixelCopy = isEffectivePixelCopyMode();
        boolean hasVisibleEffect = false;
        int leftC, rightC, topC, bottomC;

        if (usePixelCopy) {
            leftC = sampledLeftColor;
            rightC = sampledRightColor;
            topC = sampledTopColor;
            bottomC = sampledBottomColor;
            hasVisibleEffect = true;
        } else if (cfg.ambBaseP1P2Color || isEditMode) {
            leftC = cfg.p1Color;
            rightC = cfg.p2Color;
            topC = blendColor(leftC, rightC, 0.5f);
            bottomC = blendColor(rightC, leftC, 0.5f);
            hasVisibleEffect = true;
        } else {
            leftC = rightC = topC = bottomC = Color.TRANSPARENT;
            baseAlpha = 0;
        }

        // 战局状态变色叠加（每一项均由各自独立开关控制）
        boolean allowStateColors = (inFight || isEditMode) && (!usePixelCopy || cfg.ambStateOverlayOnPixelCopy || isEditMode);
        if (allowStateColors) {
            // 高连击升温渐变
            if (cfg.ambComboHeat && currentCombo >= 5) {
                float heat = Math.min(1f, (currentCombo - 4) / 20f);
                int hot = Color.rgb(255, (int) (180 * (1f - heat) + 40 * heat), 0);
                leftC = hasVisibleEffect ? blendColor(leftC, hot, heat * 0.75f) : hot;
                rightC = hasVisibleEffect ? blendColor(rightC, hot, heat * 0.75f) : hot;
                topC = hasVisibleEffect ? blendColor(topC, hot, heat * 0.85f) : hot;
                bottomC = hasVisibleEffect ? blendColor(bottomC, hot, heat * 0.65f) : hot;
                if (!hasVisibleEffect) baseAlpha = Math.round(255f * (cfg.ambilightAlpha / 100f) * Math.max(0.45f, heat));
                hasVisibleEffect = true;
            }
            // 满气/爆气流光
            if (cfg.ambFullPower && ((p1PowerMax > 0 && p1Power >= p1PowerMax) || (p2PowerMax > 0 && p2Power >= p2PowerMax))) {
                float wave = 0.5f + 0.5f * (float) Math.sin(now / 180.0);
                int powCol = cfg.fullPowerColor;
                if (p1PowerMax > 0 && p1Power >= p1PowerMax) {
                    leftC = hasVisibleEffect ? blendColor(leftC, powCol, 0.55f * wave + 0.25f) : powCol;
                }
                if (p2PowerMax > 0 && p2Power >= p2PowerMax) {
                    rightC = hasVisibleEffect ? blendColor(rightC, powCol, 0.55f * wave + 0.25f) : powCol;
                }
                if (!hasVisibleEffect) {
                    topC = bottomC = powCol;
                    baseAlpha = Math.round(255f * (cfg.ambilightAlpha / 100f) * (0.5f + 0.5f * wave));
                }
                hasVisibleEffect = true;
            }
            // 丝血心跳红脉动
            if (cfg.ambLowHpPulse) {
                float p1Ratio = p1LifeMax > 0 ? (float) p1Life / p1LifeMax : 1f;
                float p2Ratio = p2LifeMax > 0 ? (float) p2Life / p2LifeMax : 1f;
                float thr = cfg.lowHpThresholdPercent / 100f;
                boolean low = (p1Alive > 0 && p1Ratio <= thr) || (p2Alive > 0 && p2Ratio <= thr);
                if (low) {
                    float minR = Math.min(p1Ratio, p2Ratio);
                    double period = Math.max(120.0, 420.0 * (minR / Math.max(0.05f, thr)));
                    float pulse = 0.35f + 0.65f * Math.abs((float) Math.sin(now / period * Math.PI));
                    int lowC = cfg.lowHpColor;
                    leftC = hasVisibleEffect ? blendColor(leftC, lowC, pulse * 0.9f) : lowC;
                    rightC = hasVisibleEffect ? blendColor(rightC, lowC, pulse * 0.9f) : lowC;
                    topC = hasVisibleEffect ? blendColor(topC, lowC, pulse * 0.9f) : lowC;
                    bottomC = hasVisibleEffect ? blendColor(bottomC, lowC, pulse * 0.9f) : lowC;
                    int targetA = Math.round(255f * (cfg.ambilightAlpha / 100f));
                    baseAlpha = Math.min(255, Math.round(Math.max(baseAlpha, targetA) * (0.65f + 0.35f * pulse)));
                    hasVisibleEffect = true;
                }
            }
            // 受击瞬间变色闪烁（按受击侧分边闪，大伤害全框闪）
            if (cfg.ambHitFlash) {
                boolean p1Hit = now < hitFlashP1Until;
                boolean p2Hit = now < hitFlashP2Until;
                boolean allHit = now < hitFlashAllUntil;
                if (p1Hit || p2Hit || allHit) {
                    int hc = cfg.hitFlashColor;
                    if (allHit) {
                        float t = clamp((hitFlashAllUntil - now) / 320f, 0f, 1f);
                        leftC = hasVisibleEffect ? blendColor(leftC, hc, t * 0.95f) : hc;
                        rightC = hasVisibleEffect ? blendColor(rightC, hc, t * 0.95f) : hc;
                        topC = hasVisibleEffect ? blendColor(topC, hc, t * 0.95f) : hc;
                        bottomC = hasVisibleEffect ? blendColor(bottomC, hc, t * 0.95f) : hc;
                        baseAlpha = Math.max(baseAlpha, Math.round(240 * t));
                    } else {
                        if (p1Hit) {
                            float t = clamp((hitFlashP1Until - now) / 240f, 0f, 1f);
                            leftC = hasVisibleEffect ? blendColor(leftC, hc, t * 0.9f) : hc;
                            topC = hasVisibleEffect ? blendColor(topC, hc, t * 0.45f) : hc;
                            baseAlpha = Math.max(baseAlpha, Math.round(220 * t));
                        }
                        if (p2Hit) {
                            float t = clamp((hitFlashP2Until - now) / 240f, 0f, 1f);
                            rightC = hasVisibleEffect ? blendColor(rightC, hc, t * 0.9f) : hc;
                            bottomC = hasVisibleEffect ? blendColor(bottomC, hc, t * 0.45f) : hc;
                            baseAlpha = Math.max(baseAlpha, Math.round(220 * t));
                        }
                    }
                    hasVisibleEffect = true;
                }
            }
        }

        // 超杀冻结爆闪
        if (cfg.ambSuperFlash && now < superFlashUntil) {
            float t = clamp((superFlashUntil - now) / 480f, 0f, 1f);
            int flash = Color.rgb(220, 245, 255);
            leftC = hasVisibleEffect ? blendColor(leftC, flash, t) : flash;
            rightC = hasVisibleEffect ? blendColor(rightC, flash, t) : flash;
            topC = hasVisibleEffect ? blendColor(topC, flash, t) : flash;
            bottomC = hasVisibleEffect ? blendColor(bottomC, flash, t) : flash;
            baseAlpha = Math.max(baseAlpha, Math.round(255 * t));
            hasVisibleEffect = true;
        }
        // KO 强闪/黑闪
        if (cfg.ambKoFlash && now < koFlashUntil) {
            float t = clamp((koFlashUntil - now) / 700f, 0f, 1f);
            int koCol = koInvertMode ? Color.BLACK : Color.WHITE;
            leftC = hasVisibleEffect ? blendColor(leftC, koCol, t) : koCol;
            rightC = hasVisibleEffect ? blendColor(rightC, koCol, t) : koCol;
            topC = hasVisibleEffect ? blendColor(topC, koCol, t) : koCol;
            bottomC = hasVisibleEffect ? blendColor(bottomC, koCol, t) : koCol;
            baseAlpha = Math.max(baseAlpha, Math.round(255 * t));
            hasVisibleEffect = true;
        }

        if (!hasVisibleEffect || baseAlpha <= 0) return;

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
                tmpRect.set(d.x - 10, y - textSize * 0.9f, d.x + d.width + 10, y + textSize * 0.25f);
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

    /**
     * 真实战局标题栏：只显示引擎探针返回的真实游戏模式、真实回合数与真实双方角色名（零虚构人气/联机数据）
     */
    private void drawLiveHeader(Canvas canvas, RectF box) {
        pFill.setShader(null);
        pFill.setColor(Color.argb(165, 10, 14, 24));
        canvas.drawRoundRect(box, 16f, 16f, pFill);
        pStroke.setColor(Color.argb(130, 0, 229, 255));
        pStroke.setStrokeWidth(2f);
        canvas.drawRoundRect(box, 16f, 16f, pStroke);

        boolean isNet = rawGameMode != null && rawGameMode.toLowerCase(Locale.ROOT).startsWith("netplay");
        float dotR = Math.max(5f, box.height() * 0.16f);
        pFill.setColor(isNet ? Color.parseColor("#00E676") : Color.parseColor("#FF2E63"));
        canvas.drawCircle(box.left + dotR * 2.2f, box.centerY(), dotR, pFill);

        canvas.save();
        canvas.clipRect(box);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(Math.max(15f, box.height() * 0.42f));
        pText.setColor(Color.WHITE);
        String modeLabel = formatRealGameMode(rawGameMode);
        String comboSuffix = currentCombo >= 2 ? ("  |  " + currentCombo + " Hit") : "";
        String txt = modeLabel + " · R" + Math.max(1, roundNo) + "  |  " + p1Name + " VS " + p2Name + comboSuffix;
        canvas.drawText(txt, box.left + dotR * 4.2f, box.centerY() + pText.getTextSize() * 0.34f, pText);
        canvas.restore();
    }

    private static String formatRealGameMode(String mode) {
        if (mode == null || mode.trim().isEmpty()) return L("对局中");
        String m = mode.trim().toLowerCase(Locale.ROOT);
        if (m.equals("randomtest")) return L("无限轮战");
        if (m.equals("watch")) return L("观战模式");
        if (m.equals("demo")) return L("演示模式");
        if (m.equals("arcade")) return L("街机模式");
        if (m.equals("versus") || m.equals("versuscoop")) return L("本地VS");
        if (m.equals("training")) return L("练习模式");
        if (m.equals("survival") || m.equals("survivalcoop")) return L("生存模式");
        if (m.equals("timeattack")) return L("限时挑战");
        if (m.equals("bossrush")) return L("Boss战");
        if (m.startsWith("netplay")) return L("联机对战");
        return mode;
    }

    /**
     * 真实血量优势条：展示双方实时真实剩余血量百分比（不做虚构胜率猜测）
     */
    private void drawHpBalanceBar(Canvas canvas, RectF box) {
        float p1Pct = p1LifeMax > 0 ? clamp((float) p1Life / p1LifeMax, 0f, 1f) : 1f;
        float p2Pct = p2LifeMax > 0 ? clamp((float) p2Life / p2LifeMax, 0f, 1f) : 1f;
        float sum = p1Pct + p2Pct;
        float p1Share = sum > 0.001f ? clamp(p1Pct / sum, 0.06f, 0.94f) : 0.5f;
        float splitX = box.left + box.width() * p1Share;

        pFill.setShader(null);
        pFill.setColor(Color.argb(200, Color.red(cfg.p1Color), Color.green(cfg.p1Color), Color.blue(cfg.p1Color)));
        canvas.drawRoundRect(box.left, box.top, splitX, box.bottom, 8f, 8f, pFill);
        pFill.setColor(Color.argb(200, Color.red(cfg.p2Color), Color.green(cfg.p2Color), Color.blue(cfg.p2Color)));
        canvas.drawRoundRect(splitX, box.top, box.right, box.bottom, 8f, 8f, pFill);

        pText.setTextSize(Math.max(13f, box.height() * 0.56f));
        pText.setColor(Color.WHITE);
        pText.setShadowLayer(2f, 1f, 1f, Color.BLACK);
        pText.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("HP " + Math.round(p1Pct * 100) + "%", box.left + 8f, box.centerY() + pText.getTextSize() * 0.34f, pText);
        pText.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("HP " + Math.round(p2Pct * 100) + "%", box.right - 8f, box.centerY() + pText.getTextSize() * 0.34f, pText);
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

        String streak = winStreakCount > 0 ? (L("连胜王: ") + winStreakChar + " (" + winStreakCount + L("连胜)")) : L("连胜王: 虚位以待");
        String msg = L("📺 观战电视") + "  |  " + streak + "  |  " + L("上场战报: ") + lastMatchReport
                + "  |  " + cachedClockStr + "  " + L("电量") + cachedBatteryPct + "%   •   ";

        canvas.save();
        canvas.clipRect(box);
        pText.setTextAlign(Paint.Align.LEFT);
        pText.setTextSize(Math.max(16f, box.height() * 0.52f));
        pText.setColor(Color.parseColor("#E2F8FF"));
        float tw = Math.max(1f, pText.measureText(msg));
        lastTickerWidth = tw;
        float offset = tickerOffset % tw;
        if (offset < 0f) offset += tw;
        float curX = box.left - offset;
        float y = box.centerY() + pText.getTextSize() * 0.35f;
        int guard = 0;
        while (curX < box.right + 4f && guard++ < 16) {
            canvas.drawText(msg, curX, y, pText);
            curX += tw;
        }
        canvas.restore();
    }

    private void drawEditGuides(Canvas canvas, int w, int h, ArenaConfig.LayoutBucket b) {
        pFill.setShader(null);
        pFill.setColor(Color.argb(55, 0, 0, 0));
        canvas.drawRect(0, 0, w, h, pFill);

        cfg.fillPixelRect(b.ambilightRect, w, h, tmpEditBox);
        drawOneGuide(canvas, tmpEditBox, L("✨ 氛围灯框体"), Color.parseColor("#00E5FF"), selectedEditTarget == EDIT_AMBILIGHT);
        cfg.fillPixelRect(b.danmakuRect, w, h, tmpEditBox);
        drawOneGuide(canvas, tmpEditBox, L("💬 弹幕/聊天区"), Color.parseColor("#FFEB3B"), selectedEditTarget == EDIT_DANMAKU);
        cfg.fillPixelRect(b.headerRect, w, h, tmpEditBox);
        drawOneGuide(canvas, tmpEditBox, L("📺 战局标题栏"), Color.parseColor("#FF4081"), selectedEditTarget == EDIT_HEADER);
        cfg.fillPixelRect(b.winBarRect, w, h, tmpEditBox);
        drawOneGuide(canvas, tmpEditBox, L("⚖️ 血量对比条"), Color.parseColor("#4CAF50"), selectedEditTarget == EDIT_WINBAR);
        cfg.fillPixelRect(b.tickerRect, w, h, tmpEditBox);
        drawOneGuide(canvas, tmpEditBox, L("📰 观战新闻条"), Color.parseColor("#FF9800"), selectedEditTarget == EDIT_TICKER);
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
    // 可视化对齐编辑器 (仅编辑态置顶，退出立即退回按键下方)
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
        setClickable(false);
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

        HorizontalScrollView hsv1 = new HorizontalScrollView(ctx);
        hsv1.setHorizontalScrollBarEnabled(false);
        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        String[] targets = {L("氛围灯"), L("弹幕区"), L("标题栏"), L("血量条"), L("新闻条")};
        for (int i = 0; i < targets.length; i++) {
            final int idx = i;
            Button b = makeMiniBtn(targets[i], selectedEditTarget == idx ? "#0288D1" : "#37474F");
            b.setOnClickListener(v -> { selectedEditTarget = idx; showEditControlBar(); invalidate(); });
            row1.addView(b);
        }
        Button collapseBtn = makeMiniBtn(isEditPanelCollapsed ? L("展开") : L("收起"), "#607D8B");
        collapseBtn.setOnClickListener(v -> { isEditPanelCollapsed = !isEditPanelCollapsed; showEditControlBar(); });
        row1.addView(collapseBtn);
        Button doneBtn = makeMiniBtn(L("✓ 保存退出"), "#2E7D32");
        doneBtn.setOnClickListener(v -> exitVisualEditMode());
        row1.addView(doneBtn);
        hsv1.addView(row1);
        bar.addView(hsv1);

        if (!isEditPanelCollapsed) {
            HorizontalScrollView hsv2 = new HorizontalScrollView(ctx);
            hsv2.setHorizontalScrollBarEnabled(false);
            LinearLayout row2 = new LinearLayout(ctx);
            row2.setOrientation(LinearLayout.HORIZONTAL);
            row2.setPadding(0, (int) dpToPx(6f), 0, 0);

            Button snapFull = makeMiniBtn(L("📱 吸手机全屏"), "#455A64");
            snapFull.setOnClickListener(v -> applySnapMode(0));
            row2.addView(snapFull);

            Button snapGame = makeMiniBtn(L("🖥️ 吸游戏边缘"), "#455A64");
            snapGame.setOnClickListener(v -> applySnapMode(1));
            row2.addView(snapGame);

            Button testHit = makeMiniBtn(L("💢 试受击"), "#E65100");
            testHit.setOnClickListener(v -> {
                hitFlashAllUntil = SystemClock.uptimeMillis() + 320L;
                invalidate();
            });
            row2.addView(testHit);

            Button testLow = makeMiniBtn(L("🩸 丝血"), "#C62828");
            testLow.setOnClickListener(v -> {
                p1LowTriggered = !p1LowTriggered;
                p1Alive = 1;
                p1Life = p1LowTriggered ? Math.max(1, p1LifeMax / 8) : p1LifeMax;
                invalidate();
            });
            row2.addView(testLow);

            Button testPow = makeMiniBtn(L("⚡ 满气"), "#F9A825");
            testPow.setOnClickListener(v -> {
                p1Power = (p1Power >= p1PowerMax) ? 0 : p1PowerMax;
                invalidate();
            });
            row2.addView(testPow);

            Button testSuper = makeMiniBtn(L("💥 超杀"), "#6A1B9A");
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

            Button testDm = makeMiniBtn(L("💬 试弹幕"), "#00838F");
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

    private String getEditTargetLabel(int target) {
        switch (target) {
            case EDIT_DANMAKU: return L("弹幕区");
            case EDIT_HEADER: return L("标题栏");
            case EDIT_WINBAR: return L("血量条");
            case EDIT_TICKER: return L("新闻条");
            default: return L("氛围灯");
        }
    }

    private void applySnapMode(int mode) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        ArenaConfig.LayoutBucket bucket = cfg.getActiveBucket(gameLogicW, gameLogicH);
        RectF target = getNormRectForTarget(bucket, selectedEditTarget);

        float snapL = 0f, snapT = 0f, snapR = 1f, snapB = 1f;
        if (mode != 0) {
            float gameAspect = (gameLogicW > 0 && gameLogicH > 0) ? (float) gameLogicW / gameLogicH : (4f / 3f);
            float screenAspect = (float) w / h;
            if (screenAspect > gameAspect) {
                float fracW = gameAspect / screenAspect;
                float margin = (1f - fracW) / 2f;
                snapL = margin;
                snapR = 1f - margin;
            } else {
                float fracH = screenAspect / gameAspect;
                float margin = (1f - fracH) / 2f;
                snapT = margin;
                snapB = 1f - margin;
            }
        }

        if (selectedEditTarget == EDIT_AMBILIGHT) {
            target.set(snapL, snapT, snapR, snapB);
            cfg.ambilightAlignMode = mode;
        } else {
            // 对弹幕区/标题栏/血量条/新闻条：水平宽度精准吸附目标边缘，垂直高度保持不变并限制在画面内
            float curH = Math.max(0.03f, Math.min(snapB - snapT, target.height()));
            float newT = Math.max(snapT, Math.min(snapB - curH, target.top));
            target.set(snapL, newT, snapR, newT + curH);
        }

        String targetName = getEditTargetLabel(selectedEditTarget);
        Toast.makeText(ctx,
                targetName + (mode == 0 ? L("：已吸附到手机物理全屏边缘") : L("：已精准吸附到游戏画面边缘")),
                Toast.LENGTH_SHORT).show();
        cfg.save(prefs);
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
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
    // 真实战局事件驱动
    // =========================================================================

    private void onTelemetryFrame(JSONObject obj) {
        long now = SystemClock.uptimeMillis();
        if (obj.optInt("in_menu", 0) == 1) {
            inMenuReported = true;
            roundState = 0;
            return;
        }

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
        roundNo = Math.max(1, obj.optInt("rn", roundNo));
        String gm = obj.optString("gm", "");
        if (!gm.isEmpty()) rawGameMode = gm;
        int matchOver = obj.optInt("mo", -1);

        JSONArray ps = obj.optJSONArray("p");
        boolean hasFighters = (ps != null && ps.length() > 0);
        int engineCombo = -1;
        if (hasFighters) {
            for (int i = 0; i < ps.length(); i++) {
                JSONObject p = ps.optJSONObject(i);
                if (p == null) continue;
                int pn = p.optInt("pn", 0);
                int cc = p.optInt("cc", -1);
                if (cc >= 0) engineCombo = Math.max(engineCombo, cc);
                if (pn == 1) {
                    p1Name = p.optString("n", p1Name);
                    p1Life = p.optInt("l", p1Life);
                    p1LifeMax = Math.max(1, p.optInt("m", p1LifeMax));
                    p1Power = p.optInt("pw", p1Power);
                    p1PowerMax = Math.max(1000, p.optInt("pm", p1PowerMax));
                    int a = p.optInt("a", p1Alive);
                    p1Alive = (roundState >= 2 && p1Life <= 0) ? 0 : a;
                } else if (pn == 2) {
                    p2Name = p.optString("n", p2Name);
                    p2Life = p.optInt("l", p2Life);
                    p2LifeMax = Math.max(1, p.optInt("m", p2LifeMax));
                    p2Power = p.optInt("pw", p2Power);
                    p2PowerMax = Math.max(1000, p.optInt("pm", p2PowerMax));
                    int a = p.optInt("a", p2Alive);
                    p2Alive = (roundState >= 2 && p2Life <= 0) ? 0 : a;
                }
            }
        }
        if (!hasFighters) {
            inMenuReported = true;
            roundState = 0;
            return;
        }

        inMenuReported = false;
        lastTelemetryAt = now;

        boolean rosterOrMaxChanged = !p1Name.equals(prevP1Name) || !p2Name.equals(prevP2Name)
                || p1LifeMax != prevP1LifeMax || p2LifeMax != prevP2LifeMax;
        boolean justStartedRound = (prevRoundState != 2 && roundState == 2);

        // 开局重置
        if (rosterOrMaxChanged || (justStartedRound && roundNo <= 1) || (matchOver == 0 && roundState == 2 && matchStreakRecorded)) {
            matchStreakRecorded = false;
        }
        if (justStartedRound) {
            roundStartAt = now;
            matchFinishedHandled = false;
            currentCombo = 0;
            lastAnnouncedCombo = 0;
            p1LowTriggered = p2LowTriggered = false;
            p1FullPowTriggered = p2FullPowTriggered = false;
            p1WasLowInRound = p2WasLowInRound = false;
            emitEvent("start", null, false);
        }

        // 真实连击优先采用引擎内置 comboCount；扣血差分触发受击变色与震动
        if (!justStartedRound && !rosterOrMaxChanged) {
            int dmg1 = Math.max(0, prevP1Life - p1Life);
            int dmg2 = Math.max(0, prevP2Life - p2Life);
            int dmg = Math.max(dmg1, dmg2);

            if (engineCombo >= 0) {
                currentCombo = engineCombo;
                if (currentCombo == 0) lastAnnouncedCombo = 0;
            }

            if (dmg > 0 && roundState == 2) {
                lastHitDmg = dmg;
                if (engineCombo < 0) {
                    if (now - lastHitAt < 900L) currentCombo++;
                    else currentCombo = 1;
                }
                lastHitAt = now;

                // 受击瞬间变色闪烁（按受击侧分边闪，大伤害全框闪）
                if (cfg.ambHitFlash) {
                    if (dmg >= 200) {
                        hitFlashAllUntil = now + 320L;
                    } else {
                        if (dmg1 > 0) hitFlashP1Until = now + 240L;
                        if (dmg2 > 0) hitFlashP2Until = now + 240L;
                    }
                }

                // 4D 震动（P1 / P2 受击独立开关：都开则双侧触发，单开则仅该侧触发，都关则不震）
                boolean p1Hit = dmg1 > 0 && cfg.vibP1Hit;
                boolean p2Hit = dmg2 > 0 && cfg.vibP2Hit;
                if (cfg.vib4dEnabled && cfg.vibHit && (p1Hit || p2Hit) && !(cfg.vibMuteInAttract && cfg.attractEnabled)) {
                    int effDmg = (p1Hit && p2Hit) ? Math.max(dmg1, dmg2) : (p1Hit ? dmg1 : dmg2);
                    int maxHp = p1Hit ? p1LifeMax : p2LifeMax;
                    float pct = (float) effDmg / Math.max(1, maxHp);
                    feedback.vibrateHit(pct);
                }

                if (dmg >= 220 && cfg.evtBigDmg) {
                    emitEvent("big_dmg", String.valueOf(dmg), true);
                } else if (currentCombo >= 6 && cfg.evtCombo && currentCombo >= lastAnnouncedCombo + 4) {
                    lastAnnouncedCombo = currentCombo;
                    emitEvent("combo", String.valueOf(currentCombo), currentCombo >= 8);
                }
            } else if (engineCombo < 0 && now - lastHitAt > 1200L) {
                currentCombo = 0;
                lastAnnouncedCombo = 0;
            }
        }

        // 丝血预警（纳入 TTS 关键节点）
        float thr = cfg.lowHpThresholdPercent / 100f;
        if (roundState == 2 && p1Alive > 0 && (float) p1Life / p1LifeMax <= thr && !p1LowTriggered) {
            p1LowTriggered = p1WasLowInRound = true;
            if (cfg.evtLowHp) emitEvent("low_hp", p1Name, true);
        }
        if (roundState == 2 && p2Alive > 0 && (float) p2Life / p2LifeMax <= thr && !p2LowTriggered) {
            p2LowTriggered = p2WasLowInRound = true;
            if (cfg.evtLowHp) emitEvent("low_hp", p2Name, true);
        }

        // 满气威慑（兼容不同角色的真实 powerMax）
        if (roundState == 2 && p1PowerMax > 0 && p1Power >= p1PowerMax && !p1FullPowTriggered) {
            p1FullPowTriggered = true;
            superFlashUntil = now + 480L;
            if (cfg.vib4dEnabled && cfg.vibSuper && !(cfg.vibMuteInAttract && cfg.attractEnabled)) feedback.vibrateSuper();
            if (cfg.evtFullPower) emitEvent("full_power", p1Name, true);
        }
        if (roundState == 2 && p2PowerMax > 0 && p2Power >= p2PowerMax && !p2FullPowTriggered) {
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

            boolean isDraw = (p1Alive <= 0 && p2Alive <= 0);
            String winner = (p1Alive > 0) ? p1Name : ((p2Alive > 0) ? p2Name : L("平局"));
            String loser = (p1Alive > 0) ? p2Name : p1Name;
            long durSec = roundStartAt > 0 ? Math.max(1L, (now - roundStartAt) / 1000L) : 1L;

            lastRoundWinner = winner;
            lastRoundLoser = loser;
            lastRoundDraw = isDraw;
            lastRoundDurSec = durSec;

            // 每回合 KO 立即刷新底部战报，避免第 1 局或 matchOver 延迟帧导致新闻条停留在初始文案
            lastMatchReport = isDraw
                    ? (p1Name + " VS " + p2Name + " " + L("平局") + " (" + durSec + "s)")
                    : (winner + " " + L("击败") + " " + loser + " (R" + Math.max(1, roundNo) + " · " + durSec + "s)");
            saveAttractStats();

            if (matchOver != 0 && !matchStreakRecorded) {
                matchStreakRecorded = true;
                if (!isDraw && winner.equals(winStreakChar)) winStreakCount++;
                else if (!isDraw) { winStreakChar = winner; winStreakCount = 1; }
                lastMatchReport = isDraw
                        ? (p1Name + " VS " + p2Name + " " + L("平局") + " (" + durSec + "s)")
                        : (winner + " " + L("击败") + " " + loser + " (" + durSec + "s)");
                saveAttractStats();
            }

            String evt = "ko_fast";
            if (p1Alive == 0 && p2Alive == 0) evt = "double_ko";
            else if ((p1Alive > 0 && p1WasLowInRound) || (p2Alive > 0 && p2WasLowInRound)) evt = "comeback";
            else if ((p1Alive > 0 && p1Life >= p1LifeMax) || (p2Alive > 0 && p2Life >= p2LifeMax)) evt = "perfect";
            else if (durSec <= 12) evt = "ko_fast";

            emitEvent(evt, winner, true);

            if (cfg.liveShowGift) {
                giftBannerText = L("🎉 高光喝彩：") + winner + L(" 精彩拿下本局！");
                giftBannerUntil = now + 3800L;
            }
            if (cfg.liveShowMvp) {
                pinnedMvpText = L("本局胜者: ") + winner + "  |  " + L("用时 ") + durSec + "s";
                pinnedMvpUntil = now + 5000L;
            }
        }

        // 兜底：若 matchOver 在 KO 后延迟数帧才变为 1，同样补记连胜王与终局战报
        if (matchOver != 0 && !matchStreakRecorded) {
            matchStreakRecorded = true;
            boolean isDraw = (p1Alive <= 0 && p2Alive <= 0) || lastRoundDraw;
            String winner = (p1Alive > 0 && p2Alive <= 0) ? p1Name
                    : ((p2Alive > 0 && p1Alive <= 0) ? p2Name : lastRoundWinner);
            String loser = winner.equals(p1Name) ? p2Name : (winner.equals(p2Name) ? p1Name : lastRoundLoser);
            if (!isDraw && winner != null && !winner.isEmpty()) {
                if (winner.equals(winStreakChar)) winStreakCount++;
                else { winStreakChar = winner; winStreakCount = 1; }
                lastMatchReport = winner + " " + L("击败") + " " + loser + " (" + lastRoundDurSec + "s)";
                saveAttractStats();
            }
        }
    }

    private void emitEvent(String evtType, String extra, boolean highPriority) {
        if (!cfg.isEventEnabled(evtType)) return;
        String text = dictMgr.pickLine(evtType, p1Name, p2Name, currentCombo, lastHitDmg, extra);
        if (text == null || text.isEmpty()) return;

        if (cfg.danmakuEnabled || isEditMode) {
            int burst = (cfg.danmakuDensity == 2) ? 3 : (cfg.danmakuDensity == 1 ? 2 : 1);
            if ("idle".equals(evtType)) burst = 1;
            for (int i = 0; i < burst; i++) {
                String line = (i == 0) ? text : dictMgr.pickLine(evtType, p1Name, p2Name, currentCombo, lastHitDmg, extra);
                pushDanmaku(line != null ? line : text, highPriority && i == 0, "idle".equals(evtType));
            }
        }
        if (cfg.ttsEnabled && !isEditMode) {
            if (highPriority || cfg.ttsDensity == 1) {
                feedback.speak(text, highPriority);
            }
        }
    }

    /**
     * 防重叠轨道调度 + 同轨限速防追尾弹幕发射器
     */
    private void pushDanmaku(String text, boolean highlight, boolean isLowPriorityIdle) {
        if (cfg.danmakuLayoutMode == 1) {
            chatRoomLines.add(text);
            while (chatRoomLines.size() > 60) chatRoomLines.remove(0);
            return;
        }
        int maxCnt = Math.max(5, cfg.danmakuMaxCount);
        if (activeDanmaku.size() >= maxCnt) {
            if (isLowPriorityIdle) return;
            activeDanmaku.remove(0);
        }

        int viewW = Math.max(800, getWidth());
        int viewH = Math.max(400, getHeight());
        cfg.fillPixelRect(cfg.getActiveBucket(gameLogicW, gameLogicH).danmakuRect, viewW, viewH, tmpDmBox);
        float spawnX = tmpDmBox.right + dpToPx(8f);
        float minGap = dpToPx(34f);

        pText.setTextSize(spToPx(cfg.danmakuTextSizeSp));
        float textW = pText.measureText(text) + (highlight ? 24f : 0f);
        float baseSpeed = Math.max(60f, cfg.danmakuSpeed * 44f * (viewW / 1920f));
        float desiredSpeed = baseSpeed * (0.94f + rng.nextFloat() * 0.14f);

        int rows = Math.max(2, Math.min(8, cfg.danmakuRows));
        float[] rowRightTail = new float[rows];
        DanmakuItem[] rowLastItem = new DanmakuItem[rows];
        for (int r = 0; r < rows; r++) rowRightTail[r] = -1e9f;

        for (int i = 0; i < activeDanmaku.size(); i++) {
            DanmakuItem cur = activeDanmaku.get(i);
            int r = cur.row % rows;
            float tail = cur.x + cur.width;
            if (tail > rowRightTail[r]) {
                rowRightTail[r] = tail;
                rowLastItem[r] = cur;
            }
        }

        // 优先选择当前最空闲（最右侧弹幕尾部最靠左）的轨道
        int bestRow = 0;
        float bestTail = rowRightTail[0];
        for (int r = 1; r < rows; r++) {
            if (rowRightTail[r] < bestTail) {
                bestTail = rowRightTail[r];
                bestRow = r;
            }
        }

        // 若所有轨道都已排到屏幕右外侧很远且当前是低优先级闲聊弹幕，直接丢弃防拥堵
        if (isLowPriorityIdle && bestTail > spawnX + dpToPx(120f)) {
            return;
        }

        float startX = spawnX;
        float finalSpeed = desiredSpeed;
        DanmakuItem prev = rowLastItem[bestRow];
        if (prev != null) {
            if (bestTail + minGap > startX) {
                startX = bestTail + minGap;
            }
            // 同轨防追尾：后发弹幕速度不超过前一条弹幕，保证全程绝不重叠
            if (finalSpeed > prev.speedPxPerSec) {
                finalSpeed = prev.speedPxPerSec;
            }
        }

        DanmakuItem d = new DanmakuItem();
        d.text = text;
        d.width = textW;
        d.highlight = highlight;
        int[] palette = {Color.WHITE, Color.parseColor("#7DF9FF"), Color.parseColor("#FFE082"), Color.parseColor("#FF80AB"), Color.parseColor("#B9F6CA")};
        d.color = highlight ? Color.parseColor("#FFD54F") : palette[rng.nextInt(palette.length)];
        d.row = bestRow;
        d.speedPxPerSec = finalSpeed;
        d.x = startX;
        d.birthAt = SystemClock.uptimeMillis();
        activeDanmaku.add(d);
    }

    // =========================================================================
    // 零重启无限观战轮播（通过主菜单 hook 触发官方内置 main.f_randomtest）
    // =========================================================================

    private void triggerZeroRestartRandomTest() {
        if (MugenCoreEngine.KeyBridge.isMugenModeActive()) {
            Toast.makeText(ctx, L("当前为 MUGEN 模拟模式：氛围灯与常亮已开启，零重启 Lua 轮播仅支持 Ikemen GO"), Toast.LENGTH_LONG).show();
            return;
        }
        String gamePath = MugenCoreEngine.KeyBridge.getActiveGamePath();
        if (gamePath == null || gamePath.isEmpty()) {
            Toast.makeText(ctx, L("未检测到游戏目录，无法启动轮播"), Toast.LENGTH_SHORT).show();
            return;
        }
        boolean probeUpdated = ensureProbeIfNeeded(gamePath);
        try {
            File cmdFile = new File(gamePath, CMD_FILE_REL);
            File parent = cmdFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(cmdFile, false)) {
                fos.write("start_randomtest".getBytes(StandardCharsets.UTF_8));
            }
            if (probeUpdated) {
                Toast.makeText(ctx, L("📺 已升级轮播探针 v4 并写入指令！首次升级请重进游戏一次，此后永久零重启自动开打"), Toast.LENGTH_LONG).show();
            } else if (isInActiveFight(SystemClock.uptimeMillis())) {
                Toast.makeText(ctx, L("📺 已下发无限轮战指令！按 ESC 返回主菜单后 0.5 秒内自动开打"), Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(ctx, L("📺 已触发零重启无限观战轮播，即将自动开打！按 ESC 可随时退回"), Toast.LENGTH_LONG).show();
            }
        } catch (Exception e) {
            Toast.makeText(ctx, L("下发轮战指令失败: ") + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // =========================================================================
    // 极简装甲 Lua 探针 v4 自动注入与防呆自愈
    // =========================================================================

    private void ensureProbeIfNeeded() {
        ensureProbeIfNeeded(MugenCoreEngine.KeyBridge.getActiveGamePath());
    }

    private boolean ensureProbeIfNeeded(String gamePath) {
        if (MugenCoreEngine.KeyBridge.isMugenModeActive()) return false;
        if (!cfg.hasAnyProbeEnabled() || gamePath == null || gamePath.isEmpty()) return false;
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
                return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "ensureProbe failed: " + e.getMessage());
        }
        return false;
    }

    private static String buildDefaultProbeLua() {
        return ""
            + PROBE_VERSION_MARKER + "\n"
            + "-- ikemen_droid_live.lua (极简装甲探针 v3: 真实数据采集 + 主菜单秒检 + 零重启官方无限轮战)\n"
            + "local _t = 0\n"
            + "local _mt = 0\n"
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
            + "local function _writeJson(js)\n"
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
            + "local function _dumpFight()\n"
            + "  if type(player) ~= 'function' then return end\n"
            + "  local oldid = _safeNum(id, -1)\n"
            + "  local ps = {}\n"
            + "  local fnLifeMax = lifeMax or lifemax\n"
            + "  local fnPowMax = powerMax or powermax\n"
            + "  local fnCombo = comboCount or hitCount\n"
            + "  for pn = 1, 2 do\n"
            + "    local ok, exists = pcall(player, pn)\n"
            + "    if ok and exists then\n"
            + "      local n = _esc(_safeStr(name, 'P' .. pn))\n"
            + "      local l = math.floor(_safeNum(life, 1000))\n"
            + "      local m = math.floor(_safeNum(fnLifeMax, 1000))\n"
            + "      local pw = math.floor(_safeNum(power, 0))\n"
            + "      local pm = math.floor(_safeNum(fnPowMax, 3000))\n"
            + "      local a = _safeBoolNum(alive, 1)\n"
            + "      local cc = math.floor(_safeNum(fnCombo, -1))\n"
            + "      ps[#ps + 1] = string.format('{\"pn\":%d,\"n\":\"%s\",\"l\":%d,\"m\":%d,\"pw\":%d,\"pm\":%d,\"a\":%d,\"cc\":%d}', pn, n, l, m, pw, pm, a, cc)\n"
            + "    end\n"
            + "  end\n"
            + "  if oldid >= 0 and type(playerId) == 'function' then pcall(playerId, oldid) end\n"
            + "  local rs = (#ps > 0) and math.floor(_safeNum(roundState or roundstate, 0)) or 0\n"
            + "  local rn = math.floor(_safeNum(roundNo or roundno, 1))\n"
            + "  local mo = (#ps > 0) and _safeBoolNum(matchOver or matchover, 0) or 0\n"
            + "  local gm = _esc(_safeStr(gameMode, ''))\n"
            + "  local gw = math.floor(_safeNum(gameWidth, 0))\n"
            + "  local gh = math.floor(_safeNum(gameHeight, 0))\n"
            + "  if gw <= 0 then gw = math.floor(_safeOptNum('Config.GameWidth', 0)) end\n"
            + "  if gh <= 0 then gh = math.floor(_safeOptNum('Config.GameHeight', 0)) end\n"
            + "  local js = string.format('{\"t\":%d,\"in_menu\":0,\"rs\":%d,\"rn\":%d,\"mo\":%d,\"gm\":\"%s\",\"gw\":%d,\"gh\":%d,\"p\":[%s]}', _t, rs, rn, mo, gm, gw, gh, table.concat(ps, ','))\n"
            + "  _writeJson(js)\n"
            + "end\n"
            + "local function _menuTick()\n"
            + "  _mt = _mt + 1\n"
            + "  if _mt ~= 1 and _mt % 15 ~= 0 then return end\n"
            + "  _t = _t + 1\n"
            + "  _writeJson(string.format('{\"t\":%d,\"in_menu\":1,\"rs\":0,\"mo\":0,\"p\":[]}', _t))\n"
            + "  if main and main.menu and main.menu.f == nil then\n"
            + "    local cf = io.open('save/arena_cmd.txt', 'r')\n"
            + "    if cf then\n"
            + "      local cmd = cf:read('*a') or ''\n"
            + "      cf:close()\n"
            + "      os.remove('save/arena_cmd.txt')\n"
            + "      if cmd:find('start_randomtest') then\n"
            + "        pcall(function()\n"
            + "          if type(main.f_default) == 'function' then main.f_default() end\n"
            + "          if main.t_itemname and type(main.t_itemname.randomtest) == 'function' then\n"
            + "            main.menu.f = main.t_itemname.randomtest()\n"
            + "          elseif type(main.f_randomtest) == 'function' then\n"
            + "            if type(setGameMode) == 'function' then setGameMode('randomtest') end\n"
            + "            main.menu.f = main.f_randomtest\n"
            + "          end\n"
            + "          if main.menu.f ~= nil and motif and main.group and motif[main.group] and motif[main.group].fadeout and type(fadeOutInit) == 'function' then\n"
            + "            fadeOutInit(motif[main.group].fadeout.FadeData)\n"
            + "          end\n"
            + "        end)\n"
            + "      end\n"
            + "    end\n"
            + "  end\n"
            + "end\n"
            + "if main and type(main.f_menuCommonDraw) == 'function' and not main._arenaMenuDrawWrapped then\n"
            + "  main._arenaMenuDrawWrapped = true\n"
            + "  local _origMenuDraw = main.f_menuCommonDraw\n"
            + "  main.f_menuCommonDraw = function(...)\n"
            + "    pcall(_menuTick)\n"
            + "    return _origMenuDraw(...)\n"
            + "  end\n"
            + "end\n"
            + "if hook and type(hook.add) == 'function' then\n"
            + "  hook.add('loop', 'ikemen_droid_live_loop', function()\n"
            + "    _t = _t + 1\n"
            + "    if _t % 6 == 0 then pcall(_dumpFight) end\n"
            + "  end)\n"
            + "  hook.add('main.menu.loop', 'ikemen_droid_live_menu', function()\n"
            + "    _mt = 0\n"
            + "    pcall(_menuTick)\n"
            + "  end)\n"
            + "end\n";
    }

    // =========================================================================
    // 高级设置二级面板 UI (深色高对比输入框 + 全部颜色独立开关 + 零重启观战)
    // =========================================================================

    public void showSettingsDialog() {
        ensureProbeIfNeeded();
        final Dialog dialog = new Dialog(ctx, android.R.style.Theme_DeviceDefault_Dialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final boolean[] committed = {false};

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(244, 13, 19, 31));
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
        Button p1 = makeMiniBtn(L("🎮 手打沉浸"), "#1565C0");
        p1.setOnClickListener(v -> { committed[0] = true; cfg.applyPreset(0); applyConfigAndRefresh(dialog); });
        Button p2 = makeMiniBtn(L("🎙️ 纯整活解说"), "#6A1B9A");
        p2.setOnClickListener(v -> { committed[0] = true; cfg.applyPreset(1); applyConfigAndRefresh(dialog); });
        Button p3 = makeMiniBtn(L("📺 完整直播间"), "#C2185B");
        p3.setOnClickListener(v -> { committed[0] = true; cfg.applyPreset(2); applyConfigAndRefresh(dialog); });
        Button p4 = makeMiniBtn(L("🖥️ 挂机电竞台"), "#2E7D32");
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

        // 模块 1：物理边缘氛围灯（所有颜色与变色特效均配独立开关）
        body.addView(makeSectionLabel(L("1. ✨ 物理边缘氛围灯（每项变色效果均可独立开关）")));
        addSwitch(body, L("开启物理边缘氛围灯总开关"), cfg.ambilightEnabled, b -> cfg.ambilightEnabled = b);
        addSwitch(body, L("零脚本画面边缘实时取色（需 Android 8.0+，低版本自动回退状态色）"), cfg.ambilightSourceMode == 1, b -> cfg.ambilightSourceMode = b ? 1 : 0);
        addSwitch(body, L("屏幕取色模式下也叠加受击/丝血/满气/连击变色"), cfg.ambStateOverlayOnPixelCopy, b -> cfg.ambStateOverlayOnPixelCopy = b);
        addSwitch(body, L("开启 P1 / P2 双侧常驻主题底色（关=仅触发事件时亮灯）"), cfg.ambBaseP1P2Color, b -> cfg.ambBaseP1P2Color = b);
        addSwitch(body, L("受击瞬间变色闪烁（左/右侧按受击方变色，重击全框闪）"), cfg.ambHitFlash, b -> cfg.ambHitFlash = b);
        addSwitch(body, L("丝血心跳红脉动"), cfg.ambLowHpPulse, b -> cfg.ambLowHpPulse = b);
        addSwitch(body, L("满气/爆气流光"), cfg.ambFullPower, b -> cfg.ambFullPower = b);
        addSwitch(body, L("高连击升温渐变"), cfg.ambComboHeat, b -> cfg.ambComboHeat = b);
        addSwitch(body, L("超杀冻结爆闪"), cfg.ambSuperFlash, b -> cfg.ambSuperFlash = b);
        addSwitch(body, L("KO 强闪 (开=亮白闪)"), cfg.ambKoFlash, b -> cfg.ambKoFlash = b);
        addSwitch(body, L("KO 改为黑闪反色"), cfg.ambKoInvertBlack, b -> cfg.ambKoInvertBlack = b);
        addColorInput(body, L("P1 侧边灯颜色 (#RRGGBB)"), cfg.p1Color, c -> cfg.p1Color = c);
        addColorInput(body, L("P2 侧边灯颜色 (#RRGGBB)"), cfg.p2Color, c -> cfg.p2Color = c);
        addColorInput(body, L("受击变色颜色 (#RRGGBB)"), cfg.hitFlashColor, c -> cfg.hitFlashColor = c);
        addColorInput(body, L("丝血脉动颜色 (#RRGGBB)"), cfg.lowHpColor, c -> cfg.lowHpColor = c);
        addColorInput(body, L("满气流光颜色 (#RRGGBB)"), cfg.fullPowerColor, c -> cfg.fullPowerColor = c);
        addNumberInput(body, L("氛围灯自定义渲染帧率 (FPS)"), cfg.ambilightFps, val -> cfg.ambilightFps = Math.max(1, val));
        addNumberInput(body, L("灯带边缘宽度 (dp)"), cfg.ambilightEdgeWidthDp, val -> cfg.ambilightEdgeWidthDp = Math.max(4, Math.min(80, val)));
        addNumberInput(body, L("灯带不透明度 (10~100)"), cfg.ambilightAlpha, val -> cfg.ambilightAlpha = Math.max(10, Math.min(100, val)));
        addNumberInput(body, L("丝血心跳触发血线 (%)"), cfg.lowHpThresholdPercent, val -> cfg.lowHpThresholdPercent = Math.max(5, Math.min(50, val)));

        // 模块 2：4D 触觉震动（P1 / P2 受击独立开关）
        body.addView(makeSectionLabel(L("2. 📳 4D 触觉震动反馈")));
        addSwitch(body, L("开启 4D 触觉震动"), cfg.vib4dEnabled, b -> cfg.vib4dEnabled = b);
        addSwitch(body, L("P1 受击震动（开启后 P1 掉血触发震动）"), cfg.vibP1Hit, b -> cfg.vibP1Hit = b);
        addSwitch(body, L("P2 受击震动（开启后 P2 掉血触发震动）"), cfg.vibP2Hit, b -> cfg.vibP2Hit = b);
        addSwitch(body, L("观战电视时自动静音震动"), cfg.vibMuteInAttract, b -> cfg.vibMuteInAttract = b);
        addSwitch(body, L("命中/受击分级震动"), cfg.vibHit, b -> cfg.vibHit = b);
        addSwitch(body, L("超杀蓄力渐强震"), cfg.vibSuper, b -> cfg.vibSuper = b);
        addSwitch(body, L("KO 终结长震"), cfg.vibKo, b -> cfg.vibKo = b);
        addNumberInput(body, L("震动强度 (0轻柔 / 1标准 / 2街机重拳)"), cfg.vibStrength, val -> cfg.vibStrength = Math.max(0, Math.min(2, val)));
        addNumberInput(body, L("防手麻最小间隔 (ms)"), cfg.vibMinIntervalMs, val -> cfg.vibMinIntervalMs = Math.max(30, val));
        Button vibTestBtn = makeMiniBtn(L("📳 测试 4D 震动反馈"), "#4527A0");
        vibTestBtn.setOnClickListener(v -> {
            boolean ok = feedback.vibrateTest();
            Toast.makeText(ctx, ok ? L("已发送 4D 测试震动（请确保手机未关闭系统触感反馈）") : L("当前设备不支持震动马达"), Toast.LENGTH_SHORT).show();
        });
        body.addView(vibTestBtn, makeMatchWrapMargins(0, 4, 0, 4));

        // 模块 3：实时弹幕 & 真实战局壳层（仅战斗内显示）
        body.addView(makeSectionLabel(L("3. 💬 防重叠实时弹幕 & 战局信息栏（仅战斗内显示）")));
        addSwitch(body, L("开启实时弹幕"), cfg.danmakuEnabled, b -> cfg.danmakuEnabled = b);
        addSwitch(body, L("竖版黑边聊天室模式 (关=顶部横飘防重叠)"), cfg.danmakuLayoutMode == 1, b -> cfg.danmakuLayoutMode = b ? 1 : 0);
        addNumberInput(body, L("弹幕自定义渲染帧率 (FPS)"), cfg.danmakuFps, val -> cfg.danmakuFps = Math.max(1, val));
        addNumberInput(body, L("弹幕字号 (sp)"), cfg.danmakuTextSizeSp, val -> cfg.danmakuTextSizeSp = Math.max(8, Math.min(36, val)));
        addNumberInput(body, L("弹幕不透明度 (10~100)"), cfg.danmakuAlpha, val -> cfg.danmakuAlpha = Math.max(10, Math.min(100, val)));
        addNumberInput(body, L("弹幕速度倍率 (1~10)"), cfg.danmakuSpeed, val -> cfg.danmakuSpeed = Math.max(1, Math.min(10, val)));
        addNumberInput(body, L("弹幕轨道行数 (2~8)"), cfg.danmakuRows, val -> cfg.danmakuRows = Math.max(2, Math.min(8, val)));
        addNumberInput(body, L("同屏上限条数"), cfg.danmakuMaxCount, val -> cfg.danmakuMaxCount = Math.max(5, val));
        addNumberInput(body, L("刷屏密度 (0佛系 / 1标准 / 2狂欢)"), cfg.danmakuDensity, val -> cfg.danmakuDensity = Math.max(0, Math.min(2, val)));
        addSwitch(body, L("显示顶部真实战局标题栏（模式/回合/双方/连击）"), cfg.liveShowHeader, b -> cfg.liveShowHeader = b);
        addSwitch(body, L("显示实时真实血量对比条"), cfg.liveShowWinBar, b -> cfg.liveShowWinBar = b);
        addSwitch(body, L("显示高光喝彩飘条（本地氛围装饰）"), cfg.liveShowGift, b -> cfg.liveShowGift = b);
        addSwitch(body, L("显示本局胜者金色置顶条"), cfg.liveShowMvp, b -> cfg.liveShowMvp = b);

        // 模块 4：本地 TTS 解说（支持自由切换系统音色与引擎）
        body.addView(makeSectionLabel(L("4. 🔊 本地 Android TTS 实时解说")));
        addSwitch(body, L("开启本地 TTS 语音解说"), cfg.ttsEnabled, b -> cfg.ttsEnabled = b);
        addSwitch(body, L("高光事件抢占打断普通播报 (防排队)"), cfg.ttsPreemptHigh, b -> cfg.ttsPreemptHigh = b);
        addNumberInput(body, L("解说冷却 CD (ms)"), cfg.ttsCooldownMs, val -> cfg.ttsCooldownMs = Math.max(1000, val));
        addNumberInput(body, L("语速百分比 (80~180)"), Math.round(cfg.ttsRate * 100), val -> cfg.ttsRate = Math.max(0.8f, Math.min(1.8f, val / 100f)));
        addNumberInput(body, L("音调百分比 (50~200)"), Math.round(cfg.ttsPitch * 100), val -> cfg.ttsPitch = Math.max(0.5f, Math.min(2.0f, val / 100f)));
        addNumberInput(body, L("播报密度 (0高光节点 / 1全程高频)"), cfg.ttsDensity, val -> cfg.ttsDensity = Math.max(0, Math.min(1, val)));

        HorizontalScrollView ttsBtnScroll = new HorizontalScrollView(ctx);
        ttsBtnScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout ttsBtnRow = new LinearLayout(ctx);
        ttsBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button ttsVoiceBtn = makeMiniBtn(L("🎙️ 切换声音/音色"), "#0277BD");
        ttsVoiceBtn.setOnClickListener(v -> showTtsVoicePickerDialog());
        Button ttsEngineBtn = makeMiniBtn(L("⚙️ 切换 TTS 引擎"), "#455A64");
        ttsEngineBtn.setOnClickListener(v -> showTtsEnginePickerDialog());
        Button ttsTestBtn = makeMiniBtn(L("🔊 试听本地 TTS"), "#00695C");
        ttsTestBtn.setOnClickListener(v -> {
            feedback.speak(L("欢迎来到赛场直播间，双方选手已就绪！"), true);
            if (!cfg.ttsEnabled) {
                Toast.makeText(ctx, L("提示：请勾选上方「开启本地 TTS 语音解说」并保存，实战才会自动播报"), Toast.LENGTH_LONG).show();
            }
        });
        ttsBtnRow.addView(ttsVoiceBtn);
        ttsBtnRow.addView(ttsEngineBtn);
        ttsBtnRow.addView(ttsTestBtn);
        ttsBtnScroll.addView(ttsBtnRow);
        body.addView(ttsBtnScroll, makeMatchWrapMargins(0, 4, 0, 4));

        // 模块 5：本地 & 云端词库管理（全量编辑 + 严格只增不减云端对比上传）
        body.addView(makeSectionLabel(L("5. 📚 本地词库全量编辑 & 云端只增不减同步（DFA 过滤）")));
        HorizontalScrollView dictScroll = new HorizontalScrollView(ctx);
        dictScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout dictRow = new LinearLayout(ctx);
        dictRow.setOrientation(LinearLayout.HORIZONTAL);
        Button editAllBtn = makeMiniBtn(L("✏️ 编辑全部文案"), "#00838F");
        editAllBtn.setOnClickListener(v -> showFullDictEditorDialog());
        Button uploadDiffBtn = makeMiniBtn(L("⬆️ 对比云端上传新增"), "#E65100");
        uploadDiffBtn.setOnClickListener(v -> runAdditiveCloudUploadDiff());
        Button syncBtn = makeMiniBtn(L("☁️ 同步云端词库"), "#1976D2");
        syncBtn.setOnClickListener(v -> syncCloudDict());
        Button addWordBtn = makeMiniBtn(L("➕ 快速新增词条"), "#6A1B9A");
        addWordBtn.setOnClickListener(v -> showContributeDictDialog());
        Button clearWordBtn = makeMiniBtn(L("🔄 恢复默认文案"), "#455A64");
        clearWordBtn.setOnClickListener(v -> {
            dictMgr.resetAllLocalEdits();
            Toast.makeText(ctx, L("已恢复默认内置文案库"), Toast.LENGTH_SHORT).show();
        });
        dictRow.addView(editAllBtn);
        dictRow.addView(uploadDiffBtn);
        dictRow.addView(syncBtn);
        dictRow.addView(addWordBtn);
        dictRow.addView(clearWordBtn);
        dictScroll.addView(dictRow);
        body.addView(dictScroll);

        // 模块 6：零重启无限观战电视
        body.addView(makeSectionLabel(L("6. 📺 观战电视 (零重启无限完整局轮播 · 永不锁按键)")));
        addSwitch(body, L("开启观战电视氛围层"), cfg.attractEnabled, b -> cfg.attractEnabled = b);
        addSwitch(body, L("底部电竞新闻滚动条（连胜王/战报/真实时间与电量）"), cfg.attractShowTicker, b -> cfg.attractShowTicker = b);
        addSwitch(body, L("保持屏幕常亮"), cfg.attractKeepScreenOn, b -> cfg.attractKeepScreenOn = b);
        addSwitch(body, L("防烧屏微位移"), cfg.attractAntiBurnIn, b -> cfg.attractAntiBurnIn = b);
        Button startAttractNowBtn = makeMiniBtn(L("▶️ 立即开始零重启无限观战轮播 (主菜单自动开打，按ESC退回)"), "#2E7D32");
        startAttractNowBtn.setOnClickListener(v -> {
            committed[0] = true;
            cfg.attractEnabled = true;
            cfg.save(prefs);
            applyRuntimeConfigChange();
            dialog.dismiss();
            triggerZeroRestartRandomTest();
        });
        body.addView(startAttractNowBtn, makeMatchWrapMargins(0, 6, 0, 4));

        // 底部保存关闭
        LinearLayout foot = new LinearLayout(ctx);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setPadding(0, (int) dpToPx(12f), 0, 0);
        Button saveBtn = makeMiniBtn(L("💾 保存并立即生效"), "#2E7D32");
        saveBtn.setOnClickListener(v -> {
            committed[0] = true;
            cfg.save(prefs);
            applyRuntimeConfigChange();
            dialog.dismiss();
            Toast.makeText(ctx, L("赛场氛围配置已保存生效"), Toast.LENGTH_SHORT).show();
        });
        Button closeBtn = makeMiniBtn(L("关闭"), "#546E7A");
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
        setClickable(isEditMode);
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

    private static String getEventDisplayName(String key) {
        switch (key) {
            case "start": return L("开局登场 (start)");
            case "combo": return L("连击爆发 (combo)");
            case "big_dmg": return L("高额重击 (big_dmg)");
            case "low_hp": return L("丝血危险 (low_hp)");
            case "full_power": return L("满气爆气 (full_power)");
            case "super": return L("超杀演出 (super)");
            case "ko_fast": return L("速杀 / KO 终结 (ko_fast)");
            case "comeback": return L("丝血翻盘 (comeback)");
            case "perfect": return L("满血完胜 (perfect)");
            case "double_ko": return L("同归于尽 (double_ko)");
            case "idle": return L("冷场闲聊 (idle)");
            default: return key;
        }
    }

    private static String[] getEventDisplayNames() {
        String[] arr = new String[EVENT_KEYS.length];
        for (int i = 0; i < EVENT_KEYS.length; i++) {
            arr[i] = getEventDisplayName(EVENT_KEYS[i]);
        }
        return arr;
    }

    private void showTtsVoicePickerDialog() {
        feedback.warmupTts();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            Toast.makeText(ctx, L("当前安卓版本不支持切换系统音色"), Toast.LENGTH_SHORT).show();
            return;
        }
        final List<Voice> voices = feedback.getAvailableVoices();
        if (voices.isEmpty()) {
            Toast.makeText(ctx, L("正在初始化系统 TTS 声音列表，请 1 秒后再试"), Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[voices.size() + 1];
        labels[0] = L("🌐 自动跟随当前语言包") + (cfg.ttsVoiceName == null || cfg.ttsVoiceName.isEmpty() ? L(" [当前]") : "");
        int checked = 0;
        for (int i = 0; i < voices.size(); i++) {
            Voice v = voices.get(i);
            String loc = v.getLocale() != null ? v.getLocale().toLanguageTag() : "?";
            String netTag = v.isNetworkConnectionRequired() ? L("在线") : L("离线");
            labels[i + 1] = loc + " · " + v.getName() + " (" + netTag + ")";
            if (v.getName().equals(cfg.ttsVoiceName)) checked = i + 1;
        }
        new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L("🎙️ 选择本地 TTS 播报声音"))
            .setSingleChoiceItems(labels, checked, (d, which) -> {
                if (which == 0) {
                    cfg.ttsVoiceName = "";
                } else {
                    cfg.ttsVoiceName = voices.get(which - 1).getName();
                }
                cfg.save(prefs);
                feedback.applyCurrentVoiceSettings();
                feedback.speak(L("已切换播报声音，欢迎来到赛场直播间！"), true);
                d.dismiss();
            })
            .setNegativeButton(L("关闭"), null)
            .show();
    }

    private void showTtsEnginePickerDialog() {
        feedback.warmupTts();
        final List<TextToSpeech.EngineInfo> engines = feedback.getAvailableEngines();
        if (engines.isEmpty()) {
            Toast.makeText(ctx, L("未检测到可用的系统 TTS 引擎"), Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[engines.size() + 1];
        labels[0] = L("⚙️ 系统默认 TTS 引擎");
        int checked = 0;
        for (int i = 0; i < engines.size(); i++) {
            TextToSpeech.EngineInfo e = engines.get(i);
            labels[i + 1] = (e.label != null && !e.label.isEmpty() ? e.label : e.name) + " (" + e.name + ")";
            if (e.name != null && e.name.equals(cfg.ttsEnginePkg)) checked = i + 1;
        }
        new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L("⚙️ 选择系统 TTS 引擎"))
            .setSingleChoiceItems(labels, checked, (d, which) -> {
                cfg.ttsEnginePkg = (which == 0) ? "" : engines.get(which - 1).name;
                cfg.ttsVoiceName = "";
                cfg.save(prefs);
                feedback.reinitTtsForEngineChange();
                Toast.makeText(ctx, L("已切换 TTS 引擎，正在重新加载音色列表..."), Toast.LENGTH_SHORT).show();
                d.dismiss();
            })
            .setNegativeButton(L("关闭"), null)
            .show();
    }

    private void showFullDictEditorDialog() {
        LinearLayout lay = new LinearLayout(ctx);
        lay.setOrientation(LinearLayout.VERTICAL);
        int p = (int) dpToPx(12f);
        lay.setPadding(p, p, p, p);

        TextView tip = new TextView(ctx);
        tip.setText(L("每行一条文案，支持占位符 {p1} {p2} {combo} {dmg} {extra}。可自由增删改，上传云端时自动只增不减。"));
        tip.setTextColor(Color.parseColor("#B0BEC5"));
        tip.setTextSize(11.5f);
        lay.addView(tip);

        final Spinner evtSpinner = new Spinner(ctx);
        evtSpinner.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, getEventDisplayNames()));
        lay.addView(evtSpinner, makeMatchWrapMargins(0, 6, 0, 6));

        final TextView countTv = new TextView(ctx);
        countTv.setTextColor(Color.parseColor("#7DF9FF"));
        countTv.setTextSize(11.5f);
        lay.addView(countTv);

        final EditText editor = new EditText(ctx);
        editor.setMinLines(8);
        editor.setMaxLines(14);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTextSize(12.5f);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        styleDarkInput(editor);
        lay.addView(editor, makeMatchWrapMargins(0, 6, 0, 6));

        final int[] currentIdx = {0};
        final Runnable loadSelectedCategory = () -> {
            String evt = EVENT_KEYS[currentIdx[0]];
            List<String> lines = dictMgr.getEffectiveLines(evt);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lines.size(); i++) {
                if (i > 0) sb.append("\n");
                sb.append(lines.get(i));
            }
            editor.setText(sb.toString());
            countTv.setText(L("当前分类共有文案：") + lines.size() + L(" 条（语言：") + detectActiveLangCode() + "）");
        };
        loadSelectedCategory.run();

        evtSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                currentIdx[0] = pos;
                loadSelectedCategory.run();
            }
            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });

        AlertDialog dlg = new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L("✏️ 编辑全部本地文案"))
            .setView(lay)
            .setPositiveButton(L("💾 保存本分类"), null)
            .setNeutralButton(L("🔄 恢复本分类默认"), null)
            .setNegativeButton(L("关闭"), null)
            .create();

        dlg.setOnShowListener(di -> {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String evt = EVENT_KEYS[currentIdx[0]];
                String[] rawLines = editor.getText().toString().split("\\r?\\n");
                List<String> clean = new ArrayList<>();
                Set<String> seen = new HashSet<>();
                int blocked = 0;
                for (String rl : rawLines) {
                    String s = rl.trim();
                    if (s.isEmpty() || !seen.add(s)) continue;
                    if (dictMgr.checkSensitive(s) != null) {
                        blocked++;
                        continue;
                    }
                    clean.add(s);
                }
                dictMgr.saveEditedCategory(evt, clean);
                countTv.setText(L("当前分类共有文案：") + clean.size() + L(" 条（语言：") + detectActiveLangCode() + "）");
                String msg = L("✅ 已保存本分类文案（共 ") + clean.size() + L(" 条）");
                if (blocked > 0) msg += L("，已自动拦截违规词条 ") + blocked + L(" 条");
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
            });
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                String evt = EVENT_KEYS[currentIdx[0]];
                dictMgr.resetEditedCategory(evt);
                loadSelectedCategory.run();
                Toast.makeText(ctx, L("已恢复当前分类默认文案"), Toast.LENGTH_SHORT).show();
            });
        });
        dlg.show();
    }

    private void runAdditiveCloudUploadDiff() {
        Toast.makeText(ctx, L("正在拉取云端词库并执行只增不减自动对比..."), Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final DictManager.CloudDiffResult diff =
                    dictMgr.computeAdditiveCloudDiff(DEFAULT_DICT_RAW_URL, DEFAULT_DICT_MIRROR_URL);
            mainHandler.post(() -> showAdditiveCloudDiffDialog(diff));
        }, "ArenaCloudDiff").start();
    }

    private void showAdditiveCloudDiffDialog(final DictManager.CloudDiffResult diff) {
        StringBuilder summary = new StringBuilder();
        if (!diff.cloudFetched) {
            summary.append(L("⚠️ 云端词库暂不可达（或尚未初始化），已按空云端基线对比。\n\n"));
        }
        summary.append(L("对比语言：")).append(diff.langCode).append("\n");
        summary.append(L("• 新增可上传词条：")).append(diff.newAddedCount).append(L(" 条")).append("\n");
        summary.append(L("• 云端已存在（自动无视）：")).append(diff.ignoredDuplicates).append(L(" 条")).append("\n");
        summary.append(L("• 云端独有（完整保留不删减）：")).append(diff.preservedCloudOnlyCount).append(L(" 条")).append("\n");
        if (diff.blockedSensitive > 0) {
            summary.append(L("• 敏感/广告词拦截：")).append(diff.blockedSensitive).append(L(" 条")).append("\n");
        }
        if (diff.newAddedCount == 0) {
            summary.append("\n").append(L("本地词条云端均已收录，无需重复上传。"));
        } else {
            summary.append("\n").append(L("待新增内容预览：\n"));
            int shown = 0;
            for (Map.Entry<String, List<String>> e : diff.additions.entrySet()) {
                for (String s : e.getValue()) {
                    if (shown < 20) {
                        summary.append("[").append(getEventDisplayName(e.getKey())).append("] ").append(s).append("\n");
                    }
                    shown++;
                }
            }
            if (shown > 20) {
                summary.append(L("... 其余 ")).append(shown - 20).append(L(" 条已包含在提交数据中"));
            }
        }

        ScrollView sv = new ScrollView(ctx);
        TextView tv = new TextView(ctx);
        int p = (int) dpToPx(14f);
        tv.setPadding(p, p, p, p);
        tv.setText(summary.toString());
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(12.5f);
        sv.addView(tv);

        AlertDialog.Builder b = new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L("☁️ 云端只增不减自动对比结果"))
            .setView(sv)
            .setNegativeButton(L("关闭"), null);

        if (diff.newAddedCount > 0) {
            b.setPositiveButton(L("🚀 提交新增到 GitHub"), (d, w) -> {
                try {
                    String addJson = diff.buildAdditionsJson();
                    String title = URLEncoder.encode(L("[词库只增投稿] ") + diff.langCode + " (+" + diff.newAddedCount + ")", "UTF-8");
                    String bodyText = "Additive-only phrase submission (cloud existing items preserved):\n```json\n" + addJson + "\n```";
                    if (bodyText.length() > 3800) {
                        copyTextToClipboard("arena_dict_additions", addJson);
                        bodyText = "Additions JSON copied to clipboard (" + diff.newAddedCount + " new lines). Please paste below:\n";
                        Toast.makeText(ctx, L("新增词条较多，已自动复制到剪贴板，请直接粘贴到 Issue 正文"), Toast.LENGTH_LONG).show();
                    }
                    String url = DEFAULT_ISSUE_URL_BASE + "?title=" + title + "&body=" + URLEncoder.encode(bodyText, "UTF-8");
                    ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    Toast.makeText(ctx, L("无法打开浏览器投稿"), Toast.LENGTH_SHORT).show();
                }
            });
            b.setNeutralButton(L("📋 复制合并后 JSON"), (d, w) -> {
                copyTextToClipboard("arena_dict_merged", diff.buildMergedJson());
                Toast.makeText(ctx, L("✅ 已复制只增不减合并后的完整 JSON"), Toast.LENGTH_SHORT).show();
            });
        }
        b.show();
    }

    private void copyTextToClipboard(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text));
            }
        } catch (Throwable ignored) {}
    }

    private void showContributeDictDialog() {
        LinearLayout lay = new LinearLayout(ctx);
        lay.setOrientation(LinearLayout.VERTICAL);
        int p = (int) dpToPx(14f);
        lay.setPadding(p, p, p, p);

        final Spinner evtSpinner = new Spinner(ctx);
        evtSpinner.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, getEventDisplayNames()));
        lay.addView(evtSpinner);

        final EditText input = new EditText(ctx);
        input.setHint(L("输入词条，支持 {p1} {p2} {combo} {dmg}"));
        styleDarkInput(input);
        lay.addView(input, makeMatchWrapMargins(0, 8, 0, 0));

        new AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L("➕ 快速新增本地词条"))
            .setView(lay)
            .setPositiveButton(L("加入本地"), (d, w) -> {
                String txt = input.getText().toString().trim();
                String bad = dictMgr.checkSensitive(txt);
                if (bad != null) {
                    Toast.makeText(ctx, L("拦截: 含违规或广告内容 (") + bad + ")", Toast.LENGTH_LONG).show();
                    return;
                }
                String evt = EVENT_KEYS[evtSpinner.getSelectedItemPosition()];
                dictMgr.addUserLine(evt, txt);
                Toast.makeText(ctx, L("✅ 已加入我的自定义词库"), Toast.LENGTH_SHORT).show();
            })
            .setNeutralButton(L("对比云端并上传"), (d, w) -> {
                String txt = input.getText().toString().trim();
                if (!txt.isEmpty()) {
                    String bad = dictMgr.checkSensitive(txt);
                    if (bad != null) {
                        Toast.makeText(ctx, L("拦截: 未通过敏感词风控 (") + bad + ")", Toast.LENGTH_LONG).show();
                        return;
                    }
                    dictMgr.addUserLine(EVENT_KEYS[evtSpinner.getSelectedItemPosition()], txt);
                }
                runAdditiveCloudUploadDiff();
            })
            .setNegativeButton(L("取消"), null)
            .show();
    }

    // UI 辅助函数（深色高对比输入框，彻底避免白底白字）
    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#7DF9FF"));
        tv.setTextSize(13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, (int) dpToPx(10f), 0, (int) dpToPx(4f));
        return tv;
    }

    private void styleDarkInput(EditText et) {
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.parseColor("#94A3B8"));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor("#1B263B"));
        g.setCornerRadius(dpToPx(7f));
        g.setStroke((int) Math.max(1f, dpToPx(1.2f)), Color.parseColor("#475569"));
        et.setBackground(g);
        int ph = (int) dpToPx(8f);
        int pv = (int) dpToPx(5f);
        et.setPadding(ph, pv, ph, pv);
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
        row.setPadding(0, (int) dpToPx(3f), 0, (int) dpToPx(3f));
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#CFD8DC"));
        tv.setTextSize(12f);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final EditText et = new EditText(ctx);
        et.setText(String.valueOf(initial));
        et.setTextSize(12.5f);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setGravity(Gravity.CENTER);
        styleDarkInput(et);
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

    private void addColorInput(LinearLayout parent, String label, int initialColor, IntCb cb) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, (int) dpToPx(3f), 0, (int) dpToPx(3f));

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#CFD8DC"));
        tv.setTextSize(12f);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final View swatch = new View(ctx);
        final GradientDrawable swBg = new GradientDrawable();
        swBg.setColor(initialColor);
        swBg.setCornerRadius(dpToPx(6f));
        swBg.setStroke(2, Color.WHITE);
        swatch.setBackground(swBg);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams((int) dpToPx(24f), (int) dpToPx(24f));
        swLp.setMargins(0, 0, (int) dpToPx(8f), 0);
        row.addView(swatch, swLp);

        final EditText et = new EditText(ctx);
        et.setText(String.format("#%06X", (0xFFFFFF & initialColor)));
        et.setTextSize(12f);
        et.setGravity(Gravity.CENTER);
        styleDarkInput(et);
        et.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                String raw = s.toString().trim();
                if (!raw.startsWith("#")) raw = "#" + raw;
                if (raw.length() == 7) {
                    try {
                        int c = Color.parseColor(raw);
                        swBg.setColor(c);
                        cb.onChange(c);
                    } catch (Exception ignored) {}
                }
            }
        });
        row.addView(et, new LinearLayout.LayoutParams((int) dpToPx(92f), ViewGroup.LayoutParams.WRAP_CONTENT));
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
    // 内部类 1: 配置中心（按画面比例分档保存归一化坐标 + 全独立颜色开关）
    // =========================================================================

    public static class ArenaConfig {
        public static class LayoutBucket {
            public final RectF ambilightRect = new RectF(0f, 0f, 1f, 1f);
            public final RectF danmakuRect = new RectF(0.08f, 0.14f, 0.92f, 0.36f);
            public final RectF headerRect = new RectF(0.02f, 0.02f, 0.44f, 0.075f);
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

        // 模块 1: 氛围灯（全部独立开关）
        public boolean ambilightEnabled = false;
        public int ambilightSourceMode = 1; // 0=状态配色, 1=零脚本屏幕取色
        public boolean ambStateOverlayOnPixelCopy = true;
        public boolean ambBaseP1P2Color = true;
        public int ambilightAlignMode = 0;  // 0=全屏, 1=主程序画面, 2=自由框选
        public int ambilightFps = 60;
        public int ambilightEdgeWidthDp = 16;
        public int ambilightAlpha = 75;
        public int p1Color = Color.parseColor("#00E5FF");
        public int p2Color = Color.parseColor("#FF2E63");
        public int hitFlashColor = Color.parseColor("#FF3D00");
        public int lowHpColor = Color.parseColor("#FF1744");
        public int fullPowerColor = Color.parseColor("#FFD54F");
        public int lowHpThresholdPercent = 20;
        public boolean ambHitFlash = true;
        public boolean ambLowHpPulse = true;
        public boolean ambFullPower = true;
        public boolean ambComboHeat = true;
        public boolean ambSuperFlash = true;
        public boolean ambKoFlash = true;
        public boolean ambKoInvertBlack = false;

        // 模块 2: 4D 震动
        public boolean vib4dEnabled = false;
        public int vibStrength = 1;
        public boolean vibP1Hit = true;
        public boolean vibP2Hit = true;
        public boolean vibMuteInAttract = false;
        public boolean vibHit = true;
        public boolean vibSuper = true;
        public boolean vibKo = true;
        public int vibMinIntervalMs = 80;

        // 模块 3: 弹幕 & 战局信息栏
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
        public int ttsCooldownMs = 3000;
        public float ttsRate = 1.2f;
        public float ttsPitch = 1.0f;
        public int ttsDensity = 0;
        public String ttsEnginePkg = "";
        public String ttsVoiceName = "";

        // 模块 6: 观战电视（已移除锁屏拦截）
        public boolean attractEnabled = false;
        public boolean attractShowTicker = true;
        public boolean attractKeepScreenOn = true;
        public boolean attractAntiBurnIn = true;

        // 两档画面比例记忆 (4:3 vs 16:9+)
        public final LayoutBucket bucket4x3 = new LayoutBucket();
        public final LayoutBucket bucket16x9 = new LayoutBucket();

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
            boolean ambNeedsProbe = ambilightEnabled && (ambilightSourceMode == 0
                    || ambStateOverlayOnPixelCopy
                    || Build.VERSION.SDK_INT < Build.VERSION_CODES.O);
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
                o.put("ambOvl", ambStateOverlayOnPixelCopy); o.put("ambBase", ambBaseP1P2Color);
                o.put("ambAlign", ambilightAlignMode); o.put("ambFps", ambilightFps);
                o.put("ambW", ambilightEdgeWidthDp); o.put("ambA", ambilightAlpha);
                o.put("p1c", p1Color); o.put("p2c", p2Color);
                o.put("hitC", hitFlashColor); o.put("lowC", lowHpColor); o.put("powC", fullPowerColor);
                o.put("lowThr", lowHpThresholdPercent);
                o.put("ambHit", ambHitFlash);
                o.put("ambLow", ambLowHpPulse); o.put("ambPow", ambFullPower);
                o.put("ambCmb", ambComboHeat); o.put("ambSup", ambSuperFlash);
                o.put("ambKo", ambKoFlash); o.put("ambKoInv", ambKoInvertBlack);

                o.put("vibOn", vib4dEnabled); o.put("vibStr", vibStrength);
                o.put("vibP1Hit", vibP1Hit); o.put("vibP2Hit", vibP2Hit);
                o.put("vibMuteAt", vibMuteInAttract);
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
                o.put("ttsPitch", ttsPitch);
                o.put("ttsDen", ttsDensity); o.put("ttsPkg", ttsEnginePkg);
                o.put("ttsVoice", ttsVoiceName);

                o.put("atOn", attractEnabled);
                o.put("atTkr", attractShowTicker); o.put("atKeep", attractKeepScreenOn);
                o.put("atBurn", attractAntiBurnIn);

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
                ambStateOverlayOnPixelCopy = o.optBoolean("ambOvl", true);
                ambBaseP1P2Color = o.optBoolean("ambBase", true);
                ambilightAlignMode = o.optInt("ambAlign", 0);
                ambilightFps = Math.max(1, o.optInt("ambFps", 60));
                ambilightEdgeWidthDp = o.optInt("ambW", 16);
                ambilightAlpha = o.optInt("ambA", 75);
                p1Color = o.optInt("p1c", p1Color);
                p2Color = o.optInt("p2c", p2Color);
                hitFlashColor = o.optInt("hitC", hitFlashColor);
                lowHpColor = o.optInt("lowC", lowHpColor);
                fullPowerColor = o.optInt("powC", fullPowerColor);
                lowHpThresholdPercent = o.optInt("lowThr", 20);
                ambHitFlash = o.optBoolean("ambHit", true);
                ambLowHpPulse = o.optBoolean("ambLow", true);
                ambFullPower = o.optBoolean("ambPow", true);
                ambComboHeat = o.optBoolean("ambCmb", true);
                ambSuperFlash = o.optBoolean("ambSup", true);
                ambKoFlash = o.optBoolean("ambKo", true);
                ambKoInvertBlack = o.optBoolean("ambKoInv", false);

                vib4dEnabled = o.optBoolean("vibOn", false);
                vibStrength = o.optInt("vibStr", 1);
                if (o.has("vibP1Hit") || o.has("vibP2Hit")) {
                    vibP1Hit = o.optBoolean("vibP1Hit", true);
                    vibP2Hit = o.optBoolean("vibP2Hit", true);
                } else {
                    vibP1Hit = true;
                    vibP2Hit = !o.optBoolean("vibP1", false);
                }
                vibMuteInAttract = o.optBoolean("vibMuteAt", false);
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
                ttsCooldownMs = o.optInt("ttsCd", 3000);
                ttsRate = (float) o.optDouble("ttsRate", 1.2);
                ttsPitch = (float) o.optDouble("ttsPitch", 1.0);
                ttsDensity = o.optInt("ttsDen", 0);
                ttsEnginePkg = o.optString("ttsPkg", "");
                ttsVoiceName = o.optString("ttsVoice", "");

                attractEnabled = o.optBoolean("atOn", false);
                attractShowTicker = o.optBoolean("atTkr", true);
                attractKeepScreenOn = o.optBoolean("atKeep", true);
                attractAntiBurnIn = o.optBoolean("atBurn", true);

                bucket4x3.fromJson(o.optJSONObject("b43"));
                bucket16x9.fromJson(o.optJSONObject("b169"));
            } catch (Exception ignored) {}
        }
    }

    // =========================================================================
    // 内部类 2: 战局探针轮询器 (忽略启动前旧残留文件 + 每 3 秒防呆自愈看门狗)
    // =========================================================================

    private static class TelemetryBridge {
        private final ArenaLiveEngineView owner;
        private volatile boolean running = false;
        private Thread worker;
        private int lastTick = -1;
        private boolean baselineCaptured = false;
        private long lastProbeWatchAt = 0L;

        TelemetryBridge(ArenaLiveEngineView owner) { this.owner = owner; }

        synchronized void start() {
            if (running) return;
            running = true;
            baselineCaptured = false;
            lastTick = -1;
            worker = new Thread(() -> {
                while (running) {
                    try {
                        String gp = MugenCoreEngine.KeyBridge.getActiveGamePath();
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
                                // 首次读取记录基线，避免启动瞬间消费上次残留的对局文件
                                if (!baselineCaptured) {
                                    baselineCaptured = true;
                                    lastTick = tick;
                                    if (obj.optInt("in_menu", 0) == 1) {
                                        owner.mainHandler.post(() -> owner.onTelemetryFrame(obj));
                                    }
                                } else if (tick != lastTick) {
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

        private AudioAttributes buildVibAttributes() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                return new AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .build();
            }
            return null;
        }

        boolean vibrateTest() {
            ensureVib();
            if (vibrator == null || !vibrator.hasVibrator() || vibHandler == null) return false;
            doOneShot(85L, 220);
            return true;
        }

        void vibrateSuper() {
            ensureVib();
            if (vibrator == null || !vibrator.hasVibrator() || vibHandler == null) return;
            vibHandler.post(() -> {
                try {
                    long[] timings = new long[]{0, 40, 30, 70, 20, 120};
                    AudioAttributes attrs = buildVibAttributes();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        VibrationEffect eff = vibrator.hasAmplitudeControl()
                                ? VibrationEffect.createWaveform(timings, new int[]{0, 90, 0, 170, 0, 255}, -1)
                                : VibrationEffect.createWaveform(timings, -1);
                        if (attrs != null) vibrator.vibrate(eff, attrs);
                        else vibrator.vibrate(eff);
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && attrs != null) {
                        vibrator.vibrate(timings, -1, attrs);
                    } else {
                        vibrator.vibrate(timings, -1);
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
                    AudioAttributes attrs = buildVibAttributes();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        int finalAmp = vibrator.hasAmplitudeControl()
                                ? Math.max(1, Math.min(255, amp))
                                : VibrationEffect.DEFAULT_AMPLITUDE;
                        VibrationEffect eff = VibrationEffect.createOneShot(Math.max(10L, ms), finalAmp);
                        if (attrs != null) vibrator.vibrate(eff, attrs);
                        else vibrator.vibrate(eff);
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && attrs != null) {
                        vibrator.vibrate(Math.max(10L, ms), attrs);
                    } else {
                        vibrator.vibrate(Math.max(10L, ms));
                    }
                } catch (Throwable ignored) {}
            });
        }

        private volatile String ttsLangCode = "";

        private boolean applyTtsVoiceOrLocaleLocked(String langCode) {
            if (tts == null) return false;
            try { tts.setPitch(cfg.ttsPitch); } catch (Throwable ignored) {}
            try { tts.setSpeechRate(cfg.ttsRate); } catch (Throwable ignored) {}

            // 若玩家手动指定了系统音色，优先锁定该音色
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
                    && cfg.ttsVoiceName != null && !cfg.ttsVoiceName.isEmpty()) {
                try {
                    Set<Voice> all = tts.getVoices();
                    if (all != null) {
                        for (Voice v : all) {
                            if (v != null && cfg.ttsVoiceName.equals(v.getName())) {
                                int r = tts.setVoice(v);
                                if (r == TextToSpeech.SUCCESS) {
                                    ttsLangCode = langCode;
                                    return true;
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }

            Locale target = resolveTtsLocale(langCode);
            int res = tts.setLanguage(target);
            boolean ok = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED);
            if (!ok && !"en".equals(langCode)) {
                res = tts.setLanguage(Locale.US);
                ok = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED);
            }
            if (!ok) {
                res = tts.setLanguage(Locale.getDefault());
                ok = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED);
            }
            if (ok) ttsLangCode = langCode;
            return ok;
        }

        void applyCurrentVoiceSettings() {
            if (tts != null && ttsReady) {
                try { applyTtsVoiceOrLocaleLocked(detectActiveLangCode()); } catch (Throwable ignored) {}
            }
        }

        List<Voice> getAvailableVoices() {
            List<Voice> result = new ArrayList<>();
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP || tts == null || !ttsReady) return result;
            try {
                Set<Voice> set = tts.getVoices();
                if (set == null) return result;
                final String activeLang = detectActiveLangCode();
                final String langPrefix = activeLang.contains("-") ? activeLang.substring(0, activeLang.indexOf('-')) : activeLang;
                List<Voice> matched = new ArrayList<>();
                List<Voice> others = new ArrayList<>();
                for (Voice v : set) {
                    if (v == null || v.getName() == null) continue;
                    String vl = (v.getLocale() != null && v.getLocale().getLanguage() != null)
                            ? v.getLocale().getLanguage().toLowerCase(Locale.ROOT) : "";
                    if (vl.equals(langPrefix.toLowerCase(Locale.ROOT))) matched.add(v);
                    else others.add(v);
                }
                Collections.sort(matched, (a, b) -> {
                    int netCmp = Boolean.compare(a.isNetworkConnectionRequired(), b.isNetworkConnectionRequired());
                    return netCmp != 0 ? netCmp : a.getName().compareTo(b.getName());
                });
                Collections.sort(others, (a, b) -> {
                    String la = a.getLocale() != null ? a.getLocale().toLanguageTag() : "";
                    String lb = b.getLocale() != null ? b.getLocale().toLanguageTag() : "";
                    int lCmp = la.compareTo(lb);
                    return lCmp != 0 ? lCmp : a.getName().compareTo(b.getName());
                });
                result.addAll(matched);
                result.addAll(others);
            } catch (Throwable ignored) {}
            return result;
        }

        List<TextToSpeech.EngineInfo> getAvailableEngines() {
            List<TextToSpeech.EngineInfo> list = new ArrayList<>();
            if (tts == null) return list;
            try {
                List<TextToSpeech.EngineInfo> engs = tts.getEngines();
                if (engs != null) list.addAll(engs);
            } catch (Throwable ignored) {}
            return list;
        }

        void reinitTtsForEngineChange() {
            pendingSpeech = null;
            missingLangWarned = false;
            try {
                if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
            } catch (Throwable ignored) {}
            ttsReady = false;
            warmupTts();
        }

        void warmupTts() {
            final String curLang = detectActiveLangCode();
            if (tts != null) {
                if (ttsReady && !curLang.equals(ttsLangCode)) {
                    try { applyTtsVoiceOrLocaleLocked(curLang); } catch (Throwable ignored) {}
                }
                return;
            }
            try {
                TextToSpeech.OnInitListener listener = status -> {
                    if (status == TextToSpeech.SUCCESS && tts != null) {
                        try {
                            String activeLang = detectActiveLangCode();
                            ttsReady = applyTtsVoiceOrLocaleLocked(activeLang);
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
                                        L("本地 TTS 缺少对应语言语音包，请在系统设置-文字转语音中安装语音包"),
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
            String activeLang = detectActiveLangCode();
            if (ttsReady && tts != null && !activeLang.equals(ttsLangCode)) {
                try { applyTtsVoiceOrLocaleLocked(activeLang); } catch (Throwable ignored) {}
            }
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
                tts.setPitch(cfg.ttsPitch);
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
    // 内部类 4: 400+ 本地词库（10 倍扩充 + 防重复抽取）& GitHub 云端同步 + DFA 过滤
    // =========================================================================

    private static class DictManager {
        private final Object lock = new Object();
        private final SharedPreferences prefs;
        private final Map<String, List<String>> builtin = new HashMap<>();
        private final Map<String, List<String>> patchDict = new HashMap<>();
        private final Map<String, List<String>> cloud = new HashMap<>();
        private final Map<String, List<String>> user = new HashMap<>();
        private final Map<String, Map<String, List<String>>> editedByLang = new HashMap<>();
        private final Map<String, List<String>> recentHistory = new HashMap<>();

        static class CloudDiffResult {
            boolean cloudFetched = false;
            String langCode = "zh";
            int newAddedCount = 0;
            int ignoredDuplicates = 0;
            int preservedCloudOnlyCount = 0;
            int blockedSensitive = 0;
            final Map<String, List<String>> additions = new LinkedHashMap<>();
            final Map<String, List<String>> mergedAdditive = new LinkedHashMap<>();

            String buildAdditionsJson() {
                try {
                    JSONObject root = new JSONObject();
                    root.put("lang", langCode);
                    root.put("mode", "additive_only");
                    JSONObject evts = new JSONObject();
                    for (Map.Entry<String, List<String>> e : additions.entrySet()) {
                        if (e.getValue().isEmpty()) continue;
                        JSONArray a = new JSONArray();
                        for (String s : e.getValue()) a.put(s);
                        evts.put(e.getKey(), a);
                    }
                    root.put("additions", evts);
                    return root.toString(2);
                } catch (Exception e) {
                    return "{}";
                }
            }

            String buildMergedJson() {
                try {
                    JSONObject root = new JSONObject();
                    JSONObject langObj = new JSONObject();
                    JSONObject evts = new JSONObject();
                    for (Map.Entry<String, List<String>> e : mergedAdditive.entrySet()) {
                        if (e.getValue().isEmpty()) continue;
                        JSONArray a = new JSONArray();
                        for (String s : e.getValue()) a.put(s);
                        evts.put(e.getKey(), a);
                    }
                    langObj.put(langCode, evts);
                    root.put("lang_events", langObj);
                    if ("zh".equals(langCode)) {
                        root.put("events", evts);
                    }
                    return root.toString(2);
                } catch (Exception e) {
                    return "{}";
                }
            }
        }
        private String loadedLangCode = "";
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
            initDfa();
            synchronized (lock) {
                ensureLanguageSyncedLocked();
                loadJsonIntoMap(prefs.getString(KEY_CLOUD_DICT, ""), cloud);
                loadJsonIntoMap(prefs.getString(KEY_USER_DICT, ""), user);
                loadEditedByLangFromPrefs();
            }
        }

        private void ensureLanguageSyncedLocked() {
            String lang = detectActiveLangCode();
            if (lang.equals(loadedLangCode) && !builtin.isEmpty()) return;
            loadedLangCode = lang;
            builtin.clear();
            patchDict.clear();
            recentHistory.clear();

            // 1. 优先读取语言补丁 JSON 内置的可选 "_arena_dict" 自定义弹幕库
            try {
                JSONObject pack = DynamicGamepadView.languagePack;
                if (pack != null && pack.has("_arena_dict")) {
                    JSONObject custom = pack.optJSONObject("_arena_dict");
                    if (custom != null) {
                        Iterator<String> keys = custom.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            JSONArray arr = custom.optJSONArray(k);
                            if (arr == null) continue;
                            List<String> list = new ArrayList<>();
                            for (int i = 0; i < arr.length(); i++) {
                                String s = arr.optString(i, "").trim();
                                if (!s.isEmpty() && checkSensitive(s) == null) list.add(s);
                            }
                            if (!list.isEmpty()) patchDict.put(k, list);
                        }
                    }
                }
            } catch (Throwable ignored) {}

            // 2. 按当前显示语言加载对应语言的内置弹幕与解说文案库
            if ("zh".equals(lang)) {
                initBuiltinZh();
            } else if ("zh-TW".equals(lang)) {
                initBuiltinZhTw();
            } else if ("ja".equals(lang)) {
                initBuiltinJa();
            } else if ("ko".equals(lang)) {
                initBuiltinKo();
            } else if ("es".equals(lang)) {
                initBuiltinEs();
            } else if ("pt".equals(lang)) {
                initBuiltinPt();
            } else if ("ru".equals(lang)) {
                initBuiltinRu();
            } else {
                initBuiltinEn();
            }
        }

        private void initBuiltinZh() {
            putBuiltin("start",
                "{p1} 登场，对阵 {p2}！", "前排瓜子板凳备好！", "这把谁赢我押十包辣条！",
                "{p1} 和 {p2} 狭路相逢，大战一触即发！", "灯光就位，好戏正式开场！",
                "双方气场拉满，看谁先拿到先手！", "新的一局开始了，别眨眼！",
                "今天这场 {p1} vs {p2} 含金量拉满！", "拳脚无眼，准备迎接暴风雨！",
                "这组对决我能看一整天！", "经典宿命之战，直接开打！",
                "开局立回很重要，看谁先抢到中段！", "双方已经进入战斗姿态！",
                "买定离手，看好 {p1} 还是 {p2}？", "这把节奏感觉会非常快！",
                "热身结束，真刀真枪见真章！", "舞台交给了 {p1} 和 {p2}！",
                "观众席已经躁动起来了！", "谁能拿下这一局的主动权？",
                "格斗之魂燃烧起来吧！", "稳住呼吸，首击决定走势！",
                "{p1} 气势很足，{p2} 也不甘示弱！", "开打！让我看看你们的真实实力！",
                "这一回合火药味直接拉满！", "高手过招，一帧定胜负！",
                "前排打卡，坐等名场面诞生！", "双方距离拉开，试探正式开始！",
                "看看谁能先破掉对面的防御！", "这场对决绝对有看头！",
                "加油加油，打出最帅的连段！", "全神贯注，决战就此打响！",
                "这波匹配很有意思，拭目以待！", "双方眼神已经锁定目标！",
                "谁会先交第一管能量？", "开局别急，抓准破绽一套带走！",
                "赛场气氛已经烘托到位了！");

            putBuiltin("combo",
                "哇！{combo} 连击！根本停不下来！", "66666 {combo} Hit！",
                "手速爆炸，屏幕都要搓冒烟了！", "{combo} 连段丝滑得像德芙一样！",
                "这一套 {combo} Hit 直接把对面打懵了！", "连招衔接太丝滑了吧！",
                "浮空追击还在继续，已经 {combo} 连了！", "对面连受身的机会都没有！",
                "这波 {combo} 连击赏心悦目！", "手感彻底打热了！",
                "根本落不了地啊，{combo} Hit！", "这就是教科书级别的连段！",
                "伤害和观赏性同时拉满！", "连击数还在疯狂跳动！",
                "太凶残了，{combo} 连一套带节奏！", "这操作看着就解压！",
                "对面已经双手离开手柄了！", "{combo} Hit！节奏完全掌控！",
                "一顿输出如行云流水！", "这波连段确认太果断了！",
                "打得对面毫无还手之力！", "连招大师上线，{combo} 连！",
                "这帧数配这连段，视觉享受！", "华丽！{combo} Hit 完美衔接！",
                "一套连招直接打穿防线！", "这手速是真实存在的吗？",
                "疯狂输出，血条肉眼可见地掉！", "连击停不下来了，全场欢呼！",
                "太丝滑了，根本找不到断档！", "{combo} 连！这波必须给满分！",
                "打一套爽一套，格斗就该这么玩！", "精准确认接大套，漂亮！",
                "空中追打太帅了！", "对面已经被打成沙包了！",
                "节奏起飞，{combo} 连击达成！", "这连段肌肉记忆拉满！");

            putBuiltin("big_dmg",
                "一发 {dmg} 伤害！血条直接蒸发！", "核爆打击！裁判呢？",
                "这伤害是认真的吗？", "单发 {dmg}！血条瞬间消失术！",
                "好重的一拳，隔着屏幕都觉得疼！", "这一击直接改写局势！",
                "暴力美学！{dmg} 点毁灭伤害！", "血条：我刚才还在的啊！",
                "恐怖如斯，一发入魂！", "这是什么毁天灭地的火力！",
                "直接打掉一大截血，太狠了！", "重炮轰击，{dmg} 伤害拉满！",
                "这一招吃满谁顶得住啊！", "离谱的爆发力！",
                "血条蒸发器启动，{dmg} 伤害！", "这一下直接把人打清醒了！",
                "伤害数值炸裂屏幕！", "一招制敌的压迫感！",
                "对面防御一碎，直接吃满 {dmg}！", "太痛了，看着都替对面肉疼！",
                "这就是顶级爆发的威力！", "血压瞬间拉满的一击！",
                "重击命中，全场一片惊呼！", "这伤害简直不讲道理！",
                "一发核弹落地，{dmg}！", "刚猛无比，力量感爆棚！",
                "这招要是再吃一次就结束了！", "瞬间掉血，局势天翻地覆！",
                "真正的重拳出击！", "毁灭级打击，毫无花哨！",
                "这一脚/一拳直接踢进大动脉！", "血量告急，这爆发太离谱！",
                "震撼全场的一记重创！", "吃满这一套真的要命！",
                "暴力输出，简单粗暴！");

            putBuiltin("low_hp",
                "{extra} 丝血危险了！能不能翻盘？", "就差一下，稳住啊！",
                "心脏骤停的瞬间！", "{extra} 血条见底了，屏住呼吸！",
                "一碰就碎的血量，极限拉扯！", "丝血战神模式要开启了吗？",
                "千万别贪刀，抓一个失误就能翻！", "现在每一帧都是生死线！",
                "残血博弈才是格斗游戏的灵魂！", "{extra} 顶住啊，还有机会！",
                "差一点点就倒了，奇迹会出现吗？", "全场屏息凝神看这波残局！",
                "血皮还在跳动，决不放弃！", "一招定生死的极限时刻！",
                "残血反杀的剧本已经写好了？", "这时候心态谁稳谁就赢！",
                "{extra} 命悬一线，小心下段！", "摸到一下就结束，太刺激了！",
                "绝境之中最容易诞生神仙操作！", "血条只剩一条缝了！",
                "这就是心跳加速的感觉！", "防住！千万别被磨血带走！",
                "残血压力拉满，手心都出汗了！", "最后一口气，拼了！",
                "丝血锁血奇迹要来了吗？", "关键博弈，猜对一次就能逆转！",
                "{extra} 危险警报拉响！", "现在连普通技都能终结比赛！",
                "极限生存，每一秒都在走钢丝！", "别慌，冷静找破绽！",
                "最紧张的残血对峙来了！", "输赢就在下一秒！",
                "绝境反击的号角吹响了吗？", "稳住防御，等对面露出破绽！",
                "全场焦点都在这最后一滴血上！");

            putBuiltin("full_power",
                "{extra} 满气了！对面小心大招！", "终极奥义准备就绪！",
                "警告：高能反应！", "{extra} 能量条彻底爆满！",
                "大招蓄势待发，压迫感拉满！", "满气威慑，对面不敢乱动了！",
                "超级必杀随时可能倾泻而出！", "能量溢出，准备见证大场面！",
                "{extra} 手握满格资源，随时斩杀！", "核弹已经上膛，注意闪避！",
                "满气在手，天下我有！", "这时候谁先露破绽谁就没了！",
                "奥义槽亮了，全场欢呼准备！", "高能预警，准备接大招吧！",
                "能量拉满，华丽终结要来了吗？", "{extra} 气势瞬间暴涨！",
                "大招随时待命，空气都凝固了！", "资源拉满，这波肯定要放大！",
                "小心超必杀确反！", "满能量威压，对面步履维艰！",
                "终极杀招已经解锁！", "爆发就在一瞬间！",
                "把大招留到最帅的瞬间释放！", "满气状态下每一拳都是威胁！",
                "能量满格，决胜时刻临近！", "对面现在肯定慌得一批！",
                "大招槽已满，随时清空血条！", "高能警告，非战斗人员撤离！",
                "准备迎接全屏特效洗礼！", "{extra} 能量沸腾起来了！",
                "满气斩杀线已经覆盖全局！", "奥义就绪，一击定乾坤！",
                "这管气用好了直接翻盘！", "满气在身，底气十足！",
                "大招蓄满，胜负手出现了！");

            putBuiltin("super",
                "来了来了！超必杀技！", "全屏特效拉满！", "这帧数居然扛住了！",
                "奥义爆发！画面炸裂！", "帅呆了！超必杀特写！",
                "华丽终极技倾泻而出！", "这就是大招的压迫感！",
                "特效拉满，全场燃起来了！", "超必杀命中！伤害爆炸！",
                "必杀技演出太顶了！", "这一招直接把气氛推向最高潮！",
                "大招起手，风云变色！", "燃爆了！奥义全开！",
                "这就是格斗游戏最爽的瞬间！", "超杀特写，帅到没朋友！",
                "能量倾泻，势不可挡！", "这一波大招放得太果断了！",
                "华丽到窒息的必杀演出！", "全屏震撼，视觉冲击力拉满！",
                "终极奥义降临赛场！", "这大招特效简直经费在燃烧！",
                "超必杀确反，教科书级时机！", "一发超杀直接点燃全场！",
                "太霸气了，奥义宣判！", "必杀技出鞘，谁与争锋！",
                "这演出我看一百遍都不腻！", "大招糊脸，根本躲不开！",
                "超必杀连段收尾，完美！", "气浪翻涌，终极一击！",
                "这就是必杀技的浪漫！", "大招一出，胜负天平倾斜！",
                "全屏高光时刻！", "必杀演出直接封神！",
                "燃起来了，奥义炸屏！", "无敌大招，震撼全场！");

            putBuiltin("ko_fast",
                "光速 KO！这把太快了！", "十秒结束战斗，下一个！", "帅爆了直接带走！",
                "{extra} 干净利落拿下胜利！", "行云流水，转眼就结束了！",
                "速通大师上线，完全不拖泥带水！", "这效率也太恐怖了吧！",
                "还没看清就已经 KO 了！", "一鼓作气直接收割！",
                "{extra} 节奏无解，光速终结！", "这就是绝对的压制力！",
                "对手刚热身完比赛就结束了！", "干净利落的 KO，漂亮！",
                "雷厉风行，瞬间分出胜负！", "太快了，解说词都差点跟不上！",
                "一气呵成直接带走，帅！", "{extra} 强势拿下这一局！",
                "闪电战教科书！", "完全不给对手喘息的空间！",
                "利落终结，干脆漂亮！", "这局打得像按了快进键！",
                "瞬间爆炸，直接 KO！", "压制力拉满，轻松收下！",
                "疾风骤雨般的终结！", "{extra} 势如破竹！",
                "这一波进攻直接终结悬念！", "快准狠，毫无拖沓！",
                "KO 音效响起的那一刻太爽了！", "完美收官，干净利落！",
                "一锤定音，强势胜出！", "这就是速战速决的魅力！",
                "毫无悬念的终结一击！", "比赛结束，{extra} 笑到最后！",
                "节奏太快了，直接秒杀！", "漂亮的一击终结！");

            putBuiltin("comeback",
                "惊天丝血大翻盘！全场起立！", "这就是格斗游戏的魅力！", "逆风翻盘，封神之战！",
                "{extra} 绝境逆转，太不可思议了！", "丝血反杀！年度名场面预定！",
                "永不放弃就会有奇迹！", "大心脏！顶住压力完成逆转！",
                "从地狱杀回天堂，{extra} 封神！", "这一波翻盘直接载入史册！",
                "太励志了，血皮逆天改命！", "心态稳如泰山，极限翻盘！",
                "这就是残血战神的含金量！", "全场沸腾！奇迹真的发生了！",
                "对手以为稳了，结果被一套带走！", "惊心动魄的极限大逆转！",
                "谁说残血不能赢？{extra} 证明了一切！", "血压拉满，但结局太爽了！",
                "绝地反击，教科书级翻盘！", "这一局值得反复回看十遍！",
                "丝血锁血奇迹，太离谱了！", "真正的强者从不轻言放弃！",
                "逆风局打成顺风局，神仙操作！", "全场起立鼓掌，太精彩了！",
                "惊天逆转，戏剧性拉满！", "一滴血创造的奇迹！",
                "{extra} 硬生生把胜利抢了回来！", "这就是格斗赛场最燃的剧本！",
                "翻盘成功的瞬间鸡皮疙瘩起来了！", "极限操作，死里逃生反杀！",
                "不到最后一帧绝不认输！", "逆天翻盘，全场欢呼！",
                "大起大落，太刺激的对局！", "残局处理堪称艺术品！",
                "把不可能变成可能！", "神级逆转，实至名归！");

            putBuiltin("perfect",
                "完胜 Perfect！一滴血没掉！", "零封对手，降维打击！", "纯纯的实力碾压！",
                "{extra} 无伤通关，太恐怖了！", "满血 KO！对手甚至没摸到一下！",
                "完美的防御与进攻，无懈可击！", "滴血未损，统治级表现！",
                "这就是绝对实力的差距吗！", "Perfect！艺术品般的对局！",
                "{extra} 全程零失误拿下！", "满血胜利，压迫感窒息！",
                "无伤完胜，堪称教学录像！", "对手：我刚才是不是没按手柄？",
                "丝滑零封，太优雅了！", "完美掌控距离与节奏！",
                "连一点擦伤都没有，离谱！", "降维打击，完全不在一个频道！",
                "这就是巅峰状态的表现！", "满血收尾，帅得离谱！",
                "铜墙铁壁，一滴血不给！", "无伤胜出，全场致敬！",
                "完美无瑕的一局！", "{extra} 展现绝对统治力！",
                "零封局，干脆到令人发指！", "全程压着打，根本不给机会！",
                "教科书般的完胜！", "一尘不染的胜利！",
                "满血终结，太有面子了！", "实力悬殊的完美演示！",
                "完美节奏，对手毫无招架之力！", "无伤拿下，强得可怕！",
                "满分表现，挑不出任何毛病！", "金光闪闪的 Perfect！",
                "全程掌控雷电，零封！", "绝对压制，完美落幕！");

            putBuiltin("double_ko",
                "双双倒下！Double KO！", "世纪同归于尽！", "名场面打卡！",
                "两败俱伤！同时倒地太戏剧了！", "互换致命一击，谁也不让谁！",
                "罕见的 Double KO 诞生了！", "同帧相杀！这概率太低了吧！",
                "势均力敌到极致的结果！", "双双倒下，全场爆笑又震撼！",
                "这一帧可以截下来当壁纸了！", "真正意义上的旗鼓相当！",
                "同时出招同时倒地，太燃了！", "相爱相杀，一起躺平！",
                "裁判都懵了，两个一起倒！", "极限换血换出个平局！",
                "名场面+1，双 KO 奇观！", "谁也没占到便宜，硬碰硬！",
                "同归于尽的惨烈美学！", "两人的意志同时碰撞到极限！",
                "太罕见了，居然打出 Double KO！", "针尖对麦芒，双双倒地！",
                "这波互换太有节目效果了！", "完美同步的倒地瞬间！",
                "势均力敌的终极证明！", "双方同时打出最后一击！",
                "全场惊呼，居然同时 KO 了！", "格斗史上值得纪念的一刻！",
                "谁也不肯后退半步的结果！", "极限相杀，太震撼了！",
                "一起倒下，下一局再决雌雄！", "同步率 100% 的 Double KO！",
                "燃尽了，两人都拼到最后一刻！", "这剧本编剧都不敢这么写！",
                "双倒名场面，太精彩了！", "平分秋色，难解难分！");

            putBuiltin("idle",
                "走位很细腻，都在找破绽", "这波立回有点东西", "双方都在试探彼此距离",
                "空气突然安静，暴风雨前的宁静", "谁会先沉不住气出招？", "稳健的牵制与拉扯",
                "高手对决，细节全在立回里", "互相试探，谁也不敢乱跳", "节奏拉得很稳，耐心十足",
                "这波拉扯太考验基本功了", "都在等对方露出破绽的一瞬间", "眼神拉丝般的距离控制",
                "轻拳试探，随时准备确认连段", "中距离博弈非常胶着", "防得滴水不漏啊",
                "看看谁先打破僵局！", "稳住稳住，别急着送破绽", "双方能量都在慢慢积攒",
                "这波防守反击意识很强", "节奏放慢了，心理战开始了", "你进我退，教科书级立回",
                "都在算彼此的攻击距离", "这波牵制打得非常老道", "冷静观察，伺机而动",
                "看似平静，其实暗流涌动", "谁先抓到失误谁就起飞", "基本功非常扎实的一场对决",
                "这走位很灵性啊", "互相试探，火药味越来越浓", "防守拉满，很难找到突破口",
                "耐心比拼，看谁先破防", "双方都很谨慎，不敢轻易交大", "中段下段来回试探",
                "拉扯大师的较量", "节奏紧绷，随时可能爆发大团战", "精彩的对峙，细节拉满");
        }


        private void initBuiltinEn() {
            putBuiltin("start",
                "{p1} enters the arena against {p2}!", "Grab your popcorn, this match is live!",
                "{p1} vs {p2} — who takes this set?", "Round start! Watch the neutral game!",
                "Place your bets: {p1} or {p2}?", "High-level footsies incoming!",
                "Both fighters locked in and ready!", "Let's gooo! Show us some hype!",
                "Classic matchup right here!", "First hit is gonna set the pace!");
            putBuiltin("combo",
                "Clean {combo}-hit combo!", "SHEESH! {combo} hits and counting!",
                "Optimal route right there! {combo} hits!", "Execution on point! {combo}-hit string!",
                "That hit-confirm was crispy! {combo} hits!", "Don't drop it! {combo} hits!",
                "Hands are warm today! {combo} hits!", "Stylish {combo}-hit conversion!",
                "Locked in the blender! {combo} hits!", "Frame-perfect {combo}-hit combo!");
            putBuiltin("big_dmg",
                "MASSIVE {dmg} damage!", "WHOA! {dmg} DMG deleted that health bar!",
                "That punish hit like a truck! -{dmg}!", "Health bar just evaporated! {dmg} DMG!",
                "WHAT IS THAT DAMAGE?! {dmg}!", "Heavy counter! {dmg} damage off one touch!",
                "Ouch! Felt that {dmg} damage from here!", "Two-touch territory! {dmg} DMG!",
                "Absolute nuke! {dmg} damage!", "Brutal punish for {dmg} damage!");
            putBuiltin("low_hp",
                "ONE PIXEL LEFT! Hold the line!", "Magic pixel! One mistake and it's over!",
                "Heart rate through the roof right now!", "Chip damage danger! Stay sharp!",
                "Don't panic on magic pixel!", "Clutch factor check right now!",
                "One clean read turns this whole round around!", "Sweaty palms! Down to the wire!",
                "Last breath! Can they survive?!", "Every single frame matters now!");
            putBuiltin("full_power",
                "FULL METER! Danger zone activated!", "Max gauge! Watch out for raw super!",
                "Meter is glowing — big punish ready!", "Loaded with full bar! Don't jump!",
                "Super is on deck! Respect the meter!", "Full stock ready to cash out!",
                "Someone is about to eat a full-meter combo!", "Max power! Anything hits, it hurts!",
                "Careful! Full bar means instant death!", "Time to spend that meter!");
            putBuiltin("super",
                "SUPER ART! BIG FLASH!", "RAW SUPER! HYPE OVERLOAD!",
                "CINEMATIC FINISH INCOMING!", "LET IT RIP! MAXIMUM POWER!",
                "THE CROWD GOES WILD! HUGE SUPER!", "UNLEASHED! What a flash!",
                "Cash out the meter! Massive super!", "Pure spectacle! That super looks sick!",
                "NO MERCY! Full super activation!", "Hype level 1000! Super flash!");
            putBuiltin("ko_fast",
                "BLITZED! What a fast K.O.!", "Speedrun round! Over in a flash!",
                "Total domination! Didn't even blink!", "Steamrolled! Instant K.O.!",
                "Blink and you missed that round!", "Complete blowout!",
                "Too fast! That was surgical!", "Zero mercy, quick K.O.!",
                "Lightning pace! Round wrapped up fast!", "That was a robbery in broad daylight!");
            putBuiltin("comeback",
                "UNBELIEVABLE COMEBACK! FROM MAGIC PIXEL!", "THE REVERSE SWEEP! WHAT A CLUTCH!",
                "NEVER COUNT THEM OUT! INSANE COMEBACK!", "ICE IN THE VEINS! Clutch victory!",
                "Clip that! Comeback of the year!", "Pure mental fortitude! Turned it all around!",
                "From the brink of defeat to victory!", "ABSOLUTE CINEMA! What a turnaround!",
                "Miracle comeback! Chat is losing it!", "Heart of a champion!");
            putBuiltin("perfect",
                "FLAWLESS PERFECT! ZERO DAMAGE TAKEN!", "UNTOUCHABLE! CLEAN PERFECT!",
                "Not even a scratch! Pure mastery!", "100% HP Perfect! Respect!",
                "Download complete! Flawless round!", "Total read! Not a single hit landed!",
                "Textbook defense into Perfect K.O.!", "Squeaky clean Perfect!",
                "Masterclass! Zero damage!", "Absolute perfection!");
            putBuiltin("double_ko",
                "DOUBLE K.O.!! NO WAY!!", "MUTUAL DESTRUCTION! BOTH DOWN!",
                "Exact same frame! Double K.O.!", "You can't script this! Double K.O.!",
                "What are the odds?! Simultaneous trade!", "Both fighters hit the floor!",
                "Peak fighting games right here! Double K.O.!", "Frame-tied finish! Insane!",
                "Mutual trade to end the round!", "Historic Double K.O.!");
            putBuiltin("idle",
                "Great neutral spacing from both sides.", "Who's going to crack the defense first?",
                "Loving this match so far!", "Clean movement and footsies!",
                "Chat, who are you rooting for?", "Tight defense! Neither side giving an inch.",
                "Waiting for that whiff punish...", "The mind games are real!",
                "Solid fundamentals on display.", "Tense standoff in mid-screen!");
        }

        private void initBuiltinJa() {
            putBuiltin("start",
                "{p1} vs {p2}！試合開始！", "注目のカード来たー！",
                "どっちが勝つか予想しよう！{p1} か {p2} か！？", "立ち回り勝負、開幕！",
                "好カードすぎる！目が離せない！", "さあ、先手を取るのはどっちだ！",
                "気合十分！バトルスタート！", "熱い対戦になりそうだ！",
                "じっくり見届けよう！", "開幕の差し合い大事！");
            putBuiltin("combo",
                "うますぎる {combo} ヒットコンボ！", "出たー！{combo} 連撃！",
                "精度バツグン！{combo} ヒット！", "完璧なコンボ選択！{combo} ヒット！",
                "気持ちいい繋がり！{combo} ヒット！", "指が仕上がってる！{combo} ヒット！",
                "止められない {combo} 連撃！", "魅せコンボ炸裂！{combo} ヒット！",
                "ヒット確認完璧！{combo} ヒット！", "鮮やかな {combo} ヒット！");
            putBuiltin("big_dmg",
                "えぐい火力！{dmg} ダメージ！", "体力ごっそり消えた！{dmg}！",
                "痛すぎる一撃！{dmg} ダメージ！", "とんでもない破壊力！{dmg}！",
                "ワンタッチで {dmg} はヤバい！", "確定反撃が重すぎる！{dmg}！",
                "一気に形勢が変わる {dmg} ダメージ！", "超火力炸裂！{dmg}！",
                "これは効いた！{dmg} ダメージ！", "見事な大ダメージ！{dmg}！");
            putBuiltin("low_hp",
                "ドット体力！まだ終わってない！", "残りわずか！一撃圏内！",
                "緊張感MAX！息を呑む展開！", "削り注意！集中して！",
                "ここから逆転あるぞ！", "心臓に悪いミリ残り！",
                "ワンミス即終了の極限状態！", "粘れー！まだ勝てる！",
                "手に汗握る最終局面！", "魂のミリ耐え！");
            putBuiltin("full_power",
                "ゲージMAX！大技に警戒！", "フルゲージ溜まったぞ！",
                "超必殺技いつでも撃てる状態！", "ゲージ満タン！迂闊に飛べない！",
                "火力全開の準備完了！", "ぶっぱなし警戒！ゲージMAX！",
                "ここぞの一撃が来るか！？", "MAXゲージの圧がすごい！",
                "リーサル圏内！ゲージ満タン！", "切り札が光ってる！");
            putBuiltin("super",
                "超必殺技キターーー！！", "ド派手な演出！最高に熱い！",
                "渾身の大技炸裂！！", "ぶち込んだー！！超必殺！",
                "会場が沸く一撃！！", "決まったら終わるぞこれ！！",
                "ゲージ全開放！ロマン砲！", "完璧なタイミングの超必殺！",
                "迫力満点！！かっこよすぎる！", "最高潮の盛り上がり！");
            putBuiltin("ko_fast",
                "速攻KO！一瞬で決まった！", "圧倒的スピード決着！",
                "まばたき厳禁の電光石火KO！", "止まらない猛攻で即フィニッシュ！",
                "完璧なペース配分で速攻勝利！", "圧倒的すぎる！秒殺KO！",
                "勢いが凄まじい！", "鮮やかな短期決戦！",
                "一瞬の隙を見逃さなかった！", "電撃的なフィニッシュ！");
            putBuiltin("comeback",
                "うおおお大逆転！！鳥肌立った！！", "ドットからの奇跡の逆転劇！！",
                "諦めない心が勝った！！神試合！！", "これぞ格ゲーの醍醐味！大逆転！",
                "心臓強すぎる！完璧なクラッチ！", "まさに劇的フィニッシュ！！",
                "伝説に残る逆転勝利！！", "土壇場での読み勝ち！凄すぎる！",
                "信じられない展開！大逆転KO！", "神プレイ炸裂！！");
            putBuiltin("perfect",
                "パーフェクトKO！！無傷の完勝！！", "一発ももらわない完全勝利！",
                "完全に読み切ってる！パーフェクト！", "鉄壁の守りからのパーフェクト！",
                "美しすぎる完封勝利！", "一切隙なし！ノーダメージ！",
                "格が違う動き！パーフェクト！", "完璧すぎて言葉が出ない！",
                "鮮やかなノーミス勝利！", "圧巻のパーフェクト！");
            putBuiltin("double_ko",
                "ダブルKO！？同時相打ち！！", "奇跡の同時ダウン！！",
                "こんなことある！？ダブルKO！", "完璧に同フレーム！熱すぎる！",
                "筋書きのないドラマ！ダブルKO！", "両者譲らず相打ち決着！",
                "神展開！同時KO！！", "まさに互角の死闘！",
                "会場騒然のダブルKO！", "激アツの相打ちフィニッシュ！");
            putBuiltin("idle",
                "丁寧な差し合いが続いてるね。", "どっちが先に崩すか注目！",
                "読み合いが深くて面白い！", "ガードが堅い！",
                "いい緊張感だなぁ。", "距離調整がうまい！",
                "次の展開が楽しみ！", "お互い様子見からの仕掛け待ち。",
                "熱い試合で目が離せない！", "ナイスファイト！");
        }

        private void initBuiltinZhTw() {
            putBuiltin("start",
                "{p1} 登場，對陣 {p2}！", "前排爆米花準備好，大戰開打！",
                "{p1} 和 {p2} 狹路相逢，誰能拿下這局？", "燈光就位，好戲正式開場！",
                "雙方氣勢拉滿，看誰先搶到先手！", "新的一局開始了，別眨眼！",
                "這組對決含金量超高！");
            putBuiltin("combo",
                "漂亮！{combo} 連擊行雲流水！", "手速爆發！{combo} 連段根本停不下來！",
                "這波確認太絲滑了，{combo} Hits！", "太秀了！{combo} 連擊直接拉滿！",
                "教科書級別的 {combo} 連段！", "節奏全掌控住了，{combo} 連擊！",
                "精彩連招！{combo} Hits！");
            putBuiltin("big_dmg",
                "超高爆發！瞬間打出 {dmg} 傷害！", "血條直接蒸發一截！{dmg} 傷害！",
                "這波確反太痛了！{dmg} 傷害！", "一拳重擊！{dmg} 傷害拉滿！",
                "傷害太誇張了！{dmg}！", "這下打得太扎實了，-{dmg}！",
                "重創對手！{dmg} 傷害！");
            putBuiltin("low_hp",
                "絲血極限！心跳加速中！", "就差最後一下，千萬別失誤！",
                "絕境時刻，看能不能反殺！", "絲血不慌，一個抓破綻就能翻盤！",
                "太刺激了，全場屏住呼吸！", "防禦拉滿，頂住這波攻勢！",
                "最後一口氣，勝負就在一瞬間！");
            putBuiltin("full_power",
                "能量全滿！小心大招突襲！", "滿氣狀態，隨時準備爆發！",
                "氣槽亮起來了，壓迫感十足！", "資源全滿，這波抓到直接帶走！",
                "大招已就緒，別輕易跳入！", "滿氣威懾力拉滿！",
                "準備見證高燃時刻！");
            putBuiltin("super",
                "超必殺技發動！全場沸騰！", "大招特寫來了！太帥了！",
                "全力一擊！震撼全場！", "這發超殺時機太絕了！",
                "特效拉滿，火力全開！", "燃起來了！超必殺炸裂！",
                "毫無保留的終極一擊！");
            putBuiltin("ko_fast",
                "閃電速勝！乾淨俐落 KO！", "節奏太快了，轉眼間結束戰鬥！",
                "完全壓制！速戰速決！", "根本不給喘息空間，直接帶走！",
                "一氣呵成的快攻 KO！", "太俐落了，速推拿下！",
                "勢如破竹的終結！");
            putBuiltin("comeback",
                "史詩級絲血大翻盤！太不可思議了！", "絕境逆轉！這心態太穩了！",
                "奇蹟翻盤！全場起立鼓掌！", "不到最後一刻永不放棄！",
                "這波反殺可以載入集錦！", "太神了！硬生生把局勢扳回來！",
                "極限逆轉勝，燃爆全場！");
            putBuiltin("perfect",
                "無傷 Perfect！完美完封！", "一滴血都沒掉，統治級表現！",
                "滴水不漏的防守，完美勝利！", "全場壓制，零失誤 Perfect！",
                "太強了，完全摸不到邊！", "教科書般的無傷完勝！",
                "絕對的實力碾壓！");
            putBuiltin("double_ko",
                "雙重 KO！雙方同時倒地！", "同幀互換！太戲劇化了！",
                "竟然打出 Double KO！名場面誕生！", "勢均力敵的極致對撞！",
                "這機率太低了，雙雙倒下！", "太精彩了，毫釐之間的同步擊倒！",
                "格鬥遊戲最熱血的雙重 KO！");
            putBuiltin("idle",
                "雙方立回非常謹慎，互相試探中。", "防守都很嚴密，看誰先露出破綻。",
                "這場對局節奏很棒！", "細節拉滿，高手過招！",
                "中距離博弈太有看頭了。", "大家看好哪一邊？",
                "屏息以待下一波交鋒！");
        }

        private void initBuiltinKo() {
            putBuiltin("start",
                "{p1} 대 {p2}! 경기 시작합니다!", "꿀잼 매치업 왔다! 누가 이길까?",
                "{p1} vs {p2}, 과연 승자는?", "라운드 시작! 눈 떼지 마세요!",
                "긴장감 최고조! 배틀 스타트!", "화끈한 한 판 기대합니다!",
                "선공을 잡는 쪽이 유리합니다!");
            putBuiltin("combo",
                "깔끔한 {combo} 콤보!", "미쳤다! {combo} 히트 연타!",
                "손 풀렸네요! {combo} 콤보 작렬!", "완벽한 히트 확인! {combo} 히트!",
                "쉴 틈 없는 {combo} 연격!", "화려한 {combo} 콤보!",
                "정확도 100%! {combo} 히트!");
            putBuiltin("big_dmg",
                "엄청난 딜량! {dmg} 대미지!", "체력바가 녹았어요! {dmg}!",
                "묵직한 카운터! {dmg} 대미지!", "한 방에 {dmg} 실화냐?!",
                "치명적인 반격! -{dmg}!", "화력 미쳤다! {dmg} 대미지!",
                "제대로 꽂혔습니다! {dmg}!");
            putBuiltin("low_hp",
                "실피 생존! 한 방 싸움입니다!", "심장 쫄깃한 극한 상황!",
                "실수 한 번이면 끝! 집중!", "역전 각 나오나요?!",
                "마지막까지 버텨라!", "숨 막히는 실피 대치!",
                "한 번만 잡으면 뒤집는다!");
            putBuiltin("full_power",
                "게이지 풀충전! 필살기 조심!", "풀게이지 압박 장난 아니네요!",
                "초필살기 준비 완료!", "게이지 꽉 찼습니다! 점프 금지!",
                "한 방 노리고 있습니다!", "자원 풀장착! 위험 구간!",
                "언제 터질지 모르는 풀게이지!");
            putBuiltin("super",
                "초필살기 작렬!! 연출 대박!!", "터졌다!! 초강력 필살기!!",
                "화려한 피니시 각!!", "풀파워 해방!! 엄청납니다!!",
                "타이밍 기가 막히네요!!", "분위기 최고조!! 초필살기!!",
                "피할 곳 없는 일격!!");
            putBuiltin("ko_fast",
                "초고속 K.O.! 눈 깜짝할 새 끝!", "압도적인 스피드 승리!",
                "숨 쉴 틈도 없는 속공 K.O.!", "완벽한 초반 장악!",
                "순식간에 라운드 종료!", "거침없는 폭풍 몰아치기!",
                "시원한 속전속결!");
            putBuiltin("comeback",
                "대역전극!! 실피에서 이걸 뒤집네!!", "미쳤다!! 올해의 클러치!!",
                "포기하지 않은 자의 승리!!", "극적인 대역전 K.O.!!",
                "소름 돋는 멘탈!! 완벽한 반전!!", "이게 격투 게임의 맛이죠!!",
                "기적 같은 역전승!!");
            putBuiltin("perfect",
                "퍼펙트 K.O.!! 노대미지 완승!!", "한 대도 안 맞았어요! 완벽!",
                "완전한 심리전 압승! 퍼펙트!", "철벽 방어 후 퍼펙트 승리!",
                "흠잡을 데 없는 경기력!", "압도적인 실력 차이!",
                "깔끔한 무결점 승리!");
            putBuiltin("double_ko",
                "더블 K.O.!! 동시 다운!!", "말도 안 돼! 같은 프레임 상쇄!!",
                "명장면 탄생! 더블 K.O.!!", "한 치의 양보도 없는 맞대결!",
                "역대급 동시 격파!!", "영화 같은 더블 K.O.!!",
                "서로 동시에 쓰러졌습니다!");
            putBuiltin("idle",
                "치열한 거리 싸움이 이어집니다.", "누가 먼저 가드를 뚫을까요?",
                "수비가 정말 탄탄하네요!", "심리전 팽팽합니다!",
                "멋진 경기 운영이에요!", "다음 한 수가 중요합니다!",
                "긴장감 넘치는 중거리 대치!");
        }

        private void initBuiltinEs() {
            putBuiltin("start",
                "¡{p1} contra {p2}! ¡Que comience el combate!", "¡Combate de alto nivel en vivo!",
                "¿Quién gana este duelo: {p1} o {p2}?", "¡Arranca el round! ¡Atentos al neutral!",
                "¡Preparen las palomitas!", "¡Ambos luchadores listos para la acción!",
                "¡Vamos allá! ¡Duelo clásico!");
            putBuiltin("combo",
                "¡Brutal combo de {combo} golpes!", "¡Imparable! ¡{combo} hits seguidos!",
                "¡Qué ejecución tan limpia! {combo} golpes!", "¡Lo tiene atrapado! {combo} hits!",
                "¡Combo con estilo! {combo} golpes!", "¡Precisión total! {combo} hits!",
                "¡Qué castigo! {combo} golpes!");
            putBuiltin("big_dmg",
                "¡DAÑO MASIVO de {dmg}!", "¡Le borró la barra de vida! -{dmg}!",
                "¡Qué castigo tan bestia! {dmg} de daño!", "¡Un solo golpe y {dmg} menos!",
                "¡Tremendo impacto! {dmg} DMG!", "¡Golpe demoledor de {dmg}!",
                "¡Dolor puro! {dmg} de daño!");
            putBuiltin("low_hp",
                "¡A un píxel de vida! ¡Qué tensión!", "¡Un error y se acaba!",
                "¡Pulso al máximo en la arena!", "¡Todavía hay esperanza de remontada!",
                "¡Defensa al límite!", "¡No parpadeen, esto arde!",
                "¡Último aliento en el round!");
            putBuiltin("full_power",
                "¡Barra de poder al MÁXIMO!", "¡Cuidado con el Súper!",
                "¡Energía completa lista para castigar!", "¡No saltes, tiene barra llena!",
                "¡Peligro inminente con barra al 100%!", "¡Listo para desatar el máximo poder!",
                "¡Presión total con la barra llena!");
            putBuiltin("super",
                "¡SÚPER ATAQUE! ¡QUÉ ESPECTÁCULO!", "¡DESTELLO MÁXIMO! ¡HYPE TOTAL!",
                "¡Desatando todo el poder!", "¡Qué momento para lanzar el Súper!",
                "¡El público enloquece!", "¡Golpe definitivo en camino!",
                "¡Sin piedad! ¡Súper activado!");
            putBuiltin("ko_fast",
                "¡K.O. RELÁMPAGO! ¡Terminó en segundos!", "¡Dominio absoluto y rápido!",
                "¡No le dio ni un respiro!", "¡Victoria exprés impecable!",
                "¡Velocidad imparable!", "¡Paliza relámpago!",
                "¡Finiquitado en un abrir y cerrar de ojos!");
            putBuiltin("comeback",
                "¡REMONTADA HISTÓRICA DESDE UN PÍXEL!", "¡QUÉ LOCURA DE COMEBACK!",
                "¡Nunca lo den por vencido!", "¡Nervios de acero para remontar!",
                "¡Clipéenlo ya! ¡Remontada del año!", "¡Vuelta al marcador espectacular!",
                "¡Corazón de campeón!");
            putBuiltin("perfect",
                "¡PERFECTO! ¡CERO DAÑO RECIBIDO!", "¡Intocable en este round!",
                "¡Lectura total y victoria limpia!", "¡Maestría absoluta! ¡Perfect!",
                "¡Ni un rasguño!", "¡Defensa impenetrable!",
                "¡Round de manual!");
            putBuiltin("double_ko",
                "¡DOBLE K.O.! ¡INCREÍBLE!", "¡Ambos caen en el mismo instante!",
                "¡Intercambio simultáneo épico!", "¡Nadie cede ni un milímetro!",
                "¡Qué momento tan raro! ¡Double K.O.!", "¡Final de infarto!",
                "¡Empate explosivo!");
            putBuiltin("idle",
                "Gran control de distancias de ambos.", "¿Quién romperá la guardia primero?",
                "¡Qué buen nivel estamos viendo!", "Defensa muy sólida.",
                "Juego mental intenso en el centro.", "Esperando el castigo perfecto...",
                "¡El combate está muy parejo!");
        }

        private void initBuiltinPt() {
            putBuiltin("start",
                "{p1} contra {p2}! A luta começou!", "Prepara a pipoca que o duelo vai ser insano!",
                "Quem leva essa: {p1} ou {p2}?", "Round iniciado! Olha o neutro!",
                "Dois gigantes na arena!", "Boraaa! Queremos hype!",
                "Confronto clássico na tela!");
            putBuiltin("combo",
                "Lindo combo de {combo} hits!", "ABSURDO! {combo} golpes sem errar!",
                "Execução cirúrgica! {combo} hits!", "Não solta mais! {combo} hits!",
                "Combo estiloso demais! {combo} golpes!", "Mão quente hoje! {combo} hits!",
                "Que punição! {combo} hits!");
            putBuiltin("big_dmg",
                "DANO COLOSSAL de {dmg}!", "Derreteu a barra de vida! -{dmg}!",
                "Que patada! {dmg} de dano!", "Um toque e foi {dmg} embora!",
                "Dano absurdo! {dmg}!", "Punição pesadíssima! {dmg}!",
                "Sentiu daqui esse {dmg} de dano!");
            putBuiltin("low_hp",
                "NO PIXEL DE VIDA! Segura o coração!", "Um erro agora e já era!",
                "Tensão total na arena!", "Acredita na virada!",
                "Defesa impecável sob pressão!", "Cada frame conta agora!",
                "Último suspiro no round!");
            putBuiltin("full_power",
                "BARRA CHEIA! Perigo máximo!", "Cuidado com o Super!",
                "Energia no talo! Não pula!", "Barra 100% pronta pra punir!",
                "Pressão absurda com barra cheia!", "Hora de gastar essa barra!",
                "Qualquer acerto agora dói muito!");
            putBuiltin("super",
                "SUPER ESPECIAL!! QUE BRILHO!!", "SOLTOU TUDO!! HYPE NO TETO!!",
                "Cinema puro esse Super!", "A galera vai à loucura!!",
                "Timing perfeito no Super!!", "Sem piedade!! Poder máximo!!",
                "Que golpe espetacular!!");
            putBuiltin("ko_fast",
                "K.O. RELÂMPAGO! Acabou num piscar de olhos!", "Atropelo total!",
                "Nem deixou respirar!", "Ritmo alucinante! Vitória rápida!",
                "Domínio absoluto do começo ao fim!", "Speedrun de round!",
                "Finalização cirúrgica!");
            putBuiltin("comeback",
                "VIRADA ÉPICA DO PIXEL DE VIDA!!", "QUE CLUTCH ABSURDO!!",
                "Nunca duvide até o K.O.!!", "Sangue frio demais nessa virada!!",
                "Clipa isso agora!! Virada do ano!!", "Coração de campeão!!",
                "Reviravolta inacreditável!!");
            putBuiltin("perfect",
                "PERFECT IMPECÁVEL!! ZERO DANO!!", "Intocável nesse round!",
                "Leitura perfeita de jogo!", "Nem um arranhão! Aula!",
                "Defesa de aço e Perfect limpo!", "Domínio total!",
                "Perfeição absoluta!");
            putBuiltin("double_ko",
                "DOUBLE K.O.!! OS DOIS CAÍRAM!!", "Troca simultânea no mesmo frame!!",
                "Não dá pra inventar isso! Double K.O.!", "Que momento histórico!!",
                "Ninguém arredou o pé!", "Final explosivo!!",
                "Empate insano!");
            putBuiltin("idle",
                "Excelente controle de espaço dos dois lados.", "Quem vai quebrar a defesa primeiro?",
                "Luta muito técnica até agora!", "Guarda fechadíssima!",
                "Jogo mental pegando fogo!", "Esperando aquela brecha...",
                "Confronto super equilibrado!");
        }

        private void initBuiltinRu() {
            putBuiltin("start",
                "{p1} против {p2}! Бой начался!", "Попкорн готов, погнали!",
                "На кого ставите: {p1} или {p2}?", "Раунд стартовал! Смотрим на нейтрал!",
                "Отличный матчап!", "Оба бойца заряжены на победу!",
                "Жаркая схватка прямо сейчас!");
            putBuiltin("combo",
                "Четкое комбо на {combo} ударов!", "Мощно! {combo} хитов подряд!",
                "Идеальное исполнение! {combo} ударов!", "Не отпускает! {combo} хитов!",
                "Стильная серия! {combo} ударов!", "Техника на высоте! {combo} хитов!",
                "Красивейшее комбо — {combo}!");
            putBuiltin("big_dmg",
                "ОГРОМНЫЙ урон — {dmg}!", "Полоска здоровья просто исчезла! -{dmg}!",
                "Жесткое наказание на {dmg}!", "Один заход — и минус {dmg}!",
                "Вот это мощь! {dmg} урона!", "Сокрушительный удар! {dmg}!",
                "Больно смотреть! -{dmg}!");
            putBuiltin("low_hp",
                "Последний пиксель здоровья! Держись!", "Одна ошибка — и конец раунда!",
                "Напряжение зашкаливает!", "Шанс на камбэк еще есть!",
                "На грани! Полная концентрация!", "Каждый кадр решает исход!",
                "На последнем дыхании!");
            putBuiltin("full_power",
                "ПОЛНАЯ ШКАЛА! Осторожно, супер!", "Максимум энергии — опасный момент!",
                "Супер готов к запуску!", "Не прыгай, шкала забита!",
                "Давление на максимуме!", "Пора тратить метр!",
                "Любое касание сейчас смертельно!");
            putBuiltin("super",
                "СУПЕРПРИЕМ!! ВОТ ЭТО ВСПЫШКА!!", "МОЩНЕЙШАЯ УЛЬТА!!",
                "Зрелищный момент! Зал ревет!!", "Идеальный тайминг супера!!",
                "На всю мощь!! Красота!!", "Без пощады!! Супер активирован!!",
                "Эпичный размен энергией!!");
            putBuiltin("ko_fast",
                "МОЛНИЕНОСНЫЙ К.О.! За считанные секунды!", "Тотальное доминирование!",
                "Даже моргнуть не успели!", "Спидран раунда!",
                "Сокрушительный блицкриг!", "Быстрая и чистая победа!",
                "Ни шанса на передышку!");
            putBuiltin("comeback",
                "НЕВЕРОЯТНЫЙ КАМБЭК С ПИКСЕЛЯ!!", "СТАЛЬНЫЕ НЕРВЫ! КАКОЙ КЛАТЧ!!",
                "Никогда не сдавайся! Великий разворот!", "Вытащил мертвый раунд!!",
                "В хайлайты года!!", "Сердце чемпиона!!",
                "Фантастическое спасение!!");
            putBuiltin("perfect",
                "ИДЕАЛЬНЫЙ PERFECT!! БЕЗ УРОНА!!", "Ни царапины! Мастер-класс!",
                "Полное чтение соперника!", "Непробиваемая защита и Perfect!",
                "Безупречный раунд!", "Чистейшая победа!",
                "Абсолютное превосходство!");
            putBuiltin("double_ko",
                "ДВОЙНОЙ К.О.!! ОДНОВРЕМЕННО!!", "Кадр в кадр! Невероятно!!",
                "Взаимный нокаут! Исторический момент!", "Оба на полу!!",
                "Такое нарочно не придумаешь!", "Взрывная концовка!!",
                "Настоящая классика файтингов!");
            putBuiltin("idle",
                "Отличный контроль дистанции.", "Кто первый пробьет защиту?",
                "Очень плотный и техничный бой!", "Крепкий блок с обеих сторон!",
                "Игры разума в самом разгаре.", "Ждем ошибку для наказания...",
                "Напряженное противостояние!");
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
            if (text == null || text.trim().isEmpty()) return L("内容为空");
            if (AD_PATTERN.matcher(text).find()) return L("含网址或联系方式");
            String norm = normalize(text);
            for (int i = 0; i < norm.length(); i++) {
                TrieNode cur = dfaRoot;
                for (int j = i; j < norm.length(); j++) {
                    cur = cur.next.get(norm.charAt(j));
                    if (cur == null) break;
                    if (cur.end) return L("命中敏感词");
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

        private List<String> getEffectiveLinesLocked(String evt) {
            ensureLanguageSyncedLocked();
            Map<String, List<String>> langEdited = editedByLang.get(loadedLangCode);
            if (langEdited != null && langEdited.containsKey(evt)) {
                List<String> ov = langEdited.get(evt);
                return ov != null ? new ArrayList<>(ov) : new ArrayList<>();
            }
            LinkedHashSet<String> set = new LinkedHashSet<>();
            List<String> u = user.get(evt);
            if (u != null) set.addAll(u);
            List<String> pd = patchDict.get(evt);
            if (pd != null) set.addAll(pd);
            List<String> c = cloud.get(evt);
            if (c != null) set.addAll(c);
            if (patchDict.isEmpty() || set.isEmpty()) {
                List<String> b = builtin.get(evt);
                if (b != null) set.addAll(b);
            }
            return new ArrayList<>(set);
        }

        List<String> getEffectiveLines(String evt) {
            synchronized (lock) {
                return getEffectiveLinesLocked(evt);
            }
        }

        void saveEditedCategory(String evt, List<String> lines) {
            synchronized (lock) {
                ensureLanguageSyncedLocked();
                Map<String, List<String>> langMap = editedByLang.get(loadedLangCode);
                if (langMap == null) {
                    langMap = new HashMap<>();
                    editedByLang.put(loadedLangCode, langMap);
                }
                langMap.put(evt, new ArrayList<>(lines));
                recentHistory.remove(evt);
                saveEditedByLangToPrefs();
            }
        }

        void resetEditedCategory(String evt) {
            synchronized (lock) {
                ensureLanguageSyncedLocked();
                Map<String, List<String>> langMap = editedByLang.get(loadedLangCode);
                if (langMap != null) {
                    langMap.remove(evt);
                    saveEditedByLangToPrefs();
                }
                user.remove(evt);
                saveMapToPrefs(KEY_USER_DICT, user);
                recentHistory.remove(evt);
            }
        }

        void resetAllLocalEdits() {
            synchronized (lock) {
                user.clear();
                editedByLang.clear();
                recentHistory.clear();
                prefs.edit().remove(KEY_USER_DICT).remove(KEY_EDITED_DICT).apply();
            }
        }

        private void saveEditedByLangToPrefs() {
            try {
                JSONObject root = new JSONObject();
                for (Map.Entry<String, Map<String, List<String>>> le : editedByLang.entrySet()) {
                    JSONObject langObj = new JSONObject();
                    for (Map.Entry<String, List<String>> ce : le.getValue().entrySet()) {
                        JSONArray a = new JSONArray();
                        for (String s : ce.getValue()) a.put(s);
                        langObj.put(ce.getKey(), a);
                    }
                    root.put(le.getKey(), langObj);
                }
                prefs.edit().putString(KEY_EDITED_DICT, root.toString()).apply();
            } catch (Exception ignored) {}
        }

        private void loadEditedByLangFromPrefs() {
            editedByLang.clear();
            String raw = prefs.getString(KEY_EDITED_DICT, "");
            if (raw == null || raw.isEmpty()) return;
            try {
                JSONObject root = new JSONObject(raw);
                Iterator<String> langs = root.keys();
                while (langs.hasNext()) {
                    String lang = langs.next();
                    JSONObject langObj = root.optJSONObject(lang);
                    if (langObj == null) continue;
                    Map<String, List<String>> catMap = new HashMap<>();
                    Iterator<String> cats = langObj.keys();
                    while (cats.hasNext()) {
                        String cat = cats.next();
                        JSONArray a = langObj.optJSONArray(cat);
                        if (a == null) continue;
                        List<String> list = new ArrayList<>();
                        for (int i = 0; i < a.length(); i++) {
                            String s = a.optString(i, "").trim();
                            if (!s.isEmpty()) list.add(s);
                        }
                        catMap.put(cat, list);
                    }
                    editedByLang.put(lang, catMap);
                }
            } catch (Exception ignored) {}
        }

        CloudDiffResult computeAdditiveCloudDiff(String primaryUrl, String mirrorUrl) {
            CloudDiffResult res = new CloudDiffResult();
            String activeLang = detectActiveLangCode();
            res.langCode = activeLang;

            Map<String, List<String>> remoteMap = new LinkedHashMap<>();
            String body = httpGet(primaryUrl);
            if (body == null || body.isEmpty()) body = httpGet(mirrorUrl);
            if (body != null && !body.isEmpty()) {
                try {
                    JSONObject o = new JSONObject(body);
                    res.cloudFetched = true;
                    JSONObject dict = null;
                    if (o.has("lang_events")) {
                        JSONObject le = o.optJSONObject("lang_events");
                        if (le != null) {
                            dict = le.optJSONObject(activeLang);
                            if (dict == null && !"zh".equals(activeLang)) dict = le.optJSONObject("en");
                        }
                    }
                    if (dict == null && o.has("events_" + activeLang)) {
                        dict = o.optJSONObject("events_" + activeLang);
                    }
                    if (dict == null && "zh".equals(activeLang)) {
                        dict = o.has("events") ? o.optJSONObject("events") : o;
                    }
                    if (dict != null) {
                        Iterator<String> keys = dict.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            JSONArray arr = dict.optJSONArray(k);
                            if (arr == null) continue;
                            List<String> list = new ArrayList<>();
                            for (int i = 0; i < arr.length(); i++) {
                                String s = arr.optString(i, "").trim();
                                if (!s.isEmpty()) list.add(s);
                            }
                            remoteMap.put(k, list);
                        }
                    }
                } catch (Exception ignored) {}
            }

            // 严格只增不减对比：云端已有项永远保留；本地新增且不在云端且过审的项加入 additions；重复项自动忽略
            synchronized (lock) {
                ensureLanguageSyncedLocked();
                LinkedHashSet<String> allCats = new LinkedHashSet<>();
                for (String k : EVENT_KEYS) allCats.add(k);
                allCats.addAll(remoteMap.keySet());

                for (String cat : allCats) {
                    List<String> remoteList = remoteMap.get(cat);
                    LinkedHashSet<String> remoteSet = new LinkedHashSet<>();
                    if (remoteList != null) remoteSet.addAll(remoteList);

                    List<String> localList = getEffectiveLinesLocked(cat);
                    Set<String> localSet = new HashSet<>(localList);

                    List<String> merged = new ArrayList<>(remoteSet);
                    List<String> added = new ArrayList<>();

                    // 统计云端有而本地没有的词条（原样保留，绝不删减）
                    for (String rs : remoteSet) {
                        if (!localSet.contains(rs)) {
                            res.preservedCloudOnlyCount++;
                        }
                    }

                    // 检查本地词条：云端没有则新增，云端已有则无视
                    for (String ls : localList) {
                        String trimmed = ls.trim();
                        if (trimmed.isEmpty()) continue;
                        if (remoteSet.contains(trimmed)) {
                            res.ignoredDuplicates++;
                        } else if (checkSensitive(trimmed) != null) {
                            res.blockedSensitive++;
                        } else {
                            remoteSet.add(trimmed);
                            merged.add(trimmed);
                            added.add(trimmed);
                            res.newAddedCount++;
                        }
                    }

                    if (!added.isEmpty()) res.additions.put(cat, added);
                    if (!merged.isEmpty()) res.mergedAdditive.put(cat, merged);
                }
            }
            return res;
        }

        String pickLine(String evt, String p1, String p2, int combo, int dmg, String extra) {
            List<String> pool;
            String raw;
            synchronized (lock) {
                pool = getEffectiveLinesLocked(evt);
                if (pool.isEmpty()) return null;

                List<String> recent = recentHistory.get(evt);
                if (recent == null) {
                    recent = new ArrayList<>();
                    recentHistory.put(evt, recent);
                }

                // 近期防重复抽取：优先从未在最近 12 条内出现过的候选里随机
                List<String> fresh = new ArrayList<>();
                for (int i = 0; i < pool.size(); i++) {
                    String cand = pool.get(i);
                    if (!recent.contains(cand)) fresh.add(cand);
                }
                List<String> target = fresh.isEmpty() ? pool : fresh;
                raw = target.get(rng.nextInt(target.size()));

                recent.add(raw);
                int maxKeep = Math.min(12, Math.max(1, pool.size() / 2));
                while (recent.size() > maxKeep) recent.remove(0);
            }
            return raw.replace("{p1}", p1 != null ? p1 : "P1")
                    .replace("{p2}", p2 != null ? p2 : "P2")
                    .replace("{combo}", String.valueOf(combo))
                    .replace("{dmg}", String.valueOf(dmg))
                    .replace("{extra}", extra != null ? extra : (p1 != null ? p1 : "P1"));
        }

        void addUserLine(String evt, String line) {
            synchronized (lock) {
                ensureLanguageSyncedLocked();
                Map<String, List<String>> langMap = editedByLang.get(loadedLangCode);
                if (langMap != null && langMap.containsKey(evt)) {
                    List<String> ov = langMap.get(evt);
                    if (ov != null && !ov.contains(line)) {
                        ov.add(line);
                        saveEditedByLangToPrefs();
                    }
                    return;
                }
                List<String> list = user.get(evt);
                if (list == null) {
                    list = new ArrayList<>();
                    user.put(evt, list);
                }
                if (!list.contains(line)) {
                    list.add(line);
                    saveMapToPrefs(KEY_USER_DICT, user);
                }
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
                String activeLang = detectActiveLangCode();
                Map<String, List<String>> parsed = new HashMap<>();
                JSONObject dict = null;
                if (o.has("lang_events")) {
                    JSONObject le = o.optJSONObject("lang_events");
                    if (le != null) {
                        dict = le.optJSONObject(activeLang);
                        if (dict == null && !"zh".equals(activeLang)) dict = le.optJSONObject("en");
                    }
                }
                if (dict == null && o.has("events_" + activeLang)) {
                    dict = o.optJSONObject("events_" + activeLang);
                }
                if (dict == null && "zh".equals(activeLang)) {
                    dict = o.has("events") ? o.optJSONObject("events") : o;
                }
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