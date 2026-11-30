# Turnip multi-Mesa

Membangun beberapa Turnip Linux (glibc aarch64) dari Mesa + `extra/turnip.patch`, supaya aplikasi tidak hanya punya satu build.

| spec | arti |
| ---- | ---- |
| `25.1.0` | tag `mesa-25.1.0` (tetap) |
| `26` | rilis stabil terbaru seri 26 (`mesa-26.x.y`) |
| `27` | rilis stabil terbaru seri 27; bila belum ada -> rc terbaru -> cabang `main` (27.0-devel) |

```
extra/turnip-mesa/build.sh 26 /tmp/out     # perlu docker + arm64 (native atau QEMU)
```

`turnip.patch` ditulis terhadap satu versi Mesa. `apply-patch.py` menerapkannya per berkas dan MENGGAGALKAN build versi
yang hunk pentingnya tidak cocok (lebih baik versi itu tidak ada daripada driver rusak). Bila itu terjadi, patch perlu
di-rebase untuk versi tersebut. Hasilnya `turnip-mesa-<versi>.tzst`, diletakkan CI di `assets/linux_turnip/` dan dipasang
aplikasi ke daftar driver Vulkan Linux (Pengaturan -> Driver).
