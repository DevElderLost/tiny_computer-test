#!/usr/bin/env python3
"""Menerapkan extra/turnip.patch ke pohon Mesa mana pun, satu berkas per satu berkas.

Patch itu ditulis terhadap satu versi Mesa. Di versi lain sebagian hunk bisa bergeser/sudah ada di upstream, jadi:
  - hunk digeser dengan fuzz (patch --fuzz=2);
  - berkas di TOLERANT (hanya pthread_mutex -> mtx, kosmetik; di Mesa baru sudah mtx) boleh gagal sebagian;
  - berkas lain WAJIB bersih. Kalau gagal, skrip keluar dengan kode 1 dan build versi itu dilewati (bukan driver rusak).
Pemakaian: apply-patch.py <turnip.patch> <pohon-mesa>
"""
import os, re, subprocess, sys, tempfile

TOLERANT = {"src/freedreno/vulkan/tu_shader.cc"}

# Hunk yang konteksnya berubah antar versi Mesa: bila patch gagal untuk berkas ini, hunk yang gagal diganti dengan
# substitusi regex. (regex, pengganti, penanda "sudah diterapkan"). Regex harus cocok TEPAT satu kali.
FALLBACKS = {
    # Mesa 25.1.0: `if (wsi->sw)` di wsi_common_queue_present tanpa kurung kurawal -> konteks hunk tidak cocok.
    "src/vulkan/wsi/wsi_common.c": [
        (r"if \(wsi->sw\)(\s*\{?\s*wsi->WaitForFences)",
         r"if (wsi->sw || (wsi->is_tu_kgsl && (swapchain->dma_buf_semaphore == VK_NULL_HANDLE)))\1",
         "wsi->is_tu_kgsl && (swapchain->dma_buf_semaphore"),
    ],
}


def custom_anon_file(tree):
    """Fallback XDG_RUNTIME_DIR -> /tmp di Linux (nicety: tanpa itu shm/anon file gagal bila XDG_RUNTIME_DIR kosong).
    Kode Mesa bervariasi: `env = os_get_option("XDG_RUNTIME_DIR");` (baru), `path = getenv("XDG_RUNTIME_DIR");` atau
    deklarasi `const char *path = ...;` (25.1.0). Nama variabel diambil dari kodenya sendiri. Bila bentuknya tidak dikenali
    hanya fallback ini yang hilang (hasil "skip", tidak fatal) dan konteksnya dicetak untuk diagnosis."""
    path = os.path.join(tree, "src/util/anon_file.c")
    text = open(path, encoding="utf-8").read()
    if '"/tmp"' in text and "#ifdef __linux__" in text:
        return True
    rx = re.compile(
        r'^([ \t]*)(?:const[ \t]+char[ \t]*\*[ \t]*)?(\w+)[ \t]*=[ \t]*(?:os_get_option|getenv|secure_getenv)'
        r'\([ \t]*"XDG_RUNTIME_DIR"[ \t]*\)[ \t]*;[ \t]*\n', re.M)
    n = 0
    def sub(m):
        nonlocal n
        n += 1
        ind, var = m.group(1), m.group(2)
        return (m.group(0) + "#ifdef __linux__\n" + f"{ind}if (!{var}) {{\n{ind}   {var} = \"/tmp\";\n{ind}}}\n" + "#endif\n")
    new = rx.sub(sub, text)
    if n == 0:
        print('custom anon_file.c: bentuk XDG_RUNTIME_DIR tidak dikenali; konteks:')
        lines = text.split("\n")
        for i, l in enumerate(lines):
            if "XDG_RUNTIME_DIR" in l:
                print("\n".join(f"   {j + 1}: {lines[j]}" for j in range(max(0, i - 3), min(len(lines), i + 4))))
        return "skip"
    open(path, "w", encoding="utf-8").write(new)
    return True


def custom_wsi_drm(tree):
    """wsi_dma_buf_{export,import}_sync_file selalu mengembalikan VK_ERROR_FEATURE_NOT_PRESENT di Linux (dmabuf kgsl tidak
    mendukung ioctl sync_file). Isi fungsinya berbeda antar versi Mesa (mis. 25.1.0 memakai flag static no_dma_buf_sync_file),
    jadi return dini disisipkan tepat setelah kurung buka fungsi. Kedua fungsi WAJIB ditemukan."""
    path = os.path.join(tree, "src/vulkan/wsi/wsi_common_drm.c")
    text = open(path, encoding="utf-8").read()
    marker = "return VK_ERROR_FEATURE_NOT_PRESENT; /* turnip-kgsl */"
    if marker in text:
        return True
    rx = re.compile(r'(VkResult\s+wsi_dma_buf_(?:export|import)_sync_file\s*\([^)]*\)\s*\{[ \t]*\n)')
    found = rx.findall(text)
    if len(found) != 2:
        print(f"custom wsi_common_drm.c: butuh 2 fungsi sync_file, ditemukan {len(found)}")
        return False
    new = rx.sub(lambda m: m.group(1) + "#if defined(__linux__)\n   " + marker + "\n#endif\n", text)
    open(path, "w", encoding="utf-8").write(new)
    return True


def custom_kgsl_display(tree):
    """Turnip kgsl menolak instance yang mengaktifkan VK_KHR_display (`I can't KHR_display`), padahal Turnip tetap
    MENGIKLANKAN ekstensi itu. vulkaninfo mengaktifkan semua ekstensi instance, jadi vkEnumeratePhysicalDevices gagal
    (VK_ERROR_INITIALIZATION_FAILED) dan tidak ada GPU terdeteksi. Pengecekan itu dibuang: tanpa DRM master tidak ada
    display (daftar kosong), sedangkan jalur render/present X11 dan Wayland tidak terpengaruh. Bila bentuk kodenya tidak
    dikenali, build DIGAGALKAN (lebih baik tanpa driver itu daripada driver yang diam-diam masih menolak KHR_display)."""
    path = os.path.join(tree, "src/freedreno/vulkan/tu_knl_kgsl.cc")
    if not os.path.isfile(path):
        print("custom tu_knl_kgsl.cc: berkas tidak ada")
        return False
    text = open(path, encoding="utf-8").read()
    marker = "turnip-kgsl: KHR_display diizinkan"
    if marker in text:
        return True
    if "I can't KHR_display" not in text:
        print("custom tu_knl_kgsl.cc: tidak ada pengecekan KHR_display (sudah dibuang di versi ini)")
        return True
    rx = re.compile(
        r'^([ \t]*)if[ \t]*\([^()]*enabled_extensions\.KHR_display[^()]*\)[ \t]*\{[^{}]*I can\'t KHR_display[^{}]*\}[ \t]*\n',
        re.M)
    if len(rx.findall(text)) != 1:
        print("custom tu_knl_kgsl.cc: pengecekan KHR_display tidak ditemukan tepat 1 kali; konteks:")
        lines = text.split("\n")
        for i, l in enumerate(lines):
            if "KHR_display" in l:
                print("\n".join(f"   {j + 1}: {lines[j]}" for j in range(max(0, i - 3), min(len(lines), i + 5))))
        return False
    new = rx.sub(lambda m: f"{m.group(1)}/* {marker}: vulkaninfo mengaktifkannya */\n", text, count=1)
    open(path, "w", encoding="utf-8").write(new)
    return True


# berkas yang TIDAK memakai hunk di patch, melainkan penanganan sendiri (konteksnya terlalu bervariasi antar versi)
CUSTOM = {"src/util/anon_file.c": custom_anon_file}

# Hunk dulu; bila gagal, berkas DIKEMBALIKAN ke aslinya (hunk yang lolos sebagian bisa meninggalkan #endif yatim) lalu
# ditangani handler kustom.
RESTORE_CUSTOM = {"src/vulkan/wsi/wsi_common_drm.c": custom_wsi_drm}


def try_fallback(tree, name):
    path = os.path.join(tree, name)
    if name not in FALLBACKS or not os.path.isfile(path):
        return False
    text = open(path, encoding="utf-8").read()
    for regex, repl, marker in FALLBACKS[name]:
        if marker in text:
            continue
        if len(re.findall(regex, text)) != 1:
            print(f"fallback {name}: regex tidak cocok tepat 1 kali")
            return False
        text = re.sub(regex, repl, text, count=1)
    open(path, "w", encoding="utf-8").write(text)
    return True

def main():
    patch_file, tree = sys.argv[1], sys.argv[2]
    text = open(patch_file, encoding="utf-8").read()
    parts = re.split(r"(?m)^(?=diff --git )", text)
    bad = []
    for part in parts:
        m = re.match(r"diff --git a/(\S+) b/", part)
        if not m:
            continue
        name = m.group(1)
        if name in CUSTOM:
            res = CUSTOM[name](tree)
            if res is True:
                print(f"OK       {name} (kustom)")
            elif res == "skip":
                print(f"SKIP     {name} (kustom, tidak fatal)")
            else:
                print(f"GAGAL    {name} (kustom)")
                bad.append(name)
            continue
        target = os.path.join(tree, name)
        orig = open(target, encoding="utf-8").read() if name in RESTORE_CUSTOM and os.path.isfile(target) else None
        with tempfile.NamedTemporaryFile("w", suffix=".patch", delete=False, encoding="utf-8") as f:
            f.write(part)
            tmp = f.name
        r = subprocess.run(
            ["patch", "-p1", "--forward", "--fuzz=2", "--no-backup-if-mismatch", "-r", "-", "-i", tmp],
            cwd=tree, capture_output=True, text=True)
        os.unlink(tmp)
        out = (r.stdout + r.stderr).strip()
        if r.returncode == 0:
            print(f"OK       {name}" + (f"\n{out}" if re.search(r"fuzz|offset", out) else ""))
        elif try_fallback(tree, name):
            print(f"OK       {name} (fallback regex)\n{out}")
        elif orig is not None and (open(target, "w", encoding="utf-8").write(orig) or True) and RESTORE_CUSTOM[name](tree):
            print(f"OK       {name} (kustom setelah hunk gagal)\n{out}")
        elif name in TOLERANT:
            print(f"SKIP     {name} (boleh gagal)\n{out}")
        else:
            print(f"GAGAL    {name}\n{out}")
            bad.append(name)
    # penanganan yang tidak terikat berkas di turnip.patch (dijalankan sekali, selalu)
    res = custom_kgsl_display(tree)
    if res is True:
        print("OK       src/freedreno/vulkan/tu_knl_kgsl.cc (kustom, KHR_display)")
    else:
        print("GAGAL    src/freedreno/vulkan/tu_knl_kgsl.cc (kustom)")
        bad.append("src/freedreno/vulkan/tu_knl_kgsl.cc")
    if bad:
        print("::error::turnip.patch tidak cocok dengan pohon Mesa ini: " + ", ".join(bad), file=sys.stderr)
        sys.exit(1)

main()
