package com.example.tiny_computer.core

import android.util.Log
import java.io.File

/**
 * Server audio native: menerima PCM dari plugin ALSA `tinyaudio` di guest lewat soket unix lalu memutarnya
 * lewat AAudio (tanpa OpenSL ES). Aplikasi yang memaksa PulseAudio tetap bersuara lewat "jembatan": pulseaudio
 * hanya menjadi sink null dan keluarannya diambil server ini. Implementasi ada di cpp/tinyaudio.
 */
object TinyAudio {
    private const val TAG = "TinyAudio"

    /** Jalur soket DI DALAM guest (container/tmp di sisi Android). Harus sama dengan asound.conf. */
    const val GUEST_SOCKET = "/tmp/.tinyaudio"

    val available: Boolean = runCatching { System.loadLibrary("tinyaudio") }
        .onFailure { Log.w(TAG, "libtinyaudio.so tidak termuat: ${it.message}") }.isSuccess

    @Volatile private var path: String? = null
    @Volatile private var curBuffer = -1

    private external fun nativeStart(path: String, prefillMs: Int, bufferMs: Int, bridgePort: Int): Boolean
    private external fun nativeStop()
    private external fun nativeRunning(): Boolean
    private external fun nativeStats(): LongArray

    val running: Boolean get() = available && nativeRunning()

    fun hostSocket(): String = File(TinyEnv.runtimeDir(), ".tinyaudio").absolutePath

    /** Menyalakan server untuk kontainer saat ini; bila sudah jalan di kontainer lain, dipindahkan. */
    @Synchronized
    fun start(bufferMs: Int = Cfg.directAudioBufferMs): Boolean {
        if (!available) return false
        val want = hostSocket()
        val buffer = bufferMs.coerceIn(10, 200)
        if (running) {
            // buffer yang sama di kontainer yang sama: server dibiarkan jalan. Buffer berbeda (misal Shortcut dengan buffer sendiri,
            // atau kembali ke buffer Settings): server dimulai ulang; klien yang sedang tersambung harus menyambung lagi.
            if (path == want && curBuffer == buffer) return true
            nativeStop()
        }
        File(want).parentFile?.mkdirs()
        // jembatan PulseAudio: module-simple-protocol-tcp di port pulse + 1 (lihat Launcher.pulseConf)
        val ok = nativeStart(want, minOf(30, buffer), buffer, Cfg.defaultAudioPort + 1)
        path = if (ok) want else null
        curBuffer = if (ok) buffer else -1
        Log.i(TAG, "start($want, buffer ${buffer}ms) -> $ok")
        return ok
    }

    @Synchronized
    fun stop() {
        if (available && nativeRunning()) nativeStop()
        path = null
        curBuffer = -1
    }

    /** [klien, underrun server, xrun AAudio, buffer (frame), stream terbuka 0/1] */
    fun stats(): LongArray = if (running) nativeStats() else LongArray(5)
}
