#!/bin/sh
# Berjalan DI DALAM kontainer debian:<suite> arm64 (dipanggil build.sh). Membangun Zink dari Mesa dengan
# /src/zink-dri3.patch, lalu membungkus libgallium-<versi>.so, libGLX_mesa.so.0 dan libEGL_mesa.so.0 sebagai
# /out/zink-dri3-<versi>.tzst. Hanya driver Zink (tanpa llvmpipe, tanpa driver Vulkan): Zink rootfs tetap ada sebagai
# fallback, dan driver Vulkan (Turnip) datang dari paket lain.
# Env: MESA_REF (tag/cabang), SUITE.
set -eu
: "${MESA_REF:?}"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
# libwayland-egl-backend-dev: wajib untuk EGL dengan platform wayland (meson.build: dependency('wayland-egl-backend')); Turnip tidak
# membangun EGL sehingga job turnip tidak membutuhkannya.
# TIDAK memasang libxcb-keysyms1-dev (lihat turnip-mesa/in-container.sh): dependensi opsional yang menautkan library yang
# tidak ada di rootfs Ubuntu. Tanpa LLVM: Zink tidak membutuhkannya.
apt-get install -y -qq --no-install-recommends \
  ca-certificates git patch python3 python3-mako python3-yaml python3-ply python3-packaging python3-pycparser python3-jinja2 \
  meson ninja-build pkgconf gcc g++ bison flex glslang-tools zstd binutils \
  libdrm-dev libudev-dev libzstd-dev zlib1g-dev libexpat1-dev libelf-dev \
  libx11-dev libx11-xcb-dev libxext-dev libxfixes-dev libxdamage-dev libxrandr-dev libxxf86vm-dev \
  libxcb1-dev libxcb-glx0-dev libxcb-dri3-dev libxcb-present-dev libxcb-shm0-dev libxcb-sync-dev \
  libxcb-xfixes0-dev libxcb-randr0-dev libxshmfence-dev \
  libwayland-dev libwayland-egl-backend-dev wayland-protocols libvulkan-dev libglvnd-dev libffi-dev libxml2-dev

# wayland-scanner: sama seperti turnip-mesa/in-container.sh (scanner versi library sistem, tanpa validasi DTD).
WAYLAND_SCANNER_REF=${WAYLAND_SCANNER_REF:-$(pkg-config --modversion wayland-client)}
git clone -q --depth 1 --branch "$WAYLAND_SCANNER_REF" https://gitlab.freedesktop.org/wayland/wayland.git /wayland
meson setup /wayland/build /wayland --prefix=/usr/local --libdir=lib \
  -Dlibraries=false -Dscanner=true -Ddocumentation=false -Dtests=false -Ddtd_validation=false
ninja -C /wayland/build install
export PATH=/usr/local/bin:$PATH
export PKG_CONFIG_PATH=/usr/local/lib/pkgconfig:/usr/local/share/pkgconfig${PKG_CONFIG_PATH:+:$PKG_CONFIG_PATH}

git clone -q --depth 1 --branch "$MESA_REF" https://gitlab.freedesktop.org/mesa/mesa.git /mesa
cd /mesa
rev=$(git rev-parse --short=8 HEAD)
base=$(tr -d '[:space:]' < VERSION)
case "$MESA_REF" in mesa-*) ver=$base ;; *) ver="$base-$rev" ;; esac
echo "Mesa $ver ($MESA_REF @ $rev)"
# libgallium bernama versi di Mesa 25.1+; versi lebih lama tidak punya megadriver itu dan tidak didukung paket ini
major=${base%%.*}
[ "$major" -ge 25 ] 2>/dev/null || { echo "::error::Mesa $base terlalu lama (butuh libgallium-<versi>.so, Mesa 25.1+)" >&2; exit 1; }

# Patch EGL/X11: Zink + Kopper tidak gagal saat server menolak DRI3Open. Bila upstream sudah memuat perbaikan yang sama
# (patch ter-reverse dengan bersih) dilewati; bila konteksnya tidak cocok build DIGAGALKAN: tanpa patch ini
# LIBGL_KOPPER_DRI2 tetap dibutuhkan, padahal aplikasi akan berhenti memasangnya untuk paket ini.
if patch -p1 -R --dry-run -s -f < /src/zink-dri3.patch >/dev/null 2>&1; then
  echo "zink-dri3.patch: perbaikan sudah ada di upstream ($MESA_REF), dilewati"
elif patch -p1 -F2 --dry-run -s -f < /src/zink-dri3.patch >/dev/null 2>&1; then
  patch -p1 -F2 -s < /src/zink-dri3.patch
  echo "zink-dri3.patch diterapkan"
else
  echo "::error::zink-dri3.patch tidak cocok dengan $MESA_REF" >&2
  exit 1
fi

# Hanya opsi yang ada di meson.options versi ini (beberapa dihapus/diganti antar rilis, mis. gallium-vdpau/xa).
args=""
add() {
  if python3 - "$1" <<'PY'
import re, sys
t = open("meson.options", encoding="utf-8").read()
sys.exit(0 if sys.argv[1] in re.findall(r"option\(\s*'([^']+)'", t) else 1)
PY
  then args="$args -D$1=$2"; else echo "opsi $1 tidak ada di $MESA_REF; dilewati"; fi
}
add gallium-drivers zink
add vulkan-drivers ""
add platforms x11,wayland
add glx dri
add egl enabled
add gbm disabled
add gles1 disabled
add gles2 enabled
add opengl true
add glvnd enabled
add llvm disabled
add valgrind disabled
add libunwind disabled
add lmsensors disabled
add video-codecs ""
add vulkan-layers ""
add tools ""
add gallium-va disabled
add gallium-vdpau disabled
add gallium-xa disabled
add xlib-lease disabled
add intel-rt disabled
add build-tests false
echo "meson args:$args"
# shellcheck disable=SC2086
meson setup build --prefix=/usr --libdir=lib/aarch64-linux-gnu --buildtype=release -Dstrip=true -Db_ndebug=true $args

# -k 0: teruskan target lain walau ada yang gagal, supaya SEMUA error terlihat dalam satu run
if ninja -C build -k 0 > /tmp/ninja.log 2>&1; then
  tail -n 5 /tmp/ninja.log
else
  echo "=================== ninja GAGAL: daftar error ==================="
  grep -E 'error:|FAILED:|undefined reference|fatal error' /tmp/ninja.log | sort -u | head -80
  echo "=================== ekor log ==================="
  tail -n 15 /tmp/ninja.log
  exit 1
fi
rm -rf /stage
DESTDIR=/stage ninja -C build install > /tmp/install.log 2>&1 || { tail -n 30 /tmp/install.log; exit 1; }

libdir=/stage/usr/lib/aarch64-linux-gnu
gal=$(ls "$libdir"/libgallium-*.so 2>/dev/null | head -n 1 || true)
[ -n "$gal" ] || { echo "::error::libgallium-<versi>.so tidak terbentuk di $libdir" >&2; ls -R /stage | head -60; exit 1; }
glx=$(ls "$libdir"/libGLX_mesa.so.0 2>/dev/null | head -n 1 || true)
egl=$(ls "$libdir"/libEGL_mesa.so.0 2>/dev/null | head -n 1 || true)
[ -n "$glx" ] && [ -n "$egl" ] || { echo "::error::libGLX_mesa.so.0 / libEGL_mesa.so.0 tidak terbentuk (glvnd tidak aktif?)" >&2; ls -R /stage | head -60; exit 1; }

# Library yang dibutuhkan hasil build. Harus ada di rootfs guest; yang tidak lazim sengaja digagalkan di sini daripada
# baru ketahuan di perangkat sebagai "failed to create drawable"/jatuh ke llvmpipe.
for so in "$gal" "$glx" "$egl"; do
  echo "NEEDED $(basename "$so"):"
  readelf -d "$so" | grep NEEDED | sed 's/^.*\[\(.*\)\]/   \1/'
  if readelf -d "$so" | grep NEEDED | grep -q -E 'keysyms|LLVM'; then
    echo "::error::$so menautkan library yang tidak ada di rootfs (keysyms/LLVM)" >&2
    exit 1
  fi
done
# libGLX_mesa/libEGL_mesa harus menaut langsung ke libgallium (Mesa 26: tidak ada dlopen dri/zink_dri.so)
readelf -d "$glx" | grep -q "libgallium" || { echo "::error::libGLX_mesa tidak menaut libgallium; tata letak Mesa berubah, paket perlu disesuaikan" >&2; exit 1; }
strings -a "$gal" | grep -q -i zink || { echo "::error::libgallium tidak berisi Zink" >&2; exit 1; }

stage=/tmp/pkg; rm -rf "$stage"; mkdir -p "$stage"
cp -L "$gal" "$stage/$(basename "$gal")"
cp -L "$glx" "$stage/libGLX_mesa.so.0"
cp -L "$egl" "$stage/libEGL_mesa.so.0"
# glapi terpisah ada di Mesa lama; di 26.x menyatu di libgallium
[ -e "$libdir/libglapi.so.0" ] && cp -L "$libdir/libglapi.so.0" "$stage/libglapi.so.0" || true
printf '{\n  "name": "Zink DRI3 Mesa %s",\n  "driverVersion": "%s",\n  "source": "mesa",\n  "ref": "%s",\n  "libc": "glibc"\n}\n' "$ver" "$ver" "$MESA_REF" > "$stage/meta.json"

# nama berkas = id paket di aplikasi (aman untuk path)
safe=$(printf '%s' "$ver" | tr -c 'A-Za-z0-9._-' '_')
mkdir -p /out
( cd "$stage" && tar -cf - . ) | zstd -19 -T0 -q -f -o "/out/zink-dri3-$safe.tzst"
zstd -t "/out/zink-dri3-$safe.tzst"
echo "$ver" > /out/version.txt
ls -lh /out
