#!/usr/bin/env bash
# Membangun libasound_module_pcm_tinyaudio.so (plugin ALSA "tinyaudio" untuk Wine di Winlator, arm64 BIONIC) dengan NDK.
#   extra/directsound/build.sh <folder-keluaran>
# Hasil: <out>/libasound_module_pcm_tinyaudio.so -> dibundel ke app/src/main/assets/directsound/ oleh build.yml.
#
# Plugin hanya butuh HEADER alsa (paket libasound2-dev di runner). Simbol snd_* diselesaikan saat dimuat oleh libasound.so.2
# milik imagefs, tetapi pemuat bionic hanya mencari simbol di pustaka NEEDED plugin itu sendiri, jadi plugin ditautkan ke
# stub libasound.so.2 (hanya untuk link; stub TIDAK dibundel).
set -euo pipefail
OUT=$(mkdir -p "${1:?usage: build.sh <out dir>}" && cd "$1" && pwd)
HERE=$(cd "$(dirname "$0")" && pwd)
NDK=${ANDROID_NDK_ROOT:-${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}}
[ -n "$NDK" ] && [ -d "$NDK" ] || { echo "ANDROID_NDK_ROOT tidak ditemukan"; exit 1; }
CC=${CC:-$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang}
[ -x "$CC" ] || { echo "compiler NDK tidak ada: $CC"; exit 1; }
[ -f /usr/include/alsa/pcm_external.h ] || { echo "header ALSA host tidak ada (apt: libasound2-dev)"; exit 1; }
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT

# 1) Objek plugin. -idirafter: header ALSA host dicari TERAKHIR, header libc tetap dari sysroot bionic.
"$CC" -c -fPIC -DPIC -O2 -Wall -Wextra -Wno-unused-parameter -std=gnu11 -idirafter /usr/include \
  -o "$W/plugin.o" "$HERE/libasound_module_pcm_tinyaudio.c"

# 1b) Penjaga: plugin tidak boleh bergantung pada simbol baru yang tidak ada di libasound imagefs.
if "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm" -u "$W/plugin.o" | grep -q "snd_lib_log"; then
  echo "plugin memakai snd_lib_log (tidak ada di libasound imagefs); gunakan SNDERR kustom"; exit 1
fi

# 2) Stub libasound.so.2 dari simbol yang tidak terdefinisi di plugin (snd_lib_error adalah variabel, sisanya fungsi).
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm" -u "$W/plugin.o" | awk '$2 ~ /^_?snd_/ {print $2}' | sort -u > "$W/syms.txt" || true
{
  while read -r sym; do
    [ -z "$sym" ] && continue
    if [ "$sym" = "snd_lib_error" ]; then echo "void *snd_lib_error;"; else echo "void $sym(void) {}"; fi
  done < "$W/syms.txt"
} > "$W/stub.c"
"$CC" -shared -fPIC -Wl,-soname,libasound.so.2 -o "$W/libasound.so.2" "$W/stub.c"

# 3) Plugin: NEEDED libasound.so.2 (stub), tanpa versi simbol.
"$CC" -shared -fPIC -Wl,--no-undefined -Wl,-soname,libasound_module_pcm_tinyaudio.so \
  -o "$OUT/libasound_module_pcm_tinyaudio.so" "$W/plugin.o" "$W/libasound.so.2" -L"$W"
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$OUT/libasound_module_pcm_tinyaudio.so" 2>/dev/null || true
echo "OK: $OUT/libasound_module_pcm_tinyaudio.so"
