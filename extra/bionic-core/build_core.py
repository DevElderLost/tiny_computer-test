#!/usr/bin/env python3
"""Bangun assets/bionic/bionic-core.tzst: HANYA core DroidDeck-Bionic (runtime, adapter Vulkan, preload, skrip, desktop.reg).

Sumber: rilis terbaru Droid-Deck/DroidDeck-Proton (aset DroidDeck-Bionic-*-aarch64.tar.{gz,xz}, sha512 diperiksa). Bagian yang dipilih
per container (Wine/Proton, DXVK/VKD3D/FEX bawaan, driver, prefix templat) dibuang; daftar CORE_EXCLUDE harus sama dengan
BionicWine.CORE_EXCLUDE di aplikasi.

  build_core.py resolve            -> cetak nama aset terbaru (untuk kunci cache)
  build_core.py build <berkas.tzst> [folder-kerja]
Env: GITHUB_TOKEN (opsional, menaikkan batas API).
"""
import hashlib, json, os, re, shutil, subprocess, sys, tempfile, urllib.request

API = "https://api.github.com/repos/Droid-Deck/DroidDeck-Proton/releases?per_page=30"
ASSET = re.compile(r"^DroidDeck-Bionic-.*aarch64\.tar\.(gz|xz)$")
CORE_MARK = "bionic/desktop.reg"
CORE_EXCLUDE = ["files/lib", "files/bin", "files/default_pfx", "files/share/wine"]


def get(url, binary=False):
    req = urllib.request.Request(url, headers={"User-Agent": "tiny-computer-ci", "Accept": "application/vnd.github+json"})
    tok = os.environ.get("GITHUB_TOKEN")
    if tok and "api.github.com" in url:
        req.add_header("Authorization", "Bearer " + tok)
    with urllib.request.urlopen(req, timeout=120) as r:
        data = r.read()
    return data if binary else data.decode()


def latest():
    best = None
    for r in json.loads(get(API)):
        if r.get("draft"):
            continue
        assets = r.get("assets") or []
        a = next((x for x in assets if ASSET.match(x["name"])), None)
        if not a:
            continue
        if best and r["published_at"] <= best[0]:
            continue
        stem = re.sub(r"\.tar\.(gz|xz)$", "", a["name"])
        s = next((x for x in assets if x["name"].startswith(stem) and "sha512" in x["name"]), None)
        best = (r["published_at"], r["tag_name"], a, s)
    if not best:
        sys.exit("Tidak ada rilis DroidDeck-Bionic-*-aarch64 di Droid-Deck/DroidDeck-Proton")
    return best


def sh(*cmd, **kw):
    print("+", " ".join(cmd), flush=True)
    subprocess.run(cmd, check=True, **kw)


def build(out, work):
    _, tag, a, s = latest()
    if not s:
        sys.exit(f"Rilis {tag} tanpa berkas sha512; dibatalkan")
    os.makedirs(work, exist_ok=True)
    arc = os.path.join(work, a["name"])
    print(f"Mengunduh {a['name']} ({a.get('size', 0) // 1048576} MB) dari {tag}", flush=True)
    sh("curl", "-fL", "--retry", "5", "--retry-delay", "10", "-o", arc, a["browser_download_url"])
    want = re.search(r"(?i)\b[0-9a-f]{128}\b", get(s["browser_download_url"]))
    if not want:
        sys.exit("Berkas checksum tidak berisi sha512")
    h = hashlib.sha512()
    with open(arc, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    if h.hexdigest().lower() != want.group(0).lower():
        sys.exit("sha512 tidak cocok")
    stage = os.path.join(work, "stage")
    shutil.rmtree(stage, ignore_errors=True)
    os.makedirs(stage)
    flag = "xJf" if arc.endswith(".xz") else "xzf"
    sh("tar", flag, arc, "--no-same-owner", *[f"--exclude=*/{e}" for e in CORE_EXCLUDE], "-C", stage)
    os.remove(arc)
    tops = [d for d in os.listdir(stage) if os.path.isfile(os.path.join(stage, d, CORE_MARK))]
    if len(tops) != 1:
        sys.exit(f"Isi paket tidak dikenali ({CORE_MARK} tidak ditemukan; isi: {os.listdir(stage)})")
    top = os.path.join(stage, tops[0])
    for e in CORE_EXCLUDE:  # jaring pengaman bila --exclude tidak kena
        shutil.rmtree(os.path.join(top, e), ignore_errors=True)
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    # hardlink dijadikan berkas biasa: pemasang di aplikasi mengekstrak tanpa tar eksternal
    with open(out, "wb") as fo:
        t = subprocess.Popen(["tar", "-C", stage, "--hard-dereference", "--numeric-owner", "--owner=0", "--group=0", "-cf", "-", tops[0]],
                             stdout=subprocess.PIPE)
        z = subprocess.run(["zstd", "-19", "-T0", "-q", "-c"], stdin=t.stdout, stdout=fo)
        t.stdout.close()
        if t.wait() or z.returncode:
            sys.exit("tar/zstd gagal")
    print(f"OK: {out} ({os.path.getsize(out) // 1048576} MB), core {tops[0]} dari {tag}")


if __name__ == "__main__":
    if len(sys.argv) >= 2 and sys.argv[1] == "resolve":
        _, tag, a, _s = latest()
        print(a["name"])
    elif len(sys.argv) >= 3 and sys.argv[1] == "build":
        build(sys.argv[2], sys.argv[3] if len(sys.argv) > 3 else tempfile.mkdtemp(prefix="bionic-core-"))
    else:
        sys.exit(__doc__)
