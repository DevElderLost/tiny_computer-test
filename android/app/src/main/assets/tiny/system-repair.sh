#!/bin/bash
# Perbaikan sistem SEKALI JALAN, dijalankan di terminal kontainer (pengguna `tiny`, sudo tanpa kata sandi) oleh
# ExtraSetup pada saat pertama kali desktop dijalankan, bersama pemasangan paket Wayland dan mikrofon.
# Memperbaiki dua gangguan yang membuat `apt install` (mis. flatpak) gagal di rootfs hasil import / proot:
#   1. symlink hasil proot --link2symlink (.l2s) yang menunjuk path host lama (mis. /data/data/com.termux/...) dan
#      menggantung, sehingga berkas penting seperti /usr/bin/perl hilang -> skrip postinst Perl (adduser,
#      addgroup, update-catalog) gagal "not found";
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
say() { echo "[tiny-repair] $*"; }

if [ -f "$MARK" ]; then say "sudah pernah dijalankan"; exit 0; fi
say "memeriksa sistem (hanya sekali, saat pertama kali desktop dijalankan)"

# ---------------------------------------------------------------- 1. symlink .l2s yang menggantung
BROKEN="$(mktemp /tmp/tiny-l2s.XXXXXX)"
WORK="$(mktemp -d /tmp/tiny-fix.XXXXXX)"
trap 'rm -rf "$BROKEN" "$WORK"' EXIT
$SUDO find "$ROOT/usr" "$ROOT/etc" "$ROOT/opt" "$ROOT/var/lib" -xdev -xtype l -lname '*/.l2s/*' 2>/dev/null > "$BROKEN"
N=$(wc -l < "$BROKEN")
STILL="$WORK/still"; : > "$STILL"
if [ "$N" -gt 0 ]; then
  say "$N symlink .l2s menggantung ditemukan"
  # a) berkas aslinya ikut terbawa di /.l2s: cukup salin
  while IFS= read -r l; do
    t="$(readlink "$l")"; f="$ROOT/.l2s/${t##*/}"
    if [ -f "$f" ]; then $SUDO cp -p --remove-destination "$f" "$l" && continue; fi
    printf '%s\n' "$l" >> "$STILL"
  done < "$BROKEN"
  # b) berkas asli tidak ada: ambil dari paketnya (versi terpasang bila masih ada di mirror)
  if [ -s "$STILL" ]; then
    PKGS="$(while IFS= read -r l; do dpkg -S "${l#$ROOT}" 2>/dev/null | head -n1 | cut -d: -f1; done < "$STILL" | sort -u)"
    say "memulihkan dari paket: $(echo $PKGS)"
    mkdir -p "$WORK/deb" "$WORK/x"
    FAIL=0
    for p in $PKGS; do
      v="$(dpkg-query -W -f='${Version}' "$p" 2>/dev/null)"
      ( cd "$WORK/deb" && { apt-get download "$p=$v" || apt-get download "$p"; } ) >/dev/null 2>&1 || FAIL=1
    done
    if [ "$FAIL" = 1 ]; then
      say "GAGAL mengunduh paket pemulih (periksa internet)"
      exit 3
    fi
    for d in "$WORK"/deb/*.deb; do [ -f "$d" ] && dpkg-deb -x "$d" "$WORK/x"; done
    while IFS= read -r l; do
      s="$WORK/x/${l#$ROOT/}"
      if [ -e "$s" ] || [ -L "$s" ]; then
        $SUDO cp -a --remove-destination "$s" "$l" && say "dipulihkan: ${l#$ROOT}"
      else
        say "peringatan: tidak ada di paket: ${l#$ROOT}"
      fi
    done < "$STILL"
  fi
else
  say "tidak ada symlink .l2s yang menggantung"
fi

# ---------------------------------------------------------------- 2. groupadd / useradd tanpa antarmuka audit
if [ -x "$ROOT/usr/sbin/groupadd" ] && [ ! -e "$ROOT/usr/sbin/groupadd.distrib" ]; then
  P="tiny-audit-probe-$$"
  OUT="$($SUDO groupadd --system "$P" 2>&1)"; RC=$?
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
  $SUDO dpkg --configure -a >/dev/null 2>&1
  $SUDO apt-get install -y -f >/dev/null 2>&1
  [ -n "$(dpkg --audit 2>/dev/null)" ] && say "peringatan: masih ada paket belum terkonfigurasi (dpkg --audit)"
fi

$SUDO mkdir -p "$ROOT/var/lib/tiny" && $SUDO touch "$MARK"
say "selesai"
exit 0
