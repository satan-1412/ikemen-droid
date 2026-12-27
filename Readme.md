# 📱 I.K.E.M.E.N-Droid-Pro

&lt;p align=&quot;center&quot;&gt;
  &lt;b&gt;Enhanced Android Port &amp;amp; Performance Wrapper for I.K.E.M.E.N GO&lt;/b&gt;&lt;br&gt;
  &lt;b&gt;I.K.E.M.E.N GO 安卓增强适配版（桌面工具箱 · 动态触控手柄 · 无损三级虚拟显存）&lt;/b&gt;
&lt;/p&gt;

&lt;p align=&quot;center&quot;&gt;
  &lt;a href=&quot;#english&quot;&gt;English&lt;/a&gt; •
  &lt;a href=&quot;#简体中文&quot;&gt;简体中文&lt;/a&gt;
&lt;/p&gt;

---

&lt;a id=&quot;english&quot;&gt;&lt;/a&gt;

## 🌍 English

**I.K.E.M.E.N-Droid-Pro** is a heavily enhanced Android port and native optimization wrapper based on [Jesuszilla/ikemen-droid](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FJesuszilla%2Fikemen-droid) for [I.K.E.M.E.N GO](https://github.com/ikemen-engine/Ikemen-GO).

It is designed around one core philosophy: **push Android usability, modpack compatibility, and memory stability to the limit without modifying a single line of the upstream official I.K.E.M.E.N GO engine source code**, allowing seamless synchronization with official daily engine builds.

### ✨ Key Features

- **🎮 Custom Dynamic Gamepad & Full Controller Support (`DynamicGamepadView`)**
  - Replaced the static XML overlay with a fully customizable, draggable, resizable touch gamepad with auto-hide and direct low-level keyboard injection.
  - Native support for external physical gamepads, arcade sticks, analog triggers, and non-standard USB/PS2 adapters (`dispatchKeyEvent` / `dispatchGenericMotionEvent`).
- **🖥️ Built-in Desktop Mode & Go Asset Engine (`DesktopSystemView` + `go_engine`)**
  - Integrated portrait/landscape Desktop Mode with seamless game pause/resume and multi-language support.
  - Powered by a custom `gomobile` Go engine (`go_engine`) for inspecting and editing `.sff` sprites, `.snd` audio, `.gif` animations, and `.def` stages directly on Android.
  - Built-in **Modpack Compatibility Center** with archive extraction (`zip` / `7z` / `rar` / `xz`), multi-pack switching via `ProcessPhoenix` seamless restart, and automatic `system.def` / `motif` discovery.
- **🚀 3-Tier 100% Lossless OpenGL ES Virtual VRAM Proxy (`gles_vram_proxy.cpp` + `lz4_codec.h`)**
  - Hooks `libmain.so` OpenGL ES calls externally via **ByteHook**—**zero upstream Go engine modification** and **zero visual/color/audio degradation**.
  - **L1 GPU LRU Pool → L2 RAM LZ4 Lossless Hot Cache → L3 Auto-Cleaning UFS Disk Swap**: caps pinned GPU DMA-buf memory to prevent SystemUI freezes and Android LMKD OOM crashes when loading massive 1GB+ VFX characters.
  - Strictly preserves every colored pixel bit-for-bit; only all-zero empty transparent frames are stored in 0 bytes. Small sprites, 256×1 palette LUTs, fonts, UI atlases, and FBO targets are automatically pinned in GPU memory.
  - Automatically scales memory tiers across **64-bit (`arm64-v8a`)** (6GB / 8GB / 12GB / 16GB+) and **32-bit (`armeabi-v7a`)** devices.
- **⚡ Auto Refresh Rate & Smart Runtime Tuning (`SDLActivity`)**
  - Automatically unlocks the device's highest supported display refresh rate (64-bit) and configures Go runtime memory parameters (`GOGC`, `GOMEMLIMIT`, `GOMAXPROCS`) per device RAM and ABI.
  - Automatically initializes a minimal, forward-compatible `save/config.ini` (`VSync = 0`, `FirstRun = 0`, matched virtual keys) when missing, without overwriting existing user configs.
- **📱 Broad Device Compatibility**
  - Supports both **`arm64-v8a` (64-bit)** and **`armeabi-v7a` (32-bit)**, starting from **Android 5.0 (API 21)**.

### 🛠️ Build Instructions

1. **Prerequisites**
   - JDK 17+, Android SDK (`compileSdkVersion 34`), Android NDK (r25+ / r27d recommended), and CMake (`3.10.2+`).
2. **Prepare Engine Libraries & Assets**
   - Build the official I.K.E.M.E.N GO engine (`libmain.so` and `libSDL2.so`, plus FFmpeg/libxmp `.so` files) using upstream `build/build.sh android`.
   - Place native libraries into `app/libs/arm64-v8a/` and `app/libs/armeabi-v7a/` (or `app/src/main/jniLibs/`).
   - Place the compiled `go_engine` `.aar` module into `app/libs/`.
   - Place official engine assets (`data/`, `external/`, `font/`, etc.) into `app/src/main/assets/`.
3. **Compile APK**
   ```bash
   ./gradlew clean assembleDebug
   # Or for release:
   ./gradlew clean assembleRelease
   ```
   Output APK will be generated in `app/build/outputs/apk/`.

### 📜 License & Credits

- **Pro Modifications & Original Components** (`DynamicGamepadView`, `DesktopSystemView`, `go_engine`, `gles_vram_proxy.cpp`, `lz4_codec.h`, etc.): Copyright (C) 2025-2026 `satan-1412`, licensed under the **MIT License**.
- **SDL2 Android Wrapper**: Copyright (C) 1997-2025 Sam Lantinga (`<slouken@libsdl.org>`), licensed under the **zlib License**.
- **Upstream Projects**: [Jesuszilla/ikemen-droid](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FJesuszilla%2Fikemen-droid) & [ikemen-engine/Ikemen-GO](https://github.com/ikemen-engine/Ikemen-GO) (MIT License).
- **Third-Party Libraries**: ByteHook (MIT), Zip4j (Apache-2.0), Apache Commons Compress (Apache-2.0), XZ for Java (Public Domain), Junrar (UnRAR Freeware License), ProcessPhoenix (Apache-2.0), Three.js / nipplejs / fflate / Draco (MIT / Apache-2.0).

See [LICENSE.txt](https://www.google.com/search?q=.%2FLICENSE.txt) for full license texts and notices.

---

&lt;a id=&quot;简体中文&quot;&gt;&lt;/a&gt;

## 🇨🇳 简体中文

**I.K.E.M.E.N-Droid-Pro** 是基于 [Jesuszilla/ikemen-droid](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FJesuszilla%2Fikemen-droid) 深度重构与强化的 [I.K.E.M.E.N GO](https://github.com/ikemen-engine/Ikemen-GO) 安卓移植版。

本项目的核心理念是：**在不修改官方 I.K.E.M.E.N GO 引擎一行源码的前提下，将安卓端的操作体验、大型整合包兼容性与显存稳定性优化到极致**，方便长期无痛同步官方每日更新。

### ✨ 核心特性

- **🎮 全新动态触控手柄与外设全兼容（`DynamicGamepadView`）**
  - 彻底重构原版静态 XML 按键，支持自由拖拽、缩放、透明度与自动隐藏，底层直连键盘键值输入。
  - 原生兼容物理蓝牙/USB 手柄、街机摇杆、线性扳机及 PS2 转接器等非标外设。
- **🖥️ 内置桌面模式与原生 Go 资源引擎（`DesktopSystemView` + `go_engine`）**
  - 支持横竖屏自适应切换的内置桌面系统，进出桌面自动无缝冻结/恢复游戏与音频，并支持多语言切换。
  - 内置独立编译的 `go_engine`（gomobile），可在手机端直接解析与编辑 `.sff` 图像、`.snd` 音效、`.gif` 动图与场景 `.def` 配置。
  - 内置 **整合包兼容中心**：支持 `zip` / `7z` / `rar` / `xz` 全格式解压、自动嗅探 `system.def` 主题路径，以及基于 `ProcessPhoenix` 的多主程序无缝切换。
- **🚀 C++ 三级 100% 无损 OpenGL ES 虚拟显存代理（`gles_vram_proxy.cpp` + `lz4_codec.h`）**
  - 通过 **ByteHook** 在外部无侵入拦截 `libmain.so` 的 OpenGL ES 纹理调用，**不改官方引擎源码、画质/色彩/音质 0 损失**。
  - **L1 GPU 常驻池 → L2 内存 LZ4 无损热缓存 → L3 UFS 闪存自动清理交换文件**：锁死 GPU 不可换出显存（DMA-buf）峰值，大幅缓解加载 1GB+ 大型特效角色时的系统 UI 卡死与切局闪退。
  - 严格逐比特无损保存所有带颜色的像素，仅对全 0 纯透明空帧做 0 字节优化；小尺寸贴图、256×1 调色板、字体、UI 图集与 FBO 渲染目标自动常驻钉死防花屏。
  - 自动识别 **64 位（`arm64-v8a`）**（6G / 8G / 12G / 16G+ 内存分档）与 **32 位（`armeabi-v7a`）** 并套用安全显存水位。
- **⚡ 高刷自适应与运行环境调优（`SDLActivity`）**
  - 64 位设备自动解锁屏幕最高刷新率，并按设备架构与物理内存自动配置 Go 运行时参数（`GOGC`、`GOMEMLIMIT`、`GOMAXPROCS`）。
  - 首次运行且缺失 `save/config.ini` 时，自动生成精简前向兼容配置（关闭垂直同步、匹配刷新率与虚拟键位、`FirstRun = 0`），绝不覆盖玩家已有配置。
- **📱 广泛架构兼容**
  - 同时支持 **`arm64-v8a`（64 位）** 与 **`armeabi-v7a`（32 位）**，最低兼容 **Android 5.0（API 21）**。

### 🛠️ 构建指南

1. **环境准备**
   - JDK 17+、Android SDK（`compileSdkVersion 34`）、Android NDK（推荐 r25+ / r27d）与 CMake（`3.10.2+`）。
2. **准备引擎库与资源**
   - 使用官方仓库 `build/build.sh android` 编译出 `libmain.so`、`libSDL2.so` 及 FFmpeg/libxmp 依赖库，放入 `app/libs/arm64-v8a/` 与 `app/libs/armeabi-v7a/`（或 `app/src/main/jniLibs/`）。
   - 将 `go_engine` 编译出的 `.aar` 放入 `app/libs/`。
   - 将官方引擎基础资源（`data/`、`external/`、`font/` 等）放入 `app/src/main/assets/`。
3. **执行打包**
   ```bash
   ./gradlew clean assembleDebug
   # 或编译 Release 包：
   ./gradlew clean assembleRelease
   ```
   生成的安装包位于 `app/build/outputs/apk/` 目录。

### 📜 开源协议与致谢

- **Pro 版原创及修改部分**（`DynamicGamepadView`、`DesktopSystemView`、`go_engine`、`gles_vram_proxy.cpp`、`lz4_codec.h` 等）：Copyright (C) 2025-2026 `satan-1412`，采用 **MIT 协议**开源。
- **SDL2 安卓外壳部分**：Copyright (C) 1997-2025 Sam Lantinga（`<slouken@libsdl.org>`），保留原始 **zlib 协议**。
- **上游项目致谢**：[Jesuszilla/ikemen-droid](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FJesuszilla%2Fikemen-droid) 与 [ikemen-engine/Ikemen-GO](https://github.com/ikemen-engine/Ikemen-GO)（MIT 协议）。
- **第三方开源组件**：ByteHook（MIT）、Zip4j（Apache-2.0）、Apache Commons Compress（Apache-2.0）、XZ for Java（Public Domain）、Junrar（UnRAR Freeware License）、ProcessPhoenix（Apache-2.0）、Three.js / nipplejs / fflate / Draco（MIT / Apache-2.0）。

完整协议条款详见根目录 [LICENSE.txt](https://www.google.com/search?q=.%2FLICENSE.txt)。
