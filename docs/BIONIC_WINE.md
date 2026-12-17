# Wine bionic (DroidDeck-Bionic) tanpa proot

Shortcut `.exe` bisa dijalankan dengan Wine/Proton **bionic** dari paket `DroidDeck-Bionic-*-aarch64` langsung di Android,
tanpa proot. Xwayland dan compositor tetap berjalan dari kontainer; Wine bionic memakai soketnya di `containers/N/tmp`.

## Pemakaian
1. Pengaturan > Grafis > **Wine bionic** > **Install bionic core**. Core (runtime, adapter Vulkan, preload, skrip; tanpa Wine/Proton) sudah
   ada di APK (`assets/bionic/bionic-core.tzst`, dibuat CI oleh `extra/bionic-core/build_core.py` dari rilis `Droid-Deck/DroidDeck-Proton`,
   sha512 diperiksa di CI), jadi tidak perlu internet. Proton/DXVK/FEX dipilih atau diimpor per container.
2. Pilih jalur grafis. Berlaku pada peluncuran berikutnya.
3. Tambahkan/jalankan shortcut `.exe` seperti biasa. Log: `files/bionic/compat/default/tiny-bionic.log`.

Per shortcut, jalur grafis bisa ditimpa lewat baris env `TINY_BIONIC_GFX=wayland|zink|vortek`.
Variabel lain (`FEX_*`, `WINEDEBUG`, ...) di env shortcut juga diteruskan.

## Jalur grafis
| Nilai | Cara kerja |
|---|---|
| `wayland` (bawaan) | `winewayland.drv` langsung ke compositor; Vulkan lewat wrapper Wayland Winlator-Ludashi (assets `wrapper-wayland.tzst`, KGSL poll + forcesync) di atas Turnip (adrenotools); DXVK/VKD3D. Tanpa wrapper itu, atau dengan `TINY_BIONIC_WLWRAPPER=0` di env shortcut, dipakai adapter bawaan paket DroidDeck. Registry prefix `HKCU\Software\Wine\Drivers\Graphics=wayland` ditulis otomatis (wajib untuk Proton 9). |
| `zink` | `winex11.drv` lewat Xwayland `:4`; D3D8-11 lewat WineD3D (OpenGL) di Mesa Zink; D3D12 tetap VKD3D. Game Vulkan-native tidak didukung di mode ini. |
| `vortek` | Vulkan lewat renderer Vortek yang sudah ada. Butuh klien Vortek **bionic** di `files/bionic/vortek/libvulkan_vortek.so`; ICD Vortek di APK adalah glibc dan tidak bisa dimuat Wine bionic. Tanpa itu, otomatis jatuh ke `wayland`. |

## Berkas
- `core/BionicWine.kt`: pasang/hapus paket, terjemah path guest->host, bangun skrip host, matikan sisa proses.
- `assets/tiny/bionic_launch.sh`: peluncur (diturunkan dari `tools/bionic-runtime/tool/launch.sh` DroidDeck, tanpa Steam/gamescope).
- `ui/BionicGroup.kt`: pengaturan. Hook: `Launcher.launchAppLocked`, `Launcher.stopAppSession`, `ExeShortcuts.wineReady`.

## Catatan
- Sumber turunan DroidDeck berlisensi GPL-3.0; kredit: maxjivi05 (DroidDeck), The412Banner (proton-wine, Bannerlator).
- Perangkat Adreno 7xx/8xx (Turnip). Android 12+: nonaktifkan batas proses anak (phantom process killer).
- Belum diuji di perangkat: soket X11 memakai soket abstrak `/tmp/.X11-unix/X4` milik Xwayland.

## Layar hitam pada jalur Wayland langsung

Sesi Shortcut biasa menyalakan Xwayland layar penuh. Di compositor jendela itu menjadi "jendela terbesar": ia menentukan
ukuran scene dan menutupi jendela Wine, sehingga layar hanya hitam. Untuk shortcut yang berjalan lewat Wine bionic dengan
jalur Wayland langsung, sesi sekarang dimulai **tanpa Xwayland** (log sesi: "tanpa Xwayland"). Di sesi X++, desktop XFCE,
atau desktop yang sedang menyala, jalur Wayland langsung otomatis diganti zink (X11 :4) karena di sana layar milik server X.

## DXVK 2.4.1+: VK_ERROR_FEATURE_NOT_PRESENT (-8)

DXVK 2.4.1 ke atas menyalakan `TransformFeedback.geometryStreams` dan `multiViewport` tanpa memeriksa dukungan driver
(`d3d11_device.cpp`, `GetDeviceFeatures`). Turnip Adreno 6xx tidak punya `geometryStreams`, jadi `vkCreateDevice` gagal -8 dan D3D11
tidak pernah jalan. Jalur bionic sekarang memuat `VK_LAYER_TINY_features` (build NDK dari `extra/vkfeatures/vkfeatures.c`,
`libVkLayer_tiny_features.so` di nativeLibraryDir) yang membuang bit fitur yang tidak dimiliki driver. Log sesi memuat baris
`[tiny_features] pNext sType=...: diminta=1, driver=0 -> dibuang` bila ada yang dibuang. `TINY_VK_SPOOF_FEATURES=none` di env
shortcut mematikannya.

## Frame ring, Sync Present, zero-copy (banner_ahb_v1), konfigurasi FPS DXVK
- Compositor native (`waylandcomp`) disamakan dengan Winlator-Ludashi: frame ring di `vk_present.c` (sampai 3 frame di GPU tanpa compositor
  menunggu; buffer yang diganti baru dilepas setelah serial GPU-nya selesai), pacing vsync di thread sendiri (`CompositorHost`, `wl-vsync`),
  baris log `pacing`/`hitch`, dan buffer tanpa role dilepas berirama. **Sync Present** (Pengaturan > Grafis > Wine bionic) mematikan ring:
  tiap scene menunggu GPU seperti dulu. Env shortcut `TINY_BIONIC_SYNCPRESENT=0/1` menimpa.
- Zero-copy lewat `banner_ahb_v1`: compositor memasang global itu bila display layer tersedia dan mengirim event `mode`; klien (adapter Vulkan Wayland
  `bionic-vulkan-wrapper` dengan patch banner_ahb) mengalokasikan swapchain sebagai AHardwareBuffer dan menyerahkannya, sehingga frame penuh layar
  langsung ke SurfaceControl tanpa salinan. Winlator-Ludashi memakai wrapper buatannya (`extra/wrapper-wayland/build.sh`, `WITH_AHB=1`).
  Di tiny jalur wayland kini memakai wrapper yang sama dengan Winlator-Ludashi (`extra/wrapper-wayland/build.sh`, dibangun CI ke
  `assets/graphics_driver/wrapper-wayland.tzst`, dipasang `core/WaylandWrapper.kt`); log sesi mencatat `adapter Vulkan: wrapper Wayland Winlator (...) banner_ahb_v1=ada/TIDAK`.
- DXVK (seperti `DXVKConfigDialog.setEnvVars` Ludashi): batas FPS menyetel `DXVK_FRAME_RATE` dan `DXVK_CONFIG="dxgi.maxFrameRate = N; d3d9.maxFrameRate = N"`,
  maxFrameLatency=1 menambah `dxgi.maxFrameLatency = 1`, async menyetel `DXVK_ASYNC` / `DXVK_GPLASYNCCACHE`. Env shortcut menimpa.

## Zero-copy tidak aktif: scene harus persis seukuran frame game
`layer_candidate` (compositor.c) hanya mengirim frame game langsung ke display layer bila frame itu menutupi seluruh scene di 0,0 dengan ukuran
sama. Dengan `/desktop=shell,960x544` scene = desktop virtual 960x544 sedangkan frame game 960x522 (jendela berbingkai) lalu 960x540, jadi log
mencatat `0 zero-copy frames` walau swapchain AHB (UBWC) sudah dibuat, dan semua frame lewat jalur salin. **Sembunyikan shell Wine** (seperti
Winlator-Ludashi untuk game dari Shortcut, `nativeSetHideShell`) membuang window explorer.exe sehingga scene mengikuti window game.
Default `WINEDEBUG` tidak lagi memuat `+seh,+loaddll` (membanjiri log); pasang di env shortcut bila perlu.


## Audio: Direct Sound (ALSA -> AAudio) dan mikrofon
Setelan container > **Audio driver**: Auto/Direct Sound atau PulseAudio.
- Direct Sound: `winealsa.drv` -> plugin ALSA `tinyaudio` (dibuild NDK di CI: `extra/tinyaudio-bionic`, asset `bionic/directsound`)
  -> soket `tmp/.tinyaudio` -> server AAudio di aplikasi (`cpp/tinyaudio`). `ALSA_CONFIG_PATH` menunjuk ke `files/bionic/directsound/asound.conf`
  dan registry prefix `HKCU\Software\Wine\Drivers\Audio=alsa` ditulis sekali (penanda `.tiny-audio`).
- Butuh `winealsa.so` DAN `libasound.so.2` bionic di paket Wine/core. Bila salah satunya tidak ada, skrip otomatis memakai PulseAudio
  (log: baris `audio paket:` dan `audio:`).
- Mikrofon: AAudio input -> `tmp/.tinymic` -> plugin `tinymic` (ALSA capture default, S16 mono 48 kHz), plus monitor realtime. Saklar di
  setelan container (otomatis saat mulai) dan di menu sesi tab Sound; perlu izin RECORD_AUDIO.
- Driver lain (diport dari Winlator-Ludashi): **ALSA (Oboe)** (plugin `android_alsa` dari asset `bionic/oboe`, env `ALSA_USE_SLES`/`ALSA_BUFFER_SIZE`)
  dan **PulseAudio GN** (daemon GameNative dari asset `bionic/pulse-gn`, modul AAudio, soket `tmp/.pulse-gn`; libpulse varian GN
  disalin ke `files/bionic/pulse-client`, env `PULSEAUDIO_API`/`PULSE_LATENCY_MSEC`). Keduanya ALSA butuh `winealsa.so` + `libasound.so.2`
  di paket; PulseAudio GN butuh `winepulse.so`.

## Performa dan OpenGL (setelan container)
- **OpenGL driver**: auto (bawaan paket/core) | Zink | Freedreno, paket Mesa dari Winlator-Ludashi (`assets/bionic/opengl/opengl_<nama>.tzst`, diambil CI,
  dipasang ke `files/bionic/opengl/<nama>`, ditaruh paling depan LD_LIBRARY_PATH). Freedreno (kgsl) tidak jalan di EGL Wayland; pada jalur Wayland
  langsung skrip memakai Zink (seperti Winlator). Log: baris `OpenGL:`.
- ESYNC, NTSYNC, Fast yield (`WINE_FAST_YIELD`), Offscreen check (`WINE_OFFSCREEN_CHECK_MS=100`), Mesa GL thread, level log Wine. CPU list/topologi
  (`WINE_CPU_TOPOLOGY`) sudah ada sebelumnya.
