package com.termux.x11;

/**
 * Sisi KLIEN protokol Lorie tanpa tampilan (bukan SurfaceView): hanya membungkus native libXlorie.so yang
 * terdaftar pada nama kelas ini. Tampilan sebenarnya dipegang DisplayActivity Tiny Computer; Surface-nya
 * diserahkan ke server lewat ICmdEntryInterface.windowChanged. Semua method harus dipanggil dari thread utama
 * (native memakai ALooper thread pemanggil dan JNIEnv thread utama).
 */
public class LorieView {
    static {
        System.loadLibrary("Xlorie");
    }

    // Dibaca native lewat GetFieldID; selalu null.
    @SuppressWarnings("unused") MainActivity activity = null;

    private long ptr;

    public LorieView() { ptr = nativeInit(); }

    public void destroy() {
        if (ptr != 0) nativeDestroy(ptr);
        ptr = 0;
    }

    // ---- dipanggil dari native ----
    @SuppressWarnings("unused") void resetIme() {}
    @SuppressWarnings("unused") void setRendererViewport(int l, int t, int w, int h, float sl, float st, float sw, float sh) {}
    @SuppressWarnings("unused") void setClipboardText(String text) {}
    @SuppressWarnings("unused") void requestClipboard() {}
    @SuppressWarnings("unused") void onSyncReply(int serial) {}

    // ---- API untuk Tiny Computer ----
    public void connect(int fd) { connect(ptr, fd); }
    public boolean connected() { return ptr != 0 && connected(ptr); }
    public void sendWindowChange(int width, int height, int framerate, String name) { sendWindowChange(ptr, width, height, framerate, name); }
    public void setViewport(int x, int y, int w, int h, int expectedW, int expectedH) { setViewport(ptr, x, y, w, h, expectedW, expectedH, 0); }
    public void sendMouseEvent(float x, float y, int button, boolean down, boolean relative) { sendMouseEvent(ptr, x, y, button, down, relative); }
    public boolean sendKeyEvent(int scanCode, int keyCode, boolean down) { return sendKeyEvent(ptr, scanCode, keyCode, down); }
    public void sendTextEvent(byte[] utf8) { sendTextEvent(ptr, utf8); }
    public boolean getCursorState(int[] out) { return ptr != 0 && getCursorState(ptr, out); }

    // ---- native (nama dan signature sama dengan tabel di activity.cpp) ----
    private native long nativeInit();
    private native void nativeDestroy(long ptr);
    private native void setViewport(long ptr, int x, int y, int width, int height, int expectedWidth, int expectedHeight, int hiddenBottom);
    private native void setRendererZoom(long ptr, int percent);
    private native void setZoomAnchor(long ptr, float sourceX, float sourceY, float fracX, float fracY);
    private native void clearZoomAnchor(long ptr);
    private native void setFollowCursorPan(long ptr, boolean enabled);
    private native long getCursorPosition(long ptr);
    private native void sendSync(long ptr, int serial);
    private native void setFiltering(long ptr, int filtering);
    private static native void connect(long ptr, int fd);
    private static native boolean connected(long ptr);
    private static native void startLogcat(long ptr, int fd);
    private native void setClipboardSyncEnabled(long ptr, boolean enabled, boolean ignored);
    private native void sendClipboardAnnounce(long ptr);
    private native void sendClipboardEvent(long ptr, byte[] text);
    private native void sendWindowChange(long ptr, int width, int height, int framerate, String name);
    private native void sendMouseEvent(long ptr, float x, float y, int whichButton, boolean buttonDown, boolean relative);
    private native void sendTouchEvent(long ptr, int action, int id, int x, int y);
    private native void sendStylusEvent(long ptr, float x, float y, int pressure, int tiltX, int tiltY, int orientation, int buttons, boolean eraser, boolean mouseMode);
    private native void requestStylusEnabled(long ptr, boolean enabled);
    private native void sendLockKeysState(long ptr, int state);
    private native boolean sendKeyEvent(long ptr, int scanCode, int keyCode, boolean keyDown);
    private native void sendTextEvent(long ptr, byte[] text);
    private static native boolean requestConnection(long ptr);
    public static native long getLastInputTimestamp();
    public static native void markUserActivity();
    private native boolean getCursorState(long ptr, int[] state);

    // Tanpa @CriticalNative: native mendeteksinya sendiri dan memasang adaptor JNI biasa.
    static class CriticalNativeProbe { static native boolean probe(long value); }
}
