&lt;div align=&quot;center&quot;&gt;

# 📱 I.K.E.M.E.N-Droid-Pro

**I.K.E.M.E.N GO 安卓深度增强版 · 桌面工具箱 · 动态触控手柄 · 无损三级虚拟显存**  
*Enhanced Android Port, Built-in Creation Suite & Lossless 3-Tier Virtual VRAM Wrapper for I.K.E.M.E.N GO*

[Android](https://www.google.com/search?q=https%3A%2F%2Fdeveloper.android.com)
[ABI](https://www.google.com/search?q=https%3A%2F%2Fdeveloper.android.com%2Fndk%2Fguides%2Fabis)
[](https://github.com/ikemen-engine/Ikemen-GO)
[](#-底层极限性能优化)
[License](https://www.google.com/search?q=.%2FLICENSE.txt)

&lt;p&gt;
  &lt;a href=&quot;#简体中文&quot;&gt;&lt;b&gt;🇨🇳 简体中文&lt;/b&gt;&lt;/a&gt; &amp;nbsp;|&amp;nbsp;
  &lt;a href=&quot;#english&quot;&gt;&lt;b&gt;🌍 English&lt;/b&gt;&lt;/a&gt;
&lt;/p&gt;

&lt;/div&gt;

---

&lt;a id=&quot;简体中文&quot;&gt;&lt;/a&gt;

## 🇨🇳 简体中文

**I.K.E.M.E.N-Droid-Pro** 是基于 [Jesuszilla/ikemen-droid](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FJesuszilla%2Fikemen-droid) 深度重构与扩展的 [I.K.E.M.E.N GO](https://github.com/ikemen-engine/Ikemen-GO) 安卓移植版。

项目坚持**「零修改官方引擎源码」**原则：所有触控交互、物理外设、桌面创作工具箱、整合包兼容中心与 C++ 无损显存优化全部在安卓外壳层完成，既能把手机端体验与稳定性拉满，又能长期无痛同步官方每日更新。

### ✨ 完整功能一览

#### 🎮 动态触控手柄与物理外设（`DynamicGamepadView`）
| 模块 | 核心功能 |
| :--- | :--- |
| **自定义触控布局** | 自由拖拽位置、位置锁定、独立尺寸缩放、全局字体与不透明度调节、无操作自动隐藏、全屏自适应布局 |
| **皮肤与反馈特效** | 支持自定义常态图片皮肤与按下态独立颜色/皮肤特效、独立触觉震动与震动时长（ms）配置 |
| **进阶操控能力** | 支持新建**组合键 / 宏按键**、毫秒级间隔可调的**连发功能（Turbo）**、配置一键导入/导出 |
| **物理手柄与摇杆** | 原生接管蓝牙/USB 手柄、街机摇杆、线性扳机及 PS2 转接器等非标外设；支持自定义改键、手柄直连创建屏幕映射按键、外设硬件震动 |
| **手柄 UI 联动** | 支持 3 种模式：屏幕无反应 / 按压同步发光 / 操作物理手柄时自动隐藏屏幕 UI |
| **多语言热切换** | 内置多语言包加载机制，支持外部 JSON 语言补丁导入 |

#### 🖥️ 内置桌面系统与原生 Go 创作工具箱（`DesktopSystemView` + `go_engine`）
| 工具模块 | 核心功能 |
| :--- | :--- |
| **桌面窗口环境** | 支持横竖屏自由切换、窗口/全屏默认布局记忆；进出桌面自动无缝冻结并恢复游戏线程与音频，进度零丢失 |
| **SFF 精灵编辑器** | 基于独立 `go_engine`（gomobile），支持深度扫描、帧预览、新增/替换/删除帧、轴心坐标微调（自动升级 SFFv2.01）、`.act` 调色板提取与注入 |
| **SND 音频编辑器** | 支持 `.snd` 音频包扫描、WAV 音频提取、替换、新增、删除与强行注入 |
| **GIF / AIR 工具** | 支持 GIF 逐帧拆解、2D 原生多图层分离导出与 `.air` 动画导出 |
| **3D 地图与场景工具** | 内置离线 Three.js 3D 地图查看器（支持 `GLTF/GLB/OBJ/FBX/3DS/DAE/STL/PLY` 与 Draco 压缩模型）及场景 `.def` 工程导出 |
| **角色与技能辅助** | 角色列表与风险扫描、一键缩放角色技能伤害、技能移植辅助（全文件防 State 撞号检测 + `.bak` 自动备份） |
| **快捷启动与同步** | 支持 8 槽位配置、多主程序一键同步虚拟键位映射、快速 VS / 连续对战参数启动、多字符编码兼容（含 `GB18030` / `UTF-8`） |

#### 📦 整合包兼容中心与多主程序管理
- **全格式内置解压**：集成 `Zip4j` / `Commons Compress` / `XZ` / `Junrar`，原生兼容 `zip`、`7z`、`rar`、`xz`（支持 Android 5.0+）。
- **多主题自动嗅探**：深度扫描整合包内全部 `system.def`，自动去重生成主程序卡片并记忆绑定主题。
- **核心缺失智能补全**：检测整合包缺失 `main.lua`、`font`、`gofx` 或旧版脚本时自动备份并注入最新官方核心。
- **无感热切换主程序**：基于 `ProcessPhoenix` 跨进程无缝重启，支持桌面模式后台切包、返回游戏即刻生效。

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

&lt;a id=&quot;english&quot;&gt;&lt;/a&gt;

## 🌍 English

**I.K.E.M.E.N-Droid-Pro** is a heavily redesigned Android port, creation suite, and native optimization wrapper for [I.K.E.M.E.N GO](https://github.com/ikemen-engine/Ikemen-GO), forked from [Jesuszilla/ikemen-droid](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FJesuszilla%2Fikemen-droid).

Built around a **Zero Upstream Engine Source Modification** architecture, all touch controls, physical controller mapping, built-in desktop editors, modpack management, and C++ lossless VRAM virtualization run entirely in the Android wrapper layer—keeping daily upstream engine sync effortless.

### ✨ Complete Feature Set

#### 🎮 Dynamic Touch Gamepad & Controller System (`DynamicGamepadView`)
| Category | Capabilities |
| :--- | :--- |
| **Touch Layout Editor** | Drag-and-drop positioning, position locking, per-button scaling, global font/opacity control, auto-hide timer, fullscreen adaptive layout |
| **Skins & Haptics** | Custom normal/pressed image skins & press color effects, per-button vibration with customizable duration (ms) |
| **Advanced Inputs** | Custom **Combo / Macro buttons**, configurable millisecond **Turbo (auto-fire)**, one-click layout import/export |
| **External Controllers** | Native support for Bluetooth/USB gamepads, arcade sticks, analog triggers, and PS2/non-standard adapters; custom remapping, hardware rumble, and direct controller-to-screen binding |
| **Controller UI Modes** | 3 feedback modes: Silent / Mirror press highlight on screen / Auto-hide touch UI while using a controller |
| **Dynamic Localization** | Built-in multi-language engine with external JSON language patch import |

#### 🖥️ Built-in Desktop Mode & Go Creation Suite (`DesktopSystemView` + `go_engine`)
| Module | Capabilities |
| :--- | :--- |
| **Desktop Environment** | Portrait/landscape adaptive desktop with window/fullscreen presets; cleanly freezes & resumes game thread and audio on entry/exit |
| **SFF Sprite Editor** | Native `go_engine` (gomobile) SFF scanner, frame preview, add/replace/delete frames, axis offset editing (auto SFFv2.01 upgrade), `.act` palette extract/inject |
| **SND Audio Editor** | `.snd` scanning, WAV extraction, replacement, addition, deletion, and injection |
| **GIF / AIR Tools** | Frame-by-frame GIF splitter, native 2D multi-layer export, and `.air` animation export |
| **3D Stage & Map Viewer** | Offline Three.js viewer (`GLTF/GLB/OBJ/FBX/3DS/DAE/STL/PLY` + Draco) and stage `.def` export |
| **Character & Move Tools** | Character & risk scanner, one-click damage scaling, move porting helper (State collision avoidance + `.bak` backup) |
| **Launch & Sync Tools** | 8-slot config profiles, one-click key mapping sync across packs, quick VS / continuous match CLI launch, multi-encoding support (`UTF-8`, `GB18030`, etc.) |

#### 📦 Modpack Compatibility Center & Multi-Pack Switching
- **All-Format Extraction**: Built-in `zip` / `7z` / `rar` / `xz` extraction (`Zip4j`, `Commons Compress`, `XZ`, `Junrar`) compatible down to Android 5.0.
- **Auto Theme Discovery**: Deep-scans `system.def` motifs, deduplicates entries into pack cards, and remembers per-pack themes.
- **Smart Core Repair**: Auto-backs up outdated scripts and injects missing official engine core files (`main.lua`, `font`, `gofx`).
- **Seamless Hot Switching**: Cross-process restart via `ProcessPhoenix`, supporting background pack staging from Desktop Mode.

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

- **Pro Modifications & Original Modules** (`DynamicGamepadView`, `DesktopSystemView`, `go_engine`, `gles_vram_proxy.cpp`, `lz4_codec.h`, etc.): Copyright (C) 2025–2026 `satan-1412` (**MIT License**).
- **SDL2 Android Wrapper**: Copyright (C) 1997–2025 Sam Lantinga (**zlib License**).
- **Upstream & Third-Party Libraries**: [Ikemen-GO](https://github.com/ikemen-engine/Ikemen-GO) / [ikemen-droid](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FJesuszilla%2Fikemen-droid) (MIT), [ByteHook](https://github.com/bytedance/bhook) (MIT), Zip4j / Apache Commons Compress / ProcessPhoenix (Apache-2.0), XZ for Java (Public Domain), Junrar (UnRAR Freeware License), Three.js / nipplejs / fflate / Draco (MIT / Apache-2.0).

Full license terms are included in [LICENSE.txt](https://www.google.com/search?q=.%2FLICENSE.txt).
