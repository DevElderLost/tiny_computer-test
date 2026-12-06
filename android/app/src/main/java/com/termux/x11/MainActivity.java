package com.termux.x11;

/**
 * Pengganti kosong untuk com.termux.x11.MainActivity milik Termux:X11. libXlorie.so mencari kelas, field
 * (lastServerHeartbeat) dan method ini lewat nama ketika dimuat; Tiny Computer tidak memuat aktivitas Termux:X11
 * sama sekali. Objek ini tidak pernah dibuat (field LorieView.activity selalu null).
 */
public class MainActivity {
    @SuppressWarnings("unused") private long lastServerHeartbeat;

    @SuppressWarnings("unused") void clientConnectedStateChanged() {}

    @SuppressWarnings("unused") static native void nativeSetLaunchWindowingModeFreeform(Object options);
}
