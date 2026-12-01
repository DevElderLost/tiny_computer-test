#!/bin/sh
# Membangun Freedreno OpenGL (libGL.so.1 glibc aarch64: Gallium freedreno + backend KGSL + winsys GLX Xlib) dari
# StevenMXZ/Freedreno (sumber Freedreno milik Winlator-Ludashi) di kontainer Debian arm64 -- jalur yang sama dengan Turnip.
#   extra/freedreno-gl/build.sh [ref-FREEDRENO=main] <folder-keluaran>
# Hasil: <folder-keluaran>/freedreno-gl-<versi>.tzst (+ version.txt). Berisi libGL.so.1 + meta.json.
# Di runner arm64 (ubuntu-24.04-arm) berjalan native; di x86 butuh QEMU binfmt dan sangat lambat.
# Env: FREEDRENO_REPO (default https://github.com/StevenMXZ/Freedreno.git), FREEDRENO_SUITE (default trixie; samakan
# dengan rootfs Debian aplikasi).
set -eu
if [ "$#" -ge 2 ]; then ref=$1; out=$2; else ref=main; out=${1:?usage: build.sh [ref] <output dir>}; fi
here=$(cd "$(dirname "$0")" && pwd)
suite=${FREEDRENO_SUITE:-trixie}
repo=${FREEDRENO_REPO:-https://github.com/StevenMXZ/Freedreno.git}
mkdir -p "$out"
out=$(cd "$out" && pwd)
echo "Freedreno $repo @ $ref (Debian $suite)"
docker run --rm --platform linux/arm64 \
  -e FD_REF="$ref" -e FD_REPO="$repo" \
  -v "$here":/src:ro -v "$out":/out \
  "debian:$suite" sh /src/in-container.sh
ls "$out"/freedreno-gl-*.tzst >/dev/null
echo "OK: $(cat "$out/version.txt")"
