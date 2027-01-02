package org.libsdl.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * MugenCoreEngine - MUGEN 模拟运行核心引擎 (单文件高内聚版)
 * 集成：
 *  1. Host 宿主解耦接口 (供 DynamicGamepadView / ArenaLiveEngineView 复用全套高级设置)
 *  2. KeyBridge 按键/显存界面桥接 (Android KeyCode <-> X11 KeySym / Wine ScanCode)
 *  3. PePatcher 无损 PE 解析与 4GB LAA 自动补丁引擎 (32/64 位设备全自动检测 + .bak 备份 + CheckSum 校验)
 *  4. ConfigOptimizer mugen.cfg / cnc-ddraw 自动调优引擎
 *  5. RuntimeManager 按需拉取/本地导入 .tar.xz 运行环境 + 32 位设备弹窗提醒
 *  6. PackStore & buildMugenCenterPanel (整合包兼容中心 MUGEN 专属面板 UI)
 */
public final class MugenCoreEngine {

    private MugenCoreEngine() {}

    public static String L(String text) {
        return DynamicGamepadView.L(text);
    }

    private static volatile int sPendingTargetFps = 60;

    public static void setPendingTargetFps(int fps) {
        sPendingTargetFps = fps;
    }

    public static int consumePendingTargetFps() {
        return sPendingTargetFps;
    }

    // =========================================================================
    // 1. 宿主解耦接口 (SDLActivity 与 MugenContainerActivity 共同实现)
    // =========================================================================
    public interface Host {
        void cancelAutoHide();
        void toggleDesktopMode(boolean active);
        void setDebugHudEnabled(boolean enabled);
        void applyCustomBrightness(int percent);
        void checkAndPickFolder();
        void pickFolderForPreset();
        void saveAndRestartWithPresetUri(String uri, String motifPath);
    }

    // =========================================================================
    // 2. 按键与视图桥接层 (DynamicGamepadView & ArenaLiveEngineView 零侵入复用)
    // =========================================================================
    public static final class KeyBridge {
        public interface MugenKeyListener {
            void onKeyEvent(int androidKeyCode, int x11KeySym, int winScanCode, boolean pressed);
        }

        private static volatile boolean sMugenActive = false;
        private static volatile SurfaceView sActiveSurface = null;
        private static volatile String sActiveGamePath = null;
        private static volatile MugenKeyListener sKeyListener = null;

        public static void registerActiveSession(SurfaceView surface, String gamePath, MugenKeyListener listener) {
            sActiveSurface = surface;
            sActiveGamePath = gamePath;
            sKeyListener = listener;
            sMugenActive = true;
        }

        public static void unregisterActiveSession() {
            sMugenActive = false;
            sKeyListener = null;
            sActiveSurface = null;
            sActiveGamePath = null;
        }

        public static boolean isMugenModeActive() {
            return sMugenActive;
        }

        public static SurfaceView getActiveSurfaceView() {
            SurfaceView sv = sActiveSurface;
            return (sMugenActive && sv != null) ? sv : SDLActivity.mSurface;
        }

        public static String getActiveGamePath() {
            String gp = sActiveGamePath;
            return (sMugenActive && gp != null && !gp.isEmpty()) ? gp : SDLActivity.getCurrentGamePath();
        }

        public static void dispatchKeyDown(int keyCode) {
            MugenKeyListener l = sKeyListener;
            if (sMugenActive && l != null) {
                l.onKeyEvent(keyCode, androidKeyCodeToX11KeySym(keyCode), androidKeyCodeToWinScanCode(keyCode), true);
            } else {
                SDLActivity.onNativeKeyDown(keyCode);
            }
        }

        public static void dispatchKeyUp(int keyCode) {
            MugenKeyListener l = sKeyListener;
            if (sMugenActive && l != null) {
                l.onKeyEvent(keyCode, androidKeyCodeToX11KeySym(keyCode), androidKeyCodeToWinScanCode(keyCode), false);
            } else {
                SDLActivity.onNativeKeyUp(keyCode);
            }
        }

        /** Android KeyEvent -> X11 KeySym (覆盖 MUGEN 常用方向/字母/功能/小键盘) */
        public static int androidKeyCodeToX11KeySym(int code) {
            if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) {
                return 'a' + (code - KeyEvent.KEYCODE_A);
            }
            if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
                return '0' + (code - KeyEvent.KEYCODE_0);
            }
            if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F12) {
                return 0xFFBE + (code - KeyEvent.KEYCODE_F1);
            }
            if (code >= KeyEvent.KEYCODE_NUMPAD_0 && code <= KeyEvent.KEYCODE_NUMPAD_9) {
                return 0xFFB0 + (code - KeyEvent.KEYCODE_NUMPAD_0);
            }
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP: return 0xFF52;
                case KeyEvent.KEYCODE_DPAD_DOWN: return 0xFF54;
                case KeyEvent.KEYCODE_DPAD_LEFT: return 0xFF51;
                case KeyEvent.KEYCODE_DPAD_RIGHT: return 0xFF53;
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_DPAD_CENTER: return 0xFF0D;
                case KeyEvent.KEYCODE_ESCAPE:
                case KeyEvent.KEYCODE_BACK: return 0xFF1B;
                case KeyEvent.KEYCODE_SPACE: return 0x0020;
                case KeyEvent.KEYCODE_TAB: return 0xFF09;
                case KeyEvent.KEYCODE_DEL: return 0xFF08;
                case KeyEvent.KEYCODE_SHIFT_LEFT: return 0xFFE1;
                case KeyEvent.KEYCODE_SHIFT_RIGHT: return 0xFFE2;
                case KeyEvent.KEYCODE_CTRL_LEFT: return 0xFFE3;
                case KeyEvent.KEYCODE_CTRL_RIGHT: return 0xFFE4;
                case KeyEvent.KEYCODE_ALT_LEFT: return 0xFFE9;
                case KeyEvent.KEYCODE_ALT_RIGHT: return 0xFFEA;
                case KeyEvent.KEYCODE_SEMICOLON: return ';';
                case KeyEvent.KEYCODE_APOSTROPHE: return '\'';
                case KeyEvent.KEYCODE_COMMA: return ',';
                case KeyEvent.KEYCODE_PERIOD: return '.';
                case KeyEvent.KEYCODE_SLASH: return '/';
                case KeyEvent.KEYCODE_LEFT_BRACKET: return '[';
                case KeyEvent.KEYCODE_RIGHT_BRACKET: return ']';
                case KeyEvent.KEYCODE_MINUS: return '-';
                case KeyEvent.KEYCODE_EQUALS: return '=';
                default: return 0;
            }
        }

        /** Android KeyEvent -> IBM PC XT ScanCode (Wine DirectInput / SDL 底层扫描码) */
        public static int androidKeyCodeToWinScanCode(int code) {
            switch (code) {
                case KeyEvent.KEYCODE_ESCAPE: return 0x01;
                case KeyEvent.KEYCODE_1: return 0x02;
                case KeyEvent.KEYCODE_2: return 0x03;
                case KeyEvent.KEYCODE_3: return 0x04;
                case KeyEvent.KEYCODE_4: return 0x05;
                case KeyEvent.KEYCODE_5: return 0x06;
                case KeyEvent.KEYCODE_6: return 0x07;
                case KeyEvent.KEYCODE_7: return 0x08;
                case KeyEvent.KEYCODE_8: return 0x09;
                case KeyEvent.KEYCODE_9: return 0x0A;
                case KeyEvent.KEYCODE_0: return 0x0B;
                case KeyEvent.KEYCODE_MINUS: return 0x0C;
                case KeyEvent.KEYCODE_EQUALS: return 0x0D;
                case KeyEvent.KEYCODE_DEL: return 0x0E;
                case KeyEvent.KEYCODE_TAB: return 0x0F;
                case KeyEvent.KEYCODE_Q: return 0x10;
                case KeyEvent.KEYCODE_W: return 0x11;
                case KeyEvent.KEYCODE_E: return 0x12;
                case KeyEvent.KEYCODE_R: return 0x13;
                case KeyEvent.KEYCODE_T: return 0x14;
                case KeyEvent.KEYCODE_Y: return 0x15;
                case KeyEvent.KEYCODE_U: return 0x16;
                case KeyEvent.KEYCODE_I: return 0x17;
                case KeyEvent.KEYCODE_O: return 0x18;
                case KeyEvent.KEYCODE_P: return 0x19;
                case KeyEvent.KEYCODE_LEFT_BRACKET: return 0x1A;
                case KeyEvent.KEYCODE_RIGHT_BRACKET: return 0x1B;
                case KeyEvent.KEYCODE_ENTER: return 0x1C;
                case KeyEvent.KEYCODE_CTRL_LEFT: return 0x1D;
                case KeyEvent.KEYCODE_A: return 0x1E;
                case KeyEvent.KEYCODE_S: return 0x1F;
                case KeyEvent.KEYCODE_D: return 0x20;
                case KeyEvent.KEYCODE_F: return 0x21;
                case KeyEvent.KEYCODE_G: return 0x22;
                case KeyEvent.KEYCODE_H: return 0x23;
                case KeyEvent.KEYCODE_J: return 0x24;
                case KeyEvent.KEYCODE_K: return 0x25;
                case KeyEvent.KEYCODE_L: return 0x26;
                case KeyEvent.KEYCODE_SEMICOLON: return 0x27;
                case KeyEvent.KEYCODE_APOSTROPHE: return 0x28;
                case KeyEvent.KEYCODE_SHIFT_LEFT: return 0x2A;
                case KeyEvent.KEYCODE_Z: return 0x2C;
                case KeyEvent.KEYCODE_X: return 0x2D;
                case KeyEvent.KEYCODE_C: return 0x2E;
                case KeyEvent.KEYCODE_V: return 0x2F;
                case KeyEvent.KEYCODE_B: return 0x30;
                case KeyEvent.KEYCODE_N: return 0x31;
                case KeyEvent.KEYCODE_M: return 0x32;
                case KeyEvent.KEYCODE_COMMA: return 0x33;
                case KeyEvent.KEYCODE_PERIOD: return 0x34;
                case KeyEvent.KEYCODE_SLASH: return 0x35;
                case KeyEvent.KEYCODE_SHIFT_RIGHT: return 0x36;
                case KeyEvent.KEYCODE_ALT_LEFT: return 0x38;
                case KeyEvent.KEYCODE_SPACE: return 0x39;
                case KeyEvent.KEYCODE_F1: return 0x3B;
                case KeyEvent.KEYCODE_F2: return 0x3C;
                case KeyEvent.KEYCODE_F3: return 0x3D;
                case KeyEvent.KEYCODE_F4: return 0x3E;
                case KeyEvent.KEYCODE_F5: return 0x3F;
                case KeyEvent.KEYCODE_F6: return 0x40;
                case KeyEvent.KEYCODE_F7: return 0x41;
                case KeyEvent.KEYCODE_F8: return 0x42;
                case KeyEvent.KEYCODE_F9: return 0x43;
                case KeyEvent.KEYCODE_F10: return 0x44;
                case KeyEvent.KEYCODE_F11: return 0x57;
                case KeyEvent.KEYCODE_F12: return 0x58;
                case KeyEvent.KEYCODE_DPAD_UP: return 0xE048;
                case KeyEvent.KEYCODE_DPAD_LEFT: return 0xE04B;
                case KeyEvent.KEYCODE_DPAD_RIGHT: return 0xE04D;
                case KeyEvent.KEYCODE_DPAD_DOWN: return 0xE050;
                default: return 0;
            }
        }
    }

    // =========================================================================
    // 3. PE 文件头解析与 4GB LAA 自动补丁引擎 (幂等 + .bak 备份 + CheckSum)
    // =========================================================================
    public static final class PePatcher {
        public static final int IMAGE_FILE_MACHINE_I386 = 0x014C;
        public static final int IMAGE_FILE_MACHINE_AMD64 = 0x8664;
        public static final int IMAGE_FILE_LARGE_ADDRESS_AWARE = 0x0020;

        public enum Arch { UNKNOWN, X86_32, X86_64 }

        public enum PatchStatus {
            PATCHED_OK,
            ALREADY_PATCHED,
            SKIPPED_64BIT,
            NOT_PE_FILE,
            IO_ERROR
        }

        public static final class PeInfo {
            public final String filePath;
            public final Arch arch;
            public final boolean largeAddressAware;
            public final boolean hasBackup;
            public final int peOffset;
            public final int characteristics;
            public final String error;

            public PeInfo(String filePath, Arch arch, boolean laa, boolean hasBackup, int peOffset, int chars, String error) {
                this.filePath = filePath;
                this.arch = arch;
                this.largeAddressAware = laa;
                this.hasBackup = hasBackup;
                this.peOffset = peOffset;
                this.characteristics = chars;
                this.error = error;
            }
        }

        public static final class PatchResult {
            public final PatchStatus status;
            public final String message;
            public PatchResult(PatchStatus status, String message) {
                this.status = status;
                this.message = message;
            }
        }

        private static int readU16LE(RandomAccessFile raf, long offset) throws Exception {
            raf.seek(offset);
            int b0 = raf.read();
            int b1 = raf.read();
            if (b0 < 0 || b1 < 0) throw new Exception("EOF");
            return (b0 & 0xFF) | ((b1 & 0xFF) << 8);
        }

        private static int readU32LE(RandomAccessFile raf, long offset) throws Exception {
            raf.seek(offset);
            int b0 = raf.read();
            int b1 = raf.read();
            int b2 = raf.read();
            int b3 = raf.read();
            if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) throw new Exception("EOF");
            return (b0 & 0xFF) | ((b1 & 0xFF) << 8) | ((b2 & 0xFF) << 16) | ((b3 & 0xFF) << 24);
        }

        private static void writeU16LE(RandomAccessFile raf, long offset, int value) throws Exception {
            raf.seek(offset);
            raf.write(value & 0xFF);
            raf.write((value >>> 8) & 0xFF);
        }

        private static void writeU32LE(RandomAccessFile raf, long offset, int value) throws Exception {
            raf.seek(offset);
            raf.write(value & 0xFF);
            raf.write((value >>> 8) & 0xFF);
            raf.write((value >>> 16) & 0xFF);
            raf.write((value >>> 24) & 0xFF);
        }

        public static PeInfo inspect(File exeFile) {
            if (exeFile == null || !exeFile.exists() || !exeFile.isFile()) {
                return new PeInfo("", Arch.UNKNOWN, false, false, -1, 0, "File not found");
            }
            File bak = new File(exeFile.getAbsolutePath() + ".bak");
            RandomAccessFile raf = null;
            try {
                if (exeFile.length() < 0x80) {
                    return new PeInfo(exeFile.getAbsolutePath(), Arch.UNKNOWN, false, bak.exists(), -1, 0, "Too small");
                }
                raf = new RandomAccessFile(exeFile, "r");
                int mz = readU16LE(raf, 0);
                if (mz != 0x5A4D) {
                    return new PeInfo(exeFile.getAbsolutePath(), Arch.UNKNOWN, false, bak.exists(), -1, 0, "Not MZ");
                }
                int peOffset = readU32LE(raf, 0x3C);
                if (peOffset < 0x40 || peOffset + 24 > exeFile.length()) {
                    return new PeInfo(exeFile.getAbsolutePath(), Arch.UNKNOWN, false, bak.exists(), -1, 0, "Bad PE offset");
                }
                int peSig = readU32LE(raf, peOffset);
                if (peSig != 0x00004550) {
                    return new PeInfo(exeFile.getAbsolutePath(), Arch.UNKNOWN, false, bak.exists(), -1, 0, "Not PE");
                }
                int machine = readU16LE(raf, peOffset + 4);
                int characteristics = readU16LE(raf, peOffset + 22);
                Arch arch = Arch.UNKNOWN;
                if (machine == IMAGE_FILE_MACHINE_I386) arch = Arch.X86_32;
                else if (machine == IMAGE_FILE_MACHINE_AMD64) arch = Arch.X86_64;
                boolean laa = (characteristics & IMAGE_FILE_LARGE_ADDRESS_AWARE) != 0;
                return new PeInfo(exeFile.getAbsolutePath(), arch, laa, bak.exists(), peOffset, characteristics, null);
            } catch (Exception e) {
                return new PeInfo(exeFile.getAbsolutePath(), Arch.UNKNOWN, false, bak.exists(), -1, 0, e.getMessage());
            } finally {
                if (raf != null) { try { raf.close(); } catch (Exception ignored) {} }
            }
        }

        /**
         * 幂等自动打 4GB LAA 补丁：
         * - 64 位 EXE 自动跳过
         * - 已打过 4GB 补丁的 32 位 EXE 自动跳过
         * - 未打补丁的 32 位 EXE：仅首次备份 .bak -> 置位 0x0020 -> 重算 PE CheckSum
         * - 无论当前安卓设备是 32 位还是 64 位，均执行解锁，实际上限由系统支持决定
         */
        public static PatchResult ensure4GBPatched(File exeFile) {
            PeInfo info = inspect(exeFile);
            if (info.arch == Arch.UNKNOWN || info.peOffset < 0) {
                return new PatchResult(PatchStatus.NOT_PE_FILE, L("非有效 Windows PE 可执行文件"));
            }
            if (info.arch == Arch.X86_64) {
                return new PatchResult(PatchStatus.SKIPPED_64BIT, L("64 位原生主程序，无需 4GB 补丁"));
            }
            if (info.largeAddressAware) {
                return new PatchResult(PatchStatus.ALREADY_PATCHED, L("已包含 4GB LAA 标志，已自动跳过"));
            }

            // 1. 首次修改前自动备份 .bak（不覆盖已有 .bak）
            File bak = new File(exeFile.getAbsolutePath() + ".bak");
            if (!bak.exists()) {
                try {
                    copyFile(exeFile, bak);
                } catch (Exception e) {
                    return new PatchResult(PatchStatus.IO_ERROR, L("创建 .bak 备份失败: ") + e.getMessage());
                }
            }

            // 2. 置位 Characteristics |= 0x0020 并重算 OptionalHeader.CheckSum
            RandomAccessFile raf = null;
            try {
                raf = new RandomAccessFile(exeFile, "rw");
                int newChars = info.characteristics | IMAGE_FILE_LARGE_ADDRESS_AWARE;
                writeU16LE(raf, info.peOffset + 22, newChars);

                long checksumOffset = info.peOffset + 24 + 64; // PE32 OptionalHeader CheckSum offset
                if (checksumOffset + 4 <= raf.length()) {
                    long newChecksum = computePeChecksum(raf, checksumOffset);
                    writeU32LE(raf, checksumOffset, (int) (newChecksum & 0xFFFFFFFFL));
                }
                return new PatchResult(PatchStatus.PATCHED_OK, L("已成功打上 4GB LAA 补丁并重算校验和"));
            } catch (Exception e) {
                return new PatchResult(PatchStatus.IO_ERROR, L("写入 4GB 补丁失败: ") + e.getMessage());
            } finally {
                if (raf != null) { try { raf.close(); } catch (Exception ignored) {} }
            }
        }

        private static long computePeChecksum(RandomAccessFile raf, long checksumOffset) throws Exception {
            long fileLen = raf.length();
            long sum = 0;
            byte[] buf = new byte[65536];
            raf.seek(0);
            long pos = 0;
            int read;
            while ((read = raf.read(buf)) > 0) {
                for (int i = 0; i < read; i += 2) {
                    long curPos = pos + i;
                    int lo = buf[i] & 0xFF;
                    int hi = (i + 1 < read) ? (buf[i + 1] & 0xFF) : 0;
                    // Skip the 4-byte CheckSum field itself
                    if (curPos == checksumOffset || curPos == checksumOffset + 2) {
                        continue;
                    }
                    int word = lo | (hi << 8);
                    sum += word;
                    sum = (sum & 0xFFFFL) + (sum >>> 16);
                }
                pos += read;
            }
            sum = (sum & 0xFFFFL) + (sum >>> 16);
            return sum + fileLen;
        }

        public static boolean restoreBackup(File exeFile) {
            if (exeFile == null) return false;
            File bak = new File(exeFile.getAbsolutePath() + ".bak");
            if (!bak.exists()) return false;
            try {
                copyFile(bak, exeFile);
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        public static List<File> scanMugenExes(File dir, int maxDepth) {
            List<File> found = new ArrayList<>();
            if (dir == null || !dir.exists() || !dir.isDirectory()) return found;
            scanExesRecursive(dir, 0, maxDepth, found);
            Collections.sort(found, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return scoreExeName(b.getName()) - scoreExeName(a.getName());
                }
            });
            return found;
        }

        private static int scoreExeName(String name) {
            String n = name.toLowerCase(Locale.US);
            if (n.equals("mugen.exe")) return 100;
            if (n.equals("mugen64.exe") || n.equals("mugen11.exe")) return 95;
            if (n.equals("winmugen.exe")) return 90;
            if (n.contains("mugen")) return 80;
            if (n.contains("unins") || n.contains("setup") || n.contains("redist")) return -10;
            return 10;
        }

        private static void scanExesRecursive(File dir, int depth, int maxDepth, List<File> out) {
            if (depth > maxDepth) return;
            File[] files = dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f.isFile()) {
                    String n = f.getName().toLowerCase(Locale.US);
                    if (n.endsWith(".exe") && !n.startsWith("unins") && !n.contains("vcredist")) {
                        PeInfo pi = inspect(f);
                        if (pi.arch == Arch.X86_32 || pi.arch == Arch.X86_64) {
                            out.add(f);
                        }
                    }
                } else if (f.isDirectory() && depth < maxDepth) {
                    String dn = f.getName().toLowerCase(Locale.US);
                    if (!dn.equals("chars") && !dn.equals("stages") && !dn.equals("sound") && !dn.equals("font")) {
                        scanExesRecursive(f, depth + 1, maxDepth, out);
                    }
                }
            }
        }
    }

    // =========================================================================
    // 4. MUGEN 配置与渲染自动调优引擎 (mugen.cfg + cnc-ddraw ddraw.ini)
    // =========================================================================
    public static final class ConfigOptimizer {

        public static String optimizePackConfig(File gameRoot, File exeFile, boolean is64BitDevice, long totalRamMB) {
            return optimizePackConfig(gameRoot, exeFile, is64BitDevice, totalRamMB, 60);
        }

        public static String optimizePackConfig(File gameRoot, File exeFile, boolean is64BitDevice, long totalRamMB, int targetFps) {
            if (gameRoot == null || !gameRoot.exists()) return L("游戏目录不存在");
            File cfg = new File(gameRoot, "data/mugen.cfg");
            StringBuilder report = new StringBuilder();
            int gameSpeed = (targetFps <= 0) ? 180 : Math.max(60, targetFps);
            int ddrawMaxFps = (targetFps <= 0) ? 0 : Math.max(60, targetFps);

            if (cfg.exists() && cfg.isFile()) {
                try {
                    File bak = new File(cfg.getAbsolutePath() + ".bak");
                    if (!bak.exists()) copyFile(cfg, bak);

                    String raw = readTextFile(cfg);
                    boolean isMugen11 = raw.contains("RenderMode") || raw.contains("SpriteDecompressionBufferSize");
                    // MUGEN 1.0 / 1.1 使用 SDL 1.2 键值；WinMUGEN 使用 Allegro 4 键值
                    boolean isSdlKeymap = isMugen11 || raw.contains("GameWidth") || raw.contains("GameHeight");
                    String[] lines = raw.split("\r?\n", -1);
                    StringBuilder out = new StringBuilder(raw.length() + 512);

                    int bufKB = (!is64BitDevice) ? 16384 : (totalRamMB >= 10240 ? 65536 : 32768);
                    boolean setRender = false;
                    boolean setBuf = false;
                    boolean inP1Keys = false;
                    boolean inP2Keys = false;
                    boolean syncedKeys = false;

                    // 保留所有 P1 键 + ESC(SDL 27 / Allegro 59) + Start(SDL 13 / Allegro 67)，禁止 P2 或其它槽位冲突
                    java.util.Set<Integer> reservedKeys = new java.util.HashSet<>();
                    int[] p1Codes = isSdlKeymap
                            ? new int[]{273, 274, 276, 275, 97, 98, 99, 120, 121, 122, 13, 27}
                            : new int[]{84, 85, 82, 83, 1, 2, 3, 24, 25, 26, 67, 59};
                    for (int code : p1Codes) reservedKeys.add(code);
                    int[] p2FallbackPool = isSdlKeymap
                            ? new int[]{105, 107, 106, 108, 117, 111, 112, 104, 110, 109, 303, 116, 103, 102, 100, 115, 119, 113, 101, 114}
                            : new int[]{9, 11, 10, 12, 21, 15, 16, 8, 14, 13, 62, 20, 7, 6, 4, 19, 23, 17, 5, 18};
                    java.util.Set<Integer> usedP2Keys = new java.util.HashSet<>();

                    for (int i = 0; i < lines.length; i++) {
                        String line = lines[i];
                        String trimmed = line.trim();
                        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                            inP1Keys = trimmed.equalsIgnoreCase("[P1 Keys]");
                            inP2Keys = trimmed.equalsIgnoreCase("[P2 Keys]");
                            out.append(line);
                        } else if (inP1Keys && trimmed.contains("=")) {
                            int eq = trimmed.indexOf('=');
                            String k = trimmed.substring(0, eq).trim().toLowerCase(Locale.US);
                            if (k.equals("jump")) {
                                out.append("Jump   = ").append(isSdlKeymap ? 273 : 84);
                                syncedKeys = true;
                            } else if (k.equals("crouch")) {
                                out.append("Crouch = ").append(isSdlKeymap ? 274 : 85);
                                syncedKeys = true;
                            } else if (k.equals("left")) {
                                out.append("Left   = ").append(isSdlKeymap ? 276 : 82);
                                syncedKeys = true;
                            } else if (k.equals("right")) {
                                out.append("Right  = ").append(isSdlKeymap ? 275 : 83);
                                syncedKeys = true;
                            } else if (k.equals("a")) {
                                out.append("A      = ").append(isSdlKeymap ? 97 : 1);
                                syncedKeys = true;
                            } else if (k.equals("b")) {
                                out.append("B      = ").append(isSdlKeymap ? 98 : 2);
                                syncedKeys = true;
                            } else if (k.equals("c")) {
                                out.append("C      = ").append(isSdlKeymap ? 99 : 3);
                                syncedKeys = true;
                            } else if (k.equals("x")) {
                                out.append("X      = ").append(isSdlKeymap ? 120 : 24);
                                syncedKeys = true;
                            } else if (k.equals("y")) {
                                out.append("Y      = ").append(isSdlKeymap ? 121 : 25);
                                syncedKeys = true;
                            } else if (k.equals("z")) {
                                out.append("Z      = ").append(isSdlKeymap ? 122 : 26);
                                syncedKeys = true;
                            } else if (k.equals("start")) {
                                out.append("Start  = ").append(isSdlKeymap ? 13 : 67);
                                syncedKeys = true;
                            } else {
                                out.append(line);
                            }
                        } else if (inP2Keys && trimmed.contains("=") && !trimmed.startsWith(";")) {
                            int eq = trimmed.indexOf('=');
                            String rawKey = trimmed.substring(0, eq).trim();
                            String rawVal = trimmed.substring(eq + 1).trim();
                            int semi = rawVal.indexOf(';');
                            if (semi >= 0) rawVal = rawVal.substring(0, semi).trim();
                            int parsedCode = -1;
                            try { parsedCode = Integer.parseInt(rawVal); } catch (Throwable ignored) {}
                            if (parsedCode >= 0 && (reservedKeys.contains(parsedCode) || usedP2Keys.contains(parsedCode))) {
                                int replacement = 0;
                                for (int cand : p2FallbackPool) {
                                    if (!reservedKeys.contains(cand) && !usedP2Keys.contains(cand)) {
                                        replacement = cand;
                                        break;
                                    }
                                }
                                usedP2Keys.add(replacement);
                                out.append(rawKey).append(" = ").append(replacement);
                                syncedKeys = true;
                            } else {
                                if (parsedCode > 0) usedP2Keys.add(parsedCode);
                                out.append(line);
                            }
                        } else if (trimmed.startsWith("RenderMode")) {
                            out.append(line);
                            setRender = true;
                        } else if (trimmed.startsWith("SpriteDecompressionBufferSize")) {
                            out.append("SpriteDecompressionBufferSize = ").append(bufKB);
                            setBuf = true;
                        } else if (trimmed.startsWith("FullScreen")) {
                            out.append("FullScreen = 1");
                        } else if (trimmed.startsWith("VRetrace")) {
                            out.append("VRetrace = 0");
                        } else if (trimmed.startsWith("GameSpeed")) {
                            out.append("GameSpeed = ").append(gameSpeed);
                        } else {
                            out.append(line);
                        }
                        if (i < lines.length - 1) out.append("\r\n");
                    }

                    writeTextFile(cfg, out.toString());
                    if (isMugen11) {
                        report.append(L("mugen.cfg 已切换高速 X11 直出渲染 (System)"));
                        if (setBuf) report.append(" · ").append(L("精灵解压缓冲 ")).append(bufKB / 1024).append("MB");
                    } else {
                        report.append(L("已检测为 WinMUGEN / 1.0 配置，已启用全屏优化"));
                    }
                    if (syncedKeys) {
                        report.append(" · ").append(L("已自动适配屏幕默认按键键值"));
                    }
                    if (!setRender && !isMugen11) {
                        // WinMUGEN / 1.0 使用 DirectDraw，写入 cnc-ddraw GDI 极速桥接配置（直出到 MugenXServer）
                        File ddrawIni = new File(gameRoot, "ddraw.ini");
                        String ini = "[ddraw]\r\nrenderer=gdi\r\nfullscreen=true\r\nwindowed=false\r\n"
                                + "maintas=true\r\nvsync=false\r\nmaxfps=" + ddrawMaxFps + "\r\nvhack=false\r\n";
                        writeTextFile(ddrawIni, ini);
                        report.append(" · ").append(L("已生成 cnc-ddraw GDI 极速桥接配置"));
                    }
                } catch (Exception e) {
                    return L("优化 mugen.cfg 失败: ") + e.getMessage();
                }
            } else {
                report.append(L("未找到 data/mugen.cfg，将在启动时使用默认渲染参数"));
            }
            return report.toString();
        }
    }

    // =========================================================================
    // 5. 运行环境管理 (32/64 位检测 + 弹窗提醒 + 按需下载/本地导入 .tar.xz)
    // =========================================================================
    public static final class RuntimeManager {
        private static final String PREF_NAME = "mugen_runtime_prefs";
        private static final String KEY_HIDE_32BIT_WARN = "hide_32bit_warn";
        private static final String KEY_LOG_MODE = "mugen_log_mode";
        public static final String LOG_MODE_NONE = "none";
        public static final String LOG_MODE_ENGINE = "engine";
        public static final String LOG_MODE_FULL = "full";

        public static String getLogMode(Context ctx) {
            if (ctx == null) return LOG_MODE_NONE;
            String m = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_LOG_MODE, LOG_MODE_NONE);
            if (LOG_MODE_FULL.equals(m) || LOG_MODE_ENGINE.equals(m) || LOG_MODE_NONE.equals(m)) {
                return m;
            }
            return LOG_MODE_NONE;
        }

        public static void setLogMode(Context ctx, String mode) {
            if (ctx == null) return;
            String safe = (LOG_MODE_FULL.equals(mode) || LOG_MODE_ENGINE.equals(mode)) ? mode : LOG_MODE_NONE;
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LOG_MODE, safe).apply();
        }

        public static String getLogModeLabel(String mode) {
            if (LOG_MODE_FULL.equals(mode)) return L("📋 日志模式：完整日志（排查用，可能轻微卡顿）");
            if (LOG_MODE_ENGINE.equals(mode)) return L("📋 日志模式：引擎日志（仅 MUGEN 日志）");
            return L("⚡ 日志模式：无日志模式（最流畅，隐藏日志按钮）");
        }

        public static final String RELEASE_BASE_URL =
                "https://github.com/satan-1412/ikemen-droid/releases/download/mugen-addon-v1/";
        public static final String MIRROR_PREFIX = "https://ghfast.top/";

        public interface DownloadCallback {
            void onProgress(int percent, String statusText);
            void onFinished(boolean success, String message);
        }

        public static boolean isDevice64Bit() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                return android.os.Process.is64Bit();
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                if (Build.SUPPORTED_64_BIT_ABIS != null && Build.SUPPORTED_64_BIT_ABIS.length > 0) {
                    return true;
                }
            }
            String arch = System.getProperty("os.arch", "");
            return arch != null && (arch.contains("64") || arch.contains("aarch64"));
        }

        public static String getExpectedArchiveName() {
            return isDevice64Bit() ? "mugen-runtime-arm64.tar.xz" : "mugen-runtime-arm32.tar.xz";
        }

        public static File getRuntimeDir(Context ctx) {
            return new File(ctx.getFilesDir(), "mugen_runtime");
        }

        public static File getWinePrefixDir(Context ctx) {
            return new File(getRuntimeDir(ctx), "home/xuser/.wine");
        }

        public static boolean isRuntimeInstalled(Context ctx) {
            File rt = getRuntimeDir(ctx);
            if (!rt.isDirectory()) return false;
            if (isDevice64Bit()) {
                boolean hasBox = new File(rt, "usr/local/bin/box64").isFile() || new File(rt, "bin/box64").exists();
                boolean hasWine = new File(rt, "opt/wine/bin/wine").exists() || new File(rt, "opt/wine/bin/wine64").isFile();
                return hasBox && hasWine;
            } else {
                boolean hasBox = new File(rt, "bin/box86").isFile();
                boolean hasWine = new File(rt, "wine/bin/wine").isFile();
                boolean hasLd = new File(rt, "lib/ld-linux-armhf.so.3").isFile()
                        || new File(rt, "usr/lib/ld-linux-armhf.so.3").isFile();
                return hasBox && hasWine && hasLd;
            }
        }

        public static String getRuntimeStatusText(Context ctx) {
            if (isRuntimeInstalled(ctx)) {
                String base = isDevice64Bit()
                        ? L("已就绪 (ARM64 · Box64 + Wine WoW64)")
                        : L("已就绪 (ARM32 · Box86 + Wine 32-bit)");
                long mb = getRuntimeSizeMB(ctx);
                return mb > 0 ? (base + " · " + mb + " MB") : base;
            }
            return L("未安装 (点击下方在线拉取或本地导入 .tar.xz)");
        }

        public static long getRuntimeSizeMB(Context ctx) {
            long bytes = calcDirSizeBytes(getRuntimeDir(ctx))
                    + calcDirSizeBytes(new File(ctx.getCacheDir(), "mugen_vram_swap"));
            return bytes > 0 ? Math.max(1L, bytes / (1024L * 1024L)) : 0L;
        }

        public static void uninstallRuntimeAsync(final Context ctx, final DownloadCallback cb) {
            final Handler main = new Handler(Looper.getMainLooper());
            new Thread(new Runnable() {
                @Override
                public void run() {
                    postProgress(main, cb, 25, L("正在清理 MUGEN 运行环境与显存缓存..."));
                    try {
                        deleteRecursive(getRuntimeDir(ctx));
                        deleteRecursive(new File(ctx.getCacheDir(), "mugen_vram_swap"));
                        File part = new File(ctx.getCacheDir(), getExpectedArchiveName() + ".part");
                        if (part.exists()) part.delete();
                        postProgress(main, cb, 100, L("已卸载运行环境"));
                        postFinish(main, cb, true, L("MUGEN 运行环境已彻底卸载（您的游戏整合包与存档均已保留）"));
                    } catch (Exception e) {
                        postFinish(main, cb, false, L("卸载运行环境失败: ") + e.getMessage());
                    }
                }
            }, "MugenRuntimeUninstall").start();
        }

        private static boolean isSymlink(File f) {
            try {
                File canon = (f.getParent() == null) ? f : new File(f.getParentFile().getCanonicalFile(), f.getName());
                return !canon.getCanonicalFile().equals(canon.getAbsoluteFile());
            } catch (Exception e) {
                return false;
            }
        }

        private static long calcDirSizeBytes(File f) {
            if (f == null || !f.exists() || isSymlink(f)) return 0L;
            if (f.isFile()) return f.length();
            long total = 0L;
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) total += calcDirSizeBytes(c);
            }
            return total;
        }

        private static void deleteRecursive(File f) {
            if (f == null || !f.exists()) return;
            if (!isSymlink(f) && f.isDirectory()) {
                File[] children = f.listFiles();
                if (children != null) {
                    for (File c : children) deleteRecursive(c);
                }
            }
            f.delete();
        }

        /**
         * 32 位设备进入 MUGEN 模拟器时弹出提示；64 位设备静默放行
         */
        public static void show32BitWarningIfNeeded(Context ctx, final Runnable onContinue) {
            if (isDevice64Bit()) {
                if (onContinue != null) onContinue.run();
                return;
            }
            final SharedPreferences prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            if (prefs.getBoolean(KEY_HIDE_32BIT_WARN, false)) {
                if (onContinue != null) onContinue.run();
                return;
            }

            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            int p = (int) (18 * ctx.getResources().getDisplayMetrics().density);
            box.setPadding(p, p / 2, p, p / 2);

            TextView tv = new TextView(ctx);
            tv.setText(L("检测到当前设备为 32 位安卓系统：\n\n"
                    + "• 仅支持运行 32 位 MUGEN（WinMUGEN / 1.0 / 1.1 32-bit），无法运行 64 位 MUGEN。\n"
                    + "• 系统已自动为所有 32 位主程序开启 4GB LAA 补丁解锁（已打过会自动跳过），实际可加载人物上限取决于当前设备可用内存。"));
            tv.setTextColor(0xFF1E293B);
            tv.setTextSize(13.5f);
            box.addView(tv);

            final CheckBox cb = new CheckBox(ctx);
            cb.setText(L("不再提示此 32 位兼容提醒"));
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(-1, -2);
            cbLp.topMargin = p / 2;
            box.addView(cb, cbLp);

            new AlertDialog.Builder(ctx)
                    .setTitle(L("⚠️ 32 位设备 MUGEN 运行提示"))
                    .setView(box)
                    .setCancelable(true)
                    .setPositiveButton(L("我知道了，继续进入"), (d, w) -> {
                        if (cb.isChecked()) {
                            prefs.edit().putBoolean(KEY_HIDE_32BIT_WARN, true).apply();
                        }
                        if (onContinue != null) onContinue.run();
                    })
                    .setNegativeButton(L("返回"), null)
                    .show();
        }

        public static void downloadRuntimeAsync(final Context ctx, final String customUrl, final DownloadCallback cb) {
            final Handler main = new Handler(Looper.getMainLooper());
            new Thread(new Runnable() {
                @Override
                public void run() {
                    File tmpFile = new File(ctx.getCacheDir(), getExpectedArchiveName() + ".part");
                    String[] candidates;
                    if (customUrl != null && !customUrl.trim().isEmpty()) {
                        candidates = new String[]{ customUrl.trim() };
                    } else {
                        String direct = RELEASE_BASE_URL + getExpectedArchiveName();
                        candidates = new String[]{ direct, MIRROR_PREFIX + direct };
                    }

                    boolean downloaded = false;
                    String lastErr = "";
                    for (int i = 0; i < candidates.length; i++) {
                        String urlStr = candidates[i];
                        postProgress(main, cb, 2, (i == 0 ? L("正在连接仓库下载运行环境...") : L("正在切换加速镜像下载...")));
                        try {
                            downloadToFile(urlStr, tmpFile, main, cb);
                            downloaded = true;
                            break;
                        } catch (Exception e) {
                            lastErr = e.getMessage();
                        }
                    }
                    if (!downloaded) {
                        postFinish(main, cb, false, L("下载失败，请检查网络或使用本地导入 .tar.xz\n详情: ") + lastErr);
                        return;
                    }
                    extractTarXzInternal(ctx, tmpFile, true, main, cb);
                }
            }, "MugenRuntimeDL").start();
        }

        public static void importLocalArchiveAsync(final Context ctx, final File archiveFile, final DownloadCallback cb) {
            final Handler main = new Handler(Looper.getMainLooper());
            new Thread(new Runnable() {
                @Override
                public void run() {
                    extractTarXzInternal(ctx, archiveFile, false, main, cb);
                }
            }, "MugenRuntimeImport").start();
        }

        private static void downloadToFile(String urlStr, File outFile, Handler main, DownloadCallback cb) throws Exception {
            HttpURLConnection conn = null;
            InputStream in = null;
            BufferedOutputStream out = null;
            try {
                URL url = new URL(urlStr);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "IkemenDroid-MugenAddon/1.0");
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new Exception("HTTP " + code);
                }
                long total = conn.getContentLength();
                in = new BufferedInputStream(conn.getInputStream(), 65536);
                out = new BufferedOutputStream(new FileOutputStream(outFile), 65536);
                byte[] buf = new byte[32768];
                long readSum = 0;
                int n;
                int lastPct = -1;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    readSum += n;
                    if (total > 0) {
                        int pct = (int) ((readSum * 65L) / total);
                        if (pct != lastPct) {
                            lastPct = pct;
                            postProgress(main, cb, pct, String.format(Locale.US, "%s %.1f / %.1f MB",
                                    L("下载中"), readSum / 1048576f, total / 1048576f));
                        }
                    }
                }
                out.flush();
            } finally {
                if (out != null) { try { out.close(); } catch (Exception ignored) {} }
                if (in != null) { try { in.close(); } catch (Exception ignored) {} }
                if (conn != null) conn.disconnect();
            }
        }

        private static void extractTarXzInternal(Context ctx, File archiveFile, boolean deleteAfter, Handler main, DownloadCallback cb) {
            if (archiveFile == null || !archiveFile.exists()) {
                postFinish(main, cb, false, L("未找到运行环境压缩包"));
                return;
            }
            File targetDir = getRuntimeDir(ctx);
            if (targetDir.exists()) {
                postProgress(main, cb, 68, L("正在清理旧版运行环境残留..."));
                deleteRecursive(targetDir);
            }
            targetDir.mkdirs();
            targetDir.setExecutable(true, false);
            targetDir.setReadable(true, false);

            postProgress(main, cb, 70, L("正在流式解压 .tar.xz 运行环境..."));
            TarArchiveInputStream tarIn = null;
            try {
                InputStream fis = new BufferedInputStream(new FileInputStream(archiveFile), 65536);
                InputStream xzis = new XZInputStream(fis);
                tarIn = new TarArchiveInputStream(xzis);

                TarArchiveEntry entry;
                byte[] buf = new byte[32768];
                int count = 0;
                String canonicalRoot = targetDir.getCanonicalPath();
                String canonicalRootPrefix = canonicalRoot.endsWith(File.separator)
                        ? canonicalRoot : (canonicalRoot + File.separator);

                while ((entry = tarIn.getNextTarEntry()) != null) {
                    File outFile = new File(targetDir, entry.getName());
                    String canonicalOut = outFile.getCanonicalPath();
                    if (!canonicalOut.equals(canonicalRoot) && !canonicalOut.startsWith(canonicalRootPrefix)) {
                        continue; // 防目录穿越
                    }
                    if (entry.isDirectory()) {
                        outFile.mkdirs();
                        outFile.setExecutable(true, false);
                        outFile.setReadable(true, false);
                    } else if (entry.isSymbolicLink()) {
                        File parent = outFile.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        // 无条件 delete，防止悬空软链接导致 exists()==false 但 Os.symlink 抛 EEXIST
                        outFile.delete();
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            try {
                                android.system.Os.symlink(entry.getLinkName(), outFile.getAbsolutePath());
                            } catch (Throwable ignored) {}
                        }
                    } else if (entry.isLink()) {
                        File parent = outFile.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        File linkTarget = new File(targetDir, entry.getLinkName());
                        if (linkTarget.getCanonicalPath().startsWith(canonicalRootPrefix) && linkTarget.isFile()) {
                            outFile.delete();
                            boolean linked = false;
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                                try {
                                    android.system.Os.link(linkTarget.getAbsolutePath(), outFile.getAbsolutePath());
                                    linked = true;
                                } catch (Throwable ignored) {}
                            }
                            if (!linked) {
                                copyFile(linkTarget, outFile);
                            }
                            outFile.setExecutable(true, false);
                            outFile.setReadable(true, false);
                        }
                    } else {
                        File parent = outFile.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(outFile), 32768);
                        int r;
                        while ((r = tarIn.read(buf)) > 0) {
                            bos.write(buf, 0, r);
                        }
                        bos.flush();
                        bos.close();
                        int mode = entry.getMode();
                        String fname = outFile.getName();
                        if ((mode & 0111) != 0
                                || fname.endsWith(".sh")
                                || fname.endsWith(".so")
                                || fname.contains(".so.")
                                || fname.equals("box64")
                                || fname.equals("box86")
                                || fname.startsWith("wine")) {
                            outFile.setExecutable(true, false);
                            outFile.setReadable(true, false);
                        }
                    }
                    count++;
                    if (count % 40 == 0) {
                        postProgress(main, cb, Math.min(98, 70 + (count / 20)),
                                L("正在部署运行库文件 (") + count + ")");
                    }
                }
                File marker = new File(targetDir, ".runtime_ready");
                writeTextFile(marker, "ready:" + System.currentTimeMillis());
                if (deleteAfter) archiveFile.delete();
                postProgress(main, cb, 100, L("运行环境部署完成"));
                postFinish(main, cb, true, L("MUGEN 运行环境安装完成，共解压 ") + count + L(" 个文件"));
            } catch (Exception e) {
                postFinish(main, cb, false, L("解压运行环境失败: ") + e.getMessage());
            } finally {
                if (tarIn != null) { try { tarIn.close(); } catch (Exception ignored) {} }
            }
        }

        private static void postProgress(Handler h, final DownloadCallback cb, final int pct, final String msg) {
            if (cb == null) return;
            h.post(new Runnable() {
                @Override public void run() { cb.onProgress(pct, msg); }
            });
        }

        private static void postFinish(Handler h, final DownloadCallback cb, final boolean ok, final String msg) {
            if (cb == null) return;
            h.post(new Runnable() {
                @Override public void run() { cb.onFinished(ok, msg); }
            });
        }
    }

    // =========================================================================
    // 6. MUGEN 整合包列表存储
    // =========================================================================
    public static final class PackEntry {
        public String id;
        public String name;
        public String gameRoot;
        public String exePath;
        public String rendererMode; // "gladio_vram" | "vortek_vk"
        public String boxPreset;    // "performance" | "balanced" | "compatibility"
        public String cjkLocale;    // "zh_CN.UTF-8" | "ja_JP.UTF-8" | "en_US.UTF-8"
        public boolean auto4gbPatch = true;
        public boolean autoOptimizeCfg = true;
        public int targetFps = 60; // 60(原速) | 90 | 120 | 0(不限帧)

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", name);
                o.put("gameRoot", gameRoot);
                o.put("exePath", exePath);
                o.put("rendererMode", rendererMode);
                o.put("boxPreset", boxPreset);
                o.put("cjkLocale", cjkLocale);
                o.put("auto4gbPatch", auto4gbPatch);
                o.put("autoOptimizeCfg", autoOptimizeCfg);
                o.put("targetFps", targetFps);
            } catch (Exception ignored) {}
            return o;
        }

        public static PackEntry fromJson(JSONObject o) {
            PackEntry p = new PackEntry();
            p.id = o.optString("id", String.valueOf(System.currentTimeMillis()));
            p.name = o.optString("name", "MUGEN Pack");
            p.gameRoot = o.optString("gameRoot", "");
            p.exePath = o.optString("exePath", "");
            p.rendererMode = o.optString("rendererMode", "gladio_vram");
            p.boxPreset = o.optString("boxPreset", "performance");
            p.cjkLocale = o.optString("cjkLocale", "zh_CN.UTF-8");
            p.auto4gbPatch = o.optBoolean("auto4gbPatch", true);
            p.autoOptimizeCfg = o.optBoolean("autoOptimizeCfg", true);
            p.targetFps = o.optInt("targetFps", 60);
            return p;
        }
    }

    public static final class PackStore {
        private static final String PREF = "mugen_pack_store_v1";
        private static final String KEY_LIST = "packs_json";

        public static List<PackEntry> loadAll(Context ctx) {
            List<PackEntry> list = new ArrayList<>();
            try {
                String raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_LIST, "[]");
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    list.add(PackEntry.fromJson(arr.getJSONObject(i)));
                }
            } catch (Exception ignored) {}
            return list;
        }

        public static void saveAll(Context ctx, List<PackEntry> list) {
            JSONArray arr = new JSONArray();
            for (PackEntry p : list) arr.put(p.toJson());
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_LIST, arr.toString()).apply();
        }

        public static void upsert(Context ctx, PackEntry entry) {
            List<PackEntry> list = loadAll(ctx);
            boolean replaced = false;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).exePath.equals(entry.exePath) || list.get(i).id.equals(entry.id)) {
                    list.set(i, entry);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) list.add(0, entry);
            saveAll(ctx, list);
        }

        public static void removeById(Context ctx, String id) {
            List<PackEntry> list = loadAll(ctx);
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i).id.equals(id)) list.remove(i);
            }
            saveAll(ctx, list);
        }
    }

    // =========================================================================
    // 7. 整合包兼容中心 -> MUGEN 专属面板 UI 构建器
    // =========================================================================
    public static View buildMugenCenterPanel(final Context ctx, final float density) {
        final ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);

        final LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (4 * density);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ViewGroup.LayoutParams(-1, -2));

        // --- 卡片 1：运行环境与架构状态 ---
        LinearLayout envCard = makeCard(ctx, 0xFF131D31, 0xFF253552, density);
        LinearLayout envTitleRow = new LinearLayout(ctx);
        envTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        envTitleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvEnvTitle = new TextView(ctx);
        tvEnvTitle.setText(L("⚙️ MUGEN 扩展运行环境 (按需拉取)"));
        tvEnvTitle.setTextColor(0xFF38BDF8);
        tvEnvTitle.setTextSize(14f);
        tvEnvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        envTitleRow.addView(tvEnvTitle, new LinearLayout.LayoutParams(0, -2, 1f));

        boolean is64 = RuntimeManager.isDevice64Bit();
        envTitleRow.addView(makeBadge(ctx, is64 ? L("64 位设备 · 32/64 通吃") : L("32 位设备 · 仅限 32 位 MUGEN"),
                is64 ? 0xFF065F46 : 0xFF92400E, 0xFFF8FAFC, density));
        envCard.addView(envTitleRow);

        final TextView tvEnvStatus = new TextView(ctx);
        tvEnvStatus.setText(L("当前状态：") + RuntimeManager.getRuntimeStatusText(ctx));
        tvEnvStatus.setTextColor(0xFFCBD5E1);
        tvEnvStatus.setTextSize(12f);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.topMargin = (int) (6 * density);
        envCard.addView(tvEnvStatus, stLp);

        final ProgressBar pbDownload = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        pbDownload.setMax(100);
        pbDownload.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(-1, (int) (14 * density));
        pbLp.topMargin = (int) (6 * density);
        envCard.addView(pbDownload, pbLp);

        LinearLayout envBtnRow = new LinearLayout(ctx);
        envBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams ebLp = new LinearLayout.LayoutParams(-1, -2);
        ebLp.topMargin = (int) (8 * density);

        final Button btnDownload = makeBtn(ctx, L("⬇️ 从仓库拉取运行环境"), 0xFF0284C7, 0xFFFFFFFF, density);
        final Button btnLocalImport = makeBtn(ctx, L("📂 本地导入 .tar.xz"), 0xFF334155, 0xFFE2E8F0, density);
        LinearLayout.LayoutParams half1 = new LinearLayout.LayoutParams(0, -2, 1f);
        half1.rightMargin = (int) (4 * density);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, -2, 1f);
        half2.leftMargin = (int) (4 * density);
        envBtnRow.addView(btnDownload, half1);
        envBtnRow.addView(btnLocalImport, half2);
        envCard.addView(envBtnRow, ebLp);

        final Button btnUninstall = makeBtn(ctx, L("🗑️ 卸载运行环境"), 0xFF7F1D1D, 0xFFFECACA, density);
        btnUninstall.setVisibility(RuntimeManager.isRuntimeInstalled(ctx) ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams unLp = new LinearLayout.LayoutParams(-1, -2);
        unLp.topMargin = (int) (6 * density);
        envCard.addView(btnUninstall, unLp);

        String initLogMode = RuntimeManager.getLogMode(ctx);
        final Button btnLogMode = makeBtn(ctx, RuntimeManager.getLogModeLabel(initLogMode), 0xFF1E293B, 0xFF93C5FD, density);
        LinearLayout.LayoutParams lmLp = new LinearLayout.LayoutParams(-1, -2);
        lmLp.topMargin = (int) (6 * density);
        btnLogMode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String cur = RuntimeManager.getLogMode(ctx);
                String next;
                if (RuntimeManager.LOG_MODE_NONE.equals(cur)) {
                    next = RuntimeManager.LOG_MODE_ENGINE;
                } else if (RuntimeManager.LOG_MODE_ENGINE.equals(cur)) {
                    next = RuntimeManager.LOG_MODE_FULL;
                } else {
                    next = RuntimeManager.LOG_MODE_NONE;
                }
                RuntimeManager.setLogMode(ctx, next);
                btnLogMode.setText(RuntimeManager.getLogModeLabel(next));
                Toast.makeText(ctx, RuntimeManager.getLogModeLabel(next), Toast.LENGTH_SHORT).show();
            }
        });
        envCard.addView(btnLogMode, lmLp);
        root.addView(envCard, new LinearLayout.LayoutParams(-1, -2));

        // --- 卡片 2：MUGEN 整合包管理与 4GB 补丁工具 ---
        LinearLayout toolCard = makeCard(ctx, 0xFF131D31, 0xFF253552, density);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(-1, -2);
        tcLp.topMargin = (int) (8 * density);

        TextView tvToolTitle = new TextView(ctx);
        tvToolTitle.setText(L("🕹️ MUGEN 主程序管理与 4GB 自动解锁"));
        tvToolTitle.setTextColor(0xFFA78BFA);
        tvToolTitle.setTextSize(14f);
        tvToolTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        toolCard.addView(tvToolTitle);

        TextView tvToolSub = new TextView(ctx);
        tvToolSub.setText(L("启动时自动检测 PE 头：未打补丁的 32 位 EXE 自动备份 .bak 并打上 4GB LAA 补丁；已打补丁或 64 位 EXE 自动跳过。完整共享高级设置、虚拟显存三级代理与赛场氛围引擎。"));
        tvToolSub.setTextColor(0xFF94A3B8);
        tvToolSub.setTextSize(11.5f);
        LinearLayout.LayoutParams tsLp = new LinearLayout.LayoutParams(-1, -2);
        tsLp.topMargin = (int) (4 * density);
        toolCard.addView(tvToolSub, tsLp);

        LinearLayout toolBtnRow = new LinearLayout(ctx);
        toolBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(-1, -2);
        tbLp.topMargin = (int) (8 * density);
        Button btnAddPack = makeBtn(ctx, L("➕ 添加 MUGEN 目录/EXE"), 0xFF7C3AED, 0xFFFFFFFF, density);
        Button btnBatchPatch = makeBtn(ctx, L("⚡ 全部一键 4GB 体检"), 0xFF059669, 0xFFFFFFFF, density);
        toolBtnRow.addView(btnAddPack, half1);
        toolBtnRow.addView(btnBatchPatch, half2);
        toolCard.addView(toolBtnRow, tbLp);

        Button btnCloseMugenToIk = makeBtn(ctx, L("🛑 关闭 MUGEN 并返回 IK"), 0xFFB91C1C, 0xFFFFFFFF, density);
        LinearLayout.LayoutParams cmLp = new LinearLayout.LayoutParams(-1, -2);
        cmLp.topMargin = (int) (8 * density);
        btnCloseMugenToIk.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (SDLActivity.mSingleton != null) {
                    SDLActivity.mSingleton.closeMugenAndReturnToIk();
                } else {
                    MugenContainerActivity.closeSilently();
                }
            }
        });
        toolCard.addView(btnCloseMugenToIk, cmLp);
        root.addView(toolCard, tcLp);

        // --- 卡片 3：已添加的 MUGEN 整合包列表 ---
        final LinearLayout listContainer = new LinearLayout(ctx);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lcLp = new LinearLayout.LayoutParams(-1, -2);
        lcLp.topMargin = (int) (8 * density);
        root.addView(listContainer, lcLp);

        final Runnable refreshList = new Runnable() {
            @Override
            public void run() {
                listContainer.removeAllViews();
                List<PackEntry> packs = PackStore.loadAll(ctx);
                if (packs.isEmpty()) {
                    LinearLayout emptyCard = makeCard(ctx, 0xFF0F172A, 0xFF1E293B, density);
                    TextView tvEmpty = new TextView(ctx);
                    tvEmpty.setText(L("暂无 MUGEN 整合包。点击上方【➕ 添加 MUGEN 目录/EXE】扫描本地文件夹即可一键加入。"));
                    tvEmpty.setTextColor(0xFF64748B);
                    tvEmpty.setTextSize(12.5f);
                    emptyCard.addView(tvEmpty);
                    listContainer.addView(emptyCard);
                    return;
                }
                for (final PackEntry pack : packs) {
                    listContainer.addView(buildPackItemCard(ctx, pack, density, this));
                }
            }
        };
        refreshList.run();

        final Runnable refreshEnvUi = new Runnable() {
            @Override
            public void run() {
                tvEnvStatus.setText(L("当前状态：") + RuntimeManager.getRuntimeStatusText(ctx));
                btnUninstall.setVisibility(RuntimeManager.isRuntimeInstalled(ctx) ? View.VISIBLE : View.GONE);
            }
        };

        // 下载按钮
        btnDownload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btnDownload.setEnabled(false);
                btnUninstall.setEnabled(false);
                pbDownload.setVisibility(View.VISIBLE);
                pbDownload.setProgress(0);
                RuntimeManager.downloadRuntimeAsync(ctx, null, new RuntimeManager.DownloadCallback() {
                    @Override
                    public void onProgress(int percent, String statusText) {
                        pbDownload.setProgress(percent);
                        tvEnvStatus.setText(statusText);
                    }
                    @Override
                    public void onFinished(boolean success, String message) {
                        btnDownload.setEnabled(true);
                        btnUninstall.setEnabled(true);
                        pbDownload.setVisibility(View.GONE);
                        refreshEnvUi.run();
                        Toast.makeText(ctx, message, Toast.LENGTH_LONG).show();
                    }
                });
            }
        });

        // 本地导入 .tar.xz（逐级可视化文件浏览器，无需手填路径）
        btnLocalImport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                File dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                File startDir = (dlDir != null && dlDir.exists()) ? dlDir : Environment.getExternalStorageDirectory();
                showStepByStepFilePicker(ctx, startDir, L("📂 选择运行环境压缩包 (.tar.xz)"), ".tar.xz", false, new FilePickedCallback() {
                    @Override
                    public void onPicked(File picked) {
                        btnUninstall.setEnabled(false);
                        pbDownload.setVisibility(View.VISIBLE);
                        pbDownload.setProgress(10);
                        RuntimeManager.importLocalArchiveAsync(ctx, picked, new RuntimeManager.DownloadCallback() {
                            @Override
                            public void onProgress(int percent, String statusText) {
                                pbDownload.setProgress(percent);
                                tvEnvStatus.setText(statusText);
                            }
                            @Override
                            public void onFinished(boolean success, String message) {
                                btnUninstall.setEnabled(true);
                                pbDownload.setVisibility(View.GONE);
                                refreshEnvUi.run();
                                Toast.makeText(ctx, message, Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                });
            }
        });

        // 卸载运行环境
        btnUninstall.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long mb = RuntimeManager.getRuntimeSizeMB(ctx);
                new AlertDialog.Builder(ctx)
                        .setTitle(L("🗑️ 卸载 MUGEN 运行环境"))
                        .setMessage(L("确定要卸载已安装的 MUGEN 运行环境与虚拟显存缓存吗？\n\n• 将释放约 ")
                                + mb
                                + L(" MB 内部存储空间。\n• 不会删除您的任何 MUGEN 游戏整合包、人物或存档。\n• 后续随时可重新在线拉取或本地导入。"))
                        .setPositiveButton(L("确认卸载"), (d, w) -> {
                            btnDownload.setEnabled(false);
                            btnLocalImport.setEnabled(false);
                            btnUninstall.setEnabled(false);
                            pbDownload.setVisibility(View.VISIBLE);
                            pbDownload.setProgress(15);
                            RuntimeManager.uninstallRuntimeAsync(ctx, new RuntimeManager.DownloadCallback() {
                                @Override
                                public void onProgress(int percent, String statusText) {
                                    pbDownload.setProgress(percent);
                                    tvEnvStatus.setText(statusText);
                                }
                                @Override
                                public void onFinished(boolean success, String message) {
                                    btnDownload.setEnabled(true);
                                    btnLocalImport.setEnabled(true);
                                    btnUninstall.setEnabled(true);
                                    pbDownload.setVisibility(View.GONE);
                                    refreshEnvUi.run();
                                    Toast.makeText(ctx, message, Toast.LENGTH_LONG).show();
                                }
                            });
                        })
                        .setNegativeButton(L("取消"), null)
                        .show();
            }
        });

        // 添加 MUGEN 目录
        btnAddPack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddPackDialog(ctx, refreshList);
            }
        });

        // 批量 4GB 体检与补丁
        btnBatchPatch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                List<PackEntry> packs = PackStore.loadAll(ctx);
                if (packs.isEmpty()) {
                    Toast.makeText(ctx, L("请先添加至少一个 MUGEN 整合包"), Toast.LENGTH_SHORT).show();
                    return;
                }
                int patched = 0, already = 0, skip64 = 0, err = 0;
                for (PackEntry p : packs) {
                    PePatcher.PatchResult r = PePatcher.ensure4GBPatched(new File(p.exePath));
                    if (r.status == PePatcher.PatchStatus.PATCHED_OK) patched++;
                    else if (r.status == PePatcher.PatchStatus.ALREADY_PATCHED) already++;
                    else if (r.status == PePatcher.PatchStatus.SKIPPED_64BIT) skip64++;
                    else err++;
                }
                refreshList.run();
                String msg = L("4GB 体检完成：新打补丁 ") + patched
                        + L(" 个 · 已打跳过 ") + already
                        + L(" 个 · 64位跳过 ") + skip64
                        + (err > 0 ? (L(" 个 · 异常 ") + err + L(" 个")) : L(" 个"));
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
            }
        });

        return scroll;
    }

    private static View buildPackItemCard(final Context ctx, final PackEntry pack, final float density, final Runnable onChanged) {
        LinearLayout card = makeCard(ctx, 0xFF111A2E, 0xFF1E3A5F, density);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = (int) (8 * density);
        card.setLayoutParams(lp);

        File exeFile = new File(pack.exePath);
        final PePatcher.PeInfo info = PePatcher.inspect(exeFile);

        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvName = new TextView(ctx);
        tvName.setText(pack.name);
        tvName.setTextColor(0xFFF8FAFC);
        tvName.setTextSize(14f);
        tvName.setTypeface(null, android.graphics.Typeface.BOLD);
        topRow.addView(tvName, new LinearLayout.LayoutParams(0, -2, 1f));

        String archText = (info.arch == PePatcher.Arch.X86_64) ? "64-bit"
                : (info.arch == PePatcher.Arch.X86_32 ? "32-bit" : L("未知"));
        int archBg = (info.arch == PePatcher.Arch.X86_64) ? 0xFF6D28D9 : 0xFF1D4ED8;
        topRow.addView(makeBadge(ctx, archText, archBg, 0xFFFFFFFF, density));

        String laaText;
        int laaBg;
        if (info.arch == PePatcher.Arch.X86_64) {
            laaText = L("原生大内存");
            laaBg = 0xFF0F766E;
        } else if (info.largeAddressAware) {
            laaText = L("✅ 4GB 已解锁");
            laaBg = 0xFF065F46;
        } else {
            laaText = L("⚠️ 待打 4GB 补丁");
            laaBg = 0xFF92400E;
        }
        View laaBadge = makeBadge(ctx, laaText, laaBg, 0xFFFFFFFF, density);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
        bLp.leftMargin = (int) (4 * density);
        topRow.addView(laaBadge, bLp);
        card.addView(topRow);

        String fpsLabel = (pack.targetFps <= 0) ? L("不限帧")
                : (pack.targetFps == 60 ? L("60 原速") : (pack.targetFps + " FPS"));

        String renLabel;
        if ("system_gdi".equals(pack.rendererMode)) renLabel = L("System 软件 GDI");
        else if ("opengl_11".equals(pack.rendererMode) || "vortek_vk".equals(pack.rendererMode)) renLabel = L("OpenGL 1.1 原生");
        else if ("keep_cfg".equals(pack.rendererMode)) renLabel = L("保持原包 mugen.cfg");
        else renLabel = L("DirectX + cnc-ddraw (推荐)");

        TextView tvPath = new TextView(ctx);
        tvPath.setText(pack.exePath + "\n" + L("渲染器：") + renLabel
                + "  ·  " + L("帧率：") + fpsLabel
                + "  ·  Locale: " + pack.cjkLocale);
        tvPath.setTextColor(0xFF94A3B8);
        tvPath.setTextSize(11f);
        tvPath.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-1, -2);
        pLp.topMargin = (int) (4 * density);
        card.addView(tvPath, pLp);

        LinearLayout actionRow = new LinearLayout(ctx);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(-1, -2);
        aLp.topMargin = (int) (8 * density);

        Button btnLaunch = makeBtn(ctx, L("🚀 启动 MUGEN"), 0xFF0EA5E9, 0xFF082F49, density);
        Button btnToggleRen = makeBtn(ctx, L("🎨 切换渲染器"), 0xFF1E293B, 0xFFCBD5E1, density);
        Button btnToggleFps = makeBtn(ctx, L("⚡ ") + fpsLabel, 0xFF1E293B, 0xFF38BDF8, density);
        Button btnPatchOrBak = makeBtn(ctx, info.hasBackup ? L("↩️ 还原 .bak") : L("🔧 4GB 补丁"), 0xFF334155, 0xFFE2E8F0, density);
        Button btnDel = makeBtn(ctx, L("🗑️"), 0xFF7F1D1D, 0xFFFECACA, density);

        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, -2, 1.35f);
        l1.rightMargin = (int) (4 * density);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, -2, 1.0f);
        l2.rightMargin = (int) (4 * density);
        LinearLayout.LayoutParams lFps = new LinearLayout.LayoutParams(0, -2, 0.95f);
        lFps.rightMargin = (int) (4 * density);
        LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(0, -2, 0.95f);
        l3.rightMargin = (int) (4 * density);
        LinearLayout.LayoutParams l4 = new LinearLayout.LayoutParams((int) (40 * density), -2);

        actionRow.addView(btnLaunch, l1);
        actionRow.addView(btnToggleRen, l2);
        actionRow.addView(btnToggleFps, lFps);
        actionRow.addView(btnPatchOrBak, l3);
        actionRow.addView(btnDel, l4);
        card.addView(actionRow, aLp);

        btnToggleFps.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (pack.targetFps == 60) pack.targetFps = 90;
                else if (pack.targetFps == 90) pack.targetFps = 120;
                else if (pack.targetFps == 120) pack.targetFps = 0;
                else pack.targetFps = 60;
                PackStore.upsert(ctx, pack);
                if (pack.targetFps != 60) {
                    Toast.makeText(ctx, L("已解锁帧率上限（注意：MUGEN 引擎逻辑与帧率绑定，超过 60 会同步加快战斗速度）"), Toast.LENGTH_SHORT).show();
                }
                onChanged.run();
            }
        });

        btnLaunch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchPackWithChecks(ctx, pack, onChanged);
            }
        });

        btnToggleRen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if ("directx_ddraw".equals(pack.rendererMode) || "gladio_vram".equals(pack.rendererMode)) {
                    pack.rendererMode = "system_gdi";
                } else if ("system_gdi".equals(pack.rendererMode)) {
                    pack.rendererMode = "opengl_11";
                } else if ("opengl_11".equals(pack.rendererMode) || "vortek_vk".equals(pack.rendererMode)) {
                    pack.rendererMode = "keep_cfg";
                } else {
                    pack.rendererMode = "directx_ddraw";
                }
                PackStore.upsert(ctx, pack);
                onChanged.run();
            }
        });

        btnPatchOrBak.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (info.hasBackup && info.largeAddressAware) {
                    boolean ok = PePatcher.restoreBackup(exeFile);
                    Toast.makeText(ctx, ok ? L("已从 .bak 还原原始主程序") : L("还原失败"), Toast.LENGTH_SHORT).show();
                } else {
                    PePatcher.PatchResult r = PePatcher.ensure4GBPatched(exeFile);
                    Toast.makeText(ctx, r.message, Toast.LENGTH_SHORT).show();
                }
                onChanged.run();
            }
        });

        btnDel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PackStore.removeById(ctx, pack.id);
                onChanged.run();
            }
        });

        return card;
    }

    public static void launchPackWithChecks(final Context ctx, final PackEntry pack, final Runnable onRefresh) {
        File exeFile = new File(pack.exePath);
        if (!exeFile.exists()) {
            Toast.makeText(ctx, L("主程序文件不存在: ") + pack.exePath, Toast.LENGTH_LONG).show();
            return;
        }
        PePatcher.PeInfo info = PePatcher.inspect(exeFile);
        if (info.arch == PePatcher.Arch.X86_64 && !RuntimeManager.isDevice64Bit()) {
            new AlertDialog.Builder(ctx)
                    .setTitle(L("⛔ 32 位设备无法运行 64 位 MUGEN"))
                    .setMessage(L("检测到该主程序为 64 位 (x86_64) 可执行文件，当前设备为 32 位安卓系统，仅支持运行 32 位 MUGEN。请更换 32 位主程序或使用 64 位设备。"))
                    .setPositiveButton(L("知道了"), null)
                    .show();
            return;
        }
        if (!RuntimeManager.isRuntimeInstalled(ctx)) {
            Toast.makeText(ctx, L("请先点击上方【⬇️ 从仓库拉取运行环境】或本地导入 .tar.xz 扩展包"), Toast.LENGTH_LONG).show();
            return;
        }

        // 启动前自动执行幂等 4GB LAA 补丁（32/64 位设备均生效）
        if (pack.auto4gbPatch && info.arch == PePatcher.Arch.X86_32 && !info.largeAddressAware) {
            PePatcher.PatchResult r = PePatcher.ensure4GBPatched(exeFile);
            Toast.makeText(ctx, r.message, Toast.LENGTH_SHORT).show();
            if (onRefresh != null) onRefresh.run();
        }

        // 启动前自动优化 mugen.cfg / cnc-ddraw（解除 VSync 并应用玩家设定的帧率上限）
        setPendingTargetFps(pack.targetFps);
        if (pack.autoOptimizeCfg) {
            long totalMB = getTotalMemoryMB(ctx);
            ConfigOptimizer.optimizePackConfig(new File(pack.gameRoot), exeFile, RuntimeManager.isDevice64Bit(), totalMB, pack.targetFps);
        }

        // 交由 SDLActivity 挂起原生引擎并拉起 MugenContainerActivity
        if (ctx instanceof SDLActivity) {
            ((SDLActivity) ctx).launchMugenContainer(pack.exePath, pack.gameRoot, pack.rendererMode, pack.boxPreset, pack.cjkLocale);
        } else {
            MugenContainerActivity.start(ctx, pack.exePath, pack.gameRoot, pack.rendererMode, pack.boxPreset, pack.cjkLocale);
        }
    }

    private interface FilePickedCallback {
        void onPicked(File picked);
    }

    private static void showAddPackDialog(final Context ctx, final Runnable onAdded) {
        String cur = SDLActivity.getCurrentGamePath();
        File startDir = (cur != null && !cur.isEmpty() && new File(cur).isDirectory())
                ? new File(cur)
                : Environment.getExternalStorageDirectory();
        showStepByStepFilePicker(ctx, startDir, L("➕ 选择 MUGEN 目录或 .exe 主程序"), ".exe", true, new FilePickedCallback() {
            @Override
            public void onPicked(File target) {
                final List<File> exes = new ArrayList<>();
                if (target.isFile() && target.getName().toLowerCase(Locale.US).endsWith(".exe")) {
                    PePatcher.PeInfo pi = PePatcher.inspect(target);
                    if (pi.arch == PePatcher.Arch.X86_32 || pi.arch == PePatcher.Arch.X86_64) {
                        exes.add(target);
                    }
                } else if (target.isDirectory()) {
                    exes.addAll(PePatcher.scanMugenExes(target, 2));
                }
                if (exes.isEmpty()) {
                    Toast.makeText(ctx, L("未在该目录下找到有效的 Windows PE (.exe) 主程序"), Toast.LENGTH_LONG).show();
                    return;
                }
                if (exes.size() == 1) {
                    saveScannedExe(ctx, exes.get(0), onAdded);
                } else {
                    String[] names = new String[exes.size()];
                    for (int i = 0; i < exes.size(); i++) {
                        PePatcher.PeInfo pi = PePatcher.inspect(exes.get(i));
                        String tag = (pi.arch == PePatcher.Arch.X86_64) ? "[64-bit] " : "[32-bit] ";
                        names[i] = tag + exes.get(i).getName();
                    }
                    new AlertDialog.Builder(ctx)
                            .setTitle(L("选择要添加的主程序"))
                            .setItems(names, (d2, which) -> saveScannedExe(ctx, exes.get(which), onAdded))
                            .show();
                }
            }
        });
    }

    /**
     * 内置逐级可视化文件/文件夹选择器（返回真实绝对路径，兼容 Android 全版本与 Wine）
     */
    private static void showStepByStepFilePicker(
            final Context ctx,
            final File initialDir,
            final String title,
            final String targetExtLower,
            final boolean allowSelectCurrentDir,
            final FilePickedCallback callback) {
        final float density = ctx.getResources().getDisplayMetrics().density;
        final File storageRoot = Environment.getExternalStorageDirectory();
        final File[] currentDirHolder = new File[]{
                (initialDir != null && initialDir.exists() && initialDir.isDirectory()) ? initialDir : storageRoot
        };

        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (10 * density);
        container.setPadding(pad, pad, pad, pad);
        container.setBackgroundColor(0xFF0F172A);

        // 顶部快捷跳转栏（内部存储 / Download / QQ下载）
        LinearLayout quickRow = new LinearLayout(ctx);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnRoot = makeBtn(ctx, L("📱 内部存储"), 0xFF1E293B, 0xFFE2E8F0, density);
        Button btnDl = makeBtn(ctx, L("⬇️ Download"), 0xFF1E293B, 0xFFE2E8F0, density);
        Button btnQq = makeBtn(ctx, L("💬 QQ下载"), 0xFF1E293B, 0xFFE2E8F0, density);
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(0, -2, 1f);
        qLp.rightMargin = (int) (4 * density);
        quickRow.addView(btnRoot, qLp);
        quickRow.addView(btnDl, qLp);
        quickRow.addView(btnQq, new LinearLayout.LayoutParams(0, -2, 1f));
        container.addView(quickRow, new LinearLayout.LayoutParams(-1, -2));

        // 当前路径栏 + 返回上级按钮
        LinearLayout pathRow = new LinearLayout(ctx);
        pathRow.setOrientation(LinearLayout.HORIZONTAL);
        pathRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(-1, -2);
        prLp.topMargin = (int) (6 * density);

        final TextView tvCurPath = new TextView(ctx);
        tvCurPath.setTextColor(0xFF38BDF8);
        tvCurPath.setTextSize(11.5f);
        tvCurPath.setSingleLine(true);
        tvCurPath.setEllipsize(TextUtils.TruncateAt.START);
        pathRow.addView(tvCurPath, new LinearLayout.LayoutParams(0, -2, 1f));

        final Button btnUp = makeBtn(ctx, L("⬆️ 上一级"), 0xFF334155, 0xFFF8FAFC, density);
        LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(-2, -2);
        upLp.leftMargin = (int) (6 * density);
        pathRow.addView(btnUp, upLp);
        container.addView(pathRow, prLp);

        // 文件/文件夹滚动列表
        ScrollView sv = new ScrollView(ctx);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(-1, (int) (260 * density));
        svLp.topMargin = (int) (8 * density);
        final LinearLayout listBox = new LinearLayout(ctx);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox, new ViewGroup.LayoutParams(-1, -2));
        container.addView(sv, svLp);

        AlertDialog.Builder builder = new AlertDialog.Builder(ctx)
                .setTitle(title)
                .setView(container)
                .setNegativeButton(L("取消"), null);
        if (allowSelectCurrentDir) {
            builder.setPositiveButton(L("✅ 扫描当前文件夹"), (d, w) -> {
                if (callback != null && currentDirHolder[0] != null) {
                    callback.onPicked(currentDirHolder[0]);
                }
            });
        }
        final AlertDialog dialog = builder.create();

        final Runnable[] renderRef = new Runnable[1];
        renderRef[0] = new Runnable() {
            @Override
            public void run() {
                File dir = currentDirHolder[0];
                if (dir == null || !dir.exists() || !dir.isDirectory()) dir = storageRoot;
                currentDirHolder[0] = dir;
                tvCurPath.setText(dir.getAbsolutePath());
                listBox.removeAllViews();

                File[] children = dir.listFiles();
                List<File> dirs = new ArrayList<>();
                List<File> files = new ArrayList<>();
                if (children != null) {
                    for (File c : children) {
                        if (c.getName().startsWith(".")) continue;
                        if (c.isDirectory()) {
                            dirs.add(c);
                        } else if (c.isFile()) {
                            String low = c.getName().toLowerCase(Locale.US);
                            if (targetExtLower == null || targetExtLower.isEmpty() || low.endsWith(targetExtLower)) {
                                files.add(c);
                            }
                        }
                    }
                }
                Comparator<File> byName = new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return a.getName().compareToIgnoreCase(b.getName());
                    }
                };
                Collections.sort(dirs, byName);
                Collections.sort(files, byName);

                if (dirs.isEmpty() && files.isEmpty()) {
                    TextView empty = new TextView(ctx);
                    empty.setText(L("（当前目录无匹配文件或子文件夹）"));
                    empty.setTextColor(0xFF64748B);
                    empty.setTextSize(12f);
                    empty.setPadding((int) (8 * density), (int) (16 * density), (int) (8 * density), (int) (16 * density));
                    listBox.addView(empty);
                    return;
                }

                for (final File dItem : dirs) {
                    Button row = makeBtn(ctx, "📁  " + dItem.getName(), 0xFF1E293B, 0xFFE2E8F0, density);
                    row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                    rLp.bottomMargin = (int) (4 * density);
                    row.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            currentDirHolder[0] = dItem;
                            renderRef[0].run();
                        }
                    });
                    listBox.addView(row, rLp);
                }

                for (final File fItem : files) {
                    String icon = ".tar.xz".equals(targetExtLower) ? "📦  " : "🎮  ";
                    String sizeStr = String.format(Locale.US, " (%.1f MB)", fItem.length() / 1048576f);
                    Button row = makeBtn(ctx, icon + fItem.getName() + sizeStr, 0xFF0C4A6E, 0xFFE0F2FE, density);
                    row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                    rLp.bottomMargin = (int) (4 * density);
                    row.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            dialog.dismiss();
                            if (callback != null) callback.onPicked(fItem);
                        }
                    });
                    listBox.addView(row, rLp);
                }
            }
        };

        btnUp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                File p = (currentDirHolder[0] != null) ? currentDirHolder[0].getParentFile() : null;
                if (p != null && p.exists() && p.canRead()) {
                    currentDirHolder[0] = p;
                    renderRef[0].run();
                } else {
                    Toast.makeText(ctx, L("已到达最顶层可读目录"), Toast.LENGTH_SHORT).show();
                }
            }
        });

        btnRoot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                currentDirHolder[0] = storageRoot;
                renderRef[0].run();
            }
        });

        btnDl.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                currentDirHolder[0] = (dl != null && dl.exists()) ? dl : storageRoot;
                renderRef[0].run();
            }
        });

        btnQq.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                File qq1 = new File(storageRoot, "Download/QQ");
                File qq2 = new File(storageRoot, "Android/data/com.tencent.mobileqq/Tencent/QQfile_recv");
                if (qq1.exists() && qq1.isDirectory()) currentDirHolder[0] = qq1;
                else if (qq2.exists() && qq2.isDirectory()) currentDirHolder[0] = qq2;
                else Toast.makeText(ctx, L("未找到 QQ 默认下载目录，已停留在当前目录"), Toast.LENGTH_SHORT).show();
                renderRef[0].run();
            }
        });

        renderRef[0].run();
        dialog.show();
    }

    private static void saveScannedExe(Context ctx, File exeFile, Runnable onAdded) {
        File root = exeFile.getParentFile();
        PackEntry entry = new PackEntry();
        entry.id = "mugen_" + System.currentTimeMillis();
        entry.name = (root != null ? root.getName() : "MUGEN") + " (" + exeFile.getName() + ")";
        entry.gameRoot = root != null ? root.getAbsolutePath() : "";
        entry.exePath = exeFile.getAbsolutePath();
        entry.rendererMode = "directx_ddraw";
        entry.boxPreset = "performance";
        entry.cjkLocale = "zh_CN.UTF-8";
        PackStore.upsert(ctx, entry);
        Toast.makeText(ctx, L("已添加 MUGEN 整合包: ") + entry.name, Toast.LENGTH_SHORT).show();
        if (onAdded != null) onAdded.run();
    }

    // =========================================================================
    // 8. 通用工具方法
    // =========================================================================
    public static long getTotalMemoryMB(Context ctx) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            if (am != null) {
                am.getMemoryInfo(mi);
                return mi.totalMem / (1024L * 1024L);
            }
        } catch (Throwable ignored) {}
        return 4096L;
    }

    private static void copyFile(File src, File dst) throws Exception {
        BufferedInputStream in = null;
        BufferedOutputStream out = null;
        try {
            in = new BufferedInputStream(new FileInputStream(src), 65536);
            out = new BufferedOutputStream(new FileOutputStream(dst), 65536);
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            if (out != null) { try { out.close(); } catch (Exception ignored) {} }
            if (in != null) { try { in.close(); } catch (Exception ignored) {} }
        }
    }

    private static String readTextFile(File f) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
        try {
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
        } finally {
            br.close();
        }
        return sb.toString();
    }

    private static void writeTextFile(File f, String content) throws Exception {
        FileOutputStream fos = new FileOutputStream(f, false);
        try {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } finally {
            fos.close();
        }
    }

    private static LinearLayout makeCard(Context ctx, int fill, int stroke, float density) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(12f * density);
        gd.setStroke((int) Math.max(1f, density), stroke);
        ll.setBackground(gd);
        int p = (int) (12 * density);
        ll.setPadding(p, p, p, p);
        return ll;
    }

    private static TextView makeBadge(Context ctx, String text, int bg, int fg, float density) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(10.5f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg);
        gd.setCornerRadius(6f * density);
        tv.setBackground(gd);
        tv.setPadding((int) (7 * density), (int) (3 * density), (int) (7 * density), (int) (3 * density));
        return tv;
    }

    private static Button makeBtn(Context ctx, String text, int bg, int fg, float density) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(12f);
        b.setAllCaps(false);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg);
        gd.setCornerRadius(8f * density);
        b.setBackground(gd);
        b.setPadding((int) (8 * density), (int) (6 * density), (int) (8 * density), (int) (6 * density));
        b.setMinimumHeight((int) (36 * density));
        return b;
    }
}