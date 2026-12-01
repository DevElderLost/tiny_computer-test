#!/bin/sh
# Berjalan DI DALAM kontainer debian:<suite> arm64 (dipanggil build.sh). Membangun libGL.so.1 (glibc aarch64) dari
# StevenMXZ/Freedreno: seri patch `patches/series` di repo itu (Freedreno gallium + backend KGSL + presentasi lewat
# winsys GLX Xlib) diterapkan ke pohon Mesa-nya, lalu di-build NATIVE glibc -- bukan cross-compile NDK seperti di
# patches/build.sh (itu untuk Winlator bionic).
#
# Bedanya dengan build bionic Winlator, semuanya sudah ditangani kode itu sendiri lewat DETECT_OS_ANDROID:
#   - tanpa gralloc/AHardwareBuffer: backend KGSL tidak mengiklankan FD_FEATURE_SHARED_IMAGE, sehingga winsys Xlib tidak
#     memakai jalur DRI3 (impor AHardwareBuffer lewat soket Android tidak ada di guest glibc) dan jatuh ke
#     XShmPutImage/XPutImage;
#   - tanpa -landroid-sysvshm/-llog/-lsync/-lc++_shared (hanya untuk host_machine.system() == 'android').
# Env: FD_REF (cabang/tag, default main), FD_REPO.
set -eu
: "${FD_REF:=main}"
: "${FD_REPO:=https://github.com/StevenMXZ/Freedreno.git}"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
# TIDAK memasang libxcb-keysyms1-dev (lihat catatan di extra/turnip-mesa/in-container.sh): dependensi opsional yang
# kalau terdeteksi membuat libGL menautkan library yang tidak ada di rootfs.
apt-get install -y -qq --no-install-recommends \
  ca-certificates git patch python3 python3-mako python3-yaml python3-ply python3-packaging python3-pycparser python3-jinja2 \
  meson ninja-build pkgconf gcc g++ bison flex zstd patchelf binutils \
  libdrm-dev libudev-dev libzstd-dev zlib1g-dev libexpat1-dev libelf-dev \
  libx11-dev libx11-xcb-dev libxext-dev libxcb1-dev libxcb-dri3-dev libxcb-present-dev libxcb-shm0-dev libxcb-sync-dev \
  libxcb-xfixes0-dev libxcb-randr0-dev libxshmfence-dev libxxf86vm-dev libxrandr-dev

git clone -q --depth 1 --branch "$FD_REF" "$FD_REPO" /fd
cd /fd
rev=$(git rev-parse --short=8 HEAD)
base=$(tr -d '[:space:]' < VERSION)
ver="$base-$rev"
echo "Freedreno Mesa $ver ($FD_REF @ $rev)"

# Seri patch (urutan patches/series). Cabang yang sudah membawa seri itu ter-commit dilewati (sudah diterapkan).
[ -f patches/series ] || { echo "::error::patches/series tidak ada di $FD_REPO@$FD_REF (pakai cabang main)" >&2; exit 1; }
while read -r p; do
  [ -n "$p" ] || continue
  [ -f "patches/$p" ] || { echo "::error::patches/$p ada di series tetapi tidak ada berkasnya" >&2; exit 1; }
  if git apply --check "patches/$p" 2>/dev/null; then
    echo "applying $p"; git apply "patches/$p"
  elif git apply --reverse --check "patches/$p" 2>/dev/null; then
    echo "skip $p (sudah diterapkan)"
  else
    echo "::error::patches/$p tidak cocok dengan checkout ini" >&2; git apply --verbose "patches/$p" || true; exit 1
  fi
done < patches/series
# Patch tambahan khusus glibc milik Tiny Computer (opsional; belum diperlukan).
for p in /src/glibc-*.patch; do
  [ -f "$p" ] || continue
  echo "applying $(basename "$p")"; git apply "$p"
done

# GALLIUM_DRIVER=freedreno wajib saat dijalankan (xlib: tidak ada driver implisit); diatur oleh app (FreedrenoGl.envOpt).
meson setup build \
  --buildtype=release -Dstrip=true -Db_ndebug=true \
  -Dgallium-drivers=freedreno -Dvulkan-drivers= -Dfreedreno-kmds=kgsl \
  -Dglx=xlib -Dplatforms=x11 -Dxlib-lease=disabled \
  -Degl=disabled -Dgbm=disabled -Dgles1=disabled -Dgles2=disabled -Dopengl=true \
  -Dglvnd=disabled -Dllvm=disabled -Dxmlconfig=disabled -Dzstd=enabled \
  -Dlibunwind=disabled -Dvalgrind=disabled -Dlmsensors=disabled \
  -Dvulkan-layers= -Dvideo-codecs= -Dtools= -Dbuild-tests=false
# -k 0: teruskan target lain walau ada yang gagal, supaya SEMUA error terlihat dalam satu run
target=src/gallium/targets/libgl-xlib/libGL.so.1.5.0
if ninja -C build -k 0 "$target" > /tmp/ninja.log 2>&1; then
  tail -n 5 /tmp/ninja.log
else
  echo "=================== ninja GAGAL: daftar error ==================="
  grep -E 'error:|FAILED:|undefined reference|fatal error' /tmp/ninja.log | sort -u | head -80
  echo "=================== ekor log ==================="
  tail -n 15 /tmp/ninja.log
  exit 1
fi

so=build/$target
[ -s "$so" ] || { echo "::error::$so tidak terbentuk" >&2; exit 1; }
stage=/tmp/stage; rm -rf "$stage"; mkdir -p "$stage"
cp "$so" "$stage/libGL.so.1"
strip --strip-all "$stage/libGL.so.1"
patchelf --set-soname libGL.so.1 "$stage/libGL.so.1"
patchelf --remove-rpath "$stage/libGL.so.1"
gl="$stage/libGL.so.1"

# ---- verifikasi: gagal di sini, bukan baru ketahuan di perangkat ----
fail=0
check() { if [ "$2" = ok ]; then echo "  ok    $1"; else echo "  FAIL  $1"; fail=1; fi; }
echo "NEEDED $gl:"; readelf -d "$gl" | grep NEEDED | sed 's/^.*\[\(.*\)\]/   \1/'
needed=$(readelf -d "$gl" | grep NEEDED)
case $needed in *"[libc.so.6]"*) check "glibc (libc.so.6)" ok ;; *) check "glibc (libc.so.6)" no ;; esac
case $needed in *keysyms*|*android*|*liblog*|*libsync*|*sysvshm*|*c++_shared*) check "tanpa dependensi Android/keysyms" no ;; *) check "tanpa dependensi Android/keysyms" ok ;; esac
for l in libxcb-dri3 libxcb-present libxcb-sync libX11-xcb; do
  case $needed in *"[$l.so"*) check "menaut $l" ok ;; *) check "menaut $l" no ;; esac
done
readelf -d "$gl" | grep -qE 'RUNPATH|RPATH' && check "tanpa RUNPATH/RPATH" no || check "tanpa RUNPATH/RPATH" ok
readelf -d "$gl" | grep -q 'SONAME.*\[libGL\.so\.1\]' && check "soname libGL.so.1" ok || check "soname libGL.so.1" no
strs=$(strings "$gl")
for s in /dev/kgsl-3d0 XLIB_NO_SHM XLIB_DRI3_MEMFD; do
  [ "$(printf '%s\n' "$strs" | grep -cx -- "$s")" -gt 0 ] && check "berisi $s" ok || check "berisi $s" no
done
for sym in glGetString glXMakeCurrent glXGetProcAddressARB glXSwapBuffers; do
  readelf --dyn-syms "$gl" | grep -q " $sym\$" && check "mengekspor $sym" ok || check "mengekspor $sym" no
done
[ "$fail" = 0 ] || { echo "::error::verifikasi libGL gagal" >&2; exit 1; }

printf '{\n  "kind": "freedreno-gl",\n  "name": "Freedreno OpenGL",\n  "driverVersion": "%s",\n  "source": "StevenMXZ/Freedreno",\n  "ref": "%s",\n  "libc": "glibc",\n  "libraryName": "libGL.so.1"\n}\n' "$ver" "$FD_REF" > "$stage/meta.json"
safe=$(printf '%s' "$ver" | tr -c 'A-Za-z0-9._-' '_')
mkdir -p /out
tar -C "$stage" -cf - libGL.so.1 meta.json | zstd -19 -T0 -q -f -o "/out/freedreno-gl-$safe.tzst"
zstd -t "/out/freedreno-gl-$safe.tzst"
echo "$ver" > /out/version.txt
ls -lh /out
