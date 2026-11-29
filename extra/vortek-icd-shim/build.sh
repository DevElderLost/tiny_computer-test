#!/bin/sh
# Membangun shim ICD Vortek guest (aarch64, glibc), antarmuka loader v5:
#   extra/vortek-icd-shim/build.sh <folder-keluaran>
# Keluaran: libvulkan_vortek_shim.so. CI menaruhnya di assets/vortek/; VortekRenderer.installGuest memasangnya sebagai
# /usr/lib/libvulkan_vortek.so dan ICD asli (libvulkan_vortek.so aset) sebagai /usr/lib/libvulkan_vortek_core.so.
# Tidak butuh header Vulkan. Untuk uji di PC: CC=gcc STRIP=strip.
set -eu
out=${1:?usage: build.sh <output dir>}
here=$(dirname "$0")
mkdir -p "$out"
CC=${CC:-aarch64-linux-gnu-gcc}
tmp="$out/.libvulkan_vortek_shim.so.tmp"
rm -f "$tmp"
"$CC" -shared -fPIC -O2 -Wall -Wextra -std=gnu11 -fvisibility=hidden \
  -o "$tmp" "$here/vortek_icd_shim.c" -ldl -lpthread
${STRIP:-aarch64-linux-gnu-strip} --strip-unneeded "$tmp" 2>/dev/null || true
mv "$tmp" "$out/libvulkan_vortek_shim.so"
echo "OK: $out/libvulkan_vortek_shim.so"
