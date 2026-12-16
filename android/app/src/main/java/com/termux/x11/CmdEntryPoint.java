package com.termux.x11;

import android.os.ParcelFileDescriptor;
import android.view.Surface;

/**
 * Sisi SERVER Termux:X11 (hanya library + X server, tanpa aplikasi/aktivitas Termux:X11).
 * Kelas ini dijalankan oleh TermuxX11Service di proses terpisah ":x11"; nama kelas, nama method, dan
 * signature native harus sama dengan yang dicari libXlorie.so (registerCmdEntryPointNatives).
 * Berbeda dari Termux:X11 asli: tidak ada Loader/app_process, tidak ada broadcast ke aplikasi lain,
 * dan Looper.loop() tidak dipanggil di sini (service sudah punya looper utama sendiri).
 */
public class CmdEntryPoint extends ICmdEntryInterface.Stub {
    static {
        System.loadLibrary("Xlorie");
    }

    public CmdEntryPoint(String[] args) {
        if (!start(args))
            throw new IllegalStateException("libXlorie start() failed");
    }

    // Dipanggil dari native. Tanpa aplikasi Termux:X11 tidak ada penerima broadcast, jadi tidak melakukan apa-apa.
    @SuppressWarnings("unused") private void sendBroadcast() {}
    @SuppressWarnings("unused") private void sendBroadcastDelayed() {}
    @SuppressWarnings("unused") private void setDocumentTag(String tag) {}

    public static boolean isConnected() { return connected(); }

    public native boolean start(String[] args);
    private static native boolean connected();
    @Override public native void windowChanged(Surface surface);
    @Override public native void cursorWindowChanged(Surface surface);
    @Override public native ParcelFileDescriptor getXConnection();
    @Override public native ParcelFileDescriptor getLogcatOutput();
    @Override public native void reportFatalError(String message);
}
