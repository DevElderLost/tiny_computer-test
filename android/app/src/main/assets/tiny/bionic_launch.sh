#!/system/bin/sh
# Tiny Computer: program Windows di Wine bionic (paket DroidDeck-Bionic) LANGSUNG di Android, tanpa proot.
# Disalin dari asset oleh BionicWine.kt dan dijalankan lewat /system/bin/sh. Argumen = argumen program Windows.
# Diturunkan dari tools/bionic-runtime/tool/launch.sh (DroidDeck, GPL-3.0) tanpa Steam, gamescope, dan handoff proses.
#
# Masukan (variabel lingkungan dari BionicWine.kt):
#   TINY_BIONIC_TOOL     folder paket DroidDeck-Bionic-* (berisi files/ dan bionic/)
#   TINY_BIONIC_COMPAT   folder data prefix (pfx/, log)
#   TINY_BIONIC_RUNTIME  folder tmp kontainer = /tmp guest: soket wayland-0 dan .X11-unix
#   TINY_BIONIC_EXE      path program (path host Android atau path Windows)
#   TINY_BIONIC_GFX      wayland | zink | vortek
#   TINY_BIONIC_LOG      (opsional) berkas log; bawaan $COMPAT/tiny-bionic.log
#   TINY_BIONIC_DESKTOP  (opsional) NAMA,LxT: jalankan lewat `explorer /desktop=...` (bawaan BionicWine.kt: shell,<ukuran layar>; 0/off = langsung)
#   TINY_BIONIC_DRV      folder driver Turnip Android (adrenotools), berakhiran "/"
#   TINY_BIONIC_DRVLIB   nama library driver (meta.json libraryName)
#   TINY_BIONIC_AUDIO    port PulseAudio TCP (tiny: 4718)
#   TINY_BIONIC_VORTEK_ICD (opsional) manifest ICD klien Vortek versi bionic
#   TINY_BIONIC_VORTEK_SOCK (opsional) soket renderer Vortek di host
TOOL=${TINY_BIONIC_TOOL:?TINY_BIONIC_TOOL kosong}
COMPAT=${TINY_BIONIC_COMPAT:?TINY_BIONIC_COMPAT kosong}
RTD=${TINY_BIONIC_RUNTIME:?TINY_BIONIC_RUNTIME kosong}
EXE=${TINY_BIONIC_EXE:?TINY_BIONIC_EXE kosong}
GFX=${TINY_BIONIC_GFX:-wayland}
F=$TOOL/files
PACK=$F/runtime
# Proton .wcp impor menimpa Wine bawaan; runtime (adapter, preload, pustaka) tetap milik paket DroidDeck
WD=${TINY_BIONIC_WINE_DIR:-$F}
# Tata letak Wine: bin/lib/share di akar paket, atau (build proton-wayland-test) di arm64-v8a/{bin,lib,share} dengan
# symlink di akar yang bisa putus/tidak ada. Dipakai jalur normal bila ada, bila tidak diperiksa jalur arm64-v8a.
WBIN=$WD/bin; WLIB=$WD/lib; WSHARE=$WD/share
for _a in arm64-v8a aarch64; do
  [ -e "$WBIN/wineserver" ] || { [ -e "$WD/$_a/bin/wineserver" ] && WBIN=$WD/$_a/bin; }
  [ -d "$WLIB/wine/aarch64-unix" ] || { [ -d "$WD/$_a/lib/wine/aarch64-unix" ] && WLIB=$WD/$_a/lib; }
  [ -e "$WSHARE/wine/wine.inf" ] || { [ -e "$WD/$_a/share/wine/wine.inf" ] && WSHARE=$WD/$_a/share; }
done
LINKER=/system/bin/linker64
VERSION=$(awk '{print $2}' "$TOOL/version" 2>/dev/null)
[ "$WD" = "$F" ] || VERSION="$VERSION+${TINY_BIONIC_WINE_NAME:-import}"
# DXVK/VKD3D impor ikut menentukan penanda prefix, supaya ganti versi menautkan ulang DLL-nya
[ -z "${TINY_BIONIC_DXVK_DIR:-}" ] || VERSION="$VERSION+dxvk=${TINY_BIONIC_DXVK_DIR##*/}"
[ -z "${TINY_BIONIC_VKD3D_DIR:-}" ] || VERSION="$VERSION+vkd3d=${TINY_BIONIC_VKD3D_DIR##*/}"

# Emulator x86 (FEX atau Cross86) TIDAK masuk penanda prefix: bergantian lewat apply_emulator tanpa menyiapkan ulang prefix.

mkdir -p "$COMPAT"
LOG=${TINY_BIONIC_LOG:-$COMPAT/tiny-bionic.log}
if ! : >> "$LOG" 2>/dev/null; then LOG=$COMPAT/tiny-bionic.log; fi
[ -f "$LOG" ] && [ -z "${TINY_BIONIC_LOG:-}" ] && mv -f "$LOG" "$LOG.1"
exec >> "$LOG" 2>&1
echo "$(date +%H:%M:%S) $EXE ($VERSION, gfx=$GFX, uid $(id -u))"

# ---------------------------------------------------------------- lingkungan
# Hanya yang dibutuhkan Wine bionic; lingkungan Android aplikasi (ANDROID_ROOT, dst.) diwarisi apa adanya.
export PATH=/system/bin:/system/xbin
export HOME=$COMPAT WINEPREFIX=$COMPAT/pfx TMPDIR=$RTD XDG_RUNTIME_DIR=$RTD LANG=en_US.UTF-8
export USER=steamuser LOGNAME=steamuser
# +seh dan +loaddll: alamat dan register tiap exception serta basis tiap DLL, untuk memetakan crash (mis. c000001d).
# Ganti lewat env shortcut WINEDEBUG=err+all,fixme-all bila log terlalu besar.
export WINEDEBUG=${WINEDEBUG:-err+all,fixme-all,warn+waylanddrv}
export WINE_NEW_NDIS=${WINE_NEW_NDIS:-1}
export XENVIRONMENT=$TOOL/bionic/Xdefaults
export GST_PLUGIN_SYSTEM_PATH=$PACK/lib/gstreamer-1.0 GST_REGISTRY=$COMPAT/gst-registry.bin GST_REGISTRY_FORK=no
export XLOCALEDIR=$PACK/share/X11/locale XKB_CONFIG_ROOT=$PACK/share/X11/xkb
export SSL_CERT_FILE=$PACK/etc/tls/cert.pem SSL_CERT_DIR=$PACK/etc/tls/certs OPENSSL_CONF=$PACK/etc/tls/openssl.cnf
export WINE_ADDITIONAL_CERTS_DIR=$PACK/etc/tls/cert.pem
export ANDROID_SYSVSHM_SERVER=$COMPAT/.no-sysvshm-server
[ -n "${TINY_BIONIC_AUDIO:-}" ] && export PULSE_SERVER=tcp:127.0.0.1:$TINY_BIONIC_AUDIO

# Diagnostik CPU: SIGILL (STATUS_ILLEGAL_INSTRUCTION, c000001d) pada program x86 sering berarti CPU ARMv8.0 tanpa atomik LSE
# (Cortex-A53/A73: Snapdragon 4xx/6xx, mis. 662/665/680/685 dengan Adreno 610) sedangkan paket/FEX memakai instruksi LSE.
CPU_HW=$(grep -m1 -i '^Hardware' /proc/cpuinfo 2>/dev/null | cut -d: -f2)
CPU_NOATOM=$(grep -i '^Features' /proc/cpuinfo 2>/dev/null | grep -vcw atomics)
CPU_FEAT=$(grep -m1 -i '^Features' /proc/cpuinfo 2>/dev/null | cut -d: -f2)
echo "cpu:${CPU_HW} cores=$(grep -ci '^processor' /proc/cpuinfo 2>/dev/null) fitur:${CPU_FEAT}"
if [ "${CPU_NOATOM:-0}" -gt 0 ]; then
  echo "PERINGATAN cpu: $CPU_NOATOM inti TANPA atomik LSE (ARMv8.0); instruksi LSE di FEX/Wine paket ini akan SIGILL"
else
  echo "cpu: semua inti punya atomik LSE"
fi
# Sinkronisasi: ntsync ruang-pengguna (Android tanpa /dev/ntsync) dengan esync sebagai cadangan
export WINENTSYNC=${WINENTSYNC:-1} WINEESYNC=${WINEESYNC:-1}
export NTSYNC_SHM=$COMPAT/ntsync-shm
# Emulator x86: FEX ATAU Cross86, bergantian seperti Winlator (tidak pernah keduanya). Cross86 hanya bila BionicWine.kt
# memilihnya (TINY_BIONIC_EMULATOR=cross86 + DLL-nya lengkap); selain itu FEX. Env shortcut TINY_BIONIC_EMULATOR=fex|cross86 menimpa.
EMUL=fex
if [ "${TINY_BIONIC_EMULATOR:-fex}" = cross86 ] && [ -n "${TINY_BIONIC_EMU_AMD64:-}" ] && [ -n "${TINY_BIONIC_EMU_X86:-}" ] \
   && [ -d "${TINY_BIONIC_X86EMU_DIR:-/nonexistent}" ]; then
  EMUL=cross86
fi
if [ "${TINY_BIONIC_EMULATOR:-}" = box ] && [ -f "${TINY_BIONIC_X86EMU_DIR:-/nonexistent}/aarch64-windows/wowbox64.dll" ]; then
  EMUL=box
fi
if [ "$EMUL" = cross86 ]; then
  # Cross86 aktif: FEX tidak dimuat sama sekali (registry Wow64 dan HODLL menunjuk Cross86; tanpa env FEX_*)
  export HODLL=$TINY_BIONIC_EMU_X86
  echo "emulator x86: Cross86 ($TINY_BIONIC_X86EMU_DIR); FEX tidak dipakai"
else
  export HODLL=${TINY_BIONIC_HODLL:-libwow64fex.dll}
  [ "$EMUL" != box ] || export HODLL=wowbox64.dll
  # Log FEX ke stderr (ikut ke log ini) bila build FEX mendukung
  export FEX_SILENTLOG=${FEX_SILENTLOG:-0} FEX_OUTPUTLOG=${FEX_OUTPUTLOG:-stderr}
  # FEX: bawaan DroidDeck-Proton; FEX_* dari lingkungan shortcut menang
  export FEX_TSOENABLED=${FEX_TSOENABLED:-1} FEX_VECTORTSOENABLED=${FEX_VECTORTSOENABLED:-0} \
    FEX_MEMCPYSETTSOENABLED=${FEX_MEMCPYSETTSOENABLED:-0} FEX_HALFBARRIERTSOENABLED=${FEX_HALFBARRIERTSOENABLED:-1} \
    FEX_X87REDUCEDPRECISION=${FEX_X87REDUCEDPRECISION:-1} FEX_MULTIBLOCK=${FEX_MULTIBLOCK:-1} \
    FEX_MAXINST=${FEX_MAXINST:-500} FEX_DISKCACHE=${FEX_DISKCACHE:-1}
  echo "emulator x86: FEX"
  echo "fex $(env | grep '^FEX_' | sort | tr '\n' ' ')"
  echo "fex build: $(grep -a -o -m1 'FEX-[0-9][0-9.]*[0-9A-Za-z.+-]*' "$WLIB/wine/aarch64-windows/libarm64ecfex.dll" 2>/dev/null | head -1)"
fi

# ---------------------------------------------------------------- grafis
# Vulkan: driver Turnip Android (adrenotools) lewat adapter Wayland bionic-vulkan-wrapper milik paket.
# Tanpa gamescope: tidak ada ENABLE_GAMESCOPE_WSI / VK_ADD_IMPLICIT_LAYER_PATH.
DRV=${TINY_BIONIC_DRV:-}
if [ -n "$DRV" ] && [ -f "$DRV${TINY_BIONIC_DRVLIB:-libvulkan_freedreno.so}" ]; then
  export ADRENOTOOLS_DRIVER_PATH=$DRV ADRENOTOOLS_HOOKS_PATH=$PACK/lib
  export ADRENOTOOLS_DRIVER_NAME=${TINY_BIONIC_DRVLIB:-libvulkan_freedreno.so}
  echo "driver Turnip: $DRV$ADRENOTOOLS_DRIVER_NAME"
else
  echo "PERINGATAN: driver Turnip Android tidak ada ($DRV); adapter memakai libvulkan sistem"
fi
export VK_ICD_FILENAMES=$PACK/adapter/icd.json
# Zero-copy (banner_ahb_v1): compositor memasang global itu, tetapi buffer gralloc game hanya dipakai bila adapter Vulkan Wayland
# (bionic-vulkan-wrapper) dibuild dengan patch banner_ahb_v1. Catat apakah adapter paket ini memilikinya (hanya diagnostik).
AHB=TIDAK
for L in "$PACK"/adapter/*.so*; do [ -f "$L" ] && grep -q banner_ahb_v1 "$L" 2>/dev/null && AHB=ada; done
echo "adapter Vulkan: banner_ahb_v1=$AHB (zero-copy ${TINY_BIONIC_ZEROCOPY:-bawaan Pengaturan})"

# Adreno 60x/61x tanpa multiview hardware: Turnip hanya melaporkan Vulkan 1.0 sehingga DXVK ("butuh 1.3") melewati GPU.
# TU_DEBUG=noconform membuka 1.3 + multiViewport (tidak lolos uji konformansi). Bila sysfs tidak bisa dibaca, pakai
# tanda CPU ARMv8.0 (tanpa "atomics") sebagai penanda perangkat kelas itu.
GPU=$(cat /sys/class/kgsl/kgsl-3d0/gpu_model 2>/dev/null)
NEED_NC=0
case "$GPU" in
  Adreno60*|Adreno61*) NEED_NC=1 ;;
  "") grep -m1 '^Features' /proc/cpuinfo 2>/dev/null | grep -qw atomics || NEED_NC=1 ;;
esac
if [ "$NEED_NC" = 1 ]; then
  case ",${TU_DEBUG:-}," in
    *,noconform,*) ;;
    *) export TU_DEBUG="${TU_DEBUG:+$TU_DEBUG,}noconform" ;;
  esac
fi
echo "gpu: ${GPU:-tidak terbaca} TU_DEBUG=${TU_DEBUG:-}"

if [ "$GFX" = vortek ]; then
  if [ -f "${TINY_BIONIC_VORTEK_ICD:-/nonexistent}" ]; then
    export VK_ICD_FILENAMES=$TINY_BIONIC_VORTEK_ICD
    [ -n "${TINY_BIONIC_VORTEK_SOCK:-}" ] && export VORTEK_SERVER_PATH=$TINY_BIONIC_VORTEK_SOCK
    echo "Vortek: ICD $TINY_BIONIC_VORTEK_ICD, soket ${TINY_BIONIC_VORTEK_SOCK:-?}"
  else
    echo "PERINGATAN: klien Vortek bionic tidak terpasang (bionic/vortek/libvulkan_vortek.so); kembali ke jalur Wayland"
    GFX=wayland
  fi
fi

# Lapisan Vulkan VK_LAYER_TINY_features: DXVK 2.4.1+ selalu meminta TransformFeedback.geometryStreams (dan multiViewport) lalu
# vkCreateDevice di Turnip Adreno 6xx menjawab VK_ERROR_FEATURE_NOT_PRESENT (-8). Lapisan membuang bit yang tidak dimiliki
# driver (DXVK tetap jalan: aliran SO >0 jarang dipakai game) dan melaporkan multiViewport tersedia. Vortek melakukannya sendiri.
# Matikan: TINY_VK_SPOOF_FEATURES=none di env shortcut. Log lapisan: baris "[tiny_features]" (TINY_VK_FEATURES_DEBUG=0 untuk diam).
if [ "$GFX" != vortek ] && [ -f "${TINY_BIONIC_VKLAYER:-/nonexistent}" ]; then
  VKL=$COMPAT/vklayer
  mkdir -p "$VKL"
  printf '{"file_format_version":"1.1.2","layer":{"name":"VK_LAYER_TINY_features","type":"GLOBAL","library_path":"%s","api_version":"1.4.0","implementation_version":"1","description":"Tiny Computer: buang fitur yang tidak didukung driver sebelum vkCreateDevice"}}\n' \
    "$TINY_BIONIC_VKLAYER" > "$VKL/VkLayer_tiny_features.json"
  export VK_LAYER_PATH=$VKL${VK_LAYER_PATH:+:$VK_LAYER_PATH}
  export VK_INSTANCE_LAYERS=VK_LAYER_TINY_features${VK_INSTANCE_LAYERS:+:$VK_INSTANCE_LAYERS}
  export VK_LOADER_LAYERS_ENABLE=VK_LAYER_TINY_features${VK_LOADER_LAYERS_ENABLE:+,$VK_LOADER_LAYERS_ENABLE}
  export TINY_VK_FEATURES_DEBUG=${TINY_VK_FEATURES_DEBUG:-1}
  echo "lapisan Vulkan: VK_LAYER_TINY_features ($TINY_BIONIC_VKLAYER)"
else
  echo "lapisan Vulkan: VK_LAYER_TINY_features tidak dipakai (gfx=$GFX, pustaka: ${TINY_BIONIC_VKLAYER:-tidak ada})"
fi

# OpenGL / WineD3D: Mesa Zink di atas Vulkan. Mesa EGL milik layer (lib/) Wayland-only dan dipakai jalur Wayland;
# winex11 butuh EGL x11 dari egl/ yang harus berada paling depan.
export GALLIUM_DRIVER=zink MESA_LOADER_DRIVER_OVERRIDE=zink LIBGL_KOPPER_DRI2=1
export ZINK_DESCRIPTORS=${ZINK_DESCRIPTORS:-lazy} ZINK_DEBUG=${ZINK_DEBUG:-compact} vblank_mode=${vblank_mode:-0}
export GALLIUM_THREAD=${GALLIUM_THREAD:-0} mesa_glthread=${mesa_glthread:-false}
OVR="d3d8,d3d9,d3d10core,d3d11,dxgi,d3d12,d3d12core=n,b"
case "$GFX" in
  wayland)
    # Wine memakai winewayland.drv langsung ke compositor aplikasi: winex11 dimatikan, tanpa DISPLAY.
    unset DISPLAY
    export WAYLAND_DISPLAY=${WAYLAND_DISPLAY:-wayland-0}
    OVR="$OVR;winex11.drv=d"
    # $PACK/egl di BELAKANG: hanya melengkapi yang belum ada. winegstreamer.so -> libgstgl-1.0.so.0 -> libGL.so.1 (hanya ada di egl/);
    # tanpa ini winegstreamer.so gagal dimuat di mode wayland.
    LIBS=$WLIB:$PACK/lib:/system/lib64:$PACK/egl
    echo "tampilan: Wayland langsung ($RTD/$WAYLAND_DISPLAY)"
    # Loader Vulkan untuk winewayland.drv. Proton impor memakai winewayland.drv bawaan Wine (bukan buatan DroidDeck): ia membuka
    # libvulkan.so lewat dlopen lalu mencari vkCreateWaylandSurfaceKHR dkk. Tanpa loader dengan WSI Wayland di LD_LIBRARY_PATH,
    # dlopen jatuh ke /system/lib64/libvulkan.so (loader Android, tanpa simbol Wayland) dan Wine berhenti dengan
    # "err:vulkan:vulkan_driver_init Failed to initialize the driver vulkan functions, status 0xc000007a" sebelum jendela game ada.
    # Core DroidDeck-Bionic tidak membawa files/lib (dipilih per container), jadi loader dicari di semua tempat yang mungkin dan
    # dipasang dengan kedua nama (libvulkan.so dan libvulkan.so.1) di folder paling depan.
    VKFOUND= VKANY=
    for f in "$WLIB"/libvulkan.so* "$WD"/lib/libvulkan.so* "$PACK"/lib/libvulkan.so* "$F"/lib/libvulkan.so* \
             $(find "$TOOL" "$WD" -maxdepth 5 \( -name 'libvulkan.so' -o -name 'libvulkan.so.1*' \) 2>/dev/null); do
      [ -f "$f" ] || continue
      [ -n "$VKANY" ] || VKANY=$f
      if grep -aq vkCreateWaylandSurfaceKHR "$f" 2>/dev/null; then VKFOUND=$f; break; fi
    done
    if [ -n "$VKFOUND" ]; then
      mkdir -p "$COMPAT/vkloader"
      ln -sf "$VKFOUND" "$COMPAT/vkloader/libvulkan.so"
      ln -sf "$VKFOUND" "$COMPAT/vkloader/libvulkan.so.1"
      LIBS=$COMPAT/vkloader:$LIBS
      echo "loader Vulkan (WSI Wayland): $VKFOUND -> $COMPAT/vkloader/libvulkan.so{,.1}"
    else
      echo "PERINGATAN: tidak ada loader Vulkan dengan WSI Wayland (vkCreateWaylandSurfaceKHR) di paket Wine maupun core; kandidat tanpa simbol: ${VKANY:-tidak ada}."
      echo "  winewayland.drv akan gagal dengan status 0xc000007a. Pasang ulang core DroidDeck-Bionic yang membawa libvulkan.so.1, atau pakai Proton yang membawa loader sendiri."
    fi
    # Adapter Vulkan Wayland: wrapper Winlator-Ludashi (Pipetto wrapper-25 + patch Wayland/KGSL poll) menggantikan adapter
    # paket DroidDeck. Matikan (kembali ke adapter paket): TINY_BIONIC_WLWRAPPER=0 di env shortcut.
    if [ "${TINY_BIONIC_WLWRAPPER:-1}" != 0 ] && [ -f "${TINY_BIONIC_WLWRAPPER_ICD:-/nonexistent}" ]; then
      export VK_ICD_FILENAMES=$TINY_BIONIC_WLWRAPPER_ICD
      mkdir -p "$COMPAT/wrapper-cache" 2>/dev/null
      export WRAPPER_CACHE_PATH=$COMPAT/wrapper-cache
      WL_SO=${TINY_BIONIC_WLWRAPPER_ICD%/*}/usr/lib/wayland-wrapper/libvulkan_wrapper.so
      WL_AHB=TIDAK; grep -q banner_ahb_v1 "$WL_SO" 2>/dev/null && WL_AHB=ada
      echo "adapter Vulkan: wrapper Wayland Winlator ($WL_SO) banner_ahb_v1=$WL_AHB"
      # winewayland.drv (Proton paket) memilih ICD-nya sendiri dari share/vulkan/icd.d/banner_wayland_turnip.json milik paket
      # (log: "winewayland: Vulkan driver ...") dan mengabaikan VK_ICD_FILENAMES. Jadi berkas itu yang diarahkan ke wrapper
      # Winlator; aslinya disimpan sebagai .dd-orig dan dipulihkan bila wrapper dimatikan.
      WL_JSON=$F/share/vulkan/icd.d/banner_wayland_turnip.json
      if [ -f "$WL_JSON" ]; then
        [ -f "$WL_JSON.dd-orig" ] || cp "$WL_JSON" "$WL_JSON.dd-orig"
        cp "$TINY_BIONIC_WLWRAPPER_ICD" "$WL_JSON" && echo "winewayland ICD: $WL_JSON -> wrapper Winlator"
      else
        echo "PERINGATAN: $WL_JSON tidak ada; winewayland mungkin tetap memakai adapter paket"
      fi
    else
      echo "adapter Vulkan: adapter paket DroidDeck ($PACK/adapter) (wrapper Winlator tidak tersedia atau dimatikan)"
      WL_JSON=$F/share/vulkan/icd.d/banner_wayland_turnip.json
      [ -f "$WL_JSON.dd-orig" ] && cp "$WL_JSON.dd-orig" "$WL_JSON" && echo "winewayland ICD: dipulihkan ke adapter paket"
    fi
    # Kernel tanpa ioctl sinkron dma-buf: compositor tidak tahu kapan GPU selesai menggambar, frame bisa tampil setengah jadi.
    # forcesync membuat WSI menunggu frame selesai sebelum diserahkan (seperti "Sync Frame" Winlator, di sesi Wayland native
    # selalu menyala). Matikan: TINY_BIONIC_FORCESYNC=0 (env shortcut) atau saklar di Pengaturan bionic.
    if [ "${TINY_BIONIC_FORCESYNC:-1}" != 0 ]; then
      case ",${MESA_VK_WSI_DEBUG:-}," in
        *,forcesync,*) ;;
        *) export MESA_VK_WSI_DEBUG=${MESA_VK_WSI_DEBUG:+$MESA_VK_WSI_DEBUG,}forcesync ;;
      esac
      echo "WSI: forcesync (MESA_VK_WSI_DEBUG=$MESA_VK_WSI_DEBUG)"
    fi
    if [ -S "$RTD/$WAYLAND_DISPLAY" ]; then echo "soket Wayland: ada"; else echo "PERINGATAN: soket Wayland $RTD/$WAYLAND_DISPLAY TIDAK ADA (compositor belum jalan?)"; fi
    ;;
  zink)
    # X11 lewat Xwayland kontainer; D3D8-11 lewat WineD3D (OpenGL) di Zink, bukan DXVK. Hanya D3D12 tetap lewat VKD3D.
    unset WAYLAND_DISPLAY
    export DISPLAY=${TINY_BIONIC_DISPLAY:-:4}
    export WINE_USE_EGL=1 WINE_X11FORCEGLX=1
    OVR="d3d8,d3d9,d3d10core,d3d11,dxgi=b;d3d12,d3d12core=n,b;winewayland.drv=d"
    LIBS=$PACK/egl:$WLIB:$PACK/lib:/system/lib64
    echo "tampilan: X11 $DISPLAY + WineD3D/Zink"
    ;;
  vortek)
    unset WAYLAND_DISPLAY
    export DISPLAY=${TINY_BIONIC_DISPLAY:-:4}
    OVR="$OVR;winewayland.drv=d"
    LIBS=$PACK/egl:$WLIB:$PACK/lib:/system/lib64
    echo "tampilan: X11 $DISPLAY + Vortek"
    ;;
  *) echo "TINY_BIONIC_GFX tidak dikenal: $GFX"; exit 2 ;;
esac
export WINEDLLOVERRIDES="${WINEDLLOVERRIDES:+$WINEDLLOVERRIDES;}$OVR"

# Driver OpenGL tambahan (Mesa Winlator-Ludashi) untuk Proton mana pun. auto = bawaan paket/core (Zink di atas).
# Freedreno (kgsl) tidak jalan di EGL Wayland (butuh DRM render node yang tidak ada di HP retail): jalur Wayland langsung memakai Zink.
GLNAME=${TINY_BIONIC_GL:-auto}
if [ "$GLNAME" != auto ] && [ -d "${TINY_BIONIC_GL_DIR:-/nonexistent}" ]; then
  if [ "$GLNAME" = freedreno ] && [ "$GFX" = wayland ]; then
    echo "PERINGATAN OpenGL: Freedreno tidak didukung pada jalur Wayland langsung; memakai Zink"
    GLNAME=zink
    if [ -d "${TINY_BIONIC_GL_ZINK_DIR:-/nonexistent}" ]; then TINY_BIONIC_GL_DIR=$TINY_BIONIC_GL_ZINK_DIR
    else TINY_BIONIC_GL_DIR=; echo "PERINGATAN OpenGL: paket Zink Winlator tidak ada di APK; memakai OpenGL bawaan paket"; fi
  fi
  [ -z "$TINY_BIONIC_GL_DIR" ] || LIBS=$TINY_BIONIC_GL_DIR:$LIBS
  unset GALLIUM_DRIVER
  if [ "$GLNAME" = freedreno ]; then
    export MESA_LOADER_DRIVER_OVERRIDE=kgsl
    unset ZINK_DESCRIPTORS ZINK_DEBUG ZINK_INLINE_UNIFORMS
    export FD_MESA_DEBUG=${FD_MESA_DEBUG:-hiprio,sysmem} vblank_mode=${vblank_mode:-0}
  else
    export MESA_LOADER_DRIVER_OVERRIDE=zink ZINK_DESCRIPTORS=${ZINK_DESCRIPTORS:-lazy} ZINK_DEBUG=${ZINK_DEBUG:-compact}
  fi
  [ "$GFX" = wayland ] && export EGL_PLATFORM=wayland
  echo "OpenGL: $GLNAME (${TINY_BIONIC_GL_DIR:-bawaan paket})"
else
  [ "$GLNAME" = auto ] || echo "PERINGATAN OpenGL: driver $GLNAME diminta tetapi paketnya tidak ada; memakai bawaan paket"
  echo "OpenGL: bawaan paket (Zink)"
fi

# Audio: Direct Sound (winealsa -> plugin tinyaudio -> AAudio di aplikasi, plus mikrofon) atau PulseAudio tiny (PULSE_SERVER).
# Direct hanya dipakai bila paket Wine punya winealsa DAN ada libasound.so.2 bionic (dicari di paket, runtime, core); selain itu
# otomatis PulseAudio, jadi tidak ada yang rusak pada paket tanpa ALSA.
# Diagnostik: komponen audio yang benar-benar ada di paket (untuk membaca kenapa suara tidak keluar)
_wp=$(ls "$WLIB"/wine/*/winepulse.so 2>/dev/null | head -1); _wa=$(ls "$WLIB"/wine/*/winealsa.so 2>/dev/null | head -1)
_lp=$(ls "$WLIB"/libpulse.so* "$WD"/lib/libpulse.so* "$PACK"/lib/libpulse.so* "$F"/lib/libpulse.so* 2>/dev/null | head -1)
_la=$(ls "$WLIB"/libasound.so* "$WD"/lib/libasound.so* "$PACK"/lib/libasound.so* "$F"/lib/libasound.so* 2>/dev/null | head -1)
echo "audio paket: winepulse=${_wp:-tidak ada} libpulse=${_lp:-tidak ada} winealsa=${_wa:-tidak ada} libasound=${_la:-tidak ada} (diminta: ${TINY_BIONIC_AUDIODRV:-pulse})"
AUDIODRV=pulse
REQ=${TINY_BIONIC_AUDIODRV:-pulse}
case "$REQ" in
  direct|oboe)
    ALSALIB= WALSA=
    for f in "$WLIB"/libasound.so.2* "$WD"/lib/libasound.so.2* "$PACK"/lib/libasound.so.2* "$F"/lib/libasound.so.2* \
             $(find "$TOOL" "$WD" -maxdepth 5 -name 'libasound.so.2*' 2>/dev/null); do
      [ -f "$f" ] && { ALSALIB=$f; break; }
    done
    for f in "$WLIB"/wine/aarch64-unix/winealsa.so "$WLIB"/wine/*/winealsa.so; do [ -f "$f" ] && { WALSA=$f; break; }; done
    if [ -n "$ALSALIB" ] && [ -n "$WALSA" ] && [ -f "${ALSA_CONFIG_PATH:-/nonexistent}" ]; then
      mkdir -p "$COMPAT/alsalib"
      ln -sf "$ALSALIB" "$COMPAT/alsalib/libasound.so.2"
      LIBS=$LIBS:$COMPAT/alsalib
      # ALSA-Oboe: libOpenSLES.so/libtermux-platform-ns.so milik plugin di depan (seperti usr/lib imagefs Winlator)
      if [ "$REQ" = oboe ] && [ -d "${TINY_BIONIC_OBOE_LIB:-/nonexistent}" ]; then LIBS=$TINY_BIONIC_OBOE_LIB:$LIBS; fi
      AUDIODRV=$REQ
      echo "audio: $REQ (winealsa=$WALSA libasound=$ALSALIB conf=$ALSA_CONFIG_PATH)"
    else
      echo "PERINGATAN audio: $REQ tidak bisa dipakai (libasound.so.2 bionic: ${ALSALIB:-tidak ada}; winealsa: ${WALSA:-tidak ada}; asound.conf: ${ALSA_CONFIG_PATH:-tidak ada}); memakai PulseAudio"
    fi
    ;;
  pulsegn)
    # PulseAudio GN: daemon dijalankan aplikasi (soket unix); klien libpulse varian GN di depan LD_LIBRARY_PATH
    if [ -n "${TINY_BIONIC_PULSE_SERVER:-}" ] && [ -f "${TINY_BIONIC_PULSE_CLIENT:-/nonexistent}/libpulse.so.0" ]; then
      export PULSE_SERVER=$TINY_BIONIC_PULSE_SERVER
      LIBS=$TINY_BIONIC_PULSE_CLIENT:$LIBS
      AUDIODRV=pulsegn
      echo "audio: PulseAudio GN ($PULSE_SERVER, klien $TINY_BIONIC_PULSE_CLIENT, winepulse=${_wp:-tidak ada})"
    else
      echo "PERINGATAN audio: PulseAudio GN tidak siap (server: ${TINY_BIONIC_PULSE_SERVER:-tidak ada}); memakai PulseAudio tiny"
    fi
    ;;
esac
case "$AUDIODRV" in direct|oboe) ;; *) unset ALSA_CONFIG_PATH TINYAUDIO_SOCKET TINYAUDIO_MIC_SOCKET ALSA_USE_SLES ALSA_BUFFER_SIZE ;; esac
case "$AUDIODRV" in pulsegn) ;; *) unset PULSEAUDIO_API PULSE_LATENCY_MSEC ;; esac
[ "$AUDIODRV" = pulse ] && echo "audio: PulseAudio tiny ${PULSE_SERVER:-tidak ada PULSE_SERVER}"
# libfakeinput tetap bawaan paket core. Lib kecil APK (extra/fakeinput/devdir_redirect.c) ditambahkan SETELAHNYA
# untuk opendir("/dev/input") dan /dev (logika Winlator). TINY_BIONIC_DEVDIR=off di env shortcut mematikannya.
FAKEINPUT=$PACK/preload/libfakeinput.so
if [ "${TINY_BIONIC_DEVDIR:-}" != off ] && [ -f "${TINY_BIONIC_DEVDIR_LIB:-/nonexistent}" ]; then
  FAKEINPUT=$FAKEINPUT:$TINY_BIONIC_DEVDIR_LIB
  export FAKE_BIONIC_DEVDIR=1
  echo "pad: pengalihan /dev/input aktif ($TINY_BIONIC_DEVDIR_LIB)"
fi
# Pad (logika Winlator): backend winebus, "Disable XInput" dan "Exclusive XInput". Nilai bawaan = perilaku lama (tidak mengubah apa pun).
PADBACKEND=${TINY_BIONIC_PAD_BACKEND:-auto}
case "$PADBACKEND" in evdev|hidraw|sdl) ;; *) PADBACKEND=auto ;; esac
if [ "$PADBACKEND" = evdev ] && [ -f "${TINY_BIONIC_SYSFS_LIB:-/nonexistent}" ]; then
  FAKEINPUT=$FAKEINPUT:$TINY_BIONIC_SYSFS_LIB
  echo "pad: sysfs evdev palsu aktif ($TINY_BIONIC_SYSFS_LIB)"
else
  unset FAKE_EVDEV_SYSFS_DIR
fi
case "${TINY_BIONIC_XINPUT:-on}" in off|0|false|no) XIN=off ;; *) XIN=on ;; esac
case "${TINY_BIONIC_XINPUT_EXCLUSIVE:-0}" in 1|on|true|yes) XEXCL=1 ;; *) XEXCL=0 ;; esac
[ "$XIN" = off ] && XEXCL=0
# XInput mati cukup lewat registry winebus "Map Controllers"=0. SDL_GAMECONTROLLER_IGNORE_DEVICES JANGAN dipakai: SDL2
# membuang perangkat di daftar itu seluruhnya, sehingga pad hilang juga dari DirectInput.
echo "pad: backend=$PADBACKEND xinput=$XIN xinput-eksklusif=$XEXCL"
PRELOAD=$PACK/preload/libexecshim.so:$PACK/preload/libnotag.so:$FAKEINPUT
if [ "$WD" = "$F" ]; then
  wine_() { LD_LIBRARY_PATH=$LIBS LD_PRELOAD=$PRELOAD "$LINKER" "$WLIB/wine/aarch64-unix/wine" "$@"; }
  wineserver_() { LD_LIBRARY_PATH=$LIBS LD_PRELOAD=$PRELOAD "$LINKER" "$WBIN/wineserver" "$@"; }
else
  # Proton impor dijalankan langsung (targetSdk 28): lewat linker64, /proc/self/exe jadi linker sehingga loader Wine
  # tidak menemukan folder instalasinya. libexecshim (khusus layer DroidDeck) tidak dipakai.
  PRELOAD=$PACK/preload/libnotag.so:$FAKEINPUT
  WINE_BIN=$WLIB/wine/aarch64-unix/wine
  [ -f "$WINE_BIN" ] || WINE_BIN=$WBIN/wine
  if [ ! -e "$WINE_BIN" ]; then
    echo "ERROR: loader Wine impor tidak ada atau symlink-nya putus: $WINE_BIN"
    ls -la "$WD" "$WBIN" "$WD/arm64-v8a" 2>&1 | head -30
    echo "Impor ulang .wcp Proton (importer lama memutus symlink bin/lib)."
    exit 126
  fi
  export WINELOADER=$WINE_BIN WINESERVER=$WBIN/wineserver
  wine_() { LD_LIBRARY_PATH=$LIBS LD_PRELOAD=$PRELOAD "$WINE_BIN" "$@"; }
  wineserver_() { LD_LIBRARY_PATH=$LIBS LD_PRELOAD=$PRELOAD "$WBIN/wineserver" "$@"; }
  echo "wine impor: $WD ($WINE_BIN) bin=$WBIN lib=$WLIB share=$WSHARE"
fi
echo "container: ${TINY_BIONIC_CONTAINER:-default}"
# Core tanpa Wine bawaan: emulator x86 datang dari paket Proton, FEX impor, atau Cross86
if [ ! -f "$WLIB/wine/aarch64-windows/libarm64ecfex.dll" ] && [ -z "${TINY_BIONIC_X86EMU_DIR:-}" ]; then
  echo "PERINGATAN: container ini tidak punya emulator x86 (FEX atau Cross86); program x86 tidak bisa jalan. Impor FEX/Cross86 di setelan container."
fi

# ---------------------------------------------------------------- prefix
is_builtin() { head -c 128 "$1" 2>/dev/null | grep -q "Wine builtin DLL"; }
# Nama yang dihapus wine.inf dari system32/syswow64 (bagian FakeDlls): di Windows asli hanya ada di winsxs/.NET.
inf_drops() {
  awk -v s="[$1]" '/^\[/ { h = $0; sub(/[ \t\r]+$/, "", h); on = (h == s); next }
    on && /^11,,[^,]+,-[ \t\r]*$/ { split($0, a, ","); print a[3] }' "$WSHARE/wine/wine.inf" 2>/dev/null
}
dropped() { # nama pola
  set -f
  for p in $2; do case "$1" in $p) set +f; return 0 ;; esac; done
  set +f; return 1
}
# Tautan massal: satu `ln`/`rm` untuk puluhan berkas, bukan satu proses per berkas (fork di Android lambat; versi lama
# butuh puluhan detik dan sesi sudah dimatikan sebelum Wine sempat jalan). DLL native milik pengguna (berkas biasa
# tanpa penanda "Wine builtin DLL") di tujuan dibiarkan.
link_dir() { # src dst [pola]: tautkan tiap berkas src ke dst
  _s=$1 _d=$2 _p=${3:-}
  [ -d "$_s" ] || return 0
  _nat=$(grep -L "Wine builtin DLL" "$_d"/* 2>/dev/null | while IFS= read -r _f; do [ -L "$_f" ] || printf '%s\n' "${_f##*/}"; done)
  _nl='
'
  set --
  _rm=
  for f in "$_s"/*; do
    [ -f "$f" ] || continue
    b=${f##*/}
    if [ -n "$_p" ] && dropped "$b" "$_p"; then
      [ -L "$_d/$b" ] && _rm="$_rm $_d/$b"
      continue
    fi
    case "$_nl$_nat$_nl" in *"$_nl$b$_nl"*) continue ;; esac
    set -- "$@" "$f"
    if [ $# -ge 150 ]; then ln -sf "$@" "$_d/"; set --; fi
  done
  [ $# -gt 0 ] && ln -sf "$@" "$_d/"
  # shellcheck disable=SC2086
  [ -n "$_rm" ] && rm -f $_rm
  return 0
}
# Program prefix ini yang masih berjalan, selain layanan Wine. explorer.exe dan tabtip.exe tidak berhenti sendiri setelah
# program terakhir keluar, jadi `wineserver -w` bisa menunggu selamanya (log: prefix tidak pernah selesai, 4 menit).
programs_left() {
  for p in /proc/[0-9]*; do
    q=${p#/proc/}
    [ -O "$p" ] || continue
    [ "$q" = "$$" ] && continue
    c=; read -r c < "$p/comm" 2>/dev/null
    case "$c" in
      ""|wineserver|services.exe|winedevice.exe|plugplay.exe|explorer.exe|svchost.exe|rpcss.exe|conhost.exe|start.exe|\
      winemenubuilder|wineboot.exe|tabtip.exe) continue ;;
    esac
    tr '\0' '\n' 2>/dev/null < "$p/environ" | grep -qx "WINEPREFIX=$WINEPREFIX" && return 0
  done
  return 1
}
stop_wine() { # wineserver -k, lalu sisa proses prefix ini
  wineserver_ -k 2>/dev/null
  sleep 1
  for p in /proc/[0-9]*; do
    q=${p#/proc/}
    [ "$q" = "$$" ] && continue
    tr '\0' '\n' 2>/dev/null < "$p/environ" | grep -qx "WINEPREFIX=$WINEPREFIX" || continue
    echo "$(date +%H:%M:%S) sisa proses: $q $(cat "$p/comm" 2>/dev/null)"
    kill -9 "$q" 2>/dev/null
  done
}
winpath() { echo "Z:$1" | sed 's#/#\\#g'; }
# Drive Z: = seluruh Android (/): path /storage/... dan folder kontainer terlihat dari Wine
drive_z() {
  z=$1/dosdevices/z:
  [ -d "$1/dosdevices" ] || return 0
  [ -L "$z" ] || { [ -e "$z" ] && return 0; }
  [ "$(readlink "$z" 2>/dev/null)" = / ] && return 0
  rm -f "$z" && ln -s / "$z" && echo "drive z: -> /"
}

# Drive X: seperti Winlator = folder drive_x di dalam prefix (dosdevices/x: -> ../drive_x) dengan nomor seri Windows "X".
drive_x() {
  [ -d "$1/dosdevices" ] || return 0
  [ -d "$1/drive_x" ] || { mkdir -p "$1/drive_x" && chmod 771 "$1/drive_x" 2>/dev/null; }
  [ -f "$1/drive_x/.windows-serial" ] || printf '58000000\n' > "$1/drive_x/.windows-serial" 2>/dev/null
  x=$1/dosdevices/x:
  [ "$(readlink "$x" 2>/dev/null)" = ../drive_x ] && return 0
  rm -f "$x" && ln -s ../drive_x "$x" && echo "drive x: -> ../drive_x"
}
# Drive tambahan (storage seperti Winlator): TINY_BIONIC_DRIVES="D:/path|F:/path". Link huruf lama (selain c: x: z:) dihapus
# lalu dibuat ulang dari daftar; tanpa TINY_BIONIC_DRIVES tidak ada yang diubah. Path yang tidak ada dilewati dengan peringatan.
apply_drives() {
  [ -d "$1/dosdevices" ] || return 0
  [ -n "${TINY_BIONIC_DRIVES+x}" ] || return 0
  for l in "$1"/dosdevices/[a-z]:; do
    case "$l" in */c:|*/x:|*/z:) continue ;; esac
    [ -L "$l" ] && rm -f "$l"
  done
  printf '%s\n' "$TINY_BIONIC_DRIVES" | tr '|' '\n' | while IFS= read -r e; do
    [ -n "$e" ] || continue
    d=$(printf '%s' "${e%%:*}" | tr 'A-Z' 'a-z')
    p=${e#*:}
    case "$d" in [a-wy]) ;; *) echo "drive: huruf tidak valid '$e'"; continue ;; esac
    case "$d" in c) continue ;; esac
    case "$p" in /*) ;; *) echo "drive $d: path harus absolut ($p)"; continue ;; esac
    if [ ! -d "$p" ]; then echo "drive $d: folder tidak ada ($p), dilewati"; continue; fi
    rm -f "$1/dosdevices/$d:" && ln -s "$p" "$1/dosdevices/$d:" && echo "drive $d: -> $p"
  done
}

# Status untuk popup progress aplikasi ("persen|teks"); hanya bila TINY_BIONIC_PREPARE_STATUS diberikan.
step() { [ -z "${TINY_BIONIC_PREPARE_STATUS:-}" ] || printf '%s|%s\n' "$1" "$2" > "$TINY_BIONIC_PREPARE_STATUS" 2>/dev/null; return 0; }

prepare_prefix() {
  P=$COMPAT/pfx
  drive_z "$P"
  drive_x "$P"
  apply_drives "$P"
  if [ -f "$P/.tiny-bionic" ] && [ "$(cat "$P/.tiny-bionic")" = "$VERSION" ]; then return 0; fi
  rm -f "$COMPAT/.tiny-emu" # prefix disiapkan ulang: pilihan emulator harus ditulis lagi oleh apply_emulator
  if [ ! -f "$P/system.reg" ]; then
    echo "prefix baru dari template layer"
    step 10 "Menyalin templat prefix"
    mkdir -p "$P" && T=$WD/default_pfx
    [ -f "$T/system.reg" ] || T=$F/default_pfx
    if [ -f "$T/system.reg" ]; then
      cp -a "$T/." "$P/"
    else
      # core tanpa templat prefix dan Proton tanpa prefixPack: biarkan Wine membuat prefix sendiri (lebih lama)
      echo "prefix baru: tanpa templat, dibuat oleh wineboot"
      step 15 "Membuat prefix (wineboot, bisa beberapa menit)"
      wine_ wineboot -u
      n=0
      while [ $n -lt 180 ] && programs_left; do sleep 1; n=$((n + 1)); done
      stop_wine
    fi
  fi
  W=$P/drive_c/windows
  mkdir -p "$W/system32" "$W/syswow64" "$P/dosdevices"
  echo "menautkan builtin"
  step 35 "Menautkan DLL Wine (system32)"
  link_dir "$WLIB/wine/aarch64-windows" "$W/system32" "$(inf_drops FakeDlls)"
  echo "$(date +%H:%M:%S) system32 ditautkan"
  step 55 "Menautkan DLL Wine (syswow64)"
  link_dir "$WLIB/wine/i386-windows" "$W/syswow64" "$(inf_drops FakeDllsWow64)"
  echo "$(date +%H:%M:%S) syswow64 ditautkan"
  step 65 "Menautkan DXVK dan VKD3D"
  for c in dxvk vkd3d-proton; do
    C=$WLIB/wine/$c
    [ -d "$C" ] || C=$F/lib/wine/$c
    case $c in
      dxvk) [ -z "${TINY_BIONIC_DXVK_DIR:-}" ] || C=$TINY_BIONIC_DXVK_DIR ;;
      vkd3d-proton) [ -z "${TINY_BIONIC_VKD3D_DIR:-}" ] || C=$TINY_BIONIC_VKD3D_DIR ;;
    esac
    echo "$c: $C"
    link_dir "$C/aarch64-windows" "$P/drive_c/windows/system32"
    link_dir "$C/i386-windows" "$P/drive_c/windows/syswow64"
  done
  # Profil layer ini selalu C:\users\xuser, Proton memakai steamuser: saling tautan supaya save sama
  U=$P/drive_c/users
  if [ -d "$U/steamuser" ] && [ ! -e "$U/xuser" ]; then ln -s steamuser "$U/xuser"
  elif [ -d "$U/xuser" ] && [ ! -L "$U/xuser" ] && [ ! -e "$U/steamuser" ]; then ln -s xuser "$U/steamuser"; fi
  [ -e "$P/dosdevices/c:" ] || ln -s ../drive_c "$P/dosdevices/c:"
  [ -e "$P/dosdevices/z:" ] || ln -s / "$P/dosdevices/z:"
  drive_x "$P"
  apply_drives "$P"
  echo "$(date +%H:%M:%S) builtin ditautkan; mengimpor desktop.reg"
  step 75 "Mengimpor registry"
  wine_ regedit /S "$(winpath "$TOOL/bionic/desktop.reg")"
  echo "$(date +%H:%M:%S) regedit selesai; menutup wineserver prefix"
  n=0
  while [ $n -lt 120 ] && programs_left; do sleep 1; n=$((n + 1)); done
  stop_wine
  echo "$(date +%H:%M:%S) desktop.reg selesai"
  echo "$VERSION" > "$P/.tiny-bionic"
  echo "prefix siap"
}
# Emulator x86 aktif untuk prefix: Wine memilih DLL-nya dari HKLM\Software\Microsoft\Wow64\{amd64,x86} (nama DLL di system32,
# tanpa path). Seperti Winlator, nilai ini tidak boleh kosong dan selalu mengikuti pilihan sekarang: Cross86 menggantikan FEX
# (registry + HODLL ke Cross86), FEX dipulihkan saat Cross86 tidak dipilih. Hanya ditulis ulang bila pilihannya berubah.
# Nilai Wow64\amd64 / Wow64\x86 yang BENAR-BENAR tersimpan di system.reg prefix (bukan hanya penanda .tiny-emu)
reg_has() { # amd64 x86
  awk -v a="$1" -v x="$2" '
    /^\[/ { s = ($0 ~ /^\[Software\\\\Microsoft\\\\Wow64\\\\amd64\]/) ? 1 : (($0 ~ /^\[Software\\\\Microsoft\\\\Wow64\\\\x86\]/) ? 2 : 0); next }
    s == 1 && $0 == "@=\"" a "\"" { ga = 1 }
    s == 2 && $0 == "@=\"" x "\"" { gx = 1 }
    END { exit !(ga && gx) }' "$COMPAT/pfx/system.reg" 2>/dev/null
}
# Proton tertentu (mis. build proton-wayland-test) memuat emulator dari nama tetap C:\windows\system32\libarm64ecfex.dll tanpa
# membaca registry; tanpa FEX di system32 hasilnya status c0000135. Karena itu, saat Cross86 aktif nama-nama FEX dialihkan
# (symlink) ke DLL Cross86; saat kembali ke FEX tautan alias itu dilepas dan tautan FEX dipulihkan.
alias_emu() { # nama-fex target-cross86
  [ -e "$1" ] && [ ! -L "$1" ] && return 0 # berkas asli, jangan ditimpa
  ln -sf "$2" "$1"
}
restore_fex() {
  for n in libarm64ecfex.dll libwow64fex.dll; do
    t=$W/system32/$n
    [ -L "$t" ] || continue
    case "$(readlink "$t")" in
      */cross86-import/*) rm -f "$t"; [ -f "$WLIB/wine/aarch64-windows/$n" ] && ln -sf "$WLIB/wine/aarch64-windows/$n" "$t" ;;
    esac
  done
  # FEX diimpor setelah prefix dibuat: tautannya belum ada di system32
  for n in libarm64ecfex.dll libwow64fex.dll; do
    [ -e "$W/system32/$n" ] || { [ -f "$WLIB/wine/aarch64-windows/$n" ] && ln -sf "$WLIB/wine/aarch64-windows/$n" "$W/system32/$n"; }
  done
  return 0
}
# Lokasi DLL FEX yang dimuat Wine dari nama tetap C:\windows\system32\libarm64ecfex.dll (mode ARM64EC) / libwow64fex.dll (WoW64):
# dicari di paket Wine yang dipakai (semua tata letak), lalu cadangan paket DroidDeck. Ada = path-nya dicetak.
fex_find() { # nama
  for _d in "$WLIB/wine/aarch64-windows" "$WD/lib/wine/aarch64-windows" "$WD/arm64-v8a/lib/wine/aarch64-windows" \
            "$WD/aarch64/lib/wine/aarch64-windows" "$TOOL/fex-orig/lib/wine/aarch64-windows" "$F/lib/wine/aarch64-windows"; do
    [ -f "$_d/$1" ] && { printf '%s\n' "$_d/$1"; return 0; }
  done
  return 1
}
# Prefix yang dipakai ulang tidak otomatis punya tautan FEX di system32 (dibuat saat FEX belum ada di paket Wine, atau tautannya
# putus setelah ganti Proton). Tanpa tautan itu proses ARM64EC gagal: "could not load libarm64ecfex.dll, status c0000135"
# dan game tidak pernah tersambung ke compositor. Dipanggil di SETIAP peluncuran saat FEX aktif.
ensure_fex() {
  for n in libarm64ecfex.dll libwow64fex.dll; do
    t=$W/system32/$n
    [ -e "$t" ] && continue # -e salah untuk tautan putus: tautan putus dipasang ulang
    if src=$(fex_find "$n"); then
      ln -sf "$src" "$t" && echo "FEX: $n dipasang di system32 -> $src"
    else
      echo "PERINGATAN: $n tidak ada di paket Wine maupun cadangan DroidDeck; pilih/impor FEXCore di setelan container"
    fi
  done
  echo "fex build: $(grep -a -o -m1 'FEX-[0-9][0-9.]*[0-9A-Za-z.+-]*' "$W/system32/libarm64ecfex.dll" 2>/dev/null | head -1) (system32: $([ -e "$W/system32/libarm64ecfex.dll" ] && echo ada || echo TIDAK ADA))"
}
apply_emulator() {
  P=$COMPAT/pfx
  W=$P/drive_c/windows
  if [ "$EMUL" = cross86 ]; then
    want="cross86|$TINY_BIONIC_X86EMU_DIR|$TINY_BIONIC_EMU_AMD64|$TINY_BIONIC_EMU_X86"
    EA=$TINY_BIONIC_EMU_AMD64 EX=$TINY_BIONIC_EMU_X86
  elif [ "$EMUL" = box ]; then
    want="box|$TINY_BIONIC_X86EMU_DIR"
    EA=libarm64ecfex.dll EX=wowbox64.dll
  else
    want=fex
    EA=libarm64ecfex.dll EX=libwow64fex.dll
  fi
  if [ "$(cat "$COMPAT/.tiny-emu" 2>/dev/null)" = "$want" ]; then
    if [ "$EMUL" = fex ]; then ensure_fex; return 0; fi
    if [ "$EMUL" = box ]; then ensure_fex; ln -sf "$TINY_BIONIC_X86EMU_DIR/aarch64-windows/wowbox64.dll" "$W/system32/wowbox64.dll"; return 0; fi
    # Cross86: penanda cocok saja belum cukup; registry dan alias harus ada (penanda bisa tertulis walau regedit gagal)
    if reg_has "$EA" "$EX" && [ -e "$W/system32/libarm64ecfex.dll" ] && [ -e "$W/system32/libwow64fex.dll" ]; then return 0; fi
    echo "emulator x86: penanda Cross86 cocok tetapi registry/alias belum lengkap; dipasang ulang"
  fi
  if [ "$EMUL" = cross86 ]; then
    echo "emulator x86: memasang Cross86 ($TINY_BIONIC_X86EMU_DIR)"
    link_dir "$TINY_BIONIC_X86EMU_DIR/aarch64-windows" "$W/system32"
    link_dir "$TINY_BIONIC_X86EMU_DIR/i386-windows" "$W/syswow64"
    alias_emu "$W/system32/libarm64ecfex.dll" "$TINY_BIONIC_X86EMU_DIR/aarch64-windows/$EA"
    alias_emu "$W/system32/libwow64fex.dll" "$TINY_BIONIC_X86EMU_DIR/aarch64-windows/$EX"
    echo "alias FEX -> Cross86: libarm64ecfex.dll=$EA libwow64fex.dll=$EX"
  elif [ "$EMUL" = box ]; then
    echo "x86 emulator: Box (32-bit), FEX (64-bit)"
    restore_fex
    ensure_fex
    ln -sf "$TINY_BIONIC_X86EMU_DIR/aarch64-windows/wowbox64.dll" "$W/system32/wowbox64.dll"
  else
    echo "emulator x86: kembali ke FEX (tautan Cross86 dilepas)"
    for f in "$W"/system32/cross86-* "$W"/syswow64/cross86-*; do [ -L "$f" ] && rm -f "$f"; done
    restore_fex
    ensure_fex
  fi
  printf 'Windows Registry Editor Version 5.00\r\n\r\n[HKEY_LOCAL_MACHINE\\Software\\Microsoft\\Wow64\\amd64]\r\n@="%s"\r\n\r\n[HKEY_LOCAL_MACHINE\\Software\\Microsoft\\Wow64\\x86]\r\n@="%s"\r\n' \
    "$EA" "$EX" > "$COMPAT/emulator.reg"
  wine_ regedit /S "$(winpath "$COMPAT/emulator.reg")"
  echo "Wow64 amd64=$EA x86=$EX"
  n=0
  while [ $n -lt 120 ] && programs_left; do sleep 1; n=$((n + 1)); done
  stop_wine
  if [ "$EMUL" = cross86 ] && ! reg_has "$EA" "$EX"; then
    echo "PERINGATAN: registry Wow64 tidak tercatat di system.reg setelah regedit; penanda emulator tidak ditulis"
    return 0
  fi
  echo "$want" > "$COMPAT/.tiny-emu"
}
# Startup selection: edit service Start values in system.reg while wineserver is not running
apply_startup() {
  R=$COMPAT/pfx/system.reg
  [ -f "$R" ] || return 0
  awk -v mode="${TINY_BIONIC_STARTUP:-normal}" '
    BEGIN {
      n = split("BITS:3 Eventlog:2 FontCache:3 FontCache3.0.0.0:3 HTTP:3 LanmanServer:3 MountMgr:2 MSIServer:3 NDIS:2 nsiproxy:3 PlugPlay:2 RpcSs:3 scardsvr:3 Schedule:3 SharedGpuResources:2 Spooler:3 StiSvc:3 TermService:3 TrkWks:3 W32Time:3 winebus:2 winehid:2 Winmgmt:3 wuauserv:3", a, " ")
      # RpcSs (COM/OLE), nsiproxy (network) and SharedGpuResources (DXVK) are never disabled: games hang without them
      m = split("bits lanmanserver schedule spooler stisvc termservice trkwks w32time wuauserv scardsvr http msiserver", e, " ")
      for (i = 1; i <= m; i++) optional[e[i]] = 1
      m = split("eventlog fontcache fontcache3.0.0.0 ndis winmgmt", g, " ")
      for (i = 1; i <= m; i++) extra[g[i]] = 1
      for (i = 1; i <= n; i++) { split(a[i], b, ":"); k = tolower(b[1]); v = b[2]
        if (mode == "essential" && (k in optional)) v = 4
        if (mode == "aggressive" && ((k in optional) || (k in extra))) v = 4
        want[k] = v }
    }
    /^\[/ { svc = ""; l = tolower($0)
      if (l ~ /^\[system\\\\(currentcontrolset|controlset00[12])\\\\services\\\\[^\\]+\]/) { sub(/\].*/, "", l); sub(/.*\\/, "", l); svc = l } }
    svc in want && /^"Start"=dword:/ { printf "\"Start\"=dword:%08x\n", want[svc]; next }
    { print }' "$R" > "$R.tiny" && mv "$R.tiny" "$R"
  echo "startup selection: ${TINY_BIONIC_STARTUP:-normal} (RpcSs stays enabled)"
}
# Registry DirectSound: ditambahkan saat directsound native, dihapus hanya bila dulu kita yang menambahkan
apply_dsound_reg() {
  R=$D/dsound.reg
  K=$COMPAT/.tiny-dsound
  [ -f "$R" ] && [ -f "$COMPAT/pfx/system.reg" ] || return 0
  if grep -q FilterData "$R"; then
    [ ! -f "$K" ] || return 0
    on=1
  else
    [ -f "$K" ] || return 0
    on=0
  fi
  cp "$R" "$COMPAT/dsound.reg"
  wine_ regedit /S "$(winpath "$COMPAT/dsound.reg")"
  n=0
  while [ $n -lt 120 ] && programs_left; do sleep 1; n=$((n + 1)); done
  stop_wine
  if [ $on = 1 ]; then : > "$K"; else rm -f "$K"; fi
}
# Native Windows components: copy the enabled DLLs, restore builtins for disabled ones
apply_wincomponents() {
  D=${TINY_BIONIC_WINCOMP_DIR:-}
  [ -n "$D" ] || return 0
  W=$COMPAT/pfx/drive_c/windows
  M=$COMPAT/.tiny-wincomp
  sel="$(cat "$D/stamp" 2>/dev/null)|$VERSION"
  same=0
  if [ "$(cat "$M.sel" 2>/dev/null)" = "$sel" ]; then
    same=1
    # prefix bisa ditautkan ulang ke builtin: semua berkas yang dipasang harus masih berkas biasa
    if [ -f "$M" ]; then
      while IFS= read -r f; do [ -f "$W/$f" ] && [ ! -L "$W/$f" ] || { same=0; break; }; done < "$M"
    fi
  fi
  if [ $same = 0 ]; then
  if [ -f "$M" ]; then
    while IFS= read -r f; do
      rm -f "$W/$f"
      case $f in system32/*) a=aarch64-windows ;; *) a=i386-windows ;; esac
      [ ! -f "$WLIB/wine/$a/${f#*/}" ] || ln -s "$WLIB/wine/$a/${f#*/}" "$W/$f"
    done < "$M"
    rm -f "$M"
  fi
  for d in system32 syswow64; do
    for src in "$D/$d"/*; do
      [ -f "$src" ] || continue
      rm -f "$W/$d/${src##*/}"
      cp "$src" "$W/$d/${src##*/}" && echo "$d/${src##*/}" >> "$M"
    done
  done
  echo "$sel" > "$M.sel"
  fi
  apply_dsound_reg
  o=$(cat "$D/overrides" 2>/dev/null)
  [ -z "$o" ] || export WINEDLLOVERRIDES="$WINEDLLOVERRIDES;$o=n,b"
}
[ -z "${TINY_BIONIC_CPU_MASK:-}" ] || taskset -p "$TINY_BIONIC_CPU_MASK" $$ || echo "CPU affinity could not be set"

# Driver grafis Wine (HKCU\Software\Wine\Drivers\Graphics). Wine/Proton 9 bawaan hanya mencoba "mac,x11"; winewayland.drv
# baru masuk daftar bawaan di Wine 10. Di jalur Wayland winex11 dimatikan, jadi tanpa nilai ini tidak ada driver yang
# dimuat ("The graphics driver is missing") dan program keluar tanpa jendela. Dicek langsung di user.reg supaya prefix
# yang dibuat ulang tetap ditulisi; penanda .tiny-gfx mencatat bahwa nilai itu buatan kita (dihapus saat pindah ke X11).
graphics_is_wayland() {
  awk '/^\[/ { in_drv = index($0, "[Software\\\\Wine\\\\Drivers]") == 1 }
       in_drv && /^"Graphics"="wayland"/ { found = 1 }
       END { exit !found }' "$COMPAT/pfx/user.reg" 2>/dev/null
}
apply_graphics() {
  [ -f "$COMPAT/pfx/system.reg" ] || return 0
  K=$COMPAT/.tiny-gfx
  if [ "$GFX" = wayland ]; then
    [ -f "$WLIB/wine/aarch64-unix/winewayland.so" ] || echo "PERINGATAN: winewayland.so tidak ada di $WLIB/wine/aarch64-unix; Proton ini tidak mendukung jalur Wayland"
    if graphics_is_wayland; then : > "$K"; echo "grafis: registry sudah wayland"; return 0; fi
    v='"wayland"'
  else
    [ -f "$K" ] || return 0
    v='-'
  fi
  printf 'Windows Registry Editor Version 5.00\r\n\r\n[HKEY_CURRENT_USER\\Software\\Wine\\Drivers]\r\n"Graphics"=%s\r\n' "$v" > "$COMPAT/graphics.reg"
  wine_ regedit /S "$(winpath "$COMPAT/graphics.reg")"
  n=0
  while [ $n -lt 120 ] && programs_left; do sleep 1; n=$((n + 1)); done
  stop_wine
  if [ "$GFX" = wayland ]; then : > "$K"; else rm -f "$K"; fi
  echo "grafis: registry Wine Graphics=$v"
}

# Driver audio Wine di registry prefix (HKCU\Software\Wine\Drivers\Audio): alsa untuk Direct Sound, pulse untuk PulseAudio.
# Tanpa ini Wine mencoba pulse dahulu dan Direct Sound tidak pernah dipakai. Hanya ditulis ulang bila pilihannya berubah.
apply_audio() {
  [ -f "$COMPAT/pfx/system.reg" ] || return 0
  want=$AUDIODRV
  [ "$(cat "$COMPAT/.tiny-audio" 2>/dev/null)" = "$want" ] && { echo "audio: registry sudah $want"; return 0; }
  case "$want" in direct|oboe) v=alsa ;; *) v=pulse ;; esac
  printf 'Windows Registry Editor Version 5.00\r\n\r\n[HKEY_CURRENT_USER\\Software\\Wine\\Drivers]\r\n"Audio"="%s"\r\n' "$v" > "$COMPAT/audio.reg"
  wine_ regedit /S "$(winpath "$COMPAT/audio.reg")"
  n=0
  while [ $n -lt 120 ] && programs_left; do sleep 1; n=$((n + 1)); done
  stop_wine
  echo "$want" > "$COMPAT/.tiny-audio"
  echo "audio: registry Wine Audio=$v"
}
# Opsi pad di registry prefix: winebus (backend + Map Controllers) dan DirectInput\Joysticks (Exclusive XInput).
# Hanya ditulis ulang bila kombinasinya berubah; nilai bawaan menghapus kuncinya (kembali ke bawaan Wine).
pad_dw() { printf '"%s"=dword:%08x\r\n' "$1" "$2"; }
pad_del() { printf '"%s"=-\r\n' "$1"; }
apply_pad() {
  [ -f "$COMPAT/pfx/system.reg" ] || return 0
  want="$PADBACKEND|$XIN|$XEXCL"
  # Proton impor: backend UDEV winebus menyerahkan pad Xbox 360 (045e:028e) dari /dev/input ke backend lain
  # ("deferring ... to a different backend"), jadi evdev HANYA terbaca lewat SDL. Wine bawaan core tetap tanpa SDL.
  EVSDL=0
  [ "$WD" = "$F" ] || EVSDL=1
  [ "$PADBACKEND" = evdev ] && want="$want|sdl=$EVSDL"  # penanda baru memaksa registry lama ditulis ulang
  if [ "$(cat "$COMPAT/.tiny-pad" 2>/dev/null)" = "$want" ]; then echo "pad: registry sudah $want"; return 0; fi
  # tidak ada yang diubah dari bawaan dan tidak pernah ditulis: tidak perlu menyalakan wine hanya untuk menghapus kunci
  if [ "$want" = "auto|on|0" ] && [ ! -f "$COMPAT/.tiny-pad" ]; then return 0; fi
  {
    printf 'Windows Registry Editor Version 5.00\r\n\r\n[HKEY_LOCAL_MACHINE\\System\\CurrentControlSet\\Services\\winebus]\r\n'
    case "$PADBACKEND" in
      evdev)  pad_dw DisableHidraw 1; pad_dw DisableInput 0; pad_dw "Enable SDL" $EVSDL ;;
      hidraw) pad_dw DisableHidraw 0; pad_dw DisableInput 1; pad_dw "Enable SDL" 0 ;;
      sdl)    pad_dw DisableHidraw 1; pad_dw DisableInput 1; pad_dw "Enable SDL" 1 ;;
      *)      pad_del DisableHidraw; pad_del DisableInput; pad_del "Enable SDL" ;;
    esac
    if [ "$XIN" = off ]; then pad_dw "Map Controllers" 0; else pad_del "Map Controllers"; fi
    printf '\r\n[HKEY_CURRENT_USER\\Software\\Wine\\DirectInput\\Joysticks]\r\n'
    # nama instance DirectInput = nama produk HID pad (identitas X360 fakeinput atau SDL) dan nama gamepad Winlator
    for n in "Xbox 360 Controller" "Xbox 360 Controller (0)" "Xbox 360 Controller (1)" "Xbox 360 Controller (2)" "Xbox 360 Controller (3)" \
             "Microsoft X-Box 360 pad" "X360 Controller" "Controller (XBOX 360 For Windows)" \
             "Generic HID Gamepad 0" "Generic HID Gamepad 1" "Generic HID Gamepad 2" "Generic HID Gamepad 3"; do
      if [ "$XEXCL" = 1 ]; then printf '"%s"="disabled"\r\n' "$n"; else printf '"%s"=-\r\n' "$n"; fi
    done
  } > "$COMPAT/pad.reg"
  wine_ regedit /S "$(winpath "$COMPAT/pad.reg")"
  n=0
  while [ $n -lt 120 ] && programs_left; do sleep 1; n=$((n + 1)); done
  stop_wine
  echo "$want" > "$COMPAT/.tiny-pad"
  echo "pad: registry winebus/DirectInput diperbarui ($want)"
}
# Font CJK (font bawaan aplikasi, cadangan font sistem): tanpa ini teks Mandarin/Jepang/Korea tampil sebagai kotak-kotak, karena Wine bionic tidak membawa font CJK dan tidak
# memakai fontconfig. Font sistem Android (/system/fonts) ditautkan ke C:\windows\Fonts dan didaftarkan di registry, dipasang sebagai
# FontLink\SystemLink font UI bawaan (Tahoma, MS Shell Dlg, Arial, dst.), dan dipetakan dari nama font Windows Jepang/Korea/Mandarin
# lewat FontSubstitutes. TINY_BIONIC_CJKFONTS=0 mematikan. Registry hanya ditulis ulang bila daftar font berubah.
reg_mz() { # string ASCII -> hex(7) UTF-16LE tanpa NUL akhir daftar: "ab" -> 61,00,62,00,00,00,
  s=$1
  while [ -n "$s" ]; do
    c=${s%"${s#?}"}
    printf '%02x,00,' "'$c"
    s=${s#?}
  done
  printf '00,00,'
}
fam_for() { # $1 = pola keluarga font ("CJK JP"); jatuh ke font pertama yang terpasang
  l=$(grep -iE -m1 "$1" "$COMPAT/fonts.links" | cut -d, -f2-)
  [ -n "$l" ] || l=$(head -n1 "$COMPAT/fonts.links" | cut -d, -f2-)
  printf '%s' "$l"
}
apply_fonts() {
  [ "${TINY_BIONIC_CJKFONTS:-1}" = 0 ] && return 0
  [ -f "$COMPAT/pfx/system.reg" ] || return 0
  FD=$COMPAT/pfx/drive_c/windows/Fonts
  LST=$COMPAT/fonts.lst
  : > "$LST"
  # 1) font bawaan aplikasi (TINY_BIONIC_CJKFONT_DIR, disalin dari assets/tiny/fonts): sama di semua perangkat
  if [ -n "${TINY_BIONIC_CJKFONT_DIR:-}" ]; then
    while IFS='|' read -r f fams; do
      [ -f "$TINY_BIONIC_CJKFONT_DIR/$f" ] && echo "$TINY_BIONIC_CJKFONT_DIR/$f|$fams" >> "$LST"
    done <<'EOF'
NotoSansSC-Regular.otf|Noto Sans SC
NotoSansKR-Hangul.otf|Noto Sans KR
EOF
  fi
  # 2) cadangan bila font bawaan tidak ada: font CJK sistem Android
  if [ ! -s "$LST" ]; then
    SRC=${TINY_BIONIC_FONTDIR:-/system/fonts}
    while IFS='|' read -r f fams; do
      [ -f "$SRC/$f" ] && echo "$SRC/$f|$fams" >> "$LST"
    done <<'EOF'
NotoSansCJK-Regular.ttc|Noto Sans CJK JP;Noto Sans CJK KR;Noto Sans CJK SC;Noto Sans CJK TC;Noto Sans CJK HK
NotoSansCJK-VF.otf.ttc|Noto Sans CJK JP;Noto Sans CJK KR;Noto Sans CJK SC;Noto Sans CJK TC;Noto Sans CJK HK
NotoSansCJKjp-Regular.otf|Noto Sans CJK JP
NotoSansCJKkr-Regular.otf|Noto Sans CJK KR
NotoSansCJKsc-Regular.otf|Noto Sans CJK SC
NotoSansCJKtc-Regular.otf|Noto Sans CJK TC
DroidSansFallbackFull.ttf|Droid Sans Fallback
DroidSansFallback.ttf|Droid Sans Fallback
EOF
  fi
  if [ ! -s "$LST" ]; then echo "font cjk: tidak ada font CJK (bawaan aplikasi maupun /system/fonts), dilewati"; return 0; fi
  mkdir -p "$FD"
  : > "$COMPAT/fonts.links"
  while IFS='|' read -r path fams; do
    f=${path##*/}
    [ "$(readlink "$FD/$f" 2>/dev/null)" = "$path" ] || { rm -f "$FD/$f"; ln -s "$path" "$FD/$f"; }
    printf '%s\n' "$fams" | tr ';' '\n' | while read -r fam; do echo "$f,$fam" >> "$COMPAT/fonts.links"; done
  done < "$LST"
  sig="v2:$(cut -d'|' -f1 "$LST" | tr '\n' ',')"
  [ "$(cat "$COMPAT/pfx/.tiny-fonts" 2>/dev/null)" = "$sig" ] && { echo "font cjk: registry sudah $sig"; return 0; }
  LINKS=
  while read -r e; do LINKS="$LINKS$(reg_mz "$e")"; done < "$COMPAT/fonts.links"
  JP=$(fam_for 'CJK JP|Noto Sans SC'); KR=$(fam_for 'CJK KR|Noto Sans KR'); SC=$(fam_for 'CJK SC|Noto Sans SC'); TC=$(fam_for 'CJK TC|Noto Sans SC')
  {
    printf 'Windows Registry Editor Version 5.00\r\n\r\n'
    printf '[HKEY_LOCAL_MACHINE\\Software\\Microsoft\\Windows NT\\CurrentVersion\\Fonts]\r\n'
    while IFS='|' read -r path fams; do f=${path##*/}; printf '"%s (TrueType)"="%s"\r\n' "${f%.*}" "$f"; done < "$LST"
    printf '\r\n[HKEY_LOCAL_MACHINE\\Software\\Microsoft\\Windows NT\\CurrentVersion\\FontLink\\SystemLink]\r\n'
    for n in 'Tahoma' 'MS Shell Dlg' 'MS Shell Dlg 2' 'MS Sans Serif' 'Microsoft Sans Serif' 'Segoe UI' 'Arial' 'Verdana' 'Times New Roman' \
             'Courier New' 'Lucida Console' 'Lucida Sans Unicode' 'Georgia' 'Trebuchet MS' 'Calibri' 'Consolas'; do
      printf '"%s"=hex(7):%s00,00\r\n' "$n" "$LINKS"
    done
    printf '\r\n[HKEY_LOCAL_MACHINE\\Software\\Microsoft\\Windows NT\\CurrentVersion\\FontSubstitutes]\r\n'
    for n in 'MS Gothic' 'MS PGothic' 'MS UI Gothic' 'MS Mincho' 'MS PMincho' 'Meiryo' 'Meiryo UI' 'Yu Gothic' 'Yu Mincho'; do printf '"%s"="%s"\r\n' "$n" "$JP"; done
    for n in 'Gulim' 'GulimChe' 'Dotum' 'DotumChe' 'Batang' 'BatangChe' 'Gungsuh' 'Malgun Gothic'; do printf '"%s"="%s"\r\n' "$n" "$KR"; done
    for n in 'SimSun' 'NSimSun' 'SimHei' 'KaiTi' 'FangSong' 'Microsoft YaHei' 'Microsoft YaHei UI'; do printf '"%s"="%s"\r\n' "$n" "$SC"; done
    for n in 'MingLiU' 'PMingLiU' 'MingLiU_HKSCS' 'Microsoft JhengHei' 'Microsoft JhengHei UI'; do printf '"%s"="%s"\r\n' "$n" "$TC"; done
  } > "$COMPAT/fonts.reg"
  wine_ regedit /S "$(winpath "$COMPAT/fonts.reg")"
  n=0
  while [ $n -lt 120 ] && programs_left; do sleep 1; n=$((n + 1)); done
  stop_wine
  echo "$sig" > "$COMPAT/pfx/.tiny-fonts"
  echo "font cjk: $(cut -d'|' -f1 "$LST" | tr '\n' ' ')terpasang; JP=$JP KR=$KR SC=$SC TC=$TC"
}
echo "$(date +%H:%M:%S) menyiapkan prefix"
step 5 "Memeriksa prefix"
prepare_prefix
step 90 "Memasang emulator x86"
apply_emulator
apply_wincomponents
apply_startup
apply_graphics
apply_audio
apply_pad
apply_fonts
echo "$(date +%H:%M:%S) prefix siap dipakai"
# Pekerjaan pemasangan komponen Windows (dari aplikasi, lihat WinInstaller): skrip dibuat aplikasi, memakai wine_/winpath/programs_left
if [ -n "${TINY_BIONIC_JOB:-}" ] && [ -f "$TINY_BIONIC_JOB" ]; then
  echo "$(date +%H:%M:%S) menjalankan pekerjaan komponen: $TINY_BIONIC_JOB"
  . "$TINY_BIONIC_JOB"
  stop_wine
  echo "$(date +%H:%M:%S) pekerjaan komponen selesai"
fi
# Hanya persiapan (dipanggil aplikasi sebelum layar dibuka): berhenti di sini, program tidak dijalankan
if [ -n "${TINY_BIONIC_PREPARE_ONLY:-}" ]; then step 100 "Selesai"; exit 0; fi

# ---------------------------------------------------------------- jalankan
case "$EXE" in [A-Za-z]:[\\/]*) ;; *) cd "${TINY_BIONIC_WORKDIR:-$(dirname "$EXE")}" 2>/dev/null || cd "$(dirname "$EXE")" || exit 1 ;; esac
# Desktop virtual Wine seperti Winlator: `wine explorer /desktop=shell,LxT program.exe`. Env shortcut TINY_BIONIC_DESKTOP=0 (atau off)
# menjalankan program langsung tanpa explorer; nilai lain (mis. shell,1280x720) menimpa ukuran bawaan.
case "${TINY_BIONIC_DESKTOP:-}" in ""|0|off|OFF|none) DESK= ;; *) DESK=$TINY_BIONIC_DESKTOP ;; esac
if [ -n "$DESK" ]; then
  case "$EXE" in /*) WEXE=$(winpath "$EXE") ;; *) WEXE=$EXE ;; esac
  printf '%s menjalankan: explorer /desktop=%s %s %s\n' "$(date +%H:%M:%S)" "$DESK" "$WEXE" "$*"
  wine_ explorer "/desktop=$DESK" "$WEXE" "$@" &
else
  echo "$(date +%H:%M:%S) menjalankan: $EXE $*"
  wine_ "$EXE" "$@" &
fi
WP=$!
trap 'echo "$(date +%H:%M:%S) dihentikan"; stop_wine; exit 0' TERM INT HUP
wait $WP
rc=$?
echo "$(date +%H:%M:%S) program utama selesai (rc=$rc); menunggu sisa program prefix"
# peluncur yang keluar sementara game lanjut berjalan: tunggu sampai tidak ada program prefix selain layanan Wine
while programs_left; do sleep 2; done
stop_wine
echo "$(date +%H:%M:%S) selesai (rc=$rc)"
exit $rc
