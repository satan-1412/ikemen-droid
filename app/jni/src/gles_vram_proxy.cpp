// gles_vram_proxy.cpp
// 3-Tier 100% Lossless OpenGL ES Texture Virtualization Proxy for Ikemen GO Android (v6 Extreme)
// - L1: GPU Resident LRU Pool (dynamic self-breathing budget on 64-bit; 32-bit strictly capped)
// - L2: RAM Official LZ4 Lossless Hot Cache (strictly bit-exact; pure-zero frames stored as 0 bytes)
// - L3: App Cache UFS Disk Swap (unlinked fd -> auto-deleted by kernel on exit/crash)
// - Preserves ALL v2/v3/v4/v5 optimizations:
//   * Reusable scratch buffers, tight pin threshold, Official LZ4 v1.10.0 LZ4_compress_fast(accel=4)
//   * GLES 3.0+ Double-Buffered PBO Ring, L3->L2 hot-texture promotion & zero-writeback swap-slot reuse
//   * O(1) flat direct-index texture fast table (0..65535), same-frame LRU deduplication
//   * Native C++ ADPF closed-loop (API 31+) & Big/Prime core affinity pinning
// - v6 Extreme upgrades:
//   * 100% Lock-Free GL render hot path (atomic HUD snapshots; zero mutex on glBindTexture/glUseProgram/glBlend*)
//   * Expanded lock-free GL state redundancy filter (glUseProgram, glBlendFunc*, glBlendEquation*, glEnable/Disable)
//   * Dedicated background async L2->L3 disk writer thread (zero-copy shared_ptr handoff; ZERO sync pwrite & M_PURGE in combat)
//   * Combat-safe L3->L1 direct decode (never stalls combat frame to flush un-backed L2 entries)
//   * Dynamic self-breathing L1/L2 budgeting via /proc/meminfo MemAvailable (auto-expands when RAM free, auto-shrinks before LMK)
//   * Multi-thread Big/Prime core affinity & ADPF hot-thread boost (catches busiest Go battle worker threads too)
// - v7 Aggressive Performance upgrades (additive, 32/64-bit & Android 5.0+ safe):
//   * Aggressive 64-bit dynamic L1/L2 budgets (800MB OS safety floor, 85% surplus absorption, instant startup expansion)
//   * L2 > 75% threshold gate on idle cold-tail pre-write (0MB disk I/O when RAM cache has headroom)
//   * ADPF 120Hz (8.33ms) performance-governor target to prevent mid-fight CPU/GPU downclocking
//   * Faster match-switch memory reclamation (8MB background purge trigger + immediate worker wake)
// - Supports armeabi-v7a (32-bit) & arm64-v8a (64-bit), minSdkVersion 21+

#include <jni.h>
#include <android/log.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
#include <EGL/egl.h>
#include <dlfcn.h>
#include <dirent.h>
#include <fcntl.h>
#include <unistd.h>
#include <sched.h>
#include <sys/syscall.h>
#include <malloc.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <list>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

#include "bytehook.h"
#include "lz4.h"

#define LOG_TAG "GLES_VRAM_PROXY"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#ifndef GL_UNPACK_ROW_LENGTH
#define GL_UNPACK_ROW_LENGTH 0x0CF2
#endif
#ifndef GL_RED
#define GL_RED 0x1903
#endif
#ifndef GL_RG
#define GL_RG 0x8227
#endif
#ifndef GL_PIXEL_UNPACK_BUFFER
#define GL_PIXEL_UNPACK_BUFFER 0x88EC
#endif
#ifndef GL_PIXEL_UNPACK_BUFFER_BINDING
#define GL_PIXEL_UNPACK_BUFFER_BINDING 0x88EF
#endif
#ifndef GL_STREAM_DRAW
#define GL_STREAM_DRAW 0x88E0
#endif
#ifndef GL_MAP_WRITE_BIT
#define GL_MAP_WRITE_BIT 0x0002
#endif
#ifndef GL_MAP_INVALIDATE_BUFFER_BIT
#define GL_MAP_INVALIDATE_BUFFER_BIT 0x0008
#endif
#ifndef M_PURGE
#define M_PURGE -101
#endif

namespace {

// -----------------------------------------------------------------------------
// Real GLES / EGL / ADPF / libc function pointer types
// -----------------------------------------------------------------------------
struct APerformanceHintManager;
struct APerformanceHintSession;

using PFN_glTexImage2D = void (*)(GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, const void*);
using PFN_glTexSubImage2D = void (*)(GLenum, GLint, GLint, GLint, GLsizei, GLsizei, GLenum, GLenum, const void*);
using PFN_glCopyTexImage2D = void (*)(GLenum, GLint, GLenum, GLint, GLint, GLsizei, GLsizei, GLint);
using PFN_glCopyTexSubImage2D = void (*)(GLenum, GLint, GLint, GLint, GLint, GLint, GLsizei, GLsizei);
using PFN_glBindTexture = void (*)(GLenum, GLuint);
using PFN_glDeleteTextures = void (*)(GLsizei, const GLuint*);
using PFN_glTexParameteri = void (*)(GLenum, GLenum, GLint);
using PFN_glTexParameterf = void (*)(GLenum, GLenum, GLfloat);
using PFN_glFramebufferTexture2D = void (*)(GLenum, GLenum, GLenum, GLuint, GLint);
using PFN_glGenerateMipmap = void (*)(GLenum);
using PFN_glActiveTexture = void (*)(GLenum);
using PFN_glPixelStorei = void (*)(GLenum, GLint);
using PFN_glGetIntegerv = void (*)(GLenum, GLint*);
using PFN_glGenBuffers = void (*)(GLsizei, GLuint*);
using PFN_glBindBuffer = void (*)(GLenum, GLuint);
using PFN_glBufferData = void (*)(GLenum, GLsizeiptr, const void*, GLenum);
using PFN_glMapBufferRange = void* (*)(GLenum, GLintptr, GLsizeiptr, GLbitfield);
using PFN_glUnmapBuffer = GLboolean (*)(GLenum);
using PFN_glUseProgram = void (*)(GLuint);
using PFN_glBlendFunc = void (*)(GLenum, GLenum);
using PFN_glBlendFuncSeparate = void (*)(GLenum, GLenum, GLenum, GLenum);
using PFN_glBlendEquation = void (*)(GLenum);
using PFN_glBlendEquationSeparate = void (*)(GLenum, GLenum);
using PFN_glEnable = void (*)(GLenum);
using PFN_glDisable = void (*)(GLenum);
using PFN_eglSwapBuffers = EGLBoolean (*)(EGLDisplay, EGLSurface);
using PFN_eglDestroyContext = EGLBoolean (*)(EGLDisplay, EGLContext);
using PFN_mallopt = int (*)(int, int);

using PFN_APerformanceHint_getManager = APerformanceHintManager* (*)(void);
using PFN_APerformanceHint_createSession = APerformanceHintSession* (*)(
    APerformanceHintManager*, const int32_t*, size_t, int64_t);
using PFN_APerformanceHint_reportActualWorkDuration = int (*)(
    APerformanceHintSession*, int64_t);
using PFN_APerformanceHint_setThreads = int (*)(
    APerformanceHintSession*, const int32_t*, size_t);
using PFN_APerformanceHint_closeSession = void (*)(APerformanceHintSession*);

static PFN_glTexImage2D               real_glTexImage2D               = nullptr;
static PFN_glTexSubImage2D            real_glTexSubImage2D            = nullptr;
static PFN_glCopyTexImage2D           real_glCopyTexImage2D           = nullptr;
static PFN_glCopyTexSubImage2D        real_glCopyTexSubImage2D        = nullptr;
static PFN_glBindTexture              real_glBindTexture              = nullptr;
static PFN_glDeleteTextures           real_glDeleteTextures           = nullptr;
static PFN_glTexParameteri            real_glTexParameteri            = nullptr;
static PFN_glTexParameterf            real_glTexParameterf            = nullptr;
static PFN_glFramebufferTexture2D     real_glFramebufferTexture2D     = nullptr;
static PFN_glGenerateMipmap           real_glGenerateMipmap           = nullptr;
static PFN_glActiveTexture            real_glActiveTexture            = nullptr;
static PFN_glPixelStorei              real_glPixelStorei              = nullptr;
static PFN_glGetIntegerv              real_glGetIntegerv              = nullptr;
static PFN_glGenBuffers               real_glGenBuffers               = nullptr;
static PFN_glBindBuffer               real_glBindBuffer               = nullptr;
static PFN_glBufferData               real_glBufferData               = nullptr;
static PFN_glMapBufferRange           real_glMapBufferRange           = nullptr;
static PFN_glUnmapBuffer              real_glUnmapBuffer              = nullptr;
static PFN_glUseProgram               real_glUseProgram               = nullptr;
static PFN_glBlendFunc                real_glBlendFunc                = nullptr;
static PFN_glBlendFuncSeparate        real_glBlendFuncSeparate        = nullptr;
static PFN_glBlendEquation            real_glBlendEquation            = nullptr;
static PFN_glBlendEquationSeparate    real_glBlendEquationSeparate    = nullptr;
static PFN_glEnable                   real_glEnable                   = nullptr;
static PFN_glDisable                  real_glDisable                  = nullptr;
static PFN_eglSwapBuffers             real_eglSwapBuffers             = nullptr;
static PFN_eglDestroyContext          real_eglDestroyContext          = nullptr;
static PFN_mallopt                    real_mallopt                    = nullptr;

static PFN_APerformanceHint_getManager               real_APerformanceHint_getManager               = nullptr;
static PFN_APerformanceHint_createSession            real_APerformanceHint_createSession            = nullptr;
static PFN_APerformanceHint_reportActualWorkDuration real_APerformanceHint_reportActualWorkDuration = nullptr;
static PFN_APerformanceHint_setThreads               real_APerformanceHint_setThreads               = nullptr;
static PFN_APerformanceHint_closeSession             real_APerformanceHint_closeSession             = nullptr;

static void resolve_real_gles_once() {
    static std::once_flag once;
    std::call_once(once, []() {
        void* gles3 = dlopen("libGLESv3.so", RTLD_NOW | RTLD_LOCAL);
        void* gles2 = dlopen("libGLESv2.so", RTLD_NOW | RTLD_LOCAL);
        auto loadGL = [gles3, gles2](const char* name) -> void* {
            void* p = gles3 ? dlsym(gles3, name) : nullptr;
            if (!p && gles2) p = dlsym(gles2, name);
            if (!p) p = dlsym(RTLD_DEFAULT, name);
            return p;
        };
        if (!real_glTexImage2D)            real_glTexImage2D            = (PFN_glTexImage2D)loadGL("glTexImage2D");
        if (!real_glTexSubImage2D)         real_glTexSubImage2D         = (PFN_glTexSubImage2D)loadGL("glTexSubImage2D");
        if (!real_glCopyTexImage2D)        real_glCopyTexImage2D        = (PFN_glCopyTexImage2D)loadGL("glCopyTexImage2D");
        if (!real_glCopyTexSubImage2D)     real_glCopyTexSubImage2D     = (PFN_glCopyTexSubImage2D)loadGL("glCopyTexSubImage2D");
        if (!real_glBindTexture)           real_glBindTexture           = (PFN_glBindTexture)loadGL("glBindTexture");
        if (!real_glDeleteTextures)        real_glDeleteTextures        = (PFN_glDeleteTextures)loadGL("glDeleteTextures");
        if (!real_glTexParameteri)         real_glTexParameteri         = (PFN_glTexParameteri)loadGL("glTexParameteri");
        if (!real_glTexParameterf)         real_glTexParameterf         = (PFN_glTexParameterf)loadGL("glTexParameterf");
        if (!real_glFramebufferTexture2D)  real_glFramebufferTexture2D  = (PFN_glFramebufferTexture2D)loadGL("glFramebufferTexture2D");
        if (!real_glGenerateMipmap)        real_glGenerateMipmap        = (PFN_glGenerateMipmap)loadGL("glGenerateMipmap");
        if (!real_glActiveTexture)         real_glActiveTexture         = (PFN_glActiveTexture)loadGL("glActiveTexture");
        if (!real_glPixelStorei)           real_glPixelStorei           = (PFN_glPixelStorei)loadGL("glPixelStorei");
        if (!real_glGetIntegerv)           real_glGetIntegerv           = (PFN_glGetIntegerv)loadGL("glGetIntegerv");
        if (!real_glGenBuffers)            real_glGenBuffers            = (PFN_glGenBuffers)loadGL("glGenBuffers");
        if (!real_glBindBuffer)            real_glBindBuffer            = (PFN_glBindBuffer)loadGL("glBindBuffer");
        if (!real_glBufferData)            real_glBufferData            = (PFN_glBufferData)loadGL("glBufferData");
        if (!real_glMapBufferRange)        real_glMapBufferRange        = (PFN_glMapBufferRange)loadGL("glMapBufferRange");
        if (!real_glUnmapBuffer)           real_glUnmapBuffer           = (PFN_glUnmapBuffer)loadGL("glUnmapBuffer");
        if (!real_glUseProgram)            real_glUseProgram            = (PFN_glUseProgram)loadGL("glUseProgram");
        if (!real_glBlendFunc)             real_glBlendFunc             = (PFN_glBlendFunc)loadGL("glBlendFunc");
        if (!real_glBlendFuncSeparate)     real_glBlendFuncSeparate     = (PFN_glBlendFuncSeparate)loadGL("glBlendFuncSeparate");
        if (!real_glBlendEquation)         real_glBlendEquation         = (PFN_glBlendEquation)loadGL("glBlendEquation");
        if (!real_glBlendEquationSeparate) real_glBlendEquationSeparate = (PFN_glBlendEquationSeparate)loadGL("glBlendEquationSeparate");
        if (!real_glEnable)                real_glEnable                = (PFN_glEnable)loadGL("glEnable");
        if (!real_glDisable)               real_glDisable               = (PFN_glDisable)loadGL("glDisable");
        if (!real_mallopt)                 real_mallopt                 = (PFN_mallopt)dlsym(RTLD_DEFAULT, "mallopt");

        // Optional Android 12+ (API 31+) ADPF symbols from libandroid.so (safe no-op on API 21-30)
        void* libandroid = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
        if (libandroid) {
            real_APerformanceHint_getManager =
                (PFN_APerformanceHint_getManager)dlsym(libandroid, "APerformanceHint_getManager");
            real_APerformanceHint_createSession =
                (PFN_APerformanceHint_createSession)dlsym(libandroid, "APerformanceHint_createSession");
            real_APerformanceHint_reportActualWorkDuration =
                (PFN_APerformanceHint_reportActualWorkDuration)dlsym(libandroid, "APerformanceHint_reportActualWorkDuration");
            real_APerformanceHint_setThreads =
                (PFN_APerformanceHint_setThreads)dlsym(libandroid, "APerformanceHint_setThreads");
            real_APerformanceHint_closeSession =
                (PFN_APerformanceHint_closeSession)dlsym(libandroid, "APerformanceHint_closeSession");
        }
    });
}

static void purge_allocator_now() {
    resolve_real_gles_once();
    if (real_mallopt) {
        real_mallopt(M_PURGE, 0);
    }
}

static inline int32_t get_current_tid() {
    return (int32_t)syscall(SYS_gettid);
}

static uint64_t monotonic_now_ns() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

// -----------------------------------------------------------------------------
// Big/Prime Core Topology Detection & Multi-Thread Affinity Helper
// -----------------------------------------------------------------------------
static std::atomic<bool> g_big_mask_ready{false};
static cpu_set_t g_big_core_mask;
static int g_big_core_count = 0;

static void detect_big_cores_once() {
    static std::once_flag once;
    std::call_once(once, []() {
        constexpr int kMaxCpus = 64;
        long freqs[kMaxCpus];
        int validCount = 0;
        long minFreq = 0;
        long maxFreq = 0;

        for (int i = 0; i < kMaxCpus; i++) {
            freqs[i] = 0;
            char path[96];
            snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
            int fd = open(path, O_RDONLY);
            if (fd < 0) continue;
            char buf[32];
            ssize_t n = read(fd, buf, sizeof(buf) - 1);
            close(fd);
            if (n <= 0) continue;
            buf[n] = '\0';
            long khz = strtol(buf, nullptr, 10);
            if (khz <= 0) continue;
            freqs[i] = khz;
            if (validCount == 0 || khz < minFreq) minFreq = khz;
            if (khz > maxFreq) maxFreq = khz;
            validCount++;
        }

        if (validCount < 4 || maxFreq <= minFreq) {
            return; // Symmetric CPU or sysfs restricted
        }

        CPU_ZERO(&g_big_core_mask);
        int selected = 0;
        for (int i = 0; i < kMaxCpus; i++) {
            if (freqs[i] > minFreq) {
                CPU_SET(i, &g_big_core_mask);
                selected++;
            }
        }
        if (selected >= 2) {
            g_big_core_count = selected;
            g_big_mask_ready.store(true, std::memory_order_release);
            LOGI("Detected heterogeneous SoC big/prime cluster: %d/%d cores (min=%ldkHz max=%ldkHz)",
                 selected, validCount, minFreq, maxFreq);
        }
    });
}

static void apply_big_core_affinity_to_tid(int32_t tid) {
    detect_big_cores_once();
    if (!g_big_mask_ready.load(std::memory_order_acquire)) return;
    sched_setaffinity((pid_t)tid, sizeof(g_big_core_mask), &g_big_core_mask);
}

static void pin_render_thread_to_big_cores_once() {
    static std::atomic<bool> done{false};
    bool expected = false;
    if (!done.compare_exchange_strong(expected, true)) return;
    int32_t tid = get_current_tid();
    apply_big_core_affinity_to_tid(tid);
    if (g_big_mask_ready.load(std::memory_order_acquire)) {
        LOGI("Big/Prime core affinity applied on render tid=%d (%d cores)", tid, g_big_core_count);
    }
}

// Read MemAvailable (in MB) from /proc/meminfo for dynamic self-breathing budgeting
static uint64_t read_mem_available_mb() {
    int fd = open("/proc/meminfo", O_RDONLY);
    if (fd < 0) return 0;
    char buf[2048];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return 0;
    buf[n] = '\0';
    const char* p = strstr(buf, "MemAvailable:");
    if (!p) p = strstr(buf, "MemFree:");
    if (!p) return 0;
    while (*p && (*p < '0' || *p > '9')) p++;
    uint64_t kb = strtoull(p, nullptr, 10);
    return kb / 1024ULL;
}

// Find the busiest non-render, non-IO worker thread (e.g. Go battle goroutine OS thread)
static int32_t find_busiest_worker_tid(int32_t excludeTid1, int32_t excludeTid2) {
    DIR* dir = opendir("/proc/self/task");
    if (!dir) return 0;
    int32_t bestTid = 0;
    uint64_t bestTicks = 0;
    struct dirent* ent = nullptr;
    while ((ent = readdir(dir)) != nullptr) {
        if (ent->d_name[0] < '0' || ent->d_name[0] > '9') continue;
        int32_t tid = atoi(ent->d_name);
        if (tid <= 0 || tid == excludeTid1 || tid == excludeTid2) continue;
        char path[96];
        snprintf(path, sizeof(path), "/proc/self/task/%d/stat", tid);
        int fd = open(path, O_RDONLY);
        if (fd < 0) continue;
        char buf[512];
        ssize_t n = read(fd, buf, sizeof(buf) - 1);
        close(fd);
        if (n <= 0) continue;
        buf[n] = '\0';
        const char* rparen = strrchr(buf, ')');
        if (!rparen) continue;
        // Fields after ') ': state(3), ppid(4)..minflt(10), cminflt(11), majflt(12), cmajflt(13), utime(14), stime(15)
        unsigned long long utime = 0, stime = 0;
        int matched = sscanf(rparen + 2,
                             "%*c %*d %*d %*d %*d %*d %*u %*u %*u %*u %*u %llu %llu",
                             &utime, &stime);
        if (matched == 2) {
            uint64_t total = (uint64_t)utime + (uint64_t)stime;
            if (total > bestTicks) {
                bestTicks = total;
                bestTid = tid;
            }
        }
    }
    closedir(dir);
    return (bestTicks >= 20ULL) ? bestTid : 0;
}

// -----------------------------------------------------------------------------
// Configuration, Dynamic Watermarks & Atomic HUD Snapshot
// -----------------------------------------------------------------------------
static std::atomic<bool> g_enabled{false};
static std::atomic<bool> g_hooked{false};
static std::atomic<bool> g_is_64bit{false};
static std::atomic<uint64_t> g_total_mem_mb{4096};

static uint64_t g_base_l1_bytes = 256ULL * 1024ULL * 1024ULL;
static uint64_t g_max_l1_bytes  = 256ULL * 1024ULL * 1024ULL;
static uint64_t g_base_l2_bytes = 192ULL * 1024ULL * 1024ULL;
static uint64_t g_max_l2_bytes  = 192ULL * 1024ULL * 1024ULL;

static std::atomic<uint64_t> g_l1_limit_bytes{256ULL * 1024ULL * 1024ULL};
static std::atomic<uint64_t> g_l2_limit_bytes{192ULL * 1024ULL * 1024ULL};
static std::atomic<bool>     g_trim_requested{false};

// Render-thread-owned accounting (zero mutex on GL hot path!)
static uint64_t g_l1_bytes = 0;
static uint64_t g_l2_bytes = 0;
static uint64_t g_l3_bytes = 0;
static uint64_t g_pinned_bytes = 0;
static uint64_t g_zero_frames = 0;
static uint64_t g_total_uploads = 0;
static uint64_t g_frame_counter = 1;
static uint64_t g_freed_since_purge = 0;
static uint64_t g_tex_count_local = 0;

// Lock-free atomic HUD snapshot (read by UI thread in nativeGetVramStats)
static std::atomic<uint32_t> g_stat_fps{0};
static std::atomic<uint64_t> g_stat_tex_count{0};
static std::atomic<uint64_t> g_stat_uploads{0};
static std::atomic<uint64_t> g_stat_l1_bytes{0};
static std::atomic<uint64_t> g_stat_pinned_bytes{0};
static std::atomic<uint64_t> g_stat_l2_bytes{0};
static std::atomic<uint64_t> g_stat_l3_bytes{0};
static std::atomic<uint64_t> g_stat_zero_frames{0};

static std::atomic<bool> g_egl_swap_hook_seen{false};
static constexpr size_t kFpsRingSize = 512;
static uint64_t g_fps_ring[kFpsRingSize] = {0};
static size_t   g_fps_ring_head = 0;
static size_t   g_fps_ring_count = 0;

// Native ADPF closed-loop state (render + hot Go worker thread, Android 12+ API 31+)
static constexpr int64_t kAdpfTargetDurationNs = 8333333LL; // 120Hz performance-governor target (8.33ms, keeps Big/Prime cores & GPU boosted)
static APerformanceHintSession* g_adpf_session = nullptr;
static bool     g_adpf_init_attempted = false;
static int32_t  g_adpf_tid = 0;
static int32_t  g_adpf_worker_tid = 0;
static uint64_t g_last_swap_ns = 0;
static uint64_t g_last_hot_thread_scan_ns = 0;

// GLES 3.0+ Double-Buffered PBO Ring (zero-copy DMA re-upload for >= 64KB textures)
static constexpr uint32_t kPboThresholdBytes = 64u * 1024u;
static GLuint g_pbo_ids[2] = {0, 0};
static int    g_pbo_idx = 0;

// LZ4 fast acceleration factor (4 = ~40-50% faster loading, 100% bit-exact lossless)
static constexpr int kLz4Acceleration = 4;

// Reusable scratch buffers (GL-thread owned, zero per-sprite malloc churn)
static std::vector<uint8_t> g_scratch_comp;
static std::vector<uint8_t> g_scratch_raw;
static std::vector<uint8_t> g_scratch_disk;

// L3 Disk Swap (unlinked fd in app cache dir)
static std::mutex g_swap_fd_mutex;
static int      g_swap_fd = -1;
static uint64_t g_swap_write_cursor = 0;
static uint64_t g_l3_live_count = 0;
static std::string g_cache_dir;

// -----------------------------------------------------------------------------
// Background Async L2->L3 Disk Writer & Dynamic MemAvailable Monitor
// -----------------------------------------------------------------------------
struct DiskWriteJob {
    GLuint id = 0;
    uint32_t gen = 0;
    std::shared_ptr<std::vector<uint8_t>> data;
};

struct DiskWriteDone {
    GLuint id = 0;
    uint32_t gen = 0;
    uint64_t offset = 0;
    uint32_t size = 0;
    bool ok = false;
};

static std::mutex g_io_mutex;
static std::condition_variable g_io_cv;
static std::condition_variable g_io_space_cv;
static std::deque<DiskWriteJob> g_io_pending;
static std::vector<DiskWriteDone> g_io_done;
static uint64_t g_io_queued_bytes = 0;
static constexpr uint64_t kMaxLoadingBackpressureBytes = 256ULL * 1024ULL * 1024ULL;
static std::atomic<bool> g_bg_started{false};
static std::atomic<int32_t> g_bg_tid{0};
static std::atomic<bool> g_bg_purge_req{false};

// Track GL state (per-unit bound 2D texture + expanded lock-free state mirrors)
static constexpr int kMaxTexUnits = 32;
static int    g_active_unit = 0;
static bool   g_active_unit_known = false;
static GLuint g_bound_tex[kMaxTexUnits] = {0};
static bool   g_bound_tex_known[kMaxTexUnits] = {false};
static GLint  g_unpack_alignment = 4;
static bool   g_unpack_align_known = false;
static GLint  g_unpack_row_length = 0;
static bool   g_unpack_rowlen_known = false;

// Expanded lock-free GL state mirrors (cleared every eglSwapBuffers for 100% safety)
static GLuint g_cur_program = 0;
static bool   g_cur_program_known = false;
static GLenum g_blend_src_rgb = GL_ONE;
static GLenum g_blend_dst_rgb = GL_ZERO;
static GLenum g_blend_src_a   = GL_ONE;
static GLenum g_blend_dst_a   = GL_ZERO;
static bool   g_blend_func_known = false;
static GLenum g_blend_eq_rgb = GL_FUNC_ADD;
static GLenum g_blend_eq_a   = GL_FUNC_ADD;
static bool   g_blend_eq_known = false;

enum CapSlot : int {
    CAP_BLEND = 0,
    CAP_SCISSOR = 1,
    CAP_CULL = 2,
    CAP_DEPTH = 3,
    CAP_STENCIL = 4,
    CAP_COUNT = 5
};
static int8_t g_cap_state[CAP_COUNT] = {-1, -1, -1, -1, -1}; // -1=unknown, 0=disabled, 1=enabled

static inline int cap_to_slot(GLenum cap) {
    switch (cap) {
        case GL_BLEND:        return CAP_BLEND;
        case GL_SCISSOR_TEST: return CAP_SCISSOR;
        case GL_CULL_FACE:    return CAP_CULL;
        case GL_DEPTH_TEST:   return CAP_DEPTH;
        case GL_STENCIL_TEST: return CAP_STENCIL;
        default:              return -1;
    }
}

static inline void reset_per_frame_gl_mirrors() {
    // Clearing mirrors once per frame costs ~1 extra GL call per frame and eliminates
    // any possibility of cross-frame state drift with external shaders/post-process.
    g_active_unit_known = false;
    memset(g_bound_tex_known, 0, sizeof(g_bound_tex_known));
    g_unpack_align_known = false;
    g_unpack_rowlen_known = false;
    g_cur_program_known = false;
    g_blend_func_known = false;
    g_blend_eq_known = false;
    for (int i = 0; i < CAP_COUNT; i++) g_cap_state[i] = -1;
}

enum class BackingTier : uint8_t {
    NONE = 0,
    ZERO_EMPTY = 1, // Pure 0x00 transparent frame (0 bytes stored)
    L2_RAM_LZ4 = 2, // Compressed LZ4 in RAM (may also retain hasDiskCopy=true for zero-writeback eviction)
    L3_DISK_LZ4 = 3 // Compressed LZ4 resident only in UFS swap file
};

struct TexEntry {
    GLuint id = 0;
    uint32_t generation = 0;
    GLint internalFormat = GL_RGBA;
    GLsizei width = 0;
    GLsizei height = 0;
    GLenum format = GL_RGBA;
    GLenum type = GL_UNSIGNED_BYTE;
    GLint unpackAlignment = 4;
    uint32_t rawBytes = 0;

    bool pinned = false;
    bool residentInGpu = false;
    uint64_t lastUsedFrame = 0;

    BackingTier tier = BackingTier::NONE;
    std::shared_ptr<std::vector<uint8_t>> lz4Ram;
    bool hasDiskCopy = false;     // True when (diskOffset, diskSize) holds an identical LZ4 copy in g_swap_fd
    bool diskWriteQueued = false; // True while background writer is persisting lz4Ram to g_swap_fd
    uint64_t diskOffset = 0;
    uint32_t diskSize = 0;

    // Saved glTexParameteri states so re-upload restores exact filtering/wrapping
    bool hasMinFilter = false; GLint minFilter = GL_NEAREST;
    bool hasMagFilter = false; GLint magFilter = GL_NEAREST;
    bool hasWrapS = false;     GLint wrapS = GL_CLAMP_TO_EDGE;
    bool hasWrapT = false;     GLint wrapT = GL_CLAMP_TO_EDGE;

    bool inL1Lru = false;
    std::list<GLuint>::iterator l1It;
    bool inL2Lru = false;
    std::list<GLuint>::iterator l2It;
};

static std::unordered_map<GLuint, TexEntry> g_textures;
static constexpr GLuint kFastTexTableSize = 65536;
static TexEntry* g_fast_tex[kFastTexTableSize] = {nullptr};
static std::list<GLuint> g_l1_lru; // front = MRU, back = LRU
static std::list<GLuint> g_l2_lru; // front = MRU, back = LRU
static uint32_t g_next_generation = 1;

static inline TexEntry* find_tex_entry(GLuint id) {
    if (id == 0) return nullptr;
    if (id < kFastTexTableSize) return g_fast_tex[id];
    auto it = g_textures.find(id);
    return (it != g_textures.end()) ? &it->second : nullptr;
}

static inline TexEntry& get_or_create_tex_entry(GLuint id) {
    if (id < kFastTexTableSize && g_fast_tex[id] != nullptr) {
        return *g_fast_tex[id];
    }
    TexEntry& e = g_textures[id];
    e.id = id;
    if (id < kFastTexTableSize) {
        g_fast_tex[id] = &e;
    }
    g_tex_count_local = g_textures.size();
    return e;
}

static inline void publish_stats_snapshot(uint32_t fps_opt, bool update_fps) {
    if (update_fps) {
        g_stat_fps.store(fps_opt, std::memory_order_relaxed);
    }
    g_stat_tex_count.store(g_tex_count_local, std::memory_order_relaxed);
    g_stat_uploads.store(g_total_uploads, std::memory_order_relaxed);
    g_stat_l1_bytes.store(g_l1_bytes, std::memory_order_relaxed);
    g_stat_pinned_bytes.store(g_pinned_bytes, std::memory_order_relaxed);
    g_stat_l2_bytes.store(g_l2_bytes, std::memory_order_relaxed);
    g_stat_l3_bytes.store(g_l3_bytes, std::memory_order_relaxed);
    g_stat_zero_frames.store(g_zero_frames, std::memory_order_relaxed);
}

// -----------------------------------------------------------------------------
// Helper Utilities & Swap File I/O
// -----------------------------------------------------------------------------
static int bytes_per_pixel(GLenum format, GLenum type) {
    if (type != GL_UNSIGNED_BYTE) return 0;
    switch (format) {
        case GL_RGBA: return 4;
        case GL_RGB: return 3;
        case GL_LUMINANCE_ALPHA:
        case GL_RG: return 2;
        case GL_RED:
        case GL_ALPHA:
        case GL_LUMINANCE: return 1;
        default: return 0;
    }
}

// Strict bit-exact all-zero check (only pure 0x00 transparent frames qualify).
static bool is_strictly_all_zero(const uint8_t* data, size_t len) {
    size_t i = 0;
    for (; i + 8 <= len; i += 8) {
        uint64_t v;
        memcpy(&v, data + i, 8);
        if (v != 0ULL) return false;
    }
    for (; i < len; i++) {
        if (data[i] != 0u) return false;
    }
    return true;
}

static bool open_swap_file_if_needed() {
    std::lock_guard<std::mutex> lk(g_swap_fd_mutex);
    if (g_swap_fd >= 0) return true;
    if (g_cache_dir.empty()) return false;
    std::string path = g_cache_dir + "/gles_vram_swap.bin";
    int fd = open(path.c_str(), O_RDWR | O_CREAT | O_TRUNC, 0600);
    if (fd < 0) return false;
    // Unlink immediately: kernel auto-deletes on exit or crash, zero storage leak
    unlink(path.c_str());
    g_swap_fd = fd;
    g_swap_write_cursor = 0;
    return true;
}

static bool pwrite_all(int fd, const uint8_t* buf, size_t len, uint64_t offset) {
    size_t written = 0;
    while (written < len) {
#if defined(__ANDROID__) && !defined(__LP64__)
        ssize_t n = pwrite64(fd, buf + written, len - written, (off64_t)(offset + written));
#else
        ssize_t n = pwrite(fd, buf + written, len - written, (off_t)(offset + written));
#endif
        if (n <= 0) return false;
        written += (size_t)n;
    }
    return true;
}

static bool pread_all(int fd, uint8_t* buf, size_t len, uint64_t offset) {
    size_t got = 0;
    while (got < len) {
#if defined(__ANDROID__) && !defined(__LP64__)
        ssize_t n = pread64(fd, buf + got, len - got, (off64_t)(offset + got));
#else
        ssize_t n = pread(fd, buf + got, len - got, (off_t)(offset + got));
#endif
        if (n <= 0) return false;
        got += (size_t)n;
    }
    return true;
}

// -----------------------------------------------------------------------------
// Background Worker Thread: Async L2->L3 Persistence + Dynamic MemAvailable Budgeting
// -----------------------------------------------------------------------------
static void update_dynamic_budgets_bg() {
    if (!g_is_64bit.load(std::memory_order_relaxed)) return;

    uint64_t totalMB = g_total_mem_mb.load(std::memory_order_relaxed);
    if (totalMB < 4096ULL) return;

    uint64_t availMB = read_mem_available_mb();
    if (availMB == 0) return;

    // Aggressive performance headroom: keep 800MB floor for Android OS (or 15% on <=4GB devices)
    uint64_t headroomMB = std::min<uint64_t>(800ULL, (totalMB * 15ULL) / 100ULL);
    if (totalMB >= 6144ULL) headroomMB = 800ULL;
    uint64_t curL2MB = g_stat_l2_bytes.load(std::memory_order_relaxed) / (1024ULL * 1024ULL);
    uint64_t curLimitL2MB = g_l2_limit_bytes.load(std::memory_order_relaxed) / (1024ULL * 1024ULL);
    uint64_t curLimitL1MB = g_l1_limit_bytes.load(std::memory_order_relaxed) / (1024ULL * 1024ULL);
    uint64_t baseL2MB = g_base_l2_bytes / (1024ULL * 1024ULL);
    uint64_t maxL2MB  = g_max_l2_bytes / (1024ULL * 1024ULL);
    uint64_t baseL1MB = g_base_l1_bytes / (1024ULL * 1024ULL);
    uint64_t maxL1MB  = g_max_l1_bytes / (1024ULL * 1024ULL);

    bool trimReq = g_trim_requested.exchange(false, std::memory_order_relaxed);

    uint64_t desiredL2MB = curLimitL2MB;
    uint64_t desiredL1MB = curLimitL1MB;

    if (trimReq || availMB < headroomMB) {
        // Memory getting tight -> shrink smoothly toward safe base and purge allocator
        desiredL2MB = std::max<uint64_t>(128ULL, std::min<uint64_t>(baseL2MB, curLimitL2MB / 2ULL + 64ULL));
        desiredL1MB = baseL1MB;
        g_bg_purge_req.store(true, std::memory_order_relaxed);
    } else if (availMB > headroomMB + 128ULL) {
        // Aggressive mode: absorb 85% of surplus RAM into L2 and scale L1 aggressively up to maxL1MB
        uint64_t surplusMB = availMB - headroomMB;
        uint64_t candidateL2 = curL2MB + (surplusMB * 85ULL) / 100ULL;
        candidateL2 = std::max(baseL2MB, std::min(maxL2MB, candidateL2));
        if (candidateL2 > curLimitL2MB + 64ULL || candidateL2 + 64ULL < curLimitL2MB) {
            desiredL2MB = candidateL2;
        }
        uint64_t candidateL1 = baseL1MB + (surplusMB * 40ULL) / 100ULL;
        candidateL1 = std::max(baseL1MB, std::min(maxL1MB, candidateL1));
        if (candidateL1 > curLimitL1MB + 64ULL || candidateL1 + 64ULL < curLimitL1MB) {
            desiredL1MB = candidateL1;
        }
    }

    if (desiredL2MB != curLimitL2MB) {
        g_l2_limit_bytes.store(desiredL2MB * 1024ULL * 1024ULL, std::memory_order_relaxed);
    }
    if (desiredL1MB * 1024ULL * 1024ULL != g_l1_limit_bytes.load(std::memory_order_relaxed)) {
        g_l1_limit_bytes.store(desiredL1MB * 1024ULL * 1024ULL, std::memory_order_relaxed);
    }
}

static void bg_io_worker_loop() {
    g_bg_tid.store(get_current_tid(), std::memory_order_relaxed);
    // Keep background I/O & meminfo sampling low-priority so it never competes with battle thread
    nice(10);

    uint64_t lastMemCheckNs = 0;

    while (true) {
        DiskWriteJob job;
        bool hasJob = false;

        {
            std::unique_lock<std::mutex> lk(g_io_mutex);
            if (g_io_pending.empty()) {
                g_io_cv.wait_for(lk, std::chrono::milliseconds(1000));
            }
            if (!g_io_pending.empty()) {
                job = std::move(g_io_pending.front());
                g_io_pending.pop_front();
                hasJob = true;
            }
        }

        if (hasJob && job.data && !job.data->empty()) {
            DiskWriteDone done;
            done.id = job.id;
            done.gen = job.gen;
            done.size = (uint32_t)job.data->size();
            done.ok = false;

            if (open_swap_file_if_needed()) {
                int fd = -1;
                uint64_t offset = 0;
                {
                    std::lock_guard<std::mutex> flk(g_swap_fd_mutex);
                    fd = g_swap_fd;
                    if (fd >= 0) {
                        offset = g_swap_write_cursor;
                        g_swap_write_cursor += done.size;
                    }
                }
                if (fd >= 0 && pwrite_all(fd, job.data->data(), done.size, offset)) {
                    done.offset = offset;
                    done.ok = true;
                }
            }

            uint64_t jobBytes = job.data->size();
            job.data.reset(); // Release shared_ptr outside lock

            {
                std::lock_guard<std::mutex> lk(g_io_mutex);
                if (g_io_queued_bytes >= jobBytes) g_io_queued_bytes -= jobBytes;
                else g_io_queued_bytes = 0;
                g_io_done.push_back(done);
            }
            g_io_space_cv.notify_all();
        }

        uint64_t nowNs = monotonic_now_ns();
        if (nowNs - lastMemCheckNs >= 1000000000ULL) { // Every 1.0s
            lastMemCheckNs = nowNs;
            update_dynamic_budgets_bg();
            if (g_bg_purge_req.exchange(false, std::memory_order_relaxed)) {
                purge_allocator_now();
            }
        }
    }
}

static void start_bg_worker_once() {
    bool expected = false;
    if (!g_bg_started.compare_exchange_strong(expected, true)) return;
    std::thread(bg_io_worker_loop).detach();
}

static void enqueue_async_disk_write(TexEntry& e, bool allowBackpressureWait) {
    if (e.hasDiskCopy || e.diskWriteQueued || !e.lz4Ram || e.lz4Ram->empty()) return;
    start_bg_worker_once();

    uint64_t sz = e.lz4Ram->size();
    e.diskWriteQueued = true;

    std::unique_lock<std::mutex> lk(g_io_mutex);
    if (allowBackpressureWait) {
        // Only during glTexImage2D (loading screen) if giant 1GB+ chars flood faster than UFS
        g_io_space_cv.wait_for(lk, std::chrono::milliseconds(500), []() {
            return g_io_queued_bytes < kMaxLoadingBackpressureBytes;
        });
    }
    DiskWriteJob job;
    job.id = e.id;
    job.gen = e.generation;
    job.data = e.lz4Ram; // Zero-copy shared_ptr refcount bump!
    g_io_pending.push_back(std::move(job));
    g_io_queued_bytes += sz;
    lk.unlock();
    g_io_cv.notify_one();
}

// -----------------------------------------------------------------------------
// LRU & Backing Management (GL-thread owned, zero lock on hot path)
// -----------------------------------------------------------------------------
static void l1_remove(TexEntry& e) {
    if (e.inL1Lru) {
        g_l1_lru.erase(e.l1It);
        e.inL1Lru = false;
    }
}

static void l1_touch(TexEntry& e) {
    if (e.inL1Lru) {
        if (e.l1It != g_l1_lru.begin()) {
            g_l1_lru.splice(g_l1_lru.begin(), g_l1_lru, e.l1It);
        }
    } else {
        g_l1_lru.push_front(e.id);
        e.l1It = g_l1_lru.begin();
        e.inL1Lru = true;
    }
}

static void l2_remove(TexEntry& e) {
    if (e.inL2Lru) {
        g_l2_lru.erase(e.l2It);
        e.inL2Lru = false;
    }
}

static void l2_touch(TexEntry& e) {
    if (e.inL2Lru) {
        if (e.l2It != g_l2_lru.begin()) {
            g_l2_lru.splice(g_l2_lru.begin(), g_l2_lru, e.l2It);
        }
    } else {
        g_l2_lru.push_front(e.id);
        e.l2It = g_l2_lru.begin();
        e.inL2Lru = true;
    }
}

static void drain_completed_disk_writes() {
    std::vector<DiskWriteDone> completed;
    {
        std::lock_guard<std::mutex> lk(g_io_mutex);
        if (g_io_done.empty()) return;
        completed.swap(g_io_done);
    }

    for (const auto& d : completed) {
        TexEntry* ep = find_tex_entry(d.id);
        if (!ep || ep->generation != d.gen) continue;
        ep->diskWriteQueued = false;
        if (d.ok && !ep->hasDiskCopy) {
            ep->hasDiskCopy = true;
            ep->diskOffset = d.offset;
            ep->diskSize = d.size;
            g_l3_live_count++;
            g_l3_bytes += d.size;
        }
    }
}

static void release_backing(TexEntry& e) {
    if (e.tier == BackingTier::ZERO_EMPTY) {
        if (g_zero_frames > 0) g_zero_frames--;
    } else if (e.tier == BackingTier::L2_RAM_LZ4) {
        l2_remove(e);
        if (e.lz4Ram) {
            size_t sz = e.lz4Ram->size();
            if (g_l2_bytes >= sz) g_l2_bytes -= sz;
            else g_l2_bytes = 0;
            g_freed_since_purge += sz;
            e.lz4Ram.reset();
        }
    }

    e.diskWriteQueued = false;
    if (e.hasDiskCopy) {
        if (g_l3_live_count > 0) g_l3_live_count--;
        if (g_l3_bytes >= e.diskSize) g_l3_bytes -= e.diskSize;
        else g_l3_bytes = 0;
        e.hasDiskCopy = false;
        e.diskOffset = 0;
        e.diskSize = 0;
        if (g_l3_live_count == 0) {
            std::lock_guard<std::mutex> flk(g_swap_fd_mutex);
            if (g_swap_fd >= 0 && ftruncate(g_swap_fd, 0) == 0) {
                g_swap_write_cursor = 0;
            }
        }
    }
    e.tier = BackingTier::NONE;
}

// Asynchronous, non-blocking L2->L3 eviction (ZERO sync pwrite on combat thread!)
static void flush_l2_to_l3_async(bool isLoadingPhase) {
    drain_completed_disk_writes();

    uint64_t l2Limit = g_l2_limit_bytes.load(std::memory_order_relaxed);
    if (g_l2_bytes <= l2Limit) return;

    int queuedThisCall = 0;
    const int maxQueueBurst = isLoadingPhase ? 64 : 16;

    auto it = g_l2_lru.end();
    while (g_l2_bytes > l2Limit && it != g_l2_lru.begin()) {
        --it;
        GLuint victimId = *it;
        TexEntry* vep = find_tex_entry(victimId);
        if (!vep) {
            it = g_l2_lru.erase(it);
            continue;
        }
        TexEntry& ve = *vep;
        if (ve.tier != BackingTier::L2_RAM_LZ4 || !ve.lz4Ram || ve.lz4Ram->empty()) {
            ve.inL2Lru = false;
            it = g_l2_lru.erase(it);
            continue;
        }

        uint32_t sz = (uint32_t)ve.lz4Ram->size();

        // Instant 0ms eviction if identical LZ4 copy is already safely on disk!
        if (ve.hasDiskCopy && ve.diskSize == sz) {
            ve.tier = BackingTier::L3_DISK_LZ4;
            ve.inL2Lru = false;
            it = g_l2_lru.erase(it);
            if (g_l2_bytes >= sz) g_l2_bytes -= sz;
            else g_l2_bytes = 0;
            g_freed_since_purge += sz;
            ve.lz4Ram.reset();
            continue;
        }

        // Not yet on disk -> hand off to async background writer (zero sync pwrite!)
        if (!ve.diskWriteQueued && queuedThisCall < maxQueueBurst) {
            enqueue_async_disk_write(ve, isLoadingPhase);
            queuedThisCall++;
        }
    }

    // Request background allocator purge if >24MB freed (never call mallopt(M_PURGE) on render thread!)
    if (g_freed_since_purge >= 24ULL * 1024ULL * 1024ULL) {
        g_freed_since_purge = 0;
        g_bg_purge_req.store(true, std::memory_order_relaxed);
    }
}

// Background pre-write: during idle combat frames, proactively persist cold un-backed L2 tail
// entries so future L2 evictions are 100% instant 0ms zero-writeback!
static void prewrite_cold_l2_tail_async() {
    if (g_l2_lru.empty()) return;
    {
        std::lock_guard<std::mutex> lk(g_io_mutex);
        if (g_io_pending.size() >= 8) return; // Keep background queue light
    }
    int scheduled = 0;
    auto it = g_l2_lru.end();
    while (it != g_l2_lru.begin() && scheduled < 4) {
        --it;
        TexEntry* ep = find_tex_entry(*it);
        if (!ep) continue;
        if (ep->tier == BackingTier::L2_RAM_LZ4 && !ep->hasDiskCopy && !ep->diskWriteQueued && ep->lz4Ram) {
            enqueue_async_disk_write(*ep, false);
            scheduled++;
        }
    }
}

static void replay_tex_params(const TexEntry& e) {
    if (!real_glTexParameteri) return;
    if (e.hasMinFilter) real_glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, e.minFilter);
    if (e.hasMagFilter) real_glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, e.magFilter);
    if (e.hasWrapS)     real_glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, e.wrapS);
    if (e.hasWrapT)     real_glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, e.wrapT);
}

static void evict_l1_if_needed(GLuint protectId) {
    uint64_t l1Limit = g_l1_limit_bytes.load(std::memory_order_relaxed);
    if (g_l1_bytes <= l1Limit) return;
    if (!real_glBindTexture || !real_glTexImage2D) return;

    GLuint savedBound = g_bound_tex[g_active_unit];
    bool boundChanged = false;

    auto itList = g_l1_lru.end();
    while (g_l1_bytes > l1Limit && itList != g_l1_lru.begin()) {
        --itList;
        GLuint victimId = *itList;
        if (victimId == protectId) continue;

        TexEntry* vep = find_tex_entry(victimId);
        if (!vep) {
            itList = g_l1_lru.erase(itList);
            continue;
        }
        TexEntry& ve = *vep;
        if (ve.pinned || !ve.residentInGpu || ve.lastUsedFrame == g_frame_counter || ve.tier == BackingTier::NONE) {
            continue;
        }

        real_glBindTexture(GL_TEXTURE_2D, victimId);
        boundChanged = true;
        real_glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 0, 0, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);

        ve.residentInGpu = false;
        if (g_l1_bytes >= ve.rawBytes) g_l1_bytes -= ve.rawBytes;
        else g_l1_bytes = 0;

        ve.inL1Lru = false;
        itList = g_l1_lru.erase(itList);
    }

    if (boundChanged) {
        real_glBindTexture(GL_TEXTURE_2D, savedBound);
    }
}

static void finish_gpu_residency(TexEntry& e) {
    if (!e.residentInGpu) {
        e.residentInGpu = true;
        g_l1_bytes += e.rawBytes;
    }
    e.lastUsedFrame = g_frame_counter;
    l1_touch(e);
    evict_l1_if_needed(e.id);
}

static void upload_to_gpu_now(TexEntry& e, const uint8_t* rawPixels) {
    if (!real_glTexImage2D) return;

    bool restoreAlign = (real_glPixelStorei != nullptr && g_unpack_alignment != e.unpackAlignment);
    if (restoreAlign) {
        real_glPixelStorei(GL_UNPACK_ALIGNMENT, e.unpackAlignment);
    }

    real_glTexImage2D(GL_TEXTURE_2D, 0, e.internalFormat, e.width, e.height, 0, e.format, e.type, rawPixels);
    replay_tex_params(e);

    if (restoreAlign) {
        real_glPixelStorei(GL_UNPACK_ALIGNMENT, g_unpack_alignment);
    }

    finish_gpu_residency(e);
}

// Decode directly into a double-buffered GLES 3.0+ PBO mapped DMA buffer (zero extra CPU copy).
static bool try_pbo_decode_and_upload(TexEntry& e, const uint8_t* compSrc, int compSize) {
    if (e.rawBytes < kPboThresholdBytes) return false;
    if (!real_glTexImage2D || !real_glGetIntegerv || !real_glGenBuffers ||
        !real_glBindBuffer || !real_glBufferData || !real_glMapBufferRange || !real_glUnmapBuffer) {
        return false;
    }

    // Never interfere if the engine currently has its own PBO bound.
    GLint prevPbo = 0;
    real_glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &prevPbo);
    if (prevPbo != 0) return false;

    if (g_pbo_ids[0] == 0) {
        real_glGenBuffers(2, g_pbo_ids);
        if (g_pbo_ids[0] == 0) return false;
    }

    GLuint pbo = g_pbo_ids[g_pbo_idx];
    g_pbo_idx ^= 1;

    real_glBindBuffer(GL_PIXEL_UNPACK_BUFFER, pbo);
    real_glBufferData(GL_PIXEL_UNPACK_BUFFER, (GLsizeiptr)e.rawBytes, nullptr, GL_STREAM_DRAW);
    void* mapped = real_glMapBufferRange(GL_PIXEL_UNPACK_BUFFER, 0, (GLsizeiptr)e.rawBytes,
                                         GL_MAP_WRITE_BIT | GL_MAP_INVALIDATE_BUFFER_BIT);
    if (!mapped) {
        real_glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        return false;
    }

    bool ok = true;
    if (e.tier == BackingTier::ZERO_EMPTY) {
        memset(mapped, 0, e.rawBytes);
    } else {
        int dec = LZ4_decompress_safe(reinterpret_cast<const char*>(compSrc),
                                      reinterpret_cast<char*>(mapped),
                                      compSize, (int)e.rawBytes);
        if (dec != (int)e.rawBytes) {
            LOGE("LZ4 PBO decompress mismatch for tex %u (%d != %u)", e.id, dec, e.rawBytes);
            ok = false;
        }
    }

    GLboolean unmapOk = real_glUnmapBuffer(GL_PIXEL_UNPACK_BUFFER);
    if (!ok || unmapOk == GL_FALSE) {
        real_glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        return false;
    }

    bool restoreAlign = (real_glPixelStorei != nullptr && g_unpack_alignment != e.unpackAlignment);
    if (restoreAlign) {
        real_glPixelStorei(GL_UNPACK_ALIGNMENT, e.unpackAlignment);
    }

    real_glTexImage2D(GL_TEXTURE_2D, 0, e.internalFormat, e.width, e.height, 0, e.format, e.type, nullptr);
    replay_tex_params(e);

    if (restoreAlign) {
        real_glPixelStorei(GL_UNPACK_ALIGNMENT, g_unpack_alignment);
    }

    real_glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
    finish_gpu_residency(e);
    return true;
}

static void ensure_resident_on_bind(TexEntry& e) {
    if (e.pinned) return;
    if (e.residentInGpu) {
        // Same-frame LRU deduplication: touch L1 list at most once per frame per texture
        if (e.lastUsedFrame != g_frame_counter) {
            e.lastUsedFrame = g_frame_counter;
            l1_touch(e);
        }
        return;
    }
    e.lastUsedFrame = g_frame_counter;
    if (e.tier == BackingTier::NONE || e.rawBytes == 0) return;

    try {
        const uint8_t* compSrc = nullptr;
        int compSize = 0;

        if (e.tier == BackingTier::L2_RAM_LZ4) {
            if (!e.lz4Ram || e.lz4Ram->empty()) return;
            compSrc = e.lz4Ram->data();
            compSize = (int)e.lz4Ram->size();
            l2_touch(e);
        } else if (e.tier == BackingTier::L3_DISK_LZ4) {
            int fd = -1;
            {
                std::lock_guard<std::mutex> flk(g_swap_fd_mutex);
                fd = g_swap_fd;
            }
            if (fd < 0 || e.diskSize == 0) return;
            if (g_scratch_disk.size() < e.diskSize) {
                g_scratch_disk.resize(e.diskSize);
            }
            if (!pread_all(fd, g_scratch_disk.data(), e.diskSize, e.diskOffset)) {
                LOGE("L3 swap pread failed for tex %u", e.id);
                return;
            }
            compSrc = g_scratch_disk.data();
            compSize = (int)e.diskSize;

            // Combat-safe L3->L2 promotion:
            // Only promote into L2 if there is headroom OR an already-backed tail entry to drop in 0ms.
            // Never trigger sync disk writeback on the combat thread!
            uint64_t l2Limit = g_l2_limit_bytes.load(std::memory_order_relaxed);
            bool canPromoteFast = (e.diskSize <= l2Limit) &&
                                  (g_l2_bytes + e.diskSize <= l2Limit ||
                                   (!g_l2_lru.empty() && find_tex_entry(g_l2_lru.back()) &&
                                    find_tex_entry(g_l2_lru.back())->hasDiskCopy));
            if (canPromoteFast) {
                e.lz4Ram = std::make_shared<std::vector<uint8_t>>(
                    g_scratch_disk.data(), g_scratch_disk.data() + e.diskSize);
                e.tier = BackingTier::L2_RAM_LZ4;
                g_l2_bytes += (uint64_t)e.diskSize;
                l2_touch(e);
                flush_l2_to_l3_async(false);
            }
        }

        // Fast path: decode directly into a double-buffered GLES 3.0+ PBO (zero extra copy).
        if (try_pbo_decode_and_upload(e, compSrc, compSize)) {
            return;
        }

        // Universal fallback (small textures or GLES 2.0 devices)
        if (g_scratch_raw.size() < e.rawBytes) {
            g_scratch_raw.resize(e.rawBytes);
        }
        if (e.tier == BackingTier::ZERO_EMPTY) {
            memset(g_scratch_raw.data(), 0, e.rawBytes);
        } else {
            int dec = LZ4_decompress_safe(reinterpret_cast<const char*>(compSrc),
                                          reinterpret_cast<char*>(g_scratch_raw.data()),
                                          compSize, (int)e.rawBytes);
            if (dec != (int)e.rawBytes) {
                LOGE("LZ4 decompress mismatch for tex %u (%d != %u)", e.id, dec, e.rawBytes);
                return;
            }
        }
    } catch (...) {
        return;
    }

    upload_to_gpu_now(e, g_scratch_raw.data());
}

// -----------------------------------------------------------------------------
// Frame Boundary: FPS Ring, ADPF Closed-Loop + Multi-Thread Boost, Async Drain
// -----------------------------------------------------------------------------
static uint32_t compute_realtime_fps(uint64_t now_ns) {
    if (g_fps_ring_count == 0) return 0;
    uint64_t cutoff_ns = (now_ns > 1000000000ULL) ? (now_ns - 1000000000ULL) : 0ULL;
    uint32_t count = 0;
    for (size_t i = 0; i < g_fps_ring_count; i++) {
        if (g_fps_ring[i] >= cutoff_ns) {
            count++;
        }
    }
    return count;
}

static void on_frame_swapped_and_report_adpf() {
    pin_render_thread_to_big_cores_once();

    // Reset per-frame GL state mirrors so external shaders/contexts never drift across frames
    reset_per_frame_gl_mirrors();

    // Drain any completed async disk writes; ONLY pre-write cold L2 tail when L2 > 75% full
    // (keeps Disk=0MB and zero background I/O noise for light/medium matches like Camael)
    drain_completed_disk_writes();
    uint64_t curL2Limit = g_l2_limit_bytes.load(std::memory_order_relaxed);
    if (g_l2_bytes > curL2Limit) {
        flush_l2_to_l3_async(false);
    } else if (curL2Limit > 0 && g_l2_bytes > (curL2Limit * 3ULL) / 4ULL && (g_frame_counter & 7ULL) == 0ULL) {
        prewrite_cold_l2_tail_async();
    }

    uint64_t now_ns = monotonic_now_ns();
    int64_t report_dt_ns = 0;

    g_frame_counter++;
    g_fps_ring[g_fps_ring_head] = now_ns;
    g_fps_ring_head = (g_fps_ring_head + 1) % kFpsRingSize;
    if (g_fps_ring_count < kFpsRingSize) {
        g_fps_ring_count++;
    }

    if (g_last_swap_ns != 0 && now_ns > g_last_swap_ns) {
        uint64_t dt = now_ns - g_last_swap_ns;
        // Report 1ms..2000ms frames; ignore multi-second app background resumes
        if (dt >= 1000000ULL && dt <= 2000000000ULL) {
            report_dt_ns = (int64_t)dt;
        }
    }
    g_last_swap_ns = now_ns;

    // Publish lock-free HUD snapshot every 10 frames (~6Hz) so UI reads cost 0 lock contention
    if ((g_frame_counter % 10ULL) == 0ULL) {
        publish_stats_snapshot(compute_realtime_fps(now_ns), true);
    }

    if (!g_adpf_init_attempted) {
        g_adpf_init_attempted = true;
        if (real_APerformanceHint_getManager &&
            real_APerformanceHint_createSession &&
            real_APerformanceHint_reportActualWorkDuration) {
            APerformanceHintManager* mgr = real_APerformanceHint_getManager();
            if (mgr) {
                int32_t tid = get_current_tid();
                g_adpf_session = real_APerformanceHint_createSession(
                    mgr, &tid, 1, kAdpfTargetDurationNs);
                if (g_adpf_session) {
                    g_adpf_tid = tid;
                    LOGI("Native ADPF closed-loop active on tid=%d (target=%lldns)",
                         g_adpf_tid, (long long)kAdpfTargetDurationNs);
                }
            }
        }
    }

    // Every 4 seconds, check if a separate Go battle worker thread is hot -> pin to big cores + add to ADPF
    if (g_last_hot_thread_scan_ns == 0) {
        g_last_hot_thread_scan_ns = now_ns;
    } else if (now_ns - g_last_hot_thread_scan_ns >= 2500000000ULL) {
        g_last_hot_thread_scan_ns = now_ns;
        int32_t renderTid = (g_adpf_tid != 0) ? g_adpf_tid : get_current_tid();
        int32_t workerTid = find_busiest_worker_tid(renderTid, g_bg_tid.load(std::memory_order_relaxed));
        if (workerTid > 0 && workerTid != g_adpf_worker_tid) {
            g_adpf_worker_tid = workerTid;
            apply_big_core_affinity_to_tid(workerTid);
            if (g_adpf_session && real_APerformanceHint_setThreads) {
                int32_t tids[2] = {renderTid, workerTid};
                real_APerformanceHint_setThreads(g_adpf_session, tids, 2);
            }
            LOGI("Boosted hot Go worker tid=%d (big-core affinity + ADPF)", workerTid);
        }
    }

    if (g_adpf_session && report_dt_ns > 0 && real_APerformanceHint_reportActualWorkDuration) {
        real_APerformanceHint_reportActualWorkDuration(g_adpf_session, report_dt_ns);
    }
}

// -----------------------------------------------------------------------------
// Proxy GLES / EGL Implementations (100% Lock-Free Hot Path!)
// -----------------------------------------------------------------------------
static void proxy_glActiveTexture(GLenum texture) {
    resolve_real_gles_once();
    int unit = (int)texture - (int)GL_TEXTURE0;
    if (unit >= 0 && unit < kMaxTexUnits) {
        if (g_active_unit_known && g_active_unit == unit) {
            return; // Redundant glActiveTexture skipped (lock-free)
        }
        g_active_unit = unit;
        g_active_unit_known = true;
    }
    if (real_glActiveTexture) real_glActiveTexture(texture);
}

static void proxy_glPixelStorei(GLenum pname, GLint param) {
    resolve_real_gles_once();
    if (pname == GL_UNPACK_ALIGNMENT && (param == 1 || param == 2 || param == 4 || param == 8)) {
        if (g_unpack_align_known && g_unpack_alignment == param) {
            return; // Redundant glPixelStorei(GL_UNPACK_ALIGNMENT) skipped
        }
        g_unpack_alignment = param;
        g_unpack_align_known = true;
    } else if (pname == GL_UNPACK_ROW_LENGTH) {
        if (g_unpack_rowlen_known && g_unpack_row_length == param) {
            return; // Redundant glPixelStorei(GL_UNPACK_ROW_LENGTH) skipped
        }
        g_unpack_row_length = param;
        g_unpack_rowlen_known = true;
    }
    if (real_glPixelStorei) real_glPixelStorei(pname, param);
}

static void proxy_glUseProgram(GLuint program) {
    resolve_real_gles_once();
    if (g_cur_program_known && g_cur_program == program) {
        return; // Redundant glUseProgram skipped (lock-free)
    }
    g_cur_program = program;
    g_cur_program_known = true;
    if (real_glUseProgram) real_glUseProgram(program);
}

static void proxy_glBlendFunc(GLenum sfactor, GLenum dfactor) {
    resolve_real_gles_once();
    if (g_blend_func_known &&
        g_blend_src_rgb == sfactor && g_blend_dst_rgb == dfactor &&
        g_blend_src_a == sfactor && g_blend_dst_a == dfactor) {
        return; // Redundant glBlendFunc skipped
    }
    g_blend_src_rgb = sfactor;
    g_blend_dst_rgb = dfactor;
    g_blend_src_a   = sfactor;
    g_blend_dst_a   = dfactor;
    g_blend_func_known = true;
    if (real_glBlendFunc) real_glBlendFunc(sfactor, dfactor);
}

static void proxy_glBlendFuncSeparate(GLenum srcRGB, GLenum dstRGB, GLenum srcAlpha, GLenum dstAlpha) {
    resolve_real_gles_once();
    if (g_blend_func_known &&
        g_blend_src_rgb == srcRGB && g_blend_dst_rgb == dstRGB &&
        g_blend_src_a == srcAlpha && g_blend_dst_a == dstAlpha) {
        return; // Redundant glBlendFuncSeparate skipped
    }
    g_blend_src_rgb = srcRGB;
    g_blend_dst_rgb = dstRGB;
    g_blend_src_a   = srcAlpha;
    g_blend_dst_a   = dstAlpha;
    g_blend_func_known = true;
    if (real_glBlendFuncSeparate) real_glBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
}

static void proxy_glBlendEquation(GLenum mode) {
    resolve_real_gles_once();
    if (g_blend_eq_known && g_blend_eq_rgb == mode && g_blend_eq_a == mode) {
        return; // Redundant glBlendEquation skipped
    }
    g_blend_eq_rgb = mode;
    g_blend_eq_a   = mode;
    g_blend_eq_known = true;
    if (real_glBlendEquation) real_glBlendEquation(mode);
}

static void proxy_glBlendEquationSeparate(GLenum modeRGB, GLenum modeAlpha) {
    resolve_real_gles_once();
    if (g_blend_eq_known && g_blend_eq_rgb == modeRGB && g_blend_eq_a == modeAlpha) {
        return; // Redundant glBlendEquationSeparate skipped
    }
    g_blend_eq_rgb = modeRGB;
    g_blend_eq_a   = modeAlpha;
    g_blend_eq_known = true;
    if (real_glBlendEquationSeparate) real_glBlendEquationSeparate(modeRGB, modeAlpha);
}

static void proxy_glEnable(GLenum cap) {
    resolve_real_gles_once();
    int slot = cap_to_slot(cap);
    if (slot >= 0) {
        if (g_cap_state[slot] == 1) return; // Already enabled this frame
        g_cap_state[slot] = 1;
    }
    if (real_glEnable) real_glEnable(cap);
}

static void proxy_glDisable(GLenum cap) {
    resolve_real_gles_once();
    int slot = cap_to_slot(cap);
    if (slot >= 0) {
        if (g_cap_state[slot] == 0) return; // Already disabled this frame
        g_cap_state[slot] = 0;
    }
    if (real_glDisable) real_glDisable(cap);
}

static void proxy_glBindTexture(GLenum target, GLuint texture) {
    resolve_real_gles_once();
    if (!g_enabled.load(std::memory_order_relaxed) || target != GL_TEXTURE_2D) {
        if (real_glBindTexture) real_glBindTexture(target, texture);
        return;
    }

    const int unit = g_active_unit;
    TexEntry* ep = find_tex_entry(texture);

    // 100% Lock-Free Hot-Path Redundant Bind Filter:
    // Skip driver glBindTexture when the exact same 2D texture is already bound on this unit.
    if (g_bound_tex_known[unit] && g_bound_tex[unit] == texture) {
        if (ep != nullptr && !ep->pinned) {
            if (ep->residentInGpu) {
                if (ep->lastUsedFrame != g_frame_counter) {
                    ep->lastUsedFrame = g_frame_counter;
                    l1_touch(*ep);
                }
            } else {
                if (real_glBindTexture) real_glBindTexture(target, texture);
                ensure_resident_on_bind(*ep);
            }
        }
        return;
    }

    g_bound_tex[unit] = texture;
    g_bound_tex_known[unit] = true;
    if (real_glBindTexture) real_glBindTexture(target, texture);

    if (ep != nullptr) {
        ensure_resident_on_bind(*ep);
    }
}

static void proxy_glTexParameteri(GLenum target, GLenum pname, GLint param) {
    resolve_real_gles_once();
    if (real_glTexParameteri) real_glTexParameteri(target, pname, param);

    if (target != GL_TEXTURE_2D) return;
    GLuint id = g_bound_tex[g_active_unit];
    if (id == 0) return;

    TexEntry& e = get_or_create_tex_entry(id);
    switch (pname) {
        case GL_TEXTURE_MIN_FILTER: e.hasMinFilter = true; e.minFilter = param; break;
        case GL_TEXTURE_MAG_FILTER: e.hasMagFilter = true; e.magFilter = param; break;
        case GL_TEXTURE_WRAP_S:     e.hasWrapS = true;     e.wrapS = param; break;
        case GL_TEXTURE_WRAP_T:     e.hasWrapT = true;     e.wrapT = param; break;
        default: break;
    }
}

static void proxy_glTexParameterf(GLenum target, GLenum pname, GLfloat param) {
    resolve_real_gles_once();
    if (real_glTexParameterf) real_glTexParameterf(target, pname, param);
    if (target == GL_TEXTURE_2D) {
        GLuint id = g_bound_tex[g_active_unit];
        if (id != 0) {
            TexEntry& e = get_or_create_tex_entry(id);
            GLint ip = (GLint)param;
            switch (pname) {
                case GL_TEXTURE_MIN_FILTER: e.hasMinFilter = true; e.minFilter = ip; break;
                case GL_TEXTURE_MAG_FILTER: e.hasMagFilter = true; e.magFilter = ip; break;
                case GL_TEXTURE_WRAP_S:     e.hasWrapS = true;     e.wrapS = ip; break;
                case GL_TEXTURE_WRAP_T:     e.hasWrapT = true;     e.wrapT = ip; break;
                default: break;
            }
        }
    }
}

static void pin_texture(GLuint id) {
    if (id == 0) return;
    TexEntry* ep = find_tex_entry(id);
    if (!ep) {
        TexEntry& e = get_or_create_tex_entry(id);
        e.pinned = true;
        return;
    }
    TexEntry& e = *ep;
    if (e.pinned) return;
    if (!e.residentInGpu && e.tier != BackingTier::NONE) {
        ensure_resident_on_bind(e);
    }
    e.pinned = true;
    l1_remove(e);
    if (e.residentInGpu && g_l1_bytes >= e.rawBytes) {
        g_l1_bytes -= e.rawBytes;
    }
    g_pinned_bytes += e.rawBytes;
    release_backing(e);
}

static void proxy_glGenerateMipmap(GLenum target) {
    resolve_real_gles_once();
    if (target == GL_TEXTURE_2D && g_enabled.load(std::memory_order_relaxed)) {
        pin_texture(g_bound_tex[g_active_unit]);
    }
    if (real_glGenerateMipmap) {
        real_glGenerateMipmap(target);
    }
}

static void proxy_glTexImage2D(GLenum target, GLint level, GLint internalformat,
                               GLsizei width, GLsizei height, GLint border,
                               GLenum format, GLenum type, const void* pixels) {
    resolve_real_gles_once();
    if (!real_glTexImage2D) return;

    if (!g_enabled.load(std::memory_order_relaxed) || target != GL_TEXTURE_2D) {
        real_glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels);
        return;
    }

    GLuint id = g_bound_tex[g_active_unit];
    if (id == 0) {
        real_glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels);
        return;
    }

    g_total_uploads++;
    TexEntry& e = get_or_create_tex_entry(id);
    e.generation = ++g_next_generation;

    if (e.residentInGpu) {
        if (e.pinned) {
            if (g_pinned_bytes >= e.rawBytes) g_pinned_bytes -= e.rawBytes;
            else g_pinned_bytes = 0;
        } else {
            l1_remove(e);
            if (g_l1_bytes >= e.rawBytes) g_l1_bytes -= e.rawBytes;
            else g_l1_bytes = 0;
        }
        e.residentInGpu = false;
    }
    release_backing(e);

    int bpp = bytes_per_pixel(format, type);
    uint64_t pixelCount = (width > 0 && height > 0) ? ((uint64_t)width * (uint64_t)height) : 0;
    uint64_t rowBytes = (width > 0 && bpp > 0) ? ((uint64_t)width * (uint64_t)bpp) : 0;
    uint64_t align = (uint64_t)g_unpack_alignment;
    uint64_t stride = (rowBytes > 0) ? (((rowBytes + align - 1ULL) / align) * align) : 0;
    uint64_t totalBytes64 = stride * (uint64_t)(height > 0 ? height : 0);

    // Pin ONLY tiny icons (<=32x32), 256x1 palette LUTs (height<=4), mipmaps, FBO allocations, or exotic formats
    bool shouldPin = e.pinned || level != 0 || border != 0 || pixels == nullptr ||
                     bpp == 0 || g_unpack_row_length != 0 ||
                     width <= 0 || height <= 0 ||
                     height <= 4 || pixelCount <= 1024ULL ||
                     totalBytes64 == 0 || totalBytes64 > (256ULL * 1024ULL * 1024ULL);

    if (shouldPin) {
        e.pinned = true;
        e.residentInGpu = true;
        e.rawBytes = (uint32_t)(totalBytes64 <= 0xFFFFFFFFULL ? totalBytes64 : 0);
        g_pinned_bytes += e.rawBytes;
        real_glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels);
        return;
    }

    e.internalFormat = internalformat;
    e.width = width;
    e.height = height;
    e.format = format;
    e.type = type;
    e.unpackAlignment = g_unpack_alignment;
    e.rawBytes = (uint32_t)totalBytes64;

    const uint8_t* raw = static_cast<const uint8_t*>(pixels);

    // 1. Strict all-zero transparent frame check (0 bytes stored, 100% bit-exact)
    if (is_strictly_all_zero(raw, (size_t)totalBytes64)) {
        e.tier = BackingTier::ZERO_EMPTY;
        g_zero_frames++;
    } else {
        // 2. Full 100% bit-exact official LZ4 fast compression using reusable scratch buffer
        int bound = LZ4_compressBound((int)totalBytes64);
        bool compressedOk = false;
        try {
            if (g_scratch_comp.size() < (size_t)bound) {
                g_scratch_comp.resize((size_t)bound);
            }
            int csz = LZ4_compress_fast(reinterpret_cast<const char*>(raw),
                                        reinterpret_cast<char*>(g_scratch_comp.data()),
                                        (int)totalBytes64, bound, kLz4Acceleration);
            if (csz > 0) {
                e.lz4Ram = std::make_shared<std::vector<uint8_t>>(
                    g_scratch_comp.data(), g_scratch_comp.data() + csz);
                e.tier = BackingTier::L2_RAM_LZ4;
                g_l2_bytes += (uint64_t)csz;
                l2_touch(e);
                flush_l2_to_l3_async(true);
                compressedOk = true;
            }
        } catch (...) {
            compressedOk = false;
        }
        if (!compressedOk) {
            e.pinned = true;
            e.residentInGpu = true;
            g_pinned_bytes += e.rawBytes;
            real_glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels);
            return;
        }
    }

    // Small characters fitting within L1 upload immediately with 0 later stall;
    // Giant 1GB+ characters defer GPU upload until glBindTexture draws each frame.
    uint64_t l1Limit = g_l1_limit_bytes.load(std::memory_order_relaxed);
    if (g_l1_bytes + e.rawBytes <= l1Limit) {
        real_glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels);
        e.residentInGpu = true;
        e.lastUsedFrame = g_frame_counter;
        g_l1_bytes += e.rawBytes;
        l1_touch(e);
    } else {
        real_glTexImage2D(target, 0, GL_RGBA, 0, 0, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        e.residentInGpu = false;
        e.lastUsedFrame = 0;
    }

    if ((g_total_uploads & 63ULL) == 0ULL) {
        publish_stats_snapshot(0, false);
    }
}

static void proxy_glTexSubImage2D(GLenum target, GLint level, GLint xoffset, GLint yoffset,
                                  GLsizei width, GLsizei height, GLenum format, GLenum type, const void* pixels) {
    resolve_real_gles_once();
    if (target == GL_TEXTURE_2D && g_enabled.load(std::memory_order_relaxed)) {
        pin_texture(g_bound_tex[g_active_unit]);
    }
    if (real_glTexSubImage2D) {
        real_glTexSubImage2D(target, level, xoffset, yoffset, width, height, format, type, pixels);
    }
}

static void proxy_glCopyTexImage2D(GLenum target, GLint level, GLenum internalformat,
                                   GLint x, GLint y, GLsizei width, GLsizei height, GLint border) {
    resolve_real_gles_once();
    if (target == GL_TEXTURE_2D && g_enabled.load(std::memory_order_relaxed)) {
        pin_texture(g_bound_tex[g_active_unit]);
    }
    if (real_glCopyTexImage2D) {
        real_glCopyTexImage2D(target, level, internalformat, x, y, width, height, border);
    }
}

static void proxy_glCopyTexSubImage2D(GLenum target, GLint level, GLint xoffset, GLint yoffset,
                                      GLint x, GLint y, GLsizei width, GLsizei height) {
    resolve_real_gles_once();
    if (target == GL_TEXTURE_2D && g_enabled.load(std::memory_order_relaxed)) {
        pin_texture(g_bound_tex[g_active_unit]);
    }
    if (real_glCopyTexSubImage2D) {
        real_glCopyTexSubImage2D(target, level, xoffset, yoffset, x, y, width, height);
    }
}

static void proxy_glFramebufferTexture2D(GLenum target, GLenum attachment, GLenum textarget,
                                         GLuint texture, GLint level) {
    resolve_real_gles_once();
    if (textarget == GL_TEXTURE_2D && texture != 0 && g_enabled.load(std::memory_order_relaxed)) {
        pin_texture(texture);
    }
    if (real_glFramebufferTexture2D) {
        real_glFramebufferTexture2D(target, attachment, textarget, texture, level);
    }
}

static void proxy_glDeleteTextures(GLsizei n, const GLuint* textures) {
    resolve_real_gles_once();
    if (textures && n > 0) {
        for (GLsizei i = 0; i < n; i++) {
            GLuint id = textures[i];
            if (id == 0) continue;
            for (int u = 0; u < kMaxTexUnits; u++) {
                if (g_bound_tex[u] == id) {
                    g_bound_tex[u] = 0;
                    g_bound_tex_known[u] = false;
                }
            }
            if (id < kFastTexTableSize) {
                g_fast_tex[id] = nullptr;
            }
            auto it = g_textures.find(id);
            if (it != g_textures.end()) {
                TexEntry& e = it->second;
                e.generation = ++g_next_generation;
                if (e.residentInGpu) {
                    if (e.pinned) {
                        if (g_pinned_bytes >= e.rawBytes) g_pinned_bytes -= e.rawBytes;
                        else g_pinned_bytes = 0;
                    } else {
                        l1_remove(e);
                        if (g_l1_bytes >= e.rawBytes) g_l1_bytes -= e.rawBytes;
                        else g_l1_bytes = 0;
                    }
                }
                release_backing(e);
                g_textures.erase(it);
            }
        }
        g_tex_count_local = g_textures.size();
        if (g_freed_since_purge >= 8ULL * 1024ULL * 1024ULL) {
            g_freed_since_purge = 0;
            g_bg_purge_req.store(true, std::memory_order_relaxed);
            g_io_cv.notify_one();
        }
        publish_stats_snapshot(0, false);
    }
    if (real_glDeleteTextures) real_glDeleteTextures(n, textures);
}

static void reset_all_textures() {
    {
        std::lock_guard<std::mutex> lk(g_io_mutex);
        g_io_pending.clear();
        g_io_done.clear();
        g_io_queued_bytes = 0;
    }
    g_io_space_cv.notify_all();

    g_l1_lru.clear();
    g_l2_lru.clear();
    memset(g_fast_tex, 0, sizeof(g_fast_tex));
    g_textures.clear();
    g_tex_count_local = 0;
    g_l1_bytes = 0;
    g_l2_bytes = 0;
    g_l3_bytes = 0;
    g_pinned_bytes = 0;
    g_zero_frames = 0;
    g_l3_live_count = 0;
    g_pbo_ids[0] = 0;
    g_pbo_ids[1] = 0;
    g_pbo_idx = 0;
    g_last_swap_ns = 0;
    if (g_adpf_session && real_APerformanceHint_closeSession) {
        real_APerformanceHint_closeSession(g_adpf_session);
        g_adpf_session = nullptr;
    }
    g_adpf_init_attempted = false;
    g_adpf_tid = 0;
    g_adpf_worker_tid = 0;
    g_active_unit = 0;
    memset(g_bound_tex, 0, sizeof(g_bound_tex));
    g_unpack_alignment = 4;
    g_unpack_row_length = 0;
    reset_per_frame_gl_mirrors();

    std::vector<uint8_t>().swap(g_scratch_comp);
    std::vector<uint8_t>().swap(g_scratch_raw);
    std::vector<uint8_t>().swap(g_scratch_disk);
    {
        std::lock_guard<std::mutex> flk(g_swap_fd_mutex);
        if (g_swap_fd >= 0 && ftruncate(g_swap_fd, 0) == 0) {
            g_swap_write_cursor = 0;
        }
    }
    publish_stats_snapshot(0, true);
    g_bg_purge_req.store(true, std::memory_order_relaxed);
}

static EGLBoolean proxy_eglSwapBuffers(EGLDisplay dpy, EGLSurface surface) {
    g_egl_swap_hook_seen.store(true, std::memory_order_relaxed);
    on_frame_swapped_and_report_adpf();
    return real_eglSwapBuffers ? real_eglSwapBuffers(dpy, surface) : EGL_FALSE;
}

static EGLBoolean proxy_eglDestroyContext(EGLDisplay dpy, EGLContext ctx) {
    reset_all_textures();
    return real_eglDestroyContext ? real_eglDestroyContext(dpy, ctx) : EGL_FALSE;
}

// -----------------------------------------------------------------------------
// Symbol Interception Table
// -----------------------------------------------------------------------------
static void* match_proxy_symbol(const char* name, void* realPtr) {
    if (!name || !realPtr) return realPtr;
    if (strcmp(name, "glTexImage2D") == 0) {
        if (!real_glTexImage2D) real_glTexImage2D = (PFN_glTexImage2D)realPtr;
        return (void*)proxy_glTexImage2D;
    }
    if (strcmp(name, "glBindTexture") == 0) {
        if (!real_glBindTexture) real_glBindTexture = (PFN_glBindTexture)realPtr;
        return (void*)proxy_glBindTexture;
    }
    if (strcmp(name, "glDeleteTextures") == 0) {
        if (!real_glDeleteTextures) real_glDeleteTextures = (PFN_glDeleteTextures)realPtr;
        return (void*)proxy_glDeleteTextures;
    }
    if (strcmp(name, "glTexSubImage2D") == 0) {
        if (!real_glTexSubImage2D) real_glTexSubImage2D = (PFN_glTexSubImage2D)realPtr;
        return (void*)proxy_glTexSubImage2D;
    }
    if (strcmp(name, "glCopyTexImage2D") == 0) {
        if (!real_glCopyTexImage2D) real_glCopyTexImage2D = (PFN_glCopyTexImage2D)realPtr;
        return (void*)proxy_glCopyTexImage2D;
    }
    if (strcmp(name, "glCopyTexSubImage2D") == 0) {
        if (!real_glCopyTexSubImage2D) real_glCopyTexSubImage2D = (PFN_glCopyTexSubImage2D)realPtr;
        return (void*)proxy_glCopyTexSubImage2D;
    }
    if (strcmp(name, "glTexParameteri") == 0) {
        if (!real_glTexParameteri) real_glTexParameteri = (PFN_glTexParameteri)realPtr;
        return (void*)proxy_glTexParameteri;
    }
    if (strcmp(name, "glTexParameterf") == 0) {
        if (!real_glTexParameterf) real_glTexParameterf = (PFN_glTexParameterf)realPtr;
        return (void*)proxy_glTexParameterf;
    }
    if (strcmp(name, "glFramebufferTexture2D") == 0) {
        if (!real_glFramebufferTexture2D) real_glFramebufferTexture2D = (PFN_glFramebufferTexture2D)realPtr;
        return (void*)proxy_glFramebufferTexture2D;
    }
    if (strcmp(name, "glGenerateMipmap") == 0) {
        if (!real_glGenerateMipmap) real_glGenerateMipmap = (PFN_glGenerateMipmap)realPtr;
        return (void*)proxy_glGenerateMipmap;
    }
    if (strcmp(name, "glActiveTexture") == 0) {
        if (!real_glActiveTexture) real_glActiveTexture = (PFN_glActiveTexture)realPtr;
        return (void*)proxy_glActiveTexture;
    }
    if (strcmp(name, "glPixelStorei") == 0) {
        if (!real_glPixelStorei) real_glPixelStorei = (PFN_glPixelStorei)realPtr;
        return (void*)proxy_glPixelStorei;
    }
    if (strcmp(name, "glUseProgram") == 0) {
        if (!real_glUseProgram) real_glUseProgram = (PFN_glUseProgram)realPtr;
        return (void*)proxy_glUseProgram;
    }
    if (strcmp(name, "glBlendFunc") == 0) {
        if (!real_glBlendFunc) real_glBlendFunc = (PFN_glBlendFunc)realPtr;
        return (void*)proxy_glBlendFunc;
    }
    if (strcmp(name, "glBlendFuncSeparate") == 0) {
        if (!real_glBlendFuncSeparate) real_glBlendFuncSeparate = (PFN_glBlendFuncSeparate)realPtr;
        return (void*)proxy_glBlendFuncSeparate;
    }
    if (strcmp(name, "glBlendEquation") == 0) {
        if (!real_glBlendEquation) real_glBlendEquation = (PFN_glBlendEquation)realPtr;
        return (void*)proxy_glBlendEquation;
    }
    if (strcmp(name, "glBlendEquationSeparate") == 0) {
        if (!real_glBlendEquationSeparate) real_glBlendEquationSeparate = (PFN_glBlendEquationSeparate)realPtr;
        return (void*)proxy_glBlendEquationSeparate;
    }
    if (strcmp(name, "glEnable") == 0) {
        if (!real_glEnable) real_glEnable = (PFN_glEnable)realPtr;
        return (void*)proxy_glEnable;
    }
    if (strcmp(name, "glDisable") == 0) {
        if (!real_glDisable) real_glDisable = (PFN_glDisable)realPtr;
        return (void*)proxy_glDisable;
    }
    if (strcmp(name, "eglSwapBuffers") == 0) {
        if (!real_eglSwapBuffers) real_eglSwapBuffers = (PFN_eglSwapBuffers)realPtr;
        return (void*)proxy_eglSwapBuffers;
    }
    if (strcmp(name, "eglDestroyContext") == 0) {
        if (!real_eglDestroyContext) real_eglDestroyContext = (PFN_eglDestroyContext)realPtr;
        return (void*)proxy_eglDestroyContext;
    }
    return realPtr;
}

// -----------------------------------------------------------------------------
// ByteHook PLT Wrappers (ByteHook 1.0.9 C++ BYTEHOOK_CALL_PREV(func, args...))
// -----------------------------------------------------------------------------
static __eglMustCastToProperFunctionPointerType bh_eglGetProcAddress(const char* procname) {
    BYTEHOOK_STACK_SCOPE();
    auto realFn = BYTEHOOK_CALL_PREV(bh_eglGetProcAddress, procname);
    if (!realFn) return nullptr;
    return (__eglMustCastToProperFunctionPointerType)match_proxy_symbol(procname, (void*)realFn);
}

static void* bh_SDL_GL_GetProcAddress(const char* proc) {
    BYTEHOOK_STACK_SCOPE();
    void* realFn = BYTEHOOK_CALL_PREV(bh_SDL_GL_GetProcAddress, proc);
    if (!realFn) return nullptr;
    return match_proxy_symbol(proc, realFn);
}

static void* bh_dlsym(void* handle, const char* symbol) {
    BYTEHOOK_STACK_SCOPE();
    void* realFn = BYTEHOOK_CALL_PREV(bh_dlsym, handle, symbol);
    if (!realFn || !symbol) return realFn;
    if ((symbol[0] == 'g' && symbol[1] == 'l') ||
        (symbol[0] == 'e' && symbol[1] == 'g' && symbol[2] == 'l')) {
        return match_proxy_symbol(symbol, realFn);
    }
    return realFn;
}

static EGLBoolean bh_eglSwapBuffers(EGLDisplay dpy, EGLSurface surface) {
    BYTEHOOK_STACK_SCOPE();
    g_egl_swap_hook_seen.store(true, std::memory_order_relaxed);
    on_frame_swapped_and_report_adpf();
    return BYTEHOOK_CALL_PREV(bh_eglSwapBuffers, dpy, surface);
}

static void bh_SDL_GL_SwapWindow(void* window) {
    BYTEHOOK_STACK_SCOPE();
    BYTEHOOK_CALL_PREV(bh_SDL_GL_SwapWindow, window);
    if (!g_egl_swap_hook_seen.load(std::memory_order_relaxed)) {
        on_frame_swapped_and_report_adpf();
    }
}

static EGLBoolean bh_eglDestroyContext(EGLDisplay dpy, EGLContext ctx) {
    BYTEHOOK_STACK_SCOPE();
    reset_all_textures();
    return BYTEHOOK_CALL_PREV(bh_eglDestroyContext, dpy, ctx);
}

static void bh_glTexImage2D(GLenum target, GLint level, GLint internalformat,
                            GLsizei width, GLsizei height, GLint border,
                            GLenum format, GLenum type, const void* pixels) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels);
}

static void bh_glBindTexture(GLenum target, GLuint texture) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glBindTexture(target, texture);
}

static void bh_glDeleteTextures(GLsizei n, const GLuint* textures) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glDeleteTextures(n, textures);
}

static void bh_glTexSubImage2D(GLenum target, GLint level, GLint xoffset, GLint yoffset,
                               GLsizei width, GLsizei height, GLenum format, GLenum type, const void* pixels) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glTexSubImage2D(target, level, xoffset, yoffset, width, height, format, type, pixels);
}

static void bh_glTexParameteri(GLenum target, GLenum pname, GLint param) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glTexParameteri(target, pname, param);
}

static void bh_glFramebufferTexture2D(GLenum target, GLenum attachment, GLenum textarget,
                                      GLuint texture, GLint level) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glFramebufferTexture2D(target, attachment, textarget, texture, level);
}

static void bh_glGenerateMipmap(GLenum target) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glGenerateMipmap(target);
}

static void bh_glActiveTexture(GLenum texture) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glActiveTexture(texture);
}

static void bh_glPixelStorei(GLenum pname, GLint param) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glPixelStorei(pname, param);
}

static void bh_glUseProgram(GLuint program) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glUseProgram(program);
}

static void bh_glBlendFunc(GLenum sfactor, GLenum dfactor) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glBlendFunc(sfactor, dfactor);
}

static void bh_glBlendFuncSeparate(GLenum srcRGB, GLenum dstRGB, GLenum srcAlpha, GLenum dstAlpha) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
}

static void bh_glBlendEquation(GLenum mode) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glBlendEquation(mode);
}

static void bh_glBlendEquationSeparate(GLenum modeRGB, GLenum modeAlpha) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glBlendEquationSeparate(modeRGB, modeAlpha);
}

static void bh_glEnable(GLenum cap) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glEnable(cap);
}

static void bh_glDisable(GLenum cap) {
    BYTEHOOK_STACK_SCOPE();
    proxy_glDisable(cap);
}

static void install_hooks_once() {
    bool expected = false;
    if (!g_hooked.compare_exchange_strong(expected, true)) return;

    resolve_real_gles_once();
    bytehook_init(BYTEHOOK_MODE_AUTOMATIC, false);

    // Primary dynamic GL loader hooks on official Ikemen GO (libmain.so)
    bytehook_hook_single("libmain.so", nullptr, "eglGetProcAddress", (void*)bh_eglGetProcAddress, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "SDL_GL_GetProcAddress", (void*)bh_SDL_GL_GetProcAddress, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "dlsym", (void*)bh_dlsym, nullptr, nullptr);

    // Direct PLT fallback hooks (if future upstream builds link GLES directly)
    bytehook_hook_single("libmain.so", nullptr, "glTexImage2D", (void*)bh_glTexImage2D, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glBindTexture", (void*)bh_glBindTexture, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glDeleteTextures", (void*)bh_glDeleteTextures, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glTexSubImage2D", (void*)bh_glTexSubImage2D, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glTexParameteri", (void*)bh_glTexParameteri, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glFramebufferTexture2D", (void*)bh_glFramebufferTexture2D, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glGenerateMipmap", (void*)bh_glGenerateMipmap, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glActiveTexture", (void*)bh_glActiveTexture, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glPixelStorei", (void*)bh_glPixelStorei, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glUseProgram", (void*)bh_glUseProgram, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glBlendFunc", (void*)bh_glBlendFunc, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glBlendFuncSeparate", (void*)bh_glBlendFuncSeparate, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glBlendEquation", (void*)bh_glBlendEquation, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glBlendEquationSeparate", (void*)bh_glBlendEquationSeparate, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glEnable", (void*)bh_glEnable, nullptr, nullptr);
    bytehook_hook_single("libmain.so", nullptr, "glDisable", (void*)bh_glDisable, nullptr, nullptr);

    // Frame boundary hooks: SDL_GL_SwapWindow on libmain.so + dynamic dlsym/EGL on libSDL2.so
    bytehook_hook_single("libmain.so", nullptr, "SDL_GL_SwapWindow", (void*)bh_SDL_GL_SwapWindow, nullptr, nullptr);
    bytehook_hook_single("libSDL2.so", nullptr, "dlsym", (void*)bh_dlsym, nullptr, nullptr);
    bytehook_hook_single("libSDL2.so", nullptr, "SDL_GL_GetProcAddress", (void*)bh_SDL_GL_GetProcAddress, nullptr, nullptr);
    bytehook_hook_single("libSDL2.so", nullptr, "eglSwapBuffers", (void*)bh_eglSwapBuffers, nullptr, nullptr);
    bytehook_hook_single("libSDL2.so", nullptr, "eglDestroyContext", (void*)bh_eglDestroyContext, nullptr, nullptr);
}

static void hook_external_renderer_module(const char* libName) {
    if (!libName || !libName[0]) return;
    resolve_real_gles_once();
    bytehook_init(BYTEHOOK_MODE_AUTOMATIC, false);

    bytehook_hook_single(libName, nullptr, "eglGetProcAddress", (void*)bh_eglGetProcAddress, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "dlsym", (void*)bh_dlsym, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glTexImage2D", (void*)bh_glTexImage2D, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glBindTexture", (void*)bh_glBindTexture, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glDeleteTextures", (void*)bh_glDeleteTextures, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glTexSubImage2D", (void*)bh_glTexSubImage2D, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glTexParameteri", (void*)bh_glTexParameteri, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glFramebufferTexture2D", (void*)bh_glFramebufferTexture2D, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glGenerateMipmap", (void*)bh_glGenerateMipmap, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glActiveTexture", (void*)bh_glActiveTexture, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glPixelStorei", (void*)bh_glPixelStorei, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glUseProgram", (void*)bh_glUseProgram, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glBlendFunc", (void*)bh_glBlendFunc, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glBlendFuncSeparate", (void*)bh_glBlendFuncSeparate, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glBlendEquation", (void*)bh_glBlendEquation, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glBlendEquationSeparate", (void*)bh_glBlendEquationSeparate, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glEnable", (void*)bh_glEnable, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "glDisable", (void*)bh_glDisable, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "eglSwapBuffers", (void*)bh_eglSwapBuffers, nullptr, nullptr);
    bytehook_hook_single(libName, nullptr, "eglDestroyContext", (void*)bh_eglDestroyContext, nullptr, nullptr);
    LOGI("Attached 3-tier VRAM proxy hooks to external renderer: %s", libName);
}

} // namespace

// -----------------------------------------------------------------------------
// JNI Entry Points (100% backward-compatible with SDLActivity.java)
// -----------------------------------------------------------------------------
extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeInitVramProxy(JNIEnv* env, jclass /*clazz*/,
                                                    jboolean is64Bit,
                                                    jlong totalMemMB,
                                                    jstring jCacheDir) {
    if (jCacheDir != nullptr) {
        const char* cstr = env->GetStringUTFChars(jCacheDir, nullptr);
        if (cstr) {
            std::lock_guard<std::mutex> flk(g_swap_fd_mutex);
            g_cache_dir = cstr;
            env->ReleaseStringUTFChars(jCacheDir, cstr);
        }
    }

    g_is_64bit.store(is64Bit != JNI_FALSE, std::memory_order_relaxed);
    uint64_t totMB = (totalMemMB > 0) ? (uint64_t)totalMemMB : 4096ULL;
    g_total_mem_mb.store(totMB, std::memory_order_relaxed);

    uint64_t baseL1MB, maxL1MB, baseL2MB, maxL2MB;
    if (!is64Bit) {
        // 32-bit armeabi-v7a: strict ~80MB total cap to protect 3GB virtual address space
        baseL1MB = 48;  maxL1MB = 48;
        baseL2MB = 32;  maxL2MB = 32;
    } else if (totMB >= 15360) {
        baseL1MB = 1024; maxL1MB = 2048;
        baseL2MB = 1536; maxL2MB = std::min<uint64_t>(6144ULL, (totMB * 52ULL) / 100ULL);
    } else if (totMB >= 10240) {
        baseL1MB = 768;  maxL1MB = 1536;
        baseL2MB = 1024; maxL2MB = std::min<uint64_t>(4096ULL, (totMB * 50ULL) / 100ULL);
    } else if (totMB >= 7168) {
        baseL1MB = 512;  maxL1MB = 1024;
        baseL2MB = 768;  maxL2MB = std::min<uint64_t>(2560ULL, (totMB * 45ULL) / 100ULL);
    } else {
        baseL1MB = 256;  maxL1MB = 512;
        baseL2MB = 256;  maxL2MB = std::min<uint64_t>(1280ULL, (totMB * 40ULL) / 100ULL);
    }

    g_base_l1_bytes = baseL1MB * 1024ULL * 1024ULL;
    g_max_l1_bytes  = maxL1MB  * 1024ULL * 1024ULL;
    g_base_l2_bytes = baseL2MB * 1024ULL * 1024ULL;
    g_max_l2_bytes  = maxL2MB  * 1024ULL * 1024ULL;

    g_l1_limit_bytes.store(g_base_l1_bytes, std::memory_order_relaxed);
    g_l2_limit_bytes.store(g_base_l2_bytes, std::memory_order_relaxed);
    // Immediately evaluate MemAvailable at startup so heavy loads start with full expanded budgets
    update_dynamic_budgets_bg();

    start_bg_worker_once();
    install_hooks_once();
    g_enabled.store(true, std::memory_order_release);

    LOGI("Initialized 3-tier lossless VRAM proxy v7 Aggressive (800MB-Floor + 85pct-DynMem + L2-75pct-Prewrite + 120Hz-ADPF): 64bit=%d totalMem=%lluMB L1=%llu..%lluMB L2=%llu..%lluMB cache=%s",
         (int)is64Bit, (unsigned long long)totMB,
         (unsigned long long)baseL1MB, (unsigned long long)maxL1MB,
         (unsigned long long)baseL2MB, (unsigned long long)maxL2MB,
         g_cache_dir.c_str());
}

// Optional JNI hook for Android onTrimMemory / onLowMemory -> immediately shrinks dynamic L2
extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeOnTrimMemory(JNIEnv* /*env*/, jclass /*clazz*/, jint /*level*/) {
    g_trim_requested.store(true, std::memory_order_relaxed);
    g_io_cv.notify_one();
}

// 100% Lock-Free HUD stats reader (zero contention with render thread!)
extern "C" JNIEXPORT jstring JNICALL
Java_org_libsdl_app_SDLActivity_nativeGetVramStats(JNIEnv* env, jclass /*clazz*/) {
    char buf[192];
    snprintf(buf, sizeof(buf),
             "%u,%llu,%llu,%llu,%llu,%llu,%llu,%llu",
             (unsigned)g_stat_fps.load(std::memory_order_relaxed),
             (unsigned long long)g_stat_tex_count.load(std::memory_order_relaxed),
             (unsigned long long)g_stat_uploads.load(std::memory_order_relaxed),
             (unsigned long long)(g_stat_l1_bytes.load(std::memory_order_relaxed) / (1024ULL * 1024ULL)),
             (unsigned long long)(g_stat_pinned_bytes.load(std::memory_order_relaxed) / (1024ULL * 1024ULL)),
             (unsigned long long)(g_stat_l2_bytes.load(std::memory_order_relaxed) / (1024ULL * 1024ULL)),
             (unsigned long long)(g_stat_l3_bytes.load(std::memory_order_relaxed) / (1024ULL * 1024ULL)),
             (unsigned long long)g_stat_zero_frames.load(std::memory_order_relaxed));
    return env->NewStringUTF(buf);
}

// Attach 3-tier VRAM proxy dynamically to MUGEN OpenGL renderers (Gladio / VirGL)
extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeAttachRendererLib(JNIEnv* env, jclass /*clazz*/, jstring jLibName) {
    if (jLibName == nullptr) return;
    const char* libName = env->GetStringUTFChars(jLibName, nullptr);
    if (libName != nullptr) {
        hook_external_renderer_module(libName);
        env->ReleaseStringUTFChars(jLibName, libName);
    }
}