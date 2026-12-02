/*
 * Jembatan window Vortek untuk Xwayland (mode desktop/Wayland).
 *
 * Di X++ renderer meminta AHardwareBuffer milik window X ke server X yang hidup di proses aplikasi. Xwayland adalah proses
 * guest terpisah, jadi tidak ada buffer window yang bisa dipinjam. Di sini renderer menjadi KLIEN X biasa:
 *  - ukuran window dibaca lewat GetGeometry,
 *  - AHardwareBuffer dialokasikan sendiri (Vortek merender ke sana seperti biasa),
 *  - saat frame selesai (updateWindowContent) isinya disalin ke window dengan PutImage (ZPixmap, potongan per baris).
 * Xwayland dijalankan dengan -ac (tanpa otorisasi) di /tmp/.X11-unix/X4 dan -extension MIT-SHM, jadi hanya protokol
 * inti yang dipakai. Satu soket untuk semua window, dilindungi mutex; sambungan dibuka ulang otomatis bila putus.
 */
#include <jni.h>
#include <errno.h>
#include <poll.h>
#include <stdbool.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <android/hardware_buffer.h>

#include "vortek_log.h"

#define XW_MAX_WINDOWS 64

typedef struct XwWindow {
    uint32_t id;
    uint32_t gc;
    uint16_t w, h;
    uint8_t depth;
    bool bgra;
    AHardwareBuffer* ahb;
} XwWindow;

static pthread_mutex_t xwLock = PTHREAD_MUTEX_INITIALIZER;
static char xwPath[256];
static int xwFd = -1;
static uint16_t xwSeq = 0;
static uint32_t xwIdBase, xwIdMask, xwNextId = 1;
static uint32_t xwMaxRequestBytes = 65535 * 4;
static bool xwLsbFirst = true;
static XwWindow xwWindows[XW_MAX_WINDOWS];
static uint8_t* xwStrip = NULL;
static size_t xwStripSize = 0;

static bool xwWriteAll(const void* data, size_t len) {
    const uint8_t* p = data;
    while (len) {
        ssize_t n = send(xwFd, p, len, MSG_NOSIGNAL);
        if (n < 0) { if (errno == EINTR) continue; return false; }
        p += n; len -= (size_t)n;
    }
    return true;
}

static bool xwReadAll(void* data, size_t len) {
    uint8_t* p = data;
    while (len) {
        ssize_t n = recv(xwFd, p, len, 0);
        if (n < 0) { if (errno == EINTR) continue; return false; }
        if (n == 0) return false;
        p += n; len -= (size_t)n;
    }
    return true;
}

/* buang error/event yang menumpuk (paket 32 byte) supaya soket tidak penuh; balasan tidak pernah tertunda di sini */
static void xwDrain(void) {
    uint8_t junk[512];
    for (;;) {
        struct pollfd pfd = { xwFd, POLLIN, 0 };
        if (poll(&pfd, 1, 0) <= 0 || !(pfd.revents & POLLIN)) return;
        ssize_t n = recv(xwFd, junk, sizeof(junk), MSG_DONTWAIT);
        if (n <= 0) return;
        if (junk[0] == 0 && n >= 32) vortekLog("xwayland: error X code=%u opcode=%u", junk[1], junk[10]);
    }
}

static void xwDisconnect(void) {
    if (xwFd >= 0) close(xwFd);
    xwFd = -1;
    for (int i = 0; i < XW_MAX_WINDOWS; i++) xwWindows[i].gc = 0; /* GC milik sambungan lama */
}

static bool xwConnect(void) {
    if (xwFd >= 0) return true;
    if (!xwPath[0]) return false;
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return false;
    struct sockaddr_un addr = {0};
    addr.sun_family = AF_UNIX;
    strncpy(addr.sun_path, xwPath, sizeof(addr.sun_path) - 1);
    if (connect(fd, (struct sockaddr*)&addr, sizeof(addr)) < 0) { close(fd); return false; }
    xwFd = fd;

    uint8_t setup[12] = { 'l', 0, 11, 0, 0, 0, 0, 0, 0, 0, 0, 0 };
    uint8_t head[8];
    if (!xwWriteAll(setup, sizeof(setup)) || !xwReadAll(head, 8)) { xwDisconnect(); return false; }
    uint32_t extra = (uint32_t)(head[6] | (head[7] << 8)) * 4;
    uint8_t* body = malloc(extra ? extra : 1);
    if (!body || !xwReadAll(body, extra)) { free(body); xwDisconnect(); return false; }
    if (head[0] != 1 || extra < 32) { vortekLog("xwayland: setup X ditolak (status=%u)", head[0]); free(body); xwDisconnect(); return false; }
    /* body = isi setelah 8 byte pertama: release(0) id-base(4) id-mask(8) motion(12) vendor-len(16) max-req(18) ... order(22) */
    xwIdBase = body[4] | (body[5] << 8) | (body[6] << 16) | ((uint32_t)body[7] << 24);
    xwIdMask = body[8] | (body[9] << 8) | (body[10] << 16) | ((uint32_t)body[11] << 24);
    uint32_t maxReq = body[18] | (body[19] << 8);
    if (maxReq > 0) xwMaxRequestBytes = maxReq * 4;
    xwLsbFirst = body[22] == 0;
    xwSeq = 0; xwNextId = 1;
    free(body);
    vortekLog("xwayland: tersambung %s (id-base=0x%x max-request=%u byte lsb=%d)", xwPath, xwIdBase, xwMaxRequestBytes, (int)xwLsbFirst);
    return xwLsbFirst; /* hanya little-endian (semua target Android) */
}

/* kirim permintaan; hasil false = sambungan putus (sudah ditutup) */
static bool xwSend(const void* req, size_t len) {
    if (!xwWriteAll(req, len)) { xwDisconnect(); return false; }
    xwSeq++;
    return true;
}

/* GetGeometry: ukuran dan kedalaman window. false bila window tidak ada atau sambungan putus. */
static bool xwGeometry(uint32_t id, uint16_t* w, uint16_t* h, uint8_t* depth) {
    if (!xwConnect()) return false;
    xwDrain();
    uint8_t req[8] = { 14, 0, 2, 0, id & 0xff, (id >> 8) & 0xff, (id >> 16) & 0xff, (id >> 24) & 0xff };
    if (!xwSend(req, sizeof(req))) return false;
    const uint16_t want = xwSeq;
    for (;;) {
        uint8_t pkt[32];
        if (!xwReadAll(pkt, sizeof(pkt))) { xwDisconnect(); return false; }
        uint16_t seq = (uint16_t)(pkt[2] | (pkt[3] << 8));
        if (pkt[0] == 1 && seq == want) {
            uint32_t more = (uint32_t)(pkt[4] | (pkt[5] << 8) | (pkt[6] << 16) | ((uint32_t)pkt[7] << 24)) * 4;
            while (more) { uint8_t t[64]; size_t n = more > sizeof(t) ? sizeof(t) : more; if (!xwReadAll(t, n)) { xwDisconnect(); return false; } more -= n; }
            *depth = pkt[1];
            *w = (uint16_t)(pkt[16] | (pkt[17] << 8));
            *h = (uint16_t)(pkt[18] | (pkt[19] << 8));
            return true;
        }
        if (pkt[0] == 0 && seq == want) return false; /* BadDrawable: window sudah hilang */
        if (pkt[0] == 1) { /* balasan lain (tidak diharapkan): lewati isi tambahannya */
            uint32_t more = (uint32_t)(pkt[4] | (pkt[5] << 8) | (pkt[6] << 16) | ((uint32_t)pkt[7] << 24)) * 4;
            while (more) { uint8_t t[64]; size_t n = more > sizeof(t) ? sizeof(t) : more; if (!xwReadAll(t, n)) { xwDisconnect(); return false; } more -= n; }
        }
    }
}

static XwWindow* xwFind(uint32_t id, bool create) {
    XwWindow* freeSlot = NULL;
    for (int i = 0; i < XW_MAX_WINDOWS; i++) {
        if (xwWindows[i].id == id) return &xwWindows[i];
        if (!xwWindows[i].id && !freeSlot) freeSlot = &xwWindows[i];
    }
    if (!create || !freeSlot) return NULL;
    memset(freeSlot, 0, sizeof(*freeSlot));
    freeSlot->id = id;
    return freeSlot;
}

static bool xwEnsureGc(XwWindow* win) {
    if (win->gc) return true;
    if (!xwConnect()) return false;
    uint32_t gc = xwIdBase | (xwNextId++ & xwIdMask);
    uint8_t req[16] = { 55, 0, 4, 0 };
    memcpy(req + 4, &gc, 4);
    memcpy(req + 8, &win->id, 4);
    /* value-mask = 0 */
    if (!xwSend(req, sizeof(req))) return false;
    win->gc = gc;
    return true;
}

static bool xwReserveStrip(size_t bytes) {
    if (xwStripSize >= bytes) return true;
    uint8_t* p = realloc(xwStrip, bytes);
    if (!p) return false;
    xwStrip = p; xwStripSize = bytes;
    return true;
}

static void xwPresent(XwWindow* win) {
    if (!win->ahb || !win->w || !win->h) return;
    if (!xwConnect()) return;
    xwDrain();
    if (!xwEnsureGc(win)) return;

    AHardwareBuffer_Desc desc = {0};
    AHardwareBuffer_describe(win->ahb, &desc);
    void* mapped = NULL;
    if (AHardwareBuffer_lock(win->ahb, AHARDWAREBUFFER_USAGE_CPU_READ_RARELY, -1, NULL, &mapped) != 0 || !mapped) return;

    const uint32_t rowBytes = (uint32_t)win->w * 4;
    uint32_t rowsPerStrip = (xwMaxRequestBytes - 24) / rowBytes;
    if (rowsPerStrip == 0) rowsPerStrip = 1;
    if (rowsPerStrip > win->h) rowsPerStrip = win->h;
    if (!xwReserveStrip(24 + (size_t)rowsPerStrip * rowBytes)) { AHardwareBuffer_unlock(win->ahb, NULL); return; }

    const uint32_t stridePx = desc.stride ? desc.stride : win->w;
    for (uint32_t y = 0; y < win->h; y += rowsPerStrip) {
        uint32_t rows = win->h - y < rowsPerStrip ? win->h - y : rowsPerStrip;
        uint32_t dataBytes = rows * rowBytes;
        uint32_t units = (24 + dataBytes) / 4;
        if (units > 0xffff) break; /* tidak terjadi: rowsPerStrip dibatasi max-request */
        uint8_t* req = xwStrip;
        memset(req, 0, 24);
        req[0] = 72; req[1] = 2; /* PutImage, ZPixmap */
        req[2] = units & 0xff; req[3] = units >> 8;
        memcpy(req + 4, &win->id, 4);
        memcpy(req + 8, &win->gc, 4);
        req[12] = win->w & 0xff; req[13] = win->w >> 8;
        req[14] = rows & 0xff; req[15] = rows >> 8;
        req[16] = 0; req[17] = 0;                        /* dst-x */
        req[18] = y & 0xff; req[19] = (y >> 8) & 0xff;   /* dst-y */
        req[20] = 0; req[21] = win->depth;
        uint8_t* out = req + 24;
        for (uint32_t r = 0; r < rows; r++) {
            const uint32_t* src = (const uint32_t*)((const uint8_t*)mapped + (size_t)(y + r) * stridePx * 4);
            if (win->bgra) {
                memcpy(out, src, rowBytes);
            } else { /* RGBA di memori -> BGRA yang dipakai ZPixmap little-endian: tukar R dan B */
                uint32_t* dst = (uint32_t*)out;
                for (uint32_t x = 0; x < win->w; x++) {
                    uint32_t p = src[x];
                    dst[x] = (p & 0xff00ff00u) | ((p & 0xffu) << 16) | ((p >> 16) & 0xffu);
                }
            }
            out += rowBytes;
        }
        if (!xwSend(req, 24 + dataBytes)) break;
    }
    AHardwareBuffer_unlock(win->ahb, NULL);
}

/* ---------------------------------------------------------------- JNI (VortekRenderer, anggota statis companion) */

JNIEXPORT void JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_xwSetPath(JNIEnv* env, jclass clazz, jstring path) {
    const char* s = (*env)->GetStringUTFChars(env, path, NULL);
    if (!s) return;
    pthread_mutex_lock(&xwLock);
    if (strncmp(xwPath, s, sizeof(xwPath)) != 0) {
        strncpy(xwPath, s, sizeof(xwPath) - 1);
        xwDisconnect();
    }
    pthread_mutex_unlock(&xwLock);
    (*env)->ReleaseStringUTFChars(env, path, s);
}

static jint xwQuerySize(jint id, bool height) {
    pthread_mutex_lock(&xwLock);
    uint16_t w = 0, h = 0; uint8_t d = 0;
    jint r = 0;
    if (xwGeometry((uint32_t)id, &w, &h, &d)) r = height ? h : w;
    pthread_mutex_unlock(&xwLock);
    return r;
}

JNIEXPORT jint JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_xwWindowWidth(JNIEnv* env, jclass clazz, jint id) { return xwQuerySize(id, false); }

JNIEXPORT jint JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_xwWindowHeight(JNIEnv* env, jclass clazz, jint id) { return xwQuerySize(id, true); }

/* AHardwareBuffer* window (0 bila gagal); dipakai ulang selama ukuran dan format tetap */
JNIEXPORT jlong JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_xwWindowBuffer(JNIEnv* env, jclass clazz, jint id, jboolean bgra) {
    pthread_mutex_lock(&xwLock);
    uint16_t w = 0, h = 0; uint8_t depth = 0;
    jlong result = 0;
    if (!xwGeometry((uint32_t)id, &w, &h, &depth) || !w || !h) {
        vortekLog("xwayland: window 0x%x tidak ada atau berukuran 0", (unsigned)id);
        goto done;
    }
    XwWindow* win = xwFind((uint32_t)id, true);
    if (!win) { vortekLog("xwayland: tabel window penuh"); goto done; }
    if (win->ahb && win->w == w && win->h == h && win->bgra == (bgra == JNI_TRUE)) { win->depth = depth; result = (jlong)win->ahb; goto done; }

    AHardwareBuffer_Desc desc = {0};
    desc.width = w; desc.height = h; desc.layers = 1;
    desc.format = bgra == JNI_TRUE ? 5u : (uint32_t)AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM; /* 5 = HAL_PIXEL_FORMAT_BGRA_8888 */
    desc.usage = AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                 AHARDWAREBUFFER_USAGE_CPU_READ_RARELY | AHARDWAREBUFFER_USAGE_CPU_WRITE_RARELY;
    AHardwareBuffer* ahb = NULL;
    if (AHardwareBuffer_allocate(&desc, &ahb) != 0 || !ahb) { vortekLog("xwayland: alokasi AHB %ux%u gagal", w, h); goto done; }
    /* AHB lama mungkin masih dipakai swapchain lama; Vulkan memegang referensinya sendiri, jadi cukup lepas milik kita */
    if (win->ahb) AHardwareBuffer_release(win->ahb);
    win->ahb = ahb; win->w = w; win->h = h; win->depth = depth; win->bgra = bgra == JNI_TRUE;
    vortekLog("xwayland: buffer window=0x%x %ux%u depth=%u bgra=%d ahb=%p", (unsigned)id, w, h, depth, (int)win->bgra, (void*)ahb);
    result = (jlong)ahb;
done:
    pthread_mutex_unlock(&xwLock);
    return result;
}

/* isi AHB window baru selesai ditulis: salin ke window X */
JNIEXPORT void JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_xwWindowUpdate(JNIEnv* env, jclass clazz, jint id) {
    pthread_mutex_lock(&xwLock);
    XwWindow* win = xwFind((uint32_t)id, false);
    if (win) {
        static int updates = 0;
        if (++updates <= 5 || updates % 300 == 0) vortekLog("xwayland: update #%d window=0x%x", updates, (unsigned)id);
        xwPresent(win);
    }
    pthread_mutex_unlock(&xwLock);
}

/* bersihkan semua buffer (renderer dihentikan atau sesi berganti) */
JNIEXPORT void JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_xwReset(JNIEnv* env, jclass clazz) {
    pthread_mutex_lock(&xwLock);
    for (int i = 0; i < XW_MAX_WINDOWS; i++) {
        if (xwWindows[i].ahb) AHardwareBuffer_release(xwWindows[i].ahb);
        memset(&xwWindows[i], 0, sizeof(xwWindows[i]));
    }
    xwDisconnect();
    pthread_mutex_unlock(&xwLock);
}
