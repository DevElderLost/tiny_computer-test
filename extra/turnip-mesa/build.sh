#!/bin/sh
# Membangun Turnip (libvulkan_freedreno.so, aarch64 glibc) dari Mesa + extra/turnip.patch di kontainer Debian arm64.
#   extra/turnip-mesa/build.sh <25.1.0|26|27> <folder-keluaran>
# Hasil: <folder-keluaran>/turnip-mesa-<versi>.tzst (+ version.txt). "26"/"27" = rilis terbaru seri itu (lihat resolve-version.sh).
# Di runner arm64 (ubuntu-24.04-arm) berjalan native; di x86 butuh QEMU binfmt (docker/setup-qemu-action) dan sangat lambat.
# Env: TURNIP_SUITE (default trixie; samakan dengan rootfs Debian aplikasi).
set -eu
spec=${1:?usage: build.sh <25.1.0|26|27> <output dir>}
out=${2:?usage: build.sh <25.1.0|26|27> <output dir>}
here=$(cd "$(dirname "$0")" && pwd)
suite=${TURNIP_SUITE:-trixie}
eval "$(sh "$here/resolve-version.sh" "$spec" | grep -E '^(ref|rev)=')"
mkdir -p "$out"
out=$(cd "$out" && pwd)
echo "Mesa $spec -> $ref ($rev)"
docker run --rm --platform linux/arm64 \
  -e MESA_REF="$ref" -e SUITE="$suite" \
  -v "$here":/src:ro -v "$here/../turnip.patch":/turnip.patch:ro -v "$out":/out \
  "debian:$suite" sh /src/in-container.sh
ls "$out"/turnip-mesa-*.tzst >/dev/null
echo "OK: $(cat "$out/version.txt")"
