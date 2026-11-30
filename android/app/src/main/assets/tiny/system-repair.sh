#!/bin/bash
# Perbaikan sistem SEKALI JALAN, dijalankan di terminal kontainer (pengguna `tiny`, sudo tanpa kata sandi) oleh
# ExtraSetup pada saat pertama kali desktop dijalankan, bersama pemasangan paket Wayland dan mikrofon.
# Memperbaiki dua gangguan yang membuat `apt install` (mis. flatpak) gagal di rootfs hasil import / proot:
#   1. /usr/bin/perl (hardlink hasil proot --link2symlink, .l2s) menunjuk path host lama (mis. /data/data/com.termux/...)
#      dan menggantung -> skrip postinst Perl (adduser, addgroup, update-catalog) gagal "not found";
#   2. groupadd/useradd berhenti dengan "Cannot open audit interface - aborting" karena Android memblokir soket
#      audit netlink di dalam proot -> postinst yang membuat grup/akun sistem gagal.
# Penanda selesai: /var/lib/tiny/system-repair-v1.done (dibaca sisi Android: SystemRepair.needed()).
# Kode keluar: 0 = selesai; 3 = butuh internet tetapi unduhan gagal (penanda TIDAK ditulis, dicoba lagi nanti).
# Galat lain hanya dicatat sebagai peringatan: perbaikan ini upaya terbaik dan tidak boleh menghalangi desktop.
set -u
export LANG=C.UTF-8
export DEBIAN_FRONTEND=noninteractive
export PATH="$PATH:/usr/local/sbin:/usr/sbin:/sbin"
ROOT="${TINY_ROOT:-}"          # hanya untuk pengujian; di kontainer kosong
MARK="$ROOT/var/lib/tiny/system-repair-v1.done"
SUDO="${TINY_SUDO-sudo env PATH=$PATH}"
LOG="${TINY_REPAIR_LOG:-$HOME/.local/share/tiny/system-repair.log}"
: > "$LOG" 2>/dev/null
say() { echo "[tiny-repair] $*"; echo "$(date +%H:%M:%S) $*" >> "$LOG" 2>/dev/null; }

if [ -f "$MARK" ]; then say "sudah pernah dijalankan"; exit 0; fi
say "memeriksa sistem (hanya sekali, saat pertama kali desktop dijalankan)"

# ---------------------------------------------------------------- 1. perl: symlink .l2s yang menggantung
# Hanya berkas yang terbukti rusak di rootfs hasil import: /usr/bin/perl dan perl5.* (hardlink paket perl-base yang di
# proot-distro disimpan sebagai symlink .l2s ke path host lama). Tanpa perl, skrip postinst Perl (adduser, addgroup,
# update-catalog) gagal "not found". Tidak ada pemindaian: hanya beberapa path yang diperiksa langsung.
BAD=""
for f in "$ROOT/usr/bin/perl" "$ROOT"/usr/bin/perl5.*; do
  [ -L "$f" ] && [ ! -e "$f" ] || continue
  case "$(readlink "$f")" in */.l2s/*) BAD="$BAD $f" ;; esac
done
if [ -n "$BAD" ]; then
  say "symlink perl menggantung:$(for f in $BAD; do printf ' %s' "${f#$ROOT}"; done)"
  STILL=""
  for f in $BAD; do
    t="$(readlink "$f")"; src="$ROOT/.l2s/${t##*/}"
    # a) berkas aslinya ikut terbawa di /.l2s: cukup salin
    if [ -f "$src" ] && $SUDO cp -p --remove-destination "$src" "$f"; then say "dipulihkan dari /.l2s: ${f#$ROOT}"; else STILL="$STILL $f"; fi
  done
  if [ -n "$STILL" ]; then
    # b) tidak ada: ambil dari paket perl-base (versi terpasang bila masih ada di mirror), diekstrak tanpa Perl
    say "mengunduh perl-base untuk memulihkan perl"
    WORK="$(mktemp -d /tmp/tiny-fix.XXXXXX)"; trap 'rm -rf "$WORK"' EXIT
    mkdir -p "$WORK/deb" "$WORK/x"
    v="$(dpkg-query -W -f='${Version}' perl-base 2>/dev/null)"
    ( cd "$WORK/deb" && { timeout 120 apt-get download "perl-base=$v" || timeout 120 apt-get download perl-base; } ) >/dev/null 2>&1
    if ! ls "$WORK"/deb/*.deb >/dev/null 2>&1; then
      say "GAGAL mengunduh perl-base (periksa internet)"
      exit 3
    fi
    dpkg-deb -x "$WORK"/deb/*.deb "$WORK/x"
    for f in $STILL; do
      s="$WORK/x/usr/bin/${f##*/}"
      if [ -e "$s" ]; then $SUDO cp -a --remove-destination "$s" "$f" && say "dipulihkan dari paket: ${f#$ROOT}"; else say "peringatan: tidak ada di paket: ${f#$ROOT}"; fi
    done
  fi
else
  say "perl normal"
fi

# ---------------------------------------------------------------- 2. groupadd / useradd tanpa antarmuka audit
if [ -x "$ROOT/usr/sbin/groupadd" ] && [ ! -e "$ROOT/usr/sbin/groupadd.distrib" ]; then
  P="tiny-audit-probe-$$"
  OUT="$(timeout 20 $SUDO groupadd --system "$P" 2>&1)"; RC=$?
  if [ $RC -eq 0 ]; then
    $SUDO groupdel "$P" >/dev/null 2>&1
    say "groupadd normal"
  elif echo "$OUT" | grep -qi "audit interface"; then
    say "groupadd/useradd terblokir antarmuka audit: memasang pembungkus"
    for b in groupadd useradd; do
      $SUDO dpkg-divert --local --rename --divert "/usr/sbin/$b.distrib" --add "/usr/sbin/$b" >/dev/null 2>&1
    done
    if [ -e "$ROOT/usr/sbin/groupadd.distrib" ] && [ -e "$ROOT/usr/sbin/useradd.distrib" ]; then
      for b in groupadd useradd; do
        $SUDO install -m 0755 "${TINY_WRAPPERS:-$HOME/.local/share/tiny}/tiny-$b" "/usr/sbin/$b"
      done
    else
      say "peringatan: dpkg-divert gagal, pembungkus tidak dipasang"
    fi
  else
    say "peringatan: groupadd gagal karena hal lain: $OUT"
  fi
fi

# ---------------------------------------------------------------- 3. paket setengah terpasang
if [ -n "$(dpkg --audit 2>/dev/null)" ]; then
  say "mengonfigurasi paket yang setengah terpasang"
  timeout 300 $SUDO env DEBIAN_FRONTEND=noninteractive dpkg --configure -a >/dev/null 2>&1 </dev/null
  timeout 300 $SUDO env DEBIAN_FRONTEND=noninteractive apt-get install -y -f >/dev/null 2>&1 </dev/null
  [ -n "$(dpkg --audit 2>/dev/null)" ] && say "peringatan: masih ada paket belum terkonfigurasi (dpkg --audit)"
fi

$SUDO mkdir -p "$ROOT/var/lib/tiny" && $SUDO touch "$MARK"
say "selesai"
exit 0
