#pragma once

#include <android/hardware_buffer.h>
#include "core/xresource.h"

namespace xorg {

class Drawable;
class XScreen;

// Buffer klien (memfd) yang dikirim lewat DRI3 PixmapFromBuffer di guest glibc (tanpa gralloc/AHardwareBuffer). Server TIDAK
// memetakannya (mmap berbagi memori dengan klien: klien yang memotong berkas membuat server SIGBUS); isinya dibaca dengan pread
// ke drawable CPU saat Present ([SyncForeignPixmap] di native_extensions.cpp), jadi berkas yang menyusut hanya menghasilkan
// bacaan pendek.
struct ForeignBuffer {
    int fd{-1};
    u32 stride{}, offset{};
    ForeignBuffer() = default;
    ForeignBuffer(const ForeignBuffer&) = delete;
    ForeignBuffer& operator=(const ForeignBuffer&) = delete;
    ~ForeignBuffer();
};

class Pixmap final : public XResource {
public:
    Pixmap(XScreen& screen, u32 id, u16 width, u16 height, u8 depth);

    Pixmap(XScreen& screen, u32 id, u16 width, u16 height, AHardwareBuffer* buffer);

    // Pixmap bernama (Composite NameWindowPixmap): memakai drawable milik jendela, tanpa salinan.
    Pixmap(u32 id, u16 width, u16 height, u8 depth, sp<Drawable> shared);

    ~Pixmap() override;

    Drawable* GetDrawable() const { return drawable.get(); }

    const sp<Drawable>& SharedDrawable() const { return drawable; }

    bool IsGPUPixmap() const { return is_gpu_pixmap; }

    const u16 width;
    const u16 height;
    const u8 depth;
    bool is_gpu_pixmap{};
    // Non-null: isi pixmap berasal dari memfd klien dan disalin ulang ke drawable pada setiap Present.
    sp<ForeignBuffer> foreign;

private:
    sp<Drawable> drawable;
};

}  // namespace xorg