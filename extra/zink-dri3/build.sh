#!/bin/sh
# Membangun Zink custom (libgallium-<versi>.so + libGLX_mesa.so.0 + libEGL_mesa.so.0, aarch64 glibc) dari Mesa +
# extra/zink-dri3/zink-dri3.patch di kontainer Debian arm64.
#   extra/zink-dri3/build.sh <26|27|x.y.z> <folder-keluaran>
# Hasil: <folder-keluaran>/zink-dri3-<versi>.tzst (+ version.txt). "26"/"27" = rilis terbaru seri itu
# (lihat extra/turnip-mesa/resolve-version.sh, dipakai bersama).
# Di runner arm64 (ubuntu-24.04-arm) berjalan native; di x86 butuh QEMU binfmt dan sangat lambat.
# Env: ZINK_SUITE (default = TURNIP_SUITE atau trixie; samakan dengan rootfs aplikasi).
set -eu
spec=${1:?usage: build.sh <26|27|x.y.z> <output dir>}
out=${2:?usage: build.sh <26|27|x.y.z> <output dir>}
here=$(cd "$(dirname "$0")" && pwd)
suite=${ZINK_SUITE:-${TURNIP_SUITE:-trixie}}
eval "$(sh "$here/../turnip-mesa/resolve-version.sh" "$spec" | grep -E '^(ref|rev)=')"
mkdir -p "$out"
out=$(cd "$out" && pwd)
echo "Mesa $spec -> $ref ($rev)"
docker run --rm --platform linux/arm64 \
  -e MESA_REF="$ref" -e SUITE="$suite" \
  -v "$here":/src:ro -v "$out":/out \
  "debian:$suite" sh /src/in-container.sh
ls "$out"/zink-dri3-*.tzst >/dev/null
echo "OK: $(cat "$out/version.txt")"
