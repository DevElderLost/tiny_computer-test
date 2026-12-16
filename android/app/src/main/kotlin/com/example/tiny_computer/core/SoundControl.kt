package com.example.tiny_computer.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.tiny_computer.AudioStream
import com.example.tiny_computer.ui.findActivity
import kotlinx.coroutines.delay

/**
 * Keadaan dan aturan mikrofon yang dipakai bersama oleh tab Sound di menu sesi (SessionDrawer) dan
 * Pengaturan > Audio, supaya keduanya selalu sejalan.
 *
 * Aturan utama: mikrofon (dan monitor realtime-nya) hanya boleh hidup pada mode PulseAudio. Mikrofon
 * virtual dibuat dari modul pulseaudio (AndroidSink/AndroidMic); pada mode Direct (ALSA native Android)
 * jalur itu tidak dipakai aplikasi, jadi saklarnya dikunci mati dan mikrofon yang sedang berjalan
 * dihentikan saat mode berpindah ke Direct.
 */
object SoundControl {
    const val MIC_SOCKET = "/tmp/android_audio"

    /** Mikrofon Android sedang dialirkan ke guest. */
    var micOn by mutableStateOf(false)
        private set

    /** Loopback mik -> speaker (monitor realtime) menyala; hanya bermakna bila [micOn]. */
    var monitorOn by mutableStateOf(false)
        private set

    /** Mode yang sebenarnya dipakai: Direct hanya bila dipilih DAN plugin tinyaudio tersedia. */
    var directMode by mutableStateOf(Launcher.directAudioActive())
        private set

    /** Mikrofon hanya bisa dihidupkan pada mode PulseAudio. */
    val micAllowed: Boolean get() = !directMode

    /**
     * Seperti [micAllowed] tetapi untuk aplikasi Shortcut [app]: mode suara milik Shortcut itu (Pulse/ALSA) menang atas
     * pengaturan global; `null` (desktop) memakai pengaturan global.
     */
    fun micAllowedFor(app: String?): Boolean = if (BionicAudio.activeFor(app)) true else when (if (app == null) null else ShortcutPrefs.get(app).sound) {
        ShortcutPrefs.SOUND_PULSE -> true
        ShortcutPrefs.SOUND_ALSA -> false
        else -> micAllowed
    }

    /**
     * Perintah mikrofon dijalankan di terminal kontainer hanya bila desktop menyala (shell-nya benar-benar di dalam
     * proot). Selain itu (sesi Shortcut) lewat proot terpisah, kalau tidak klien mikrofon tidak pernah tersambung
     * dan perekam Android tidak mulai.
     */
    private fun runInGuest(ctx: Context, script: String, job: String? = null) {
        if (Launcher.guiStarted) {
            TermSessions.forCurrent(ctx).writeLine(script)
            return
        }
        // proot dibuat di thread latar (menulis skrip dan memulai proses), bukan di thread UI
        Thread({
            runCatching { if (job != null) Launcher.startGuestJob(ctx.applicationContext, job, script) else Launcher.runGuestScript(ctx.applicationContext, script) }
                .onFailure { android.util.Log.w("SoundControl", "perintah mikrofon di guest gagal: ${it.message}") }
        }, "tiny-mic-cmd").apply { isDaemon = true; start() }
    }

    /**
     * Dipanggil Pengaturan > Audio saat saklar "Direct audio" berubah (mode keluaran hanya diganti dari sana).
     * Pindah ke Direct langsung mematikan mikrofon; mode keluaran berlaku penuh pada peluncuran berikutnya.
     */
    fun setDirect(ctx: Context, direct: Boolean) {
        Cfg.directAudio = direct
        directMode = Launcher.directAudioActive()
        if (directMode) stopMic(ctx)
    }

    /** Wine bionic (Direct Sound): mik/monitor dikendalikan lewat server tinyaudio, bukan pulseaudio/guest. */
    private var bionicMode = false

    /** Dipanggil [BionicAudio.release]; mik jalur PulseAudio tidak disentuh. */
    fun releaseBionicMic() {
        if (!bionicMode) return
        bionicMode = false
        TinyAudio.setMicEnabled(false) // sekaligus mematikan monitor
        micOn = false; monitorOn = false
    }

    /** Hidupkan mikrofon; false bila ditolak (mode Direct, atau izin RECORD_AUDIO belum diberikan). */
    fun startMic(ctx: Context, app: String? = null): Boolean {
        if (!micAllowedFor(app)) return false
        if (BionicAudio.activeFor(app)) {
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ctx.findActivity()?.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
                return false
            }
            if (micOn && !bionicMode) stopMic(ctx) // lepas mik PulseAudio yang masih menyala
            if (!TinyAudio.setMicEnabled(true)) return false
            bionicMode = true; micOn = true
            return true
        }
        if (micOn) return true
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ctx.findActivity()?.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return false
        }
        // server soket di sisi Android dulu (guest menyambung), lalu klien di guest
        Launcher.ensurePulseForMic()
        AudioStream.startStreaming("${TinyEnv.dataPath}/containers/${TinyEnv.currentContainer}$MIC_SOCKET")
        runInGuest(ctx, Launcher.micCommand(MIC_SOCKET), job = "mic")
        micOn = true
        return true
    }

    fun stopMic(ctx: Context) {
        if (bionicMode) {
            bionicMode = false
            TinyAudio.setMicEnabled(false) // sekaligus mematikan monitor
            micOn = false; monitorOn = false
            return
        }
        if (!micOn && !monitorOn) return
        if (Launcher.guiStarted) TermSessions.forCurrent(ctx).writeLine(Launcher.micStopCommand(MIC_SOCKET)) // modul loopback ikut dibongkar
        else runInGuest(ctx, Launcher.micStopCommand(MIC_SOCKET))
        Launcher.stopGuestJob("mic")
        AudioStream.stopStreaming() // tidak memblokir thread UI
        micOn = false
        monitorOn = false
    }

    /** Monitor realtime; hanya bisa menyala selama mikrofon hidup. */
    fun setMonitor(ctx: Context, on: Boolean) {
        if (on && !micOn) return
        if (bionicMode) { if (TinyAudio.setMicMonitor(on) || !on) monitorOn = on; return }
        runInGuest(ctx, Launcher.micMonitorCommand(on))
        monitorOn = on
    }

    /**
     * Thread perekam bisa berhenti sendiri (guest menutup soket, AudioRecord gagal). Tanpa pemantauan ini
     * saklar tetap "hidup" padahal tidak ada suara yang mengalir. Dipanggil dari LaunchedEffect(micOn).
     */
    suspend fun watchMic(ctx: Context) {
        if (bionicMode) return // server tinyaudio tidak punya thread/soket guest yang perlu dipantau
        var waited = 0
        while (micOn) {
            delay(1000)
            if (!AudioStream.running) { stopMic(ctx); break }
            // klien di guest tidak pernah tersambung (socat/pacat tidak ada, atau proot gagal): saklar jangan tampak hidup
            if (!AudioStream.connected && ++waited >= 25) {
                android.widget.Toast.makeText(ctx.applicationContext, "Microphone client did not connect. Run: sudo apt install -y socat pulseaudio-utils", android.widget.Toast.LENGTH_LONG).show()
                stopMic(ctx)
                break
            }
        }
    }
}
