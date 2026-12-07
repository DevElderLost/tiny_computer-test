package com.example.tiny_computer.x11

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.system.Os
import android.util.Log
import com.termux.x11.CmdEntryPoint

/**
 * Server X Termux:X11 (libXlorie.so) di proses sendiri (":x11"). Bukan aplikasi Termux:X11 dan bukan bagian dari
 * proses UI: bila server berhenti fatal (library memanggil _exit), hanya proses ini yang mati, UI tetap hidup.
 * Binder yang dikembalikan adalah CmdEntryPoint itu sendiri (ICmdEntryInterface); [TermuxX11] memakainya untuk
 * mengambil koneksi X dan menyerahkan Surface.
 */
class TermuxX11Service : Service() {
    private var server: CmdEntryPoint? = null

    override fun onBind(intent: Intent): IBinder? {
        synchronized(this) {
            server?.let { return it }
            val tmp = intent.getStringExtra(EXTRA_TMP) ?: return null
            val xkb = intent.getStringExtra(EXTRA_XKB) ?: return null
            val display = intent.getStringExtra(EXTRA_DISPLAY) ?: ":4"
            return try {
                // soket X ada di $TMPDIR/.X11-unix/X<n> = /tmp/.X11-unix di dalam kontainer
                Os.setenv("TMPDIR", tmp, true)
                Os.setenv("XKB_CONFIG_ROOT", xkb, true)
                Os.setenv("TERMUX_X11_OVERRIDE_PACKAGE", packageName, true)
                // -extension MIT-SHM: SysV shm tidak bisa di-attach dari proot, jadi Mesa (WSI), Qt dan Wine mencetak
                // "Failed to attach to x11 shm" / gagal membuat swapchain bila server mengiklankan ekstensi ini. Sama
                // dengan jalur Xwayland (lihat Launcher.guiCommand). DRI3/Present tidak bergantung pada MIT-SHM.
                CmdEntryPoint(arrayOf(display, "-ac", "-noreset", "-extension", "MIT-SHM")).also { server = it }
            } catch (t: Throwable) {
                Log.e(TAG, "X server gagal dinyalakan", t)
                null
            }
        }
    }

    // proses ":x11" dimatikan bersama server: soket dibersihkan oleh sisi aplikasi pada start berikutnya
    override fun onUnbind(intent: Intent?): Boolean {
        android.os.Process.killProcess(android.os.Process.myPid())
        return false
    }

    companion object {
        private const val TAG = "TermuxX11Service"
        const val EXTRA_TMP = "tmp"
        const val EXTRA_XKB = "xkb"
        const val EXTRA_DISPLAY = "display"
    }
}
