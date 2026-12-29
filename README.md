&lt;div align=&quot;center&quot;&gt;

# 📱 I.K.E.M.E.N-Droid-Pro

**I.K.E.M.E.N GO 安卓深度增强版 · 动态触控手柄 · 赛场氛围与直播引擎 · 桌面创作工坊 · 无损三级虚拟显存**  
*Enhanced Android Port, Arena Live Engine, Built-in Creation Suite & Lossless 3-Tier Virtual VRAM Wrapper for I.K.E.M.E.N GO*

[Android](https://www.google.com/search?q=https%3A%2F%2Fdeveloper.android.com)
[ABI](https://www.google.com/search?q=https%3A%2F%2Fdeveloper.android.com%2Fndk%2Fguides%2Fabis)
[](https://github.com/ikemen-engine/Ikemen-GO)
[](#-底层极限性能优化)
[License](https://www.google.com/search?q=.%2FLICENSE.txt)

&lt;p&gt;
  &lt;a href=&quot;#-简体中文&quot;&gt;&lt;b&gt;🇨🇳 简体中文&lt;/b&gt;&lt;/a&gt; &amp;nbsp;|&amp;nbsp;
  &lt;a href=&quot;#-english&quot;&gt;&lt;b&gt;🌍 English&lt;/b&gt;&lt;/a&gt;
&lt;/p&gt;

&lt;/div&gt;

---

## 🇨🇳 简体中文

**I.K.E.M.E.N-Droid-Pro** 是基于 [Jesuszilla/ikemen-droid](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FJesuszilla%2Fikemen-droid) 深度重构与扩展的 [I.K.E.M.E.N GO](https://github.com/ikemen-engine/Ikemen-GO) 安卓移植版，完整兼容 **Android 5.0 (API 21)+** 与 **32 位 / 64 位**设备。

项目坚持「**零修改官方引擎源码**」 原则：所有触控交互、物理外设、赛场氛围与直播引擎、桌面创作工坊、整合包兼容中心与 C++ 无损虚拟显存优化全部在安卓外壳层完成，既能把手机端体验与稳定性拉满，又能长期无痛同步官方每日更新。

### ✨ 完整功能一览

#### 🎮 动态触控手柄与物理外设（`DynamicGamepadView`）
| 模块 | 核心功能 |
| :--- | :--- |
| **自定义触控布局** | 自由拖拽位置、单键/摇杆/菜单独立锁定、网格吸附与颜色透明度定制、跨分辨率动态缩放适配、无操作自动隐藏 |
| **皮肤与反馈特效** | 14 套内置按键与摇杆风格（含极简透明白边/纯净无字框）、常态/按下态独立图片皮肤与发光变色开关、独立触觉震动时长（ms）与按压形变反馈 |
| **进阶操控能力** | 支持新建**组合键 / 多步搓招宏按键 **（60FPS 逻辑帧精准对齐）、毫秒级间隔可调的**连发功能（Turbo）**、屏幕单/双图与动图/视频遮罩（含弯曲度/镜像/旋转）、配置（含 Base64 皮肤）一键导入/导出 |
| **物理手柄与摇杆** | 原生接管蓝牙/USB 手柄、街机摇杆、线性扳机及 PS2 转接器等非标外设；支持信号检测仪、摇杆死区调节、自定义改键、手柄直连创建屏幕映射按键、外设硬件震动与 3 种 UI 联动模式 |
| **系统便捷控制** | 内置**屏幕亮度独立锁定**、**调试性能监控浮层（FPS / 内存 / 显存 / 贴图）**、**定时休眠息屏**与多主程序快捷路径切换 |
| **多语言热切换** | 内置全量 `L(...)` 多语言补丁引擎，导入外部 `.json` 语言包重启即全局生效（附官方英文模板 `en_US.json`，其他语言可基于英文补丁自行翻译） |

#### 📺 赛场氛围与直播引擎（`ArenaLiveEngineView` · 横屏专用 / 纯本地零 API）
| 模块 | 核心功能 |
| :--- | :--- |
| **物理边缘氛围灯** | 支持 Android 8.0+ 零脚本画面边缘实时取色（低版本自动回退战局色），内置 **P1/P2 常驻底色、受击分边/全框变色闪烁、丝血心跳红脉动、满气流光、高连击升温渐变、超杀爆闪、KO 亮白/黑闪反色**，**每项特效均配独立开关与自定义 HEX 配色** |
| **4D 分级触觉震动** | 兼容 Android 5~7 时长分级与 Android 8+ 振幅波形；支持受击分级震、超杀蓄力波形震、KO 终结长震，支持仅 P1 触发与观战静音 |
| **防重叠弹幕与战局 HUD** | 严格**仅在战斗内显示 **（返回主菜单自动清屏）；防重叠轨道调度 + 同轨限速防追尾，支持顶部横飘与黑边竖版聊天室；顶部战局栏与血量对比条**100% 展示探针实时真实数据 **（真实模式/回合/角色/连击/HP%，零虚构） |
| **本地 Android TTS 解说** | 零 AI、零 API 消耗，支持高光事件抢占打断、语速与冷却 CD 调节；**随语言补丁自动切换对应语言 TTS 播报与对应语种内置弹幕文案库 **（内置 8 种语种，简体中文词库 380+ 条 + 近期防重复抽取），支持 GitHub 云端词库同步与 DFA 敏感词过滤 |
| **零重启无限观战电视** | 通过极简只读 Lua 探针触发官方内置 `main.f_randomtest` 完整局无限 AI 轮战，无需重启引擎、按 `ESC` 随时退出，永不遮挡虚拟按键与「高级设置」；附带连胜王/上场战报/时间/电量新闻滚动条与防烧屏微位移 |
| **可视化对齐编辑器** | 直接在游戏画面上拖拽/缩放氛围灯、弹幕区、标题栏、血量条、新闻条位置，支持手机全屏/游戏画面边缘一键吸附与 4:3 / 16:9+ 分档记忆 |

#### 🖥️ 内置桌面系统与原生 Go 创作工坊（`DesktopSystemView` + `go_engine`）
| 工具模块 | 核心功能 |
| :--- | :--- |
| **桌面窗口环境** | 类 PC 多窗口任务栏、自由拖拽/缩放/最大化/布局记忆、横竖屏自由切换、动态图片/GIF/MP4 壁纸与字体定制；进出桌面无缝冻结并恢复游戏线程与音频 |
| **SFF 精灵查看与编辑** | 基于独立 `go_engine`（gomobile），支持深度扫描、帧预览、轴心十字线、单帧/整组轴心微调、新增/替换/删除帧（自动无损升级 SFFv2.01）、单帧/批量 PNG 与 PCX 导出、`.act` 色表挂载 |
| **ACT 色表工坊** | 256 色网格可视化预览与无损实时调色（RGB 滑块 / 纯净色盘 / 十字微调 / Hex 输入）、联动 SFF 实时预览、防毁备份与内置色表提取 |
| **SND 音频 & GIF 拆解** | `.snd` 音频包扫描、试听、单个/批量 WAV 导出、替换/新增/删除强行注入；GIF 动态网格浏览、逐帧拆解与批量无损导出 PNG |
| **判定框工坊（Clsn）** | 可视化绘制 `Clsn1`（打击框）/ `Clsn2`（防御框）/ 无敌框（`NotHitBy`），支持矩形/椭圆/多边形/手绘自动闭合、**SFF 非透明像素边界自动识别**、导入现有 `.air` 与一键生成/导出 AIR 代码 |
| **角色全能编辑器与技能移植** | 解析 `.def/.cns/.cmd/.air/.zss` 基础属性、出招表、全部状态与帧动画预览；支持单技能/全局伤害缩放与**一键全自动技能移植 **（父子状态 BFS 闭包、防 State/Anim/SFF/SND 撞号重映射、原生色表保护、自动体型缩放、`.bak` 自动备份） |
| **2D/3D 地图编辑器** | 2D 多图层动作/图层双模式编排与分离打包导出；内置离线 Three.js **3D 地图查看器 **（支持 `GLTF/GLB/OBJ/FBX/3DS/DAE/STL/PLY`、Draco 压缩与多画质滤镜） |
| **十德 ik 汉化加强版** | 复刻 `SAKnifeWM` 并针对 Ikemen GO 增强：8 槽启动配置、快速 VS、连续对战队列、Debug 快捷键、实时变量/实体/Trigger 监控桥接与对战履历 |
| **引擎全能词典 & AI 工坊 & 浏览器** | 内置 WinMUGEN / 1.0 / 1.1 / 1.1b1 / Ikemen GO 全中文词库（支持同步官方 GitHub Wiki 并在线翻译）；内置多协议多 Key 故障转移 AI 对话工坊、桌面浏览器、22 种编码乱码解字板、DEF 扫描生成器与一键按键映射修复 |

#### 📦 整合包兼容中心与多主程序管理
- **全格式加密解压**：集成 `Zip4j` / `Commons Compress` / `XZ` / `Junrar`，原生兼容 `zip`、`7z`、`rar`、`tar`、`tar.gz`、`tar.xz`、`tar.bz2`（支持加密包弹窗输密码与 Android 5.0+）。
- **多主题自动嗅探**：穿透多层套娃目录定位游戏根目录，深度扫描全部 `system.def`，支持卡片内随时快捷切换 UI 主题与自定义配色标签。
- **核心缺失智能补全**：检测整合包缺失 `main.lua`、`font`、`gofx` 或旧版不兼容脚本时，自动备份旧 `external/` 并无损注入匹配官方核心。
- **无感后台切换与按键同步**：支持桌面模式后台切包（返回游戏即刻生效）或立即重启进游，一键对齐当前虚拟手柄按键映射到 `save/config.ini`（也支持每包独立手动自定义键位）。

---

### 🌐 多语言补丁与社区翻译指南

- 应用默认内置**简体中文**。
- 英文用户可直接下载仓库中的 **`en_US.json`**，在游戏中打开 `⚙ 高级设置` → `⚙️ 系统外设` → `🌐 导入语言补丁`，选中 `en_US.json` 后应用将自动重启并切换为全英文界面（同时 `ArenaLiveEngineView` 的内置弹幕词库与本地 TTS 语音也会自动同步为英文）。
- **其他语言社区翻译**：只需复制 `en_US.json`，将顶部的 `"_lang": "en"` 改为对应语言代码（如 `"ja"` / `"ko"` / `"es"` / `"pt"` / `"ru"` / `"zh-TW"`），翻译 JSON 的**右侧值（Value）** 并保持左侧键（Key）以及 `%d`、`%s`、`{p1}`、`{p2}`、`{combo}`、`{dmg}` 等占位符不变，即可直接导入使用！

---

### 🚀 底层极限性能优化

#### 1. C++ 三级 100% 无损 OpenGL ES 虚拟显存代理（`gles_vram_proxy.cpp` + `lz4_codec.h`）
- **零侵入拦截**：通过 **ByteHook** 拦截 `libmain.so` 的 OpenGL ES 纹理调用，**不改官方 Go 引擎一行源码**。
- **三级显存架构**：`L1 GPU 常驻池` → `L2 内存 LZ4 无损热缓存` → `L3 UFS 闪存自动清理交换文件`（进程退出或异常时内核自动回收，零磁盘残留）。
- **100% 画质与音质无损**：仅对全 0 纯透明空帧做 0 字节存储；只要包含任意有色像素，均独立走逐比特无损 LZ4 压缩，无偏色、无色带、零音频接触。
- **防花屏与防抖动护栏**：小尺寸贴图、256×1 调色板、字体/血条图集（`glTexSubImage2D`）与 FBO 渲染目标永久钉死在 GPU；同帧纹理防淘汰；切局时通过 `mallopt(M_PURGE)` 主动还页给内核，大幅缓解 1GB+ 大型特效角色切局闪退与系统 UI 卡死。

#### 2. 全架构自适应内存与运行时调优（32 位 / 64 位）
| 设备架构 / 物理内存 | L1 GPU 显存池 | L2 内存 LZ4 缓存 | L3 闪存交换 | `GOGC` | `GOMEMLIMIT` |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **32 位（`armeabi-v7a`）** | 64 MB | 32 MB | 自动兜底 | `60` | 45%（上限 1024 MiB） |
| **64 位 · 6GB 及以下** | 112 MB | 80 MB | 自动兜底 | `200` | 45% |
| **64 位 · 8GB** | 160 MB | 128 MB | 自动兜底 | `300` | 48% |
| **64 位 · 12GB** | 224 MB | 160 MB | 自动兜底 | `400` | 55% |
| **64 位 · 16GB+** | 256 MB | 192 MB | 自动兜底 | `500` | 60% |

#### 3. 显示、延迟与配置优化
- **高刷与低延迟**：64 位自动解锁屏幕最高刷新率并同步写入 `Framerate`，默认 `VSync = 0`、`RGBSpriteSupersample = 0`、`EnableModelShadow = 0`、`CharacterTextureAtlasSize = 0`。
- **前向兼容配置初始化**：首次启动且缺失 `save/config.ini` 时自动写入精简配置并设置 `FirstRun = 0` 与虚拟键位映射，保留官方未来新增参数的自动补全能力，绝不覆盖已有配置。
- **全面屏与手势条修复**：适配短边刘海屏与沉浸式透明状态栏/导航栏，修复底部手势白条遮挡与窗口缩放闪烁。

&lt;details&gt;
&lt;summary&gt;&lt;b&gt;🛠️ 点击展开编译与构建指南&lt;/b&gt;&lt;/summary&gt;

1. **构建环境**：JDK 17+、Android SDK（`compileSdkVersion 34`）、Android NDK（推荐 r25+ / r27d）、CMake `3.10.2+`。
2. **放置引擎库与资源**：
   - 使用官方仓库 `build/build.sh android` 编译出 `libmain.so`、`libSDL2.so` 及 FFmpeg/libxmp 依赖库，放入 `app/libs/arm64-v8a/` 与 `app/libs/armeabi-v7a/`（或 `app/src/main/jniLibs/`）。
   - 将 `go_engine` 编译生成的 `.aar` 放入 `app/libs/`。
   - 将官方基础资源（`data/`、`external/`、`font/` 等）放入 `app/src/main/assets/`。
3. **打包 APK**：
   ```bash
   ./gradlew clean assembleDebug
   # 或编译 Release：
   ./gradlew clean assembleRelease
   ```
   产物输出至 `app/build/outputs/apk/`。

&lt;/details&gt;

---

## 🌍 English

**I.K.E.M.E.N-Droid-Pro** is a heavily redesigned Android port, live arena overlay engine, built-in creation suite, and native optimization wrapper for [I.K.E.M.E.N GO](https://github.com/ikemen-engine/Ikemen-GO), forked from [Jesuszilla/ikemen-droid](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FJesuszilla%2Fikemen-droid), supporting **Android 5.0 (API 21)+** across both **32-bit and 64-bit** devices.

Built around a **Zero Upstream Engine Source Modification** architecture, all touch controls, physical controller mapping, Arena Live overlays, built-in desktop editors, modpack management, and C++ lossless VRAM virtualization run entirely in the Android wrapper layer—keeping daily upstream engine sync effortless.

### ✨ Complete Feature Set

#### 🎮 Dynamic Touch Gamepad & Controller System (`DynamicGamepadView`)
| Category | Capabilities |
| :--- | :--- |
| **Touch Layout Editor** | Drag-and-drop positioning, per-button/joystick/menu locking, customizable grid snap, cross-resolution dynamic scaling, auto-hide timer |
| **Skins & Haptics** | 14 built-in button & joystick styles (including minimalist hollow wireframe modes), custom normal/pressed skins & highlight toggles, per-button vibration duration (ms) & press scale feedback |
| **Advanced Inputs** | Custom **Combo / Multi-Step Macro buttons** (60FPS logic-frame aligned), configurable millisecond **Turbo (auto-fire)**, single/dual image/GIF/video screen overlays (curvature/mirror/rotation), one-click Base64 layout & skin import/export |
| **External Controllers** | Native support for Bluetooth/USB gamepads, arcade sticks, analog triggers, and PS2/non-standard adapters; signal tester, deadzone tuning, custom remapping, direct controller-to-screen binding, hardware rumble, and 3 UI feedback modes |
| **System Utilities** | Independent **in-game screen brightness lock**, **debug performance HUD** (FPS / RAM / VRAM / Textures), **sleep timer with blackout**, and multi-pack directory shortcuts |
| **Dynamic Localization** | Full `L(...)` localization engine with external `.json` language patch import (official `en_US.json` included as the base template for community translations) |

#### 📺 Arena Live & Broadcast Engine (`ArenaLiveEngineView` · Landscape / 100% Local, Zero API)
| Module | Capabilities |
| :--- | :--- |
| **Edge Ambilight** | Zero-script live screen-edge color sampling on Android 8.0+ (auto-fallback on older Android), plus **P1/P2 base colors, on-hit side/full-frame flash, low-HP heartbeat pulse, full-meter glow, combo heat gradient, Super flash, and KO white/black flash**—each with its own independent toggle and custom HEX color |
| **4D Haptic Vibration** | Scaled hit vibration, Super charge waveform, and KO finisher rumble (duration-based on Android 5–7, amplitude waveforms on Android 8+), with P1-only and attract-mode mute toggles |
| **Non-Overlapping Danmaku & Live HUD** | **Battle-only display** (auto-clears on main menu), anti-overlap track scheduler with anti-catchup speed capping, horizontal scrolling or vertical black-bar chat room; header & HP balance bar show **100% real probe telemetry** (mode, round, fighter names, combo, HP%) |
| **Local Android TTS Commentary** | Pure on-device Android TTS (zero AI/API), highlight preemption, customizable rate & cooldown; **automatically switches TTS locale and built-in commentary pools to match the active language patch** (8 built-in languages + GitHub cloud dict sync + DFA profanity/ad filter) |
| **Zero-Restart Attract TV Mode** | Triggers upstream `main.f_randomtest` full-match endless AI rotation directly from the main menu hook without restarting the engine or blocking touch buttons (`ESC` exits anytime), paired with win-streak/match ticker and anti-burn-in pixel drift |
| **Visual Alignment Editor** | Drag and resize Ambilight, danmaku zone, header, HP bar, and ticker directly over the game canvas, with full-screen / game-frame edge snapping and separate 4:3 vs. 16:9+ layout memory |

#### 🖥️ Built-in Desktop Mode & Go Creation Suite (`DesktopSystemView` + `go_engine`)
| Module | Capabilities |
| :--- | :--- |
| **Desktop Environment** | Multi-window taskbar UI, draggable/resizable windows with layout presets, portrait/landscape toggle, custom image/GIF/MP4 wallpapers & fonts; cleanly freezes & resumes game thread and audio |
| **SFF Sprite Viewer & Editor** | Native `go_engine` (gomobile) SFF scanner, frame viewer with axis crosshair, single/group axis offset editing, add/replace/delete frames (auto SFFv2.01 upgrade), single/batch PNG & PCX export, `.act` palette preview |
| **ACT Palette Studio** | 256-color grid editor with RGB sliders, color wheel, HSV D-pad, and HEX input; live SFF preview, auto backup, and embedded palette extraction |
| **SND Audio & GIF Splitter** | `.snd` scanning, playback preview, single/batch WAV export, replace/add/delete injection; GIF grid browser and frame-by-frame lossless PNG export |
| **Hitbox / Hurtbox Studio (Clsn)** | Draw `Clsn1` (hitbox), `Clsn2` (hurtbox), and `NotHitBy` invulnerability boxes using rect/ellipse/polygon/freehand tools or **auto transparent-pixel contour detection**, import existing `.air`, and export AIR code |
| **Character Editor & Move Porter** | Inspect `.def/.cns/.cmd/.air/.zss` stats, movelists, states, and animated hitboxes; single-move/global damage scaling and **one-click automated move porting** (BFS parent/child state closure, collision-free State/Anim/SFF/SND remapping, palette preservation, auto scale alignment, `.bak` backups) |
| **2D/3D Stage Tools** | Multi-layer 2D stage composer & exporter; offline Three.js **3D Stage Viewer** (`GLTF/GLB/OBJ/FBX/3DS/DAE/STL/PLY` + Draco + visual filters) |
| **SAKnifeWM Pro & Utilities** | 8-slot launch profiles, quick VS, continuous match queue, live Debug/Var/Trigger bridge & match logs; built-in MUGEN/IK Encyclopedia (with GitHub Wiki sync), multi-provider failover AI Chat Studio, desktop web browser, 22-charset text decipherer, DEF scanner, and one-click keymap fixer |

#### 📦 Modpack Compatibility Center & Multi-Pack Switching
- **All-Format Encrypted Extraction**: Built-in `zip` / `7z` / `rar` / `tar` / `tar.gz` / `tar.xz` / `tar.bz2` extraction with password prompts (`Zip4j`, `Commons Compress`, `XZ`, `Junrar`) compatible down to Android 5.0.
- **Auto Theme Discovery**: Penetrates nested folders to locate the real game root, deep-scans `system.def` motifs, and lets you switch themes and card colors anytime.
- **Smart Core Repair**: Auto-backs up incompatible legacy `external/` scripts and injects matching official engine core files (`main.lua`, `font`, `gofx`) without touching characters or stages.
- **Background Switching & Key Sync**: Stage pack switches in the background from Desktop Mode (takes effect when returning to game) or restart immediately; auto-syncs virtual gamepad mappings to `save/config.ini` or supports per-pack manual keymaps.

---

### 🌐 Language Patches & Community Translation

- Default built-in UI language is **Simplified Chinese**.
- **English**: Download **`en_US.json`** from this repository, then open `⚙ 高级设置` → `⚙️ 系统外设` → `🌐 导入语言补丁` and select `en_US.json`. The app will restart into full English (and `ArenaLiveEngineView` will automatically switch its built-in danmaku/commentary pool and Android TTS locale to English).
- **Translate to Other Languages**: Copy `en_US.json`, update `"_lang": "en"` at the top to your target language code (e.g., `"ja"`, `"ko"`, `"es"`, `"pt"`, `"ru"`, `"zh-TW"`), translate only the JSON **values** while keeping all **keys** and placeholders (`%d`, `%s`, `{p1}`, `{p2}`, `{combo}`, `{dmg}`) intact, and import it directly!

---

### 🚀 Low-Level Performance Optimizations

#### 1. C++ 3-Tier 100% Lossless OpenGL ES Virtual VRAM Proxy (`gles_vram_proxy.cpp` + `lz4_codec.h`)
- **Zero Engine Modification**: Intercepts `libmain.so` OpenGL ES calls externally via **ByteHook**.
- **3-Tier Virtual Memory**: `L1 GPU Resident LRU Pool` → `L2 RAM LZ4 Lossless Hot Cache` → `L3 Auto-Cleaning UFS Disk Swap` (unlinked file descriptor auto-deleted by the OS kernel on exit/crash).
- **100% Lossless Visuals & Audio**: Only strictly all-zero transparent frames are stored in 0 bytes; every frame with any colored pixel is compressed bit-for-bit losslessly with LZ4. Audio pipeline is untouched.
- **Anti-Glitch & Anti-Thrash Guards**: Small sprites, 256×1 palette LUTs, dynamic font/UI atlases (`glTexSubImage2D`), and FBO targets are permanently pinned in GPU memory; same-frame textures are never evicted; `mallopt(M_PURGE)` returns freed pages between matches to prevent SystemUI freezes and multi-match OOM crashes on 1GB+ VFX characters.

#### 2. Auto-Scaled ABI & RAM Tiers (32-bit & 64-bit)
| ABI / Device RAM | L1 GPU Pool | L2 RAM LZ4 | L3 Disk Swap | `GOGC` | `GOMEMLIMIT` |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **32-bit (`armeabi-v7a`)** | 64 MB | 32 MB | Auto fallback | `60` | 45% (cap 1024 MiB) |
| **64-bit · ≤ 6GB** | 112 MB | 80 MB | Auto fallback | `200` | 45% |
| **64-bit · 8GB** | 160 MB | 128 MB | Auto fallback | `300` | 48% |
| **64-bit · 12GB** | 224 MB | 160 MB | Auto fallback | `400` | 55% |
| **64-bit · 16GB+** | 256 MB | 192 MB | Auto fallback | `500` | 60% |

#### 3. Display, Input Latency & Config Tuning
- **High Refresh Rate & Low Latency**: Unlocks the highest supported display refresh rate on 64-bit devices, sets `VSync = 0`, `RGBSpriteSupersample = 0`, `EnableModelShadow = 0`, and `CharacterTextureAtlasSize = 0` on fresh setup.
- **Forward-Compatible First-Run Config**: Writes a minimal `save/config.ini` (`FirstRun = 0` + synced virtual keys) only when missing, letting future upstream defaults auto-populate without overwriting user settings.
- **Immersive Fullscreen Fix**: Edge-to-edge cutout support and transparent system bars to eliminate gesture-bar clipping and resize flicker.

&lt;details&gt;
&lt;summary&gt;&lt;b&gt;🛠️ Build Instructions&lt;/b&gt;&lt;/summary&gt;

1. **Requirements**: JDK 17+, Android SDK (`compileSdkVersion 34`), Android NDK (r25+ / r27d recommended), CMake `3.10.2+`.
2. **Prepare Native Libs & Assets**:
   - Compile official I.K.E.M.E.N GO (`libmain.so`, `libSDL2.so`, FFmpeg/libxmp) via upstream `build/build.sh android` and place them in `app/libs/arm64-v8a/` & `app/libs/armeabi-v7a/` (or `app/src/main/jniLibs/`).
   - Place the compiled `go_engine` `.aar` in `app/libs/`.
   - Place official engine assets (`data/`, `external/`, `font/`, etc.) in `app/src/main/assets/`.
3. **Build APK**:
   ```bash
   ./gradlew clean assembleDebug
   # Or release:
   ./gradlew clean assembleRelease
   ```
   Output APK is written to `app/build/outputs/apk/`.

&lt;/details&gt;

---

### 📜 License & Credits

- **Pro Modifications & Original Modules** (`DynamicGamepadView`, `ArenaLiveEngineView`, `DesktopSystemView`, `go_engine`, `gles_vram_proxy.cpp`, `lz4_codec.h`, etc.): Copyright (C) 2025–2026 `satan-1412` (**MIT License**).
- **SDL2 Android Wrapper**: Copyright (C) 1997–2025 Sam Lantinga (**zlib License**).
- **Upstream & Third-Party Libraries**: [Ikemen-GO](https://github.com/ikemen-engine/Ikemen-GO) / [ikemen-droid](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FJesuszilla%2Fikemen-droid) (MIT), [ByteHook](https://github.com/bytedance/bhook) (MIT), Zip4j / Apache Commons Compress / ProcessPhoenix (Apache-2.0), XZ for Java (Public Domain), Junrar (UnRAR Freeware License), Three.js / nipplejs / fflate / Draco (MIT / Apache-2.0).

Full license terms are included in [LICENSE.txt](https://www.google.com/search?q=.%2FLICENSE.txt).
