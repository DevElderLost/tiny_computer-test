#pragma once
#include <cstdint>

namespace xorg {
// Penghubung ke renderer OpenGL Gladio (libgladiorenderer.so, dikelola sisi Kotlin). Diisi lewat
// NativeX11.nativeSetGladioHandler; selama kosong, X++ memakai GLX direct-rendering (Mesa) seperti biasa.
struct GladioHooks {
    bool (*active)() = nullptr;
    void (*createGL)(int clientFd, uint32_t contextId) = nullptr;          // GLX request privat 1: ring buffer GL untuk klien
    void (*destroyGL)(int clientFd, uint32_t contextId) = nullptr;         // GLX request privat 2
    void (*createGLX)(int clientFd, uint32_t id, uint32_t shareId) = nullptr;
    void (*destroyGLX)(int clientFd, uint32_t id) = nullptr;
    void (*clientGone)(int clientFd) = nullptr;
};
GladioHooks& gladioHooks();
inline bool gladioActive() { auto& h = gladioHooks(); return h.active && h.active(); }
}
