#!/bin/sh
# Menentukan tag/cabang Mesa untuk satu "spec" dan mencetaknya sebagai baris key=value (cocok untuk $GITHUB_OUTPUT):
#   ref=<tag atau cabang>   rev=<sha dari ls-remote, untuk kunci cache>
#
#   extra/turnip-mesa/resolve-version.sh <spec>
#
# spec:
#   25.1.0  -> persis tag mesa-25.1.0 (versi tetap)
#   26 / 27 -> rilis stabil TERBARU dari seri itu (mesa-26.x.y / mesa-27.x.y). Kalau seri itu belum punya rilis stabil
#              dipakai rc terbaru, dan kalau rc pun belum ada dipakai cabang `main` (mis. 27.0-devel sebelum 27.0 rilis).
set -eu
spec=${1:?usage: resolve-version.sh <25.1.0|26|27>}
remote=${MESA_REMOTE:-https://gitlab.freedesktop.org/mesa/mesa.git}

# "<sha> <versi>" untuk semua tag mesa-<prefix>.*
list() {
  git ls-remote --tags --refs "$remote" "refs/tags/mesa-$1.*" | sed -E 's#^([0-9a-f]+)[[:space:]]+refs/tags/mesa-#\1 #'
}
pick() { # $1 = regex versi; stdin = hasil list()
  awk -v re="$1" '$2 ~ re { print $2 " " $1 }' | sort -V -k1,1 | tail -1
}

case "$spec" in
  *.*.*)
    line=$(list "${spec%.*}" | awk -v v="$spec" '$2 == v { print $2 " " $1 }')
    [ -n "$line" ] || { echo "tag mesa-$spec tidak ada di $remote" >&2; exit 1; }
    ref="mesa-${line% *}"; rev=${line#* } ;;
  [0-9]*)
    all=$(list "$spec")
    line=$(printf '%s\n' "$all" | pick "^$spec\\.[0-9]+\\.[0-9]+\$")
    [ -n "$line" ] || line=$(printf '%s\n' "$all" | pick "^$spec\\.[0-9]+\\.[0-9]+-rc[0-9]+\$")
    if [ -n "$line" ]; then
      ref="mesa-${line% *}"; rev=${line#* }
    else
      ref=main
      rev=$(git ls-remote "$remote" refs/heads/main | awk '{print $1}')
      [ -n "$rev" ] || { echo "cabang main tidak ditemukan" >&2; exit 1; }
      echo "::warning::Mesa seri $spec belum punya tag; memakai cabang main ($rev)" >&2
    fi ;;
  *) echo "spec tidak dikenal: $spec" >&2; exit 1 ;;
esac
echo "ref=$ref"
echo "rev=$rev"
