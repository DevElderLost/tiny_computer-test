#!/bin/sh
# Membangun lapisan Vulkan VK_LAYER_TINY_features (aarch64, glibc) untuk rootfs Debian di dalam Tiny Computer.
#   extra/vkfeatures/build.sh <folder-keluaran>
# Hanya butuh HEADER Vulkan (libvulkan-dev: vulkan/vulkan.h dan vulkan/vk_layer.h); lapisan tidak ditautkan ke
# libvulkan karena loader guest yang memuatnya. Keluaran: libVkLayer_tiny_features.so + VkLayer_tiny_features.json.
# CI menaruhnya di assets/vkfeatures/, Rootfs.ensureVkLayer menyalinnya ke tiny/extra/vkfeatures.
# Untuk uji di PC: CC=gcc.
set -eu
out=${1:?usage: build.sh <output dir>}
here=$(dirname "$0")
mkdir -p "$out"
CC=${CC:-aarch64-linux-gnu-gcc}
"$CC" -shared -fPIC -O2 -Wall -Wextra -Wno-unused-parameter -std=gnu11 -fvisibility=hidden -idirafter /usr/include \
  -o "$out/libVkLayer_tiny_features.so" "$here/vkfeatures.c" -lpthread
${STRIP:-aarch64-linux-gnu-strip} --strip-unneeded "$out/libVkLayer_tiny_features.so" 2>/dev/null || true
cp "$here/VkLayer_tiny_features.json" "$out/VkLayer_tiny_features.json"
echo "OK: $out/libVkLayer_tiny_features.so"
