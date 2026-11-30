#!/usr/bin/env python3
"""Menerapkan extra/turnip.patch ke pohon Mesa mana pun, satu berkas per satu berkas.

Patch itu ditulis terhadap satu versi Mesa. Di versi lain sebagian hunk bisa bergeser/sudah ada di upstream, jadi:
  - hunk digeser dengan fuzz (patch --fuzz=3);
  - berkas di TOLERANT (hanya pthread_mutex -> mtx, kosmetik; di Mesa baru sudah mtx) boleh gagal sebagian;
  - berkas lain WAJIB bersih. Kalau gagal, skrip keluar dengan kode 1 dan build versi itu dilewati (bukan driver rusak).
Pemakaian: apply-patch.py <turnip.patch> <pohon-mesa>
"""
import os, re, subprocess, sys, tempfile

TOLERANT = {"src/freedreno/vulkan/tu_shader.cc"}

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
        with tempfile.NamedTemporaryFile("w", suffix=".patch", delete=False, encoding="utf-8") as f:
            f.write(part)
            tmp = f.name
        r = subprocess.run(
            ["patch", "-p1", "--forward", "--fuzz=3", "--no-backup-if-mismatch", "-r", "-", "-i", tmp],
            cwd=tree, capture_output=True, text=True)
        os.unlink(tmp)
        out = (r.stdout + r.stderr).strip()
        if r.returncode == 0:
            print(f"OK       {name}")
        elif name in TOLERANT:
            print(f"SKIP     {name} (boleh gagal)\n{out}")
        else:
            print(f"GAGAL    {name}\n{out}")
            bad.append(name)
    if bad:
        print("::error::turnip.patch tidak cocok dengan pohon Mesa ini: " + ", ".join(bad), file=sys.stderr)
        sys.exit(1)

main()
