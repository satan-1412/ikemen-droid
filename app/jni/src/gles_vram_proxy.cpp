// gles_vram_proxy.cpp
// 3-Tier 100% Lossless OpenGL ES Texture Virtualization Proxy for Ikemen GO Android (v5)
// - L1: GPU Resident LRU Pool (scaled for 64-bit 8GB/12GB/16GB+ devices; 32-bit strictly capped)
// - L2: RAM Official LZ4 Lossless Hot Cache (strictly bit-exact; pure-zero frames stored as 0 bytes)
// - L3: App Cache UFS Disk Swap (unlinked fd -> auto-deleted by kernel on exit/crash)
// - v5 upgrades (built on v4 Official LZ4 v1.10.0 + GLES 3.0+ PBO + L3->L2 + ADPF):
//   * O(1) flat direct-index texture fast table (0..65535) replacing unordered_map on hot path
//   * Redundant GL state filter (skips duplicate glBindTexture / glActiveTexture / glPixelStorei driver calls)
//   * Same-frame LRU deduplication (eliminates thousands of redundant std::list::splice ops on Explod spam)
//   * Auto Big/Prime Core affinity pinning (excludes LITTLE efficiency cores on heterogeneous SoCs)
// - Supports armeabi-v7a (32-bit) & arm64-v8a (64-bit), minSdkVersion 21+

#include <jni.h>
#include <android/log.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
#include <EGL/egl.h>
#include <dlfcn.h>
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

#include <atomic>
#include <list>
#include <mutex>
#include <string>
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
using PFN_eglSwapBuffers = EGLBoolean (*)(EGLDisplay, EGLSurface);
using PFN_eglDestroyContext = EGLBoolean (*)(EGLDisplay, EGLContext);
using PFN_mallopt = int (*)(int, int);

using PFN_APerformanceHint_getManager = APerformanceHintManager* (*)(void);
using PFN_APerformanceHint_createSession = APerformanceHintSession* (*)(
    APerformanceHintManager*, const int32_t*, size_t, int64_t);
using PFN_APerformanceHint_reportActualWorkDuration = int (*)(
    APerformanceHintSession*, int64_t);
using PFN_APerformanceHint_closeSession = void (*)(APerformanceHintSession*);

static PFN_glTexImage2D            real_glTexImage2D            = nullptr;
static PFN_glTexSubImage2D         real_glTexSubImage2D         = nullptr;
static PFN_glCopyTexImage2D        real_glCopyTexImage2D        = nullptr;
static PFN_glCopyTexSubImage2D     real_glCopyTexSubImage2D     = nullptr;
static PFN_glBindTexture           real_glBindTexture           = nullptr;
static PFN_glDeleteTextures        real_glDeleteTextures        = nullptr;
static PFN_glTexParameteri         real_glTexParameteri         = nullptr;
static PFN_glTexParameterf         real_glTexParameterf         = nullptr;
static PFN_glFramebufferTexture2D  real_glFramebufferTexture2D  = nullptr;
static PFN_glGenerateMipmap        real_glGenerateMipmap        = nullptr;
static PFN_glActiveTexture         real_glActiveTexture         = nullptr;
static PFN_glPixelStorei           real_glPixelStorei           = nullptr;
static PFN_glGetIntegerv           real_glGetIntegerv           = nullptr;
static PFN_glGenBuffers            real_glGenBuffers            = nullptr;
static PFN_glBindBuffer            real_glBindBuffer            = nullptr;
static PFN_glBufferData            real_glBufferData            = nullptr;
static PFN_glMapBufferRange        real_glMapBufferRange        = nullptr;
static PFN_glUnmapBuffer           real_glUnmapBuffer           = nullptr;
static PFN_eglSwapBuffers          real_eglSwapBuffers          = nullptr;
static PFN_eglDestroyContext       real_eglDestroyContext       = nullptr;
static PFN_mallopt                 real_mallopt                 = nullptr;

static PFN_APerformanceHint_getManager               real_APerformanceHint_getManager               = nullptr;
static PFN_APerformanceHint_createSession            real_APerformanceHint_createSession            = nullptr;
static PFN_APerformanceHint_reportActualWorkDuration real_APerformanceHint_reportActualWorkDuration = nullptr;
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
        if (!real_glTexImage2D)           real_glTexImage2D           = (PFN_glTexImage2D)loadGL("glTexImage2D");
        if (!real_glTexSubImage2D)        real_glTexSubImage2D        = (PFN_glTexSubImage2D)loadGL("glTexSubImage2D");
        if (!real_glCopyTexImage2D)       real_glCopyTexImage2D       = (PFN_glCopyTexImage2D)loadGL("glCopyTexImage2D");
        if (!real_glCopyTexSubImage2D)    real_glCopyTexSubImage2D    = (PFN_glCopyTexSubImage2D)loadGL("glCopyTexSubImage2D");
        if (!real_glBindTexture)          real_glBindTexture          = (PFN_glBindTexture)loadGL("glBindTexture");
        if (!real_glDeleteTextures)       real_glDeleteTextures       = (PFN_glDeleteTextures)loadGL("glDeleteTextures");
        if (!real_glTexParameteri)        real_glTexParameteri        = (PFN_glTexParameteri)loadGL("glTexParameteri");
        if (!real_glTexParameterf)        real_glTexParameterf        = (PFN_glTexParameterf)loadGL("glTexParameterf");
        if (!real_glFramebufferTexture2D) real_glFramebufferTexture2D = (PFN_glFramebufferTexture2D)loadGL("glFramebufferTexture2D");
        if (!real_glGenerateMipmap)       real_glGenerateMipmap       = (PFN_glGenerateMipmap)loadGL("glGenerateMipmap");
        if (!real_glActiveTexture)        real_glActiveTexture        = (PFN_glActiveTexture)loadGL("glActiveTexture");
        if (!real_glPixelStorei)          real_glPixelStorei          = (PFN_glPixelStorei)loadGL("glPixelStorei");
        if (!real_glGetIntegerv)          real_glGetIntegerv          = (PFN_glGetIntegerv)loadGL("glGetIntegerv");
        if (!real_glGenBuffers)           real_glGenBuffers           = (PFN_glGenBuffers)loadGL("glGenBuffers");
        if (!real_glBindBuffer)           real_glBindBuffer           = (PFN_glBindBuffer)loadGL("glBindBuffer");
        if (!real_glBufferData)           real_glBufferData           = (PFN_glBufferData)loadGL("glBufferData");
        if (!real_glMapBufferRange)       real_glMapBufferRange       = (PFN_glMapBufferRange)loadGL("glMapBufferRange");
        if (!real_glUnmapBuffer)          real_glUnmapBuffer          = (PFN_glUnmapBuffer)loadGL("glUnmapBuffer");
        if (!real_mallopt)                real_mallopt                = (PFN_mallopt)dlsym(RTLD_DEFAULT, "mallopt");

        // Optional Android 12+ (API 31+) ADPF symbols from libandroid.so (safe no-op on API 21-30)
        void* libandroid = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
        if (libandroid) {
            real_APerformanceHint_getManager =
                (PFN_APerformanceHint_getManager)dlsym(libandroid, "APerformanceHint_getManager");
            real_APerformanceHint_createSession =
                (PFN_APerformanceHint_createSession)dlsym(libandroid, "APerformanceHint_createSession");
            real_APerformanceHint_reportActualWorkDuration =
                (PFN_APerformanceHint_reportActualWorkDuration)dlsym(libandroid, "APerformanceHint_reportActualWorkDuration");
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

// Automatically excludes LITTLE efficiency cores for the main battle/render thread
// on heterogeneous big.LITTLE / tri-cluster mobile SoCs, while keeping >=2 big/prime
// cores available to avoid preemption stalls.
static void pin_render_thread_to_big_cores_once() {
    static std::atomic<bool> done{false};
    bool expected = false;
    if (!done.compare_exchange_strong(expected, true)) return;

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
        return; // Symmetric CPU or sysfs restricted -> leave kernel default
    }

    cpu_set_t mask;
    CPU_ZERO(&mask);
    int selected = 0;
    for (int i = 0; i < kMaxCpus; i++) {
        if (freqs[i] > minFreq) {
            CPU_SET(i, &mask);
            selected++;
        }
    }

    if (selected >= 2) {
        if (sched_setaffinity(0, sizeof(mask), &mask) == 0) {
            LOGI("Big/Prime core affinity applied on tid=%d: %d/%d cores (min=%ldkHz max=%ldkHz)",
                 get_current_tid(), selected, validCount, minFreq, maxFreq);
        }
    }
}

// -----------------------------------------------------------------------------
// Configuration & Global State
// -----------------------------------------------------------------------------
static std::recursive_mutex g_mutex;
static std::atomic<bool> g_enabled{false};
static std::atomic<bool> g_hooked{false};

static uint64_t g_l1_limit_bytes = 256ULL * 1024ULL * 1024ULL; // GPU resident LRU pool
static uint64_t g_l2_limit_bytes = 192ULL * 1024ULL * 1024ULL; // RAM LZ4 hot cache
static uint64_t g_l1_bytes = 0;
static uint64_t g_l2_bytes = 0;
static uint64_t g_l3_bytes = 0;
static uint64_t g_pinned_bytes = 0;
static uint64_t g_zero_frames = 0;
static uint64_t g_total_uploads = 0;
static uint64_t g_frame_counter = 1;
static uint64_t g_freed_since_purge = 0;
static std::atomic<bool> g_egl_swap_hook_seen{false};
static constexpr size_t kFpsRingSize = 512;
static uint64_t g_fps_ring[kFpsRingSize] = {0};
static size_t   g_fps_ring_head = 0;
static size_t   g_fps_ring_count = 0;

// Native ADPF closed-loop state (render/main thread, Android 12+ API 31+)
static constexpr int64_t kAdpfTargetDurationNs = 16666667LL; // 60Hz baseline target (16.67ms)
static APerformanceHintSession* g_adpf_session = nullptr;
static bool     g_adpf_init_attempted = false;
static int32_t  g_adpf_tid = 0;
static uint64_t g_last_swap_ns = 0;

// GLES 3.0+ Double-Buffered PBO Ring (zero-copy DMA re-upload for >= 64KB textures)
static constexpr uint32_t kPboThresholdBytes = 64u * 1024u;
static GLuint g_pbo_ids[2] = {0, 0};
static int    g_pbo_idx = 0;

// LZ4 fast acceleration factor (4 = ~40-50% faster loading, 100% bit-exact lossless)
static constexpr int kLz4Acceleration = 4;

static uint64_t monotonic_now_ns() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static void on_frame_swapped_and_report_adpf() {
    pin_render_thread_to_big_cores_once();

    uint64_t now_ns = monotonic_now_ns();
    int64_t report_dt_ns = 0;
    APerformanceHintSession* session = nullptr;

    {
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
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
        session = g_adpf_session;
    }

    // Report outside g_mutex so kernel/binder scheduling hints never block GL state access
    if (session && report_dt_ns > 0 && real_APerformanceHint_reportActualWorkDuration) {
        real_APerformanceHint_reportActualWorkDuration(session, report_dt_ns);
    }
}

static uint32_t compute_realtime_fps_locked() {
    if (g_fps_ring_count == 0) return 0;
    uint64_t now_ns = monotonic_now_ns();
    uint64_t cutoff_ns = (now_ns > 1000000000ULL) ? (now_ns - 1000000000ULL) : 0ULL;
    uint32_t count = 0;
    for (size_t i = 0; i < g_fps_ring_count; i++) {
        if (g_fps_ring[i] >= cutoff_ns) {
            count++;
        }
    }
    return count;
}

// Reusable scratch buffers (protected by g_mutex) to eliminate per-sprite malloc churn
static std::vector<uint8_t> g_scratch_comp;
static std::vector<uint8_t> g_scratch_raw;
static std::vector<uint8_t> g_scratch_disk;

// L3 Disk Swap (unlinked fd in app cache dir)
static int      g_swap_fd = -1;
static uint64_t g_swap_write_cursor = 0;
static uint64_t g_l3_live_count = 0;
static std::string g_cache_dir;

// Track GL state (per-unit bound 2D texture + pixel unpack alignment)
static constexpr int kMaxTexUnits = 32;
static int    g_active_unit = 0;
static bool   g_active_unit_known = false;
static GLuint g_bound_tex[kMaxTexUnits] = {0};
static bool   g_bound_tex_known[kMaxTexUnits] = {false};
static GLint  g_unpack_alignment = 4;
static bool   g_unpack_align_known = false;
static GLint  g_unpack_row_length = 0;
static bool   g_unpack_rowlen_known = false;

enum class BackingTier : uint8_t {
    NONE = 0,
    ZERO_EMPTY = 1, // Pure 0x00 transparent frame (0 bytes stored)
    L2_RAM_LZ4 = 2, // Compressed LZ4 in RAM (may also retain hasDiskCopy=true for zero-writeback eviction)
    L3_DISK_LZ4 = 3 // Compressed LZ4 resident only in UFS swap file
};

struct TexEntry {
    GLuint id = 0;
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
    std::vector<uint8_t> lz4Ram;
    bool hasDiskCopy = false; // True when (diskOffset, diskSize) holds an identical LZ4 copy in g_swap_fd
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

static inline TexEntry* find_tex_entry_locked(GLuint id) {
    if (id == 0) return nullptr;
    if (id < kFastTexTableSize) return g_fast_tex[id];
    auto it = g_textures.find(id);
    return (it != g_textures.end()) ? &it->second : nullptr;
}

static inline TexEntry& get_or_create_tex_entry_locked(GLuint id) {
    if (id < kFastTexTableSize && g_fast_tex[id] != nullptr) {
        return *g_fast_tex[id];
    }
    TexEntry& e = g_textures[id];
    e.id = id;
    if (id < kFastTexTableSize) {
        g_fast_tex[id] = &e;
    }
    return e;
}

// -----------------------------------------------------------------------------
// Helper Utilities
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

static void maybe_purge_allocator() {
    if (g_freed_since_purge >= 16ULL * 1024ULL * 1024ULL) {
        g_freed_since_purge = 0;
        purge_allocator_now();
    }
}

static bool open_swap_file_if_needed() {
    if (g_swap_fd >= 0) return true;
    if (g_cache_dir.empty()) return false;
    std::string path = g_cache_dir + "/gles_vram_swap.bin";
    int fd = open(path.c_str(), O_RDWR | O_CREAT | O_TRUNC, 0600);
    if (fd < 0) return false;
    // Unlink immediately: kernel auto-deletes on exit or crash, zero storage leak
    unlink(path.c_str());
    g_swap_fd = fd;
    g_swap_write_cursor = 0;
    g_l3_live_count = 0;
    g_l3_bytes = 0;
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

static void release_backing(TexEntry& e) {
    if (e.tier == BackingTier::ZERO_EMPTY) {
        if (g_zero_frames > 0) g_zero_frames--;
    } else if (e.tier == BackingTier::L2_RAM_LZ4) {
        l2_remove(e);
        if (g_l2_bytes >= e.lz4Ram.size()) g_l2_bytes -= e.lz4Ram.size();
        else g_l2_bytes = 0;
        g_freed_since_purge += e.lz4Ram.size();
        std::vector<uint8_t>().swap(e.lz4Ram);
    }

    if (e.hasDiskCopy) {
        if (g_l3_live_count > 0) g_l3_live_count--;
        if (g_l3_bytes >= e.diskSize) g_l3_bytes -= e.diskSize;
        else g_l3_bytes = 0;
        e.hasDiskCopy = false;
        e.diskOffset = 0;
        e.diskSize = 0;
        if (g_l3_live_count == 0 && g_swap_fd >= 0) {
            if (ftruncate(g_swap_fd, 0) == 0) {
                g_swap_write_cursor = 0;
            }
        }
    }
    e.tier = BackingTier::NONE;
}

static void flush_l2_to_l3_if_needed() {
    if (g_l2_bytes <= g_l2_limit_bytes) return;

    while (g_l2_bytes > g_l2_limit_bytes && !g_l2_lru.empty()) {
        GLuint victimId = g_l2_lru.back();
        TexEntry* vep = find_tex_entry_locked(victimId);
        if (!vep) {
            g_l2_lru.pop_back();
            continue;
        }
        TexEntry& ve = *vep;
        if (ve.tier != BackingTier::L2_RAM_LZ4 || ve.lz4Ram.empty()) {
            l2_remove(ve);
            continue;
        }

        uint32_t sz = (uint32_t)ve.lz4Ram.size();

        // Fast path: texture was previously flushed to L3 and later promoted to L2.
        // Its identical LZ4 copy is still intact in g_swap_fd -> zero pwrite, zero swap growth.
        if (ve.hasDiskCopy && ve.diskSize == sz && g_swap_fd >= 0) {
            ve.tier = BackingTier::L3_DISK_LZ4;
            l2_remove(ve);
            if (g_l2_bytes >= sz) g_l2_bytes -= sz;
            else g_l2_bytes = 0;
            g_freed_since_purge += sz;
            std::vector<uint8_t>().swap(ve.lz4Ram);
            continue;
        }

        if (!open_swap_file_if_needed()) {
            break;
        }

        uint64_t offset = g_swap_write_cursor;
        if (!pwrite_all(g_swap_fd, ve.lz4Ram.data(), sz, offset)) {
            break;
        }

        g_swap_write_cursor += sz;
        ve.diskOffset = offset;
        ve.diskSize = sz;
        ve.hasDiskCopy = true;
        ve.tier = BackingTier::L3_DISK_LZ4;
        g_l3_live_count++;
        g_l3_bytes += sz;

        l2_remove(ve);
        if (g_l2_bytes >= sz) g_l2_bytes -= sz;
        else g_l2_bytes = 0;
        g_freed_since_purge += sz;
        std::vector<uint8_t>().swap(ve.lz4Ram);
    }
    // Immediately return flushed RAM pages to OS during heavy loading
    maybe_purge_allocator();
}

static void replay_tex_params(const TexEntry& e) {
    if (!real_glTexParameteri) return;
    if (e.hasMinFilter) real_glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, e.minFilter);
    if (e.hasMagFilter) real_glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, e.magFilter);
    if (e.hasWrapS)     real_glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, e.wrapS);
    if (e.hasWrapT)     real_glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, e.wrapT);
}

static void evict_l1_if_needed(GLuint protectId) {
    if (g_l1_bytes <= g_l1_limit_bytes) return;
    if (!real_glBindTexture || !real_glTexImage2D) return;

    GLuint savedBound = g_bound_tex[g_active_unit];
    bool boundChanged = false;

    auto itList = g_l1_lru.end();
    while (g_l1_bytes > g_l1_limit_bytes && itList != g_l1_lru.begin()) {
        --itList;
        GLuint victimId = *itList;
        if (victimId == protectId) continue;

        TexEntry* vep = find_tex_entry_locked(victimId);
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
            compSrc = e.lz4Ram.data();
            compSize = (int)e.lz4Ram.size();
            l2_touch(e);
        } else if (e.tier == BackingTier::L3_DISK_LZ4) {
            if (g_swap_fd < 0 || e.diskSize == 0) return;
            if (g_scratch_disk.size() < e.diskSize) {
                g_scratch_disk.resize(e.diskSize);
            }
            if (!pread_all(g_swap_fd, g_scratch_disk.data(), e.diskSize, e.diskOffset)) {
                LOGE("L3 swap pread failed for tex %u", e.id);
                return;
            }
            compSrc = g_scratch_disk.data();
            compSize = (int)e.diskSize;

            // Promote hot L3 combat texture back into L2 RAM cache while keeping hasDiskCopy=true,
            // so future re-binds hit RAM (~0.1ms) and future L2 evictions cost zero disk writes.
            if (e.diskSize <= g_l2_limit_bytes) {
                e.lz4Ram.assign(g_scratch_disk.data(), g_scratch_disk.data() + e.diskSize);
                e.tier = BackingTier::L2_RAM_LZ4;
                g_l2_bytes += (uint64_t)e.diskSize;
                l2_touch(e);
                flush_l2_to_l3_if_needed();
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
// Proxy GLES / EGL Implementations
// -----------------------------------------------------------------------------
static void proxy_glActiveTexture(GLenum texture) {
    resolve_real_gles_once();
    int unit = (int)texture - (int)GL_TEXTURE0;
    if (unit >= 0 && unit < kMaxTexUnits) {
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
        if (g_active_unit_known && g_active_unit == unit) {
            return; // Redundant glActiveTexture skipped
        }
        g_active_unit = unit;
        g_active_unit_known = true;
    }
    if (real_glActiveTexture) real_glActiveTexture(texture);
}

static void proxy_glPixelStorei(GLenum pname, GLint param) {
    resolve_real_gles_once();
    {
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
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
    }
    if (real_glPixelStorei) real_glPixelStorei(pname, param);
}

static void proxy_glBindTexture(GLenum target, GLuint texture) {
    resolve_real_gles_once();
    if (!g_enabled.load(std::memory_order_relaxed) || target != GL_TEXTURE_2D) {
        if (real_glBindTexture) real_glBindTexture(target, texture);
        return;
    }

    std::lock_guard<std::recursive_mutex> lk(g_mutex);
    const int unit = g_active_unit;
    TexEntry* ep = find_tex_entry_locked(texture);

    // Hot-path redundant bind filter: skip driver glBindTexture when the exact same
    // 2D texture is already bound on this unit (huge win for Explod/Projectile spam).
    if (g_bound_tex_known[unit] && g_bound_tex[unit] == texture) {
        if (ep != nullptr && !ep->pinned) {
            if (ep->residentInGpu) {
                if (ep->lastUsedFrame != g_frame_counter) {
                    ep->lastUsedFrame = g_frame_counter;
                    l1_touch(*ep);
                }
            } else {
                // Rare case: texture was evicted while still recorded as bound on this unit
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
    std::lock_guard<std::recursive_mutex> lk(g_mutex);
    GLuint id = g_bound_tex[g_active_unit];
    if (id == 0) return;

    TexEntry& e = get_or_create_tex_entry_locked(id);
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
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
        GLuint id = g_bound_tex[g_active_unit];
        if (id != 0) {
            TexEntry& e = get_or_create_tex_entry_locked(id);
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

static void pin_texture_locked(GLuint id) {
    if (id == 0) return;
    TexEntry* ep = find_tex_entry_locked(id);
    if (!ep) {
        TexEntry& e = get_or_create_tex_entry_locked(id);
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
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
        pin_texture_locked(g_bound_tex[g_active_unit]);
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

    std::lock_guard<std::recursive_mutex> lk(g_mutex);
    GLuint id = g_bound_tex[g_active_unit];
    if (id == 0) {
        real_glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels);
        return;
    }

    g_total_uploads++;
    TexEntry& e = get_or_create_tex_entry_locked(id);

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
                e.lz4Ram.assign(g_scratch_comp.data(), g_scratch_comp.data() + csz);
                e.tier = BackingTier::L2_RAM_LZ4;
                g_l2_bytes += (uint64_t)csz;
                l2_touch(e);
                flush_l2_to_l3_if_needed();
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
    if (g_l1_bytes + e.rawBytes <= g_l1_limit_bytes) {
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
}

static void proxy_glTexSubImage2D(GLenum target, GLint level, GLint xoffset, GLint yoffset,
                                  GLsizei width, GLsizei height, GLenum format, GLenum type, const void* pixels) {
    resolve_real_gles_once();
    if (target == GL_TEXTURE_2D && g_enabled.load(std::memory_order_relaxed)) {
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
        pin_texture_locked(g_bound_tex[g_active_unit]);
    }
    if (real_glTexSubImage2D) {
        real_glTexSubImage2D(target, level, xoffset, yoffset, width, height, format, type, pixels);
    }
}

static void proxy_glCopyTexImage2D(GLenum target, GLint level, GLenum internalformat,
                                   GLint x, GLint y, GLsizei width, GLsizei height, GLint border) {
    resolve_real_gles_once();
    if (target == GL_TEXTURE_2D && g_enabled.load(std::memory_order_relaxed)) {
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
        pin_texture_locked(g_bound_tex[g_active_unit]);
    }
    if (real_glCopyTexImage2D) {
        real_glCopyTexImage2D(target, level, internalformat, x, y, width, height, border);
    }
}

static void proxy_glCopyTexSubImage2D(GLenum target, GLint level, GLint xoffset, GLint yoffset,
                                      GLint x, GLint y, GLsizei width, GLsizei height) {
    resolve_real_gles_once();
    if (target == GL_TEXTURE_2D && g_enabled.load(std::memory_order_relaxed)) {
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
        pin_texture_locked(g_bound_tex[g_active_unit]);
    }
    if (real_glCopyTexSubImage2D) {
        real_glCopyTexSubImage2D(target, level, xoffset, yoffset, x, y, width, height);
    }
}

static void proxy_glFramebufferTexture2D(GLenum target, GLenum attachment, GLenum textarget,
                                         GLuint texture, GLint level) {
    resolve_real_gles_once();
    if (textarget == GL_TEXTURE_2D && texture != 0 && g_enabled.load(std::memory_order_relaxed)) {
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
        pin_texture_locked(texture);
    }
    if (real_glFramebufferTexture2D) {
        real_glFramebufferTexture2D(target, attachment, textarget, texture, level);
    }
}

static void proxy_glDeleteTextures(GLsizei n, const GLuint* textures) {
    resolve_real_gles_once();
    if (textures && n > 0) {
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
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
        maybe_purge_allocator();
    }
    if (real_glDeleteTextures) real_glDeleteTextures(n, textures);
}

static void reset_all_textures_locked() {
    g_l1_lru.clear();
    g_l2_lru.clear();
    memset(g_fast_tex, 0, sizeof(g_fast_tex));
    g_textures.clear();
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
    g_active_unit = 0;
    g_active_unit_known = false;
    memset(g_bound_tex, 0, sizeof(g_bound_tex));
    memset(g_bound_tex_known, 0, sizeof(g_bound_tex_known));
    g_unpack_alignment = 4;
    g_unpack_align_known = false;
    g_unpack_row_length = 0;
    g_unpack_rowlen_known = false;
    std::vector<uint8_t>().swap(g_scratch_comp);
    std::vector<uint8_t>().swap(g_scratch_raw);
    std::vector<uint8_t>().swap(g_scratch_disk);
    if (g_swap_fd >= 0) {
        if (ftruncate(g_swap_fd, 0) == 0) {
            g_swap_write_cursor = 0;
        }
    }
    purge_allocator_now();
}

static EGLBoolean proxy_eglSwapBuffers(EGLDisplay dpy, EGLSurface surface) {
    g_egl_swap_hook_seen.store(true, std::memory_order_relaxed);
    on_frame_swapped_and_report_adpf();
    return real_eglSwapBuffers ? real_eglSwapBuffers(dpy, surface) : EGL_FALSE;
}

static EGLBoolean proxy_eglDestroyContext(EGLDisplay dpy, EGLContext ctx) {
    {
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
        reset_all_textures_locked();
    }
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
    {
        std::lock_guard<std::recursive_mutex> lk(g_mutex);
        reset_all_textures_locked();
    }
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

    // Frame boundary hooks: SDL_GL_SwapWindow on libmain.so + dynamic dlsym/EGL on libSDL2.so
    bytehook_hook_single("libmain.so", nullptr, "SDL_GL_SwapWindow", (void*)bh_SDL_GL_SwapWindow, nullptr, nullptr);
    bytehook_hook_single("libSDL2.so", nullptr, "dlsym", (void*)bh_dlsym, nullptr, nullptr);
    bytehook_hook_single("libSDL2.so", nullptr, "SDL_GL_GetProcAddress", (void*)bh_SDL_GL_GetProcAddress, nullptr, nullptr);
    bytehook_hook_single("libSDL2.so", nullptr, "eglSwapBuffers", (void*)bh_eglSwapBuffers, nullptr, nullptr);
    bytehook_hook_single("libSDL2.so", nullptr, "eglDestroyContext", (void*)bh_eglDestroyContext, nullptr, nullptr);
}

} // namespace

// -----------------------------------------------------------------------------
// JNI Entry Points
// -----------------------------------------------------------------------------
extern "C" JNIEXPORT void JNICALL
Java_org_libsdl_app_SDLActivity_nativeInitVramProxy(JNIEnv* env, jclass /*clazz*/,
                                                    jboolean is64Bit,
                                                    jlong totalMemMB,
                                                    jstring jCacheDir) {
    std::lock_guard<std::recursive_mutex> lk(g_mutex);

    if (jCacheDir != nullptr) {
        const char* cstr = env->GetStringUTFChars(jCacheDir, nullptr);
        if (cstr) {
            g_cache_dir = cstr;
            env->ReleaseStringUTFChars(jCacheDir, cstr);
        }
    }

    uint64_t l1MB, l2MB;
    if (!is64Bit) {
        // 32-bit armeabi-v7a: strict ~80MB total cap to protect 3GB virtual address space
        l1MB = 48;
        l2MB = 32;
    } else if (totalMemMB >= 15360) {
        l1MB = 640;
        l2MB = 768;
    } else if (totalMemMB >= 10240) {
        l1MB = 512;
        l2MB = 512;
    } else if (totalMemMB >= 7168) {
        l1MB = 256;
        l2MB = 192;
    } else {
        l1MB = 160;
        l2MB = 128;
    }

    g_l1_limit_bytes = l1MB * 1024ULL * 1024ULL;
    g_l2_limit_bytes = l2MB * 1024ULL * 1024ULL;

    install_hooks_once();
    g_enabled.store(true, std::memory_order_release);

    LOGI("Initialized 3-tier lossless VRAM proxy v5 (FastTable + StateFilter + LRU-Dedup + BigCore + PBO + ADPF): 64bit=%d totalMem=%lldMB L1=%lluMB L2=%lluMB cache=%s",
         (int)is64Bit, (long long)totalMemMB,
         (unsigned long long)l1MB, (unsigned long long)l2MB,
         g_cache_dir.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_libsdl_app_SDLActivity_nativeGetVramStats(JNIEnv* env, jclass /*clazz*/) {
    std::lock_guard<std::recursive_mutex> lk(g_mutex);
    uint32_t display_fps = compute_realtime_fps_locked();
    char buf[192];
    snprintf(buf, sizeof(buf),
             "%u,%zu,%llu,%llu,%llu,%llu,%llu,%llu",
             display_fps,
             g_textures.size(),
             (unsigned long long)g_total_uploads,
             (unsigned long long)(g_l1_bytes / (1024ULL * 1024ULL)),
             (unsigned long long)(g_pinned_bytes / (1024ULL * 1024ULL)),
             (unsigned long long)(g_l2_bytes / (1024ULL * 1024ULL)),
             (unsigned long long)(g_l3_bytes / (1024ULL * 1024ULL)),
             (unsigned long long)g_zero_frames);
    return env->NewStringUTF(buf);
}