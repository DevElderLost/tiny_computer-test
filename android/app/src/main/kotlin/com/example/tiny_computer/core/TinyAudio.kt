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
    private external fun nativeMicStart(path: String): Boolean
    private external fun nativeMicStop()
    private external fun nativeMicSetEnabled(on: Boolean): Boolean
    private external fun nativeMicSetMonitor(on: Boolean): Boolean
    private external fun nativeMicStats(): LongArray

    val running: Boolean get() = available && nativeRunning()

    fun hostSocket(): String = File(TinyEnv.runtimeDir(), ".tinyaudio").absolutePath

    /** Soket mikrofon (plugin ALSA `tinymic` di Wine bionic menyambung ke sini). */
    fun hostMicSocket(): String = File(TinyEnv.runtimeDir(), ".tinymic").absolutePath

    /** Server mikrofon: AAudio input -> soket -> klien Wine. Perekam baru jalan setelah [setMicEnabled]. */
    @Synchronized
    fun startMic(path: String = hostMicSocket()): Boolean {
        if (!available) return false
        File(path).parentFile?.mkdirs()
        val ok = runCatching { nativeMicStart(path) }.getOrDefault(false)
        Log.i(TAG, "startMic($path) -> $ok")
        return ok
    }

    /** Hidupkan/matikan perekam Android; false bila gagal (mis. izin RECORD_AUDIO belum ada). Mematikan mik ikut mematikan monitor. */
    @Synchronized
    fun setMicEnabled(on: Boolean): Boolean = available && runCatching { nativeMicSetEnabled(on) }.getOrDefault(false)

    /** Monitor realtime (mik -> speaker/headphone); hanya bisa saat mik hidup. */
    @Synchronized
    fun setMicMonitor(on: Boolean): Boolean = available && runCatching { nativeMicSetMonitor(on) }.getOrDefault(false)

    /** [klien Wine tersambung, mik hidup 0/1, monitor hidup 0/1] */
    fun micStats(): LongArray = if (available) runCatching { nativeMicStats() }.getOrNull()?.takeIf { it.size >= 3 } ?: LongArray(3) else LongArray(3)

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
        if (available) runCatching { nativeMicStop() }
        if (available && nativeRunning()) nativeStop()
        path = null
        curBuffer = -1
    }

    /** [klien, underrun server, xrun AAudio, buffer (frame), stream terbuka 0/1] */
    fun stats(): LongArray = if (running) nativeStats() else LongArray(5)
}
