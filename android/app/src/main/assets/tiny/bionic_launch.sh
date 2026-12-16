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
    LIBS=$WLIB:$PACK/lib:/system/lib64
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
echo "$(date +%H:%M:%S) menyiapkan prefix"
step 5 "Memeriksa prefix"
prepare_prefix
step 90 "Memasang emulator x86"
apply_emulator
apply_wincomponents
apply_startup
apply_audio
echo "$(date +%H:%M:%S) prefix siap dipakai"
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
