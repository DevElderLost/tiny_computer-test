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
    """Fallback XDG_RUNTIME_DIR -> /tmp di Linux. Nama variabel berbeda antar versi Mesa (`env` di get_or_create_user_temp_dir
    pada Mesa baru, `path` di os_create_anonymous_file pada 25.1.0), jadi nama variabel diambil dari kodenya sendiri."""
    path = os.path.join(tree, "src/util/anon_file.c")
    text = open(path, encoding="utf-8").read()
    rx = re.compile(r'^([ \t]*)(\w+) = os_get_option\("XDG_RUNTIME_DIR"\);[ \t]*\n', re.M)
    n = 0
    def sub(m):
        nonlocal n
        n += 1
        ind, var = m.group(1), m.group(2)
        return (m.group(0) + "#ifdef __linux__\n" + f"{ind}if (!{var}) {{\n{ind}   {var} = \"/tmp\";\n{ind}}}\n" + "#endif\n")
    if '"/tmp"' in text and "#ifdef __linux__" in text:
        return True
    text = rx.sub(sub, text)
    if n == 0:
        print("custom anon_file.c: os_get_option(\"XDG_RUNTIME_DIR\") tidak ditemukan")
        return False
    open(path, "w", encoding="utf-8").write(text)
    return True


# berkas yang TIDAK memakai hunk di patch, melainkan penanganan sendiri (konteksnya terlalu bervariasi antar versi)
CUSTOM = {"src/util/anon_file.c": custom_anon_file}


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
            if CUSTOM[name](tree):
                print(f"OK       {name} (kustom)")
            else:
                print(f"GAGAL    {name} (kustom)")
                bad.append(name)
            continue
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
        elif name in TOLERANT:
            print(f"SKIP     {name} (boleh gagal)\n{out}")
        else:
            print(f"GAGAL    {name}\n{out}")
            bad.append(name)
    if bad:
        print("::error::turnip.patch tidak cocok dengan pohon Mesa ini: " + ", ".join(bad), file=sys.stderr)
        sys.exit(1)

main()
