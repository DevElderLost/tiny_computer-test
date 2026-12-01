# Zink custom (DRI3) untuk Tiny Computer

Mesa Zink (libgallium + libGLX_mesa + libEGL_mesa, glibc aarch64) yang dipakai MENGGANTIKAN Zink bawaan rootfs.
Zink rootfs tidak dihapus: bila paket ini tidak ada, dimatikan (Pengaturan > Driver > OpenGL driver > Custom Zink), atau
dipilih Freedreno OpenGL / Gladio, guest tetap memakai Zink rootfs.

## Mengapa perlu
- Presentasi frame Zink (Kopper) berjalan lewat WSI Vulkan milik driver Vulkan (Turnip). WSI itu memakai DRI3 selama
  `MESA_VK_WSI_DEBUG=sw` tidak dipasang dan X server punya DRI3 (Xwayland hasil patch, `extra/xwayland-dri3-nodrm`).
- Xwayland tanpa DRM menolak `DRI3Open` dengan sengaja. EGL di atas X11 (Wine, Qt, dll.) memanggil `DRI3Open` di
  `dri2_initialize_x11()` (platform_x11.c), dan di sana `dri2_dpy->kopper` baru diisi SESUDAH pengecekan, jadi Zink gagal
  walau Kopper tidak butuh render node. Selama ini ditutup dengan `LIBGL_KOPPER_DRI2=true`. `zink-dri3.patch` memperbaiki
  urutannya: Zink + Kopper melanjutkan tanpa render node (seperti jalur LIBGL_KOPPER_DRI2).
- Dengan paket ini terpakai DAN server benar-benar punya DRI3 (Enable DRI3 + `extra/Xwayland`, bukan X++), aplikasi tidak
  lagi memasang `LIBGL_KOPPER_DRI2`. Selain itu perilaku lama dipertahankan (WSI software di Xwayland biasa dan X++).

## Build
    extra/zink-dri3/build.sh 26 /tmp/zink-dri3-out      # rilis stabil terbaru seri 26 (atau 27, atau x.y.z)
Hasil `zink-dri3-<versi>.tzst`: `libgallium-<versi>.so`, `libGLX_mesa.so.0`, `libEGL_mesa.so.0`, `meta.json`.
CI (job `zink_dri3`) memasukkannya ke `assets/linux_zink_dri3/`; aplikasi memasangnya ke `files/zink_dri3/<id>/` saat dibuka.
Paket juga bisa diimpor manual (zip/tzst).

## Menyetel
Guest memuat paket lewat `LD_LIBRARY_PATH=<folder paket>` (ditambahkan oleh `Launcher.turnipOpt`). Cek di guest:
    MESA_LOADER_DRIVER_OVERRIDE=zink glxinfo -B | grep -i "version\|renderer"    # "Mesa <versi paket>"
    LD_DEBUG=libs glxinfo -B 2>&1 | grep -i "libgallium"                           # path folder zink_dri3
