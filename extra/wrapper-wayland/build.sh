#!/usr/bin/env bash
# Build libvulkan_wrapper.so (Pipetto-crypto/mesa wrapper-25, garis yang sama dengan wrapper bawaan Ludashi) dengan WSI X11 + WAYLAND.
# Kenapa: wrapper bawaan (graphics_driver/wrapper.tzst) hanya punya WSI X11/Android. Di sesi Wayland native winevulkan meminta
# VK_KHR_wayland_surface -> VK_ERROR_EXTENSION_NOT_PRESENT (res=-7) -> program Vulkan/DXVK/VKD3D langsung keluar.
# Resep memakai The412Banner/bionic-vulkan-wrapper (banner/build_wayland_wrapper.sh, SOURCE=pipetto): NDK r29 + sysroot bionic dari
# indeks paket Termux, patch Wayland (modifier DRM, KGSL poll, pass-through, subgroup, opsional banner_ahb_v1 zero-copy) dengan
# anchor yang diperiksa; setiap cek gagal = build gagal.
#   extra/wrapper-wayland/build.sh <folder-keluaran>
# Hasil: <out>/wrapper-wayland.tzst (usr/lib/wayland-wrapper/libvulkan_wrapper.so), masuk assets/graphics_driver/ di build.yml.
# Env opsional: WRAPPER_SRC_REF (commit bionic-vulkan-wrapper), WITH_AHB=1|0 (banner_ahb_v1 zero-copy; compositor Ludashi sudah punya
# global banner_ahb_v1), PIPETTO_REF. Ubah WRAPPER_SRC_REF -> samakan WAYLAND_WRAPPER_REV di XServerDisplayActivity.java.
# BELUM DIUJI di perangkat: build ini mengikuti workflow yang sudah jalan di repo asalnya, perbaiki sesuai log.
set -euo pipefail
OUT=$(mkdir -p "${1:?usage: build.sh <out dir>}" && cd "$1" && pwd)
WRAPPER_SRC_REF=${WRAPPER_SRC_REF:-f970b6c4868bc0fd7f6e4b374e4d6c04d2ce5756}   # banner/wayland-wsi-bgra-native
export WITH_AHB=${WITH_AHB:-1}
export SOURCE=pipetto
W=${WORK:-$PWD/wrapper-wayland-work}
rm -rf "$W"; mkdir -p "$W"; cd "$W"

sudo apt-get update -q
sudo apt-get install -y -q ninja-build glslang-tools bison flex pkg-config patchelf zip zstd \
  libwayland-dev libwayland-bin cmake python3-pip clang lld llvm
pip3 install --break-system-packages 'meson==1.5.2' mako pyyaml packaging

git init -q src
git -C src remote add origin https://github.com/The412Banner/bionic-vulkan-wrapper.git
for i in 1 2 3 4; do git -C src fetch -q --depth=1 origin "$WRAPPER_SRC_REF" && break; sleep 20; done
git -C src checkout -q FETCH_HEAD
[ "$(git -C src rev-parse HEAD)" = "$WRAPPER_SRC_REF" ] || { echo "checkout bukan $WRAPPER_SRC_REF"; exit 1; }

# banner/build_wayland_wrapper.sh membangun, mem-patch, dan memeriksa .so (NEEDED, SONAME, impor wl_*, string patch).
OUT_DIR="$W/_out" WORK_DIR="$W/_work" bash src/banner/build_wayland_wrapper.sh
[ -s "$W/_out/libvulkan_wrapper.so" ] || { echo "libvulkan_wrapper.so tidak terbentuk"; exit 1; }

mkdir -p pkg/usr/lib/wayland-wrapper
cp "$W/_out/libvulkan_wrapper.so" pkg/usr/lib/wayland-wrapper/libvulkan_wrapper.so
tar -C pkg -cf - . | zstd -19 -o "$OUT/wrapper-wayland.tzst"
cp "$W/_out/"*.txt "$W/_out/"*.sha256 "$OUT/" 2>/dev/null || true
echo "OK: $OUT/wrapper-wayland.tzst ($(du -h "$OUT/wrapper-wayland.tzst" | cut -f1))"
