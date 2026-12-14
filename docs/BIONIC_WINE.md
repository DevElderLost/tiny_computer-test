# Wine bionic (DroidDeck-Bionic) tanpa proot

Shortcut `.exe` bisa dijalankan dengan Wine/Proton **bionic** dari paket `DroidDeck-Bionic-*-aarch64` langsung di Android,
tanpa proot. Xwayland dan compositor tetap berjalan dari kontainer; Wine bionic memakai soketnya di `containers/N/tmp`.

## Pemakaian
1. Pengaturan > Grafis > **Wine bionic** > Pasang paket (unduh dari rilis `Droid-Deck/DroidDeck-Proton`, sha512 diperiksa).
2. Pilih jalur grafis. Berlaku pada peluncuran berikutnya.
3. Tambahkan/jalankan shortcut `.exe` seperti biasa. Log: `files/bionic/compat/default/tiny-bionic.log`.

Per shortcut, jalur grafis bisa ditimpa lewat baris env `TINY_BIONIC_GFX=wayland|zink|vortek`.
Variabel lain (`FEX_*`, `WINEDEBUG`, ...) di env shortcut juga diteruskan.

## Jalur grafis
| Nilai | Cara kerja |
|---|---|
| `wayland` (bawaan) | `winewayland.drv` langsung ke compositor; Vulkan lewat adapter Wayland (bionic-vulkan-wrapper) di atas Turnip (adrenotools); DXVK/VKD3D. |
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
