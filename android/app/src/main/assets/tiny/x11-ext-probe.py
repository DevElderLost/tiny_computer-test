#!/usr/bin/env python3
# Cek apakah server X di soket tertentu mengiklankan sebuah ekstensi (tanpa xdpyinfo / xcb).
# Pemakaian: x11-ext-probe.py <soket> <ekstensi>
# Kode keluar: 0 = ada, 1 = tidak ada, 2 = tidak bisa dicek (server tidak menjawab / protokol aneh).
import socket
import struct
import sys


def recv_all(s, n):
    b = b""
    while len(b) < n:
        c = s.recv(n - len(b))
        if not c:
            raise EOFError
        b += c
    return b


try:
    path, ext = sys.argv[1], sys.argv[2].encode()
    s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    s.settimeout(3)
    s.connect(path)
    # setup koneksi X11 (little endian, versi 11.0, tanpa otorisasi: server dijalankan dengan -ac)
    s.sendall(struct.pack("<BxHHHH2x", 0x6C, 11, 0, 0, 0))
    h = recv_all(s, 8)
    recv_all(s, struct.unpack("<H", h[6:8])[0] * 4)
    if h[0] != 1:
        sys.exit(2)
    # QueryExtension (opcode 98)
    pad = (-len(ext)) % 4
    s.sendall(struct.pack("<BxHHxx", 98, 2 + (len(ext) + pad) // 4, len(ext)) + ext + b"\0" * pad)
    r = recv_all(s, 32)
    if r[0] != 1:
        sys.exit(2)
    sys.exit(0 if r[8] else 1)
except SystemExit:
    raise
except Exception:
    sys.exit(2)
