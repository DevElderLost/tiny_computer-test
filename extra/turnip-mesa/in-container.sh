#!/bin/sh
# Berjalan DI DALAM kontainer debian:<suite> arm64 (dipanggil build.sh). Membangun libvulkan_freedreno.so (Turnip, glibc
# aarch64) dari Mesa dengan /turnip.patch, lalu membungkusnya sebagai /out/turnip-mesa-<versi>.tzst.
# Env: MESA_REF (tag/cabang), SUITE.
set -eu
: "${MESA_REF:?}"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
# TIDAK memasang libxcb-keysyms1-dev: dependensi itu opsional di Mesa, tetapi bila ada library hasil build menautkan
# libxcb-keysyms.so.1 yang tidak ada di rootfs (mis. Ubuntu 26.04) -> dlopen gagal -> Zink: VK_ERROR_INCOMPATIBLE_DRIVER.
apt-get install -y -qq --no-install-recommends \
  ca-certificates git patch python3 python3-mako python3-yaml python3-ply python3-packaging python3-pycparser python3-jinja2 \
  meson ninja-build pkgconf gcc g++ bison flex glslang-tools zstd \
  libdrm-dev libudev-dev libzstd-dev zlib1g-dev libexpat1-dev libelf-dev \
  libx11-dev libx11-xcb-dev libxcb1-dev libxcb-dri3-dev libxcb-present-dev libxcb-shm0-dev libxcb-sync-dev \
  libxcb-xfixes0-dev libxcb-randr0-dev libxshmfence-dev libxrandr-dev libxxf86vm-dev \
  libwayland-dev wayland-protocols libvulkan-dev libexpat1-dev libffi-dev libxml2-dev

# wayland-scanner bawaan trixie memvalidasi XML terhadap DTD lamanya, sehingga protokol baru (atribut `frozen`, mis.
# color-management-v1 di wayland-protocols 1.49/1.50 yang diunduh Mesa 26/27) ditolak dengan --strict. Mesa juga
# mewajibkan versi scanner SAMA PERSIS dengan libwayland-client sistem. Jadi: bangun scanner versi yang sama dengan
# library sistem (hanya scanner, tanpa library) tetapi tanpa validasi DTD. Library tetap dari sistem -> cocok dengan rootfs.
WAYLAND_SCANNER_REF=${WAYLAND_SCANNER_REF:-$(pkg-config --modversion wayland-client)}
git clone -q --depth 1 --branch "$WAYLAND_SCANNER_REF" https://gitlab.freedesktop.org/wayland/wayland.git /wayland
meson setup /wayland/build /wayland --prefix=/usr/local --libdir=lib \
  -Dlibraries=false -Dscanner=true -Ddocumentation=false -Dtests=false -Ddtd_validation=false
ninja -C /wayland/build install
export PATH=/usr/local/bin:$PATH
export PKG_CONFIG_PATH=/usr/local/lib/pkgconfig:/usr/local/share/pkgconfig${PKG_CONFIG_PATH:+:$PKG_CONFIG_PATH}
echo "wayland-scanner $(wayland-scanner --version 2>&1) / wayland-client $(pkg-config --modversion wayland-client)"

git clone -q --depth 1 --branch "$MESA_REF" https://gitlab.freedesktop.org/mesa/mesa.git /mesa
cd /mesa
rev=$(git rev-parse --short=8 HEAD)
base=$(tr -d '[:space:]' < VERSION)
case "$MESA_REF" in mesa-*) ver=$base ;; *) ver="$base-$rev" ;; esac
echo "Mesa $ver ($MESA_REF @ $rev)"

python3 /src/apply-patch.py /turnip.patch /mesa

meson setup build \
  --buildtype=release -Dstrip=true -Db_ndebug=true \
  -Dvulkan-drivers=freedreno -Dfreedreno-kmds=msm,kgsl \
  -Dgallium-drivers= -Dplatforms=x11,wayland \
  -Dglx=disabled -Degl=disabled -Dgbm=disabled -Dgles1=disabled -Dgles2=disabled -Dopengl=false \
  -Dllvm=disabled -Dvalgrind=disabled -Dlibunwind=disabled -Dlmsensors=disabled \
  -Dvulkan-layers= -Dvideo-codecs= -Dtools= -Dbuild-tests=false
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

so=build/src/freedreno/vulkan/libvulkan_freedreno.so
[ -s "$so" ] || { echo "::error::$so tidak terbentuk" >&2; exit 1; }
aarch64-linux-gnu-strip "$so" 2>/dev/null || strip "$so" 2>/dev/null || true

# Library yang dibutuhkan hasil build. Harus ada di rootfs guest; yang tidak lazim sengaja digagalkan di sini daripada
# baru ketahuan di perangkat sebagai VK_ERROR_INCOMPATIBLE_DRIVER.
echo "NEEDED $so:"
readelf -d "$so" | grep NEEDED | sed 's/^.*\[\(.*\)\]/   \1/'
if readelf -d "$so" | grep NEEDED | grep -q -E 'keysyms'; then
  echo "::error::$so menautkan libxcb-keysyms (tidak ada di rootfs); hapus paket dev-nya dari kontainer build" >&2
  exit 1
fi

stage=/tmp/stage; rm -rf "$stage"; mkdir -p "$stage"
cp "$so" "$stage/libvulkan_freedreno.so"
printf '{\n  "name": "Turnip Mesa %s",\n  "driverVersion": "%s",\n  "source": "mesa",\n  "ref": "%s",\n  "libc": "glibc"\n}\n' "$ver" "$ver" "$MESA_REF" > "$stage/meta.json"

# nama berkas = id driver di aplikasi (aman untuk path)
safe=$(printf '%s' "$ver" | tr -c 'A-Za-z0-9._-' '_')
mkdir -p /out
tar -C "$stage" -cf - libvulkan_freedreno.so meta.json | zstd -19 -T0 -q -f -o "/out/turnip-mesa-$safe.tzst"
zstd -t "/out/turnip-mesa-$safe.tzst"
echo "$ver" > /out/version.txt
ls -lh /out
