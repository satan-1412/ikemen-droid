// lz4_codec.h - Self-contained, 100% bit-exact lossless LZ4 block codec (C/C++98+, 32/64-bit safe)
// Zero external dependencies, strict bounds checking, no unaligned UB.
#pragma once

#include <stdint.h>
#include <stddef.h>
#include <string.h>

#ifdef __cplusplus
extern "C" {
#endif

static inline uint32_t lz4c_read32(const uint8_t* p) {
    uint32_t v;
    memcpy(&v, p, 4);
    return v;
}

static inline void lz4c_write16_le(uint8_t* p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xFFu);
    p[1] = (uint8_t)((v >> 8) & 0xFFu);
}

static inline uint16_t lz4c_read16_le(const uint8_t* p) {
    return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}

static inline uint32_t lz4c_hash4(uint32_t v) {
    return (v * 2654435761u) >> (32 - 14); // 16384-entry hash table (64KB stack/heap)
}

static inline int lz4c_compress_bound(int inputSize) {
    if (inputSize <= 0) return 0;
    return inputSize + (inputSize / 255) + 16;
}

// Compresses src[0..srcSize-1] into dst[0..dstCapacity-1].
// Returns compressed size (>0) on success, or 0 on failure / incompressible overflow.
static inline int lz4c_compress(const uint8_t* src, uint8_t* dst, int srcSize, int dstCapacity) {
    if (!src || !dst || srcSize <= 0 || dstCapacity <= 0) return 0;

    // 16K hash table storing 32-bit offsets relative to src base (32/64-bit safe)
    uint32_t hashTable[1 << 14];
    memset(hashTable, 0, sizeof(hashTable));

    const uint8_t* ip = src;
    const uint8_t* anchor = src;
    const uint8_t* const iend = src + srcSize;
    const uint8_t* const mflimit = (srcSize >= 12) ? (iend - 12) : src;
    const uint8_t* const matchlimit = (srcSize >= 5) ? (iend - 5) : src;

    uint8_t* op = dst;
    uint8_t* const oend = dst + dstCapacity;

    if (srcSize >= 13) {
        hashTable[lz4c_hash4(lz4c_read32(ip))] = 0;
        ip++;

        while (ip <= mflimit) {
            uint32_t h = lz4c_hash4(lz4c_read32(ip));
            uint32_t refIdx = hashTable[h];
            uint32_t curIdx = (uint32_t)(ip - src);
            hashTable[h] = curIdx;

            const uint8_t* ref = src + refIdx;
            uint32_t dist = curIdx - refIdx;

            if (dist == 0 || dist > 65535u || lz4c_read32(ref) != lz4c_read32(ip)) {
                // Fast skip on incompressible stretches (same acceleration idea as official LZ4)
                ip += 1 + ((ip - anchor) >> 6);
                continue;
            }

            // Found a >=4-byte match
            int litLen = (int)(ip - anchor);
            uint8_t* token = op++;
            if (op + litLen + (litLen / 255) + 8 > oend) return 0;

            if (litLen >= 15) {
                *token = 0xF0u;
                int rem = litLen - 15;
                while (rem >= 255) {
                    *op++ = 255;
                    rem -= 255;
                }
                *op++ = (uint8_t)rem;
            } else {
                *token = (uint8_t)(litLen << 4);
            }

            if (litLen > 0) {
                memcpy(op, anchor, (size_t)litLen);
                op += litLen;
            }

            // Write 16-bit little-endian offset
            lz4c_write16_le(op, (uint16_t)dist);
            op += 2;

            // Extend match
            ip += 4;
            ref += 4;
            const uint8_t* matchStart = ip;
            while (ip < matchlimit && *ip == *ref) {
                ip++;
                ref++;
            }
            int matchLen = (int)(ip - matchStart); // actual match length minus 4

            if (matchLen >= 15) {
                *token |= 0x0Fu;
                int rem = matchLen - 15;
                if (op + (rem / 255) + 2 > oend) return 0;
                while (rem >= 255) {
                    *op++ = 255;
                    rem -= 255;
                }
                *op++ = (uint8_t)rem;
            } else {
                *token |= (uint8_t)matchLen;
            }

            anchor = ip;
            if (ip <= mflimit) {
                hashTable[lz4c_hash4(lz4c_read32(ip - 2))] = (uint32_t)((ip - 2) - src);
            }
        }
    }

    // Emit final literals
    int lastLit = (int)(iend - anchor);
    if (op + 1 + (lastLit / 255) + 1 + lastLit > oend) return 0;

    if (lastLit >= 15) {
        *op++ = 0xF0u;
        int rem = lastLit - 15;
        while (rem >= 255) {
            *op++ = 255;
            rem -= 255;
        }
        *op++ = (uint8_t)rem;
    } else {
        *op++ = (uint8_t)(lastLit << 4);
    }
    if (lastLit > 0) {
        memcpy(op, anchor, (size_t)lastLit);
        op += lastLit;
    }

    return (int)(op - dst);
}

// Decompresses src[0..srcSize-1] into dst[0..dstCapacity-1].
// Returns decompressed byte count on success, or -1 on malformed/truncated input.
static inline int lz4c_decompress(const uint8_t* src, uint8_t* dst, int srcSize, int dstCapacity) {
    if (!src || !dst || srcSize <= 0 || dstCapacity <= 0) return -1;

    const uint8_t* ip = src;
    const uint8_t* const iend = src + srcSize;
    uint8_t* op = dst;
    uint8_t* const oend = dst + dstCapacity;

    while (ip < iend) {
        uint8_t token = *ip++;
        int litLen = (int)(token >> 4);
        if (litLen == 15) {
            uint8_t s;
            do {
                if (ip >= iend) return -1;
                s = *ip++;
                litLen += s;
            } while (s == 255);
        }

        if (litLen < 0 || ip + litLen > iend || op + litLen > oend) return -1;
        if (litLen > 0) {
            memcpy(op, ip, (size_t)litLen);
            ip += litLen;
            op += litLen;
        }

        if (ip >= iend) break; // End of block

        if (ip + 2 > iend) return -1;
        uint16_t offset = lz4c_read16_le(ip);
        ip += 2;
        if (offset == 0 || (int)(op - dst) < (int)offset) return -1;

        int matchLen = (int)(token & 0x0Fu);
        if (matchLen == 15) {
            uint8_t s;
            do {
                if (ip >= iend) return -1;
                s = *ip++;
                matchLen += s;
            } while (s == 255);
        }
        matchLen += 4;

        if (op + matchLen > oend) return -1;

        const uint8_t* match = op - offset;
        if (offset >= (uint16_t)matchLen) {
            memcpy(op, match, (size_t)matchLen);
            op += matchLen;
        } else {
            // Overlapping RLE-style copy (common for transparent spans)
            for (int i = 0; i < matchLen; i++) {
                op[i] = match[i];
            }
            op += matchLen;
        }
    }

    return (int)(op - dst);
}

#ifdef __cplusplus
}
#endif