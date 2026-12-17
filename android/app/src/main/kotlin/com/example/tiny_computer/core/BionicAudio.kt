package com.example.tiny_computer.core

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File

/**
 * Audio Wine bionic lewat "Direct Sound (Android)" seperti Winlator: winealsa.drv -> plugin ALSA `tinyaudio`
 * (dibuild dengan NDK di CI, asset bionic/directsound) -> soket unix -> server AAudio di aplikasi (cpp/tinyaudio), tanpa PulseAudio.
 * Mikrofon: AAudio input -> plugin `tinymic` di Wine, dengan monitor realtime (mik -> speaker).
 * Plugin tidak bisa dimuat dari asset langsung, jadi disalin ke files/bionic/directsound dan dipasang lewat
 * ALSA_CONFIG_PATH; imagefs/paket Wine tidak diubah. Bila plugin, libtinyaudio atau libasound bionic tidak ada,
 * skrip peluncuran jatuh kembali ke PulseAudio (PULSE_SERVER tiny) seperti sebelumnya.
 */
object BionicAudio {
    private const val TAG = "BionicAudio"
    const val PLUGIN_ASSET = "bionic/directsound/libasound_module_pcm_tinyaudio.so"
    private const val PLUGIN_NAME = "libasound_module_pcm_tinyaudio.so"

    /** State Compose: side panel ikut digambar ulang saat server bionic siap atau dilepas. */
    var activeApp by mutableStateOf<String?>(null)
        private set

    /** Direct Sound sedang dipakai oleh aplikasi bionic [app] (mik/monitor lewat [SoundControl] memakai server ini). */
    fun activeFor(app: String?): Boolean {
        val active = activeApp ?: return false
        // app == null: side panel dibuka dari layar desktop saat game bionic masih berjalan
        return (app == null || app == active) && TinyAudio.running
    }

    /** Game bionic sudah berakhir: matikan mik/monitor dan kembalikan side panel ke jalur biasa. */
    fun release() {
        activeApp = null
        SoundControl.releaseBionicMic()
    }

    fun pluginAvailable(ctx: Context): Boolean = runCatching { ctx.assets.open(PLUGIN_ASSET).close(); true }.getOrDefault(false)

    const val DIRECT = "direct"; const val OBOE = "oboe"; const val PULSE = "pulse"; const val PULSE_GN = "pulsegn"

    /** Driver yang diminta container: direct (tinyaudio), oboe (ALSA-Oboe), pulse (PulseAudio tiny), pulsegn (PulseAudio GN); auto = direct. */
    fun requested(bc: BionicSettings): String = when (bc.audioDriver) { OBOE, PULSE, PULSE_GN -> bc.audioDriver; else -> DIRECT }
    fun wantsDirect(bc: BionicSettings): Boolean = requested(bc) == DIRECT

    /**
     * Menyiapkan Direct Sound: salin plugin, tulis asound.conf, jalankan server suara dan mik. Mengembalikan env untuk skrip
     * (TINY_BIONIC_AUDIODRV=direct, ALSA_CONFIG_PATH, TINYAUDIO_*), atau null bila tidak bisa (skrip memakai PulseAudio).
     */
    fun prepare(ctx: Context, appId: String, bc: BionicSettings, start: Boolean = true): Map<String, String>? {
        if (start) activeApp = null
        when (requested(bc)) {
            OBOE -> return prepareOboe(ctx, bc)
            PULSE_GN -> return prepareGn(ctx, bc, start)
            PULSE -> return apiEnv(bc, "pulse")
        }
        if (!TinyAudio.available) { Log.w(TAG, "libtinyaudio tidak termuat"); return null }
        val dir = File(BionicWine.root(ctx), "directsound").apply { mkdirs() }
        val plugin = File(dir, PLUGIN_NAME)
        try {
            ctx.assets.open(PLUGIN_ASSET).use { i ->
                val bytes = i.readBytes()
                // bandingkan isi, bukan ukuran: build baru bisa berukuran sama sehingga plugin lama tertinggal
                if (!plugin.isFile || !plugin.readBytes().contentEquals(bytes)) {
                    val tmp = File(dir, "$PLUGIN_NAME.tmp")
                    tmp.writeBytes(bytes)
                    tmp.setReadable(true, false); tmp.setExecutable(true, false)
                    if (!tmp.renameTo(plugin)) { plugin.delete(); tmp.renameTo(plugin) }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "plugin $PLUGIN_ASSET tidak ada di APK: ${e.message}")
            return null
        }
        val sock = TinyAudio.hostSocket()
        val mic = TinyAudio.hostMicSocket()
        val conf = File(dir, "asound.conf")
        val text = listOf(
            "# Dibuat otomatis oleh Tiny Computer (Direct Sound bionic). Jangan diedit.",
            "defaults.namehint.showall off",
            "defaults.namehint.basic on",
            "defaults.namehint.extended off",
            "pcm_type.tinyaudio {", "    lib \"${plugin.absolutePath}\"", "}",
            "pcm.tiny_direct_raw {", "    type tinyaudio", "    socket \"$sock\"", "}",
            "pcm_type.tinymic {", "    lib \"${plugin.absolutePath}\"", "}",
            "pcm.tiny_mic_raw {", "    type tinymic", "    socket \"$mic\"", "}",
            "pcm.tiny_mic_in {", "    type plug", "    slave.pcm \"tiny_mic_raw\"", "}",
            "pcm.tiny_direct_out {", "    type plug", "    slave.pcm \"tiny_direct_raw\"", "}",
            // jangan pakai pcm "null": plugin null membuka /dev/full yang ditolak Android (EACCES)
            "pcm.!default {", "    type asym", "    playback.pcm \"tiny_direct_out\"", "    capture.pcm \"tiny_mic_in\"",
            "    hint { description \"Tiny Computer Direct Sound\" }", "}", "",
        ).joinToString("\n")
        if (!conf.isFile || conf.readText() != text) conf.writeText(text)
        conf.setReadable(true, false)

        if (!start) return envFor(conf, sock, mic) // hanya persiapan prefix: env yang sama supaya registry audio cocok, tanpa menyalakan server
        val buffer = bc.audioBufferMs.takeIf { it > 0 } ?: Cfg.directAudioBufferMs
        if (!TinyAudio.start(buffer)) { Log.w(TAG, "server audio gagal start"); return null }
        if (!TinyAudio.startMic(mic)) Log.w(TAG, "server mik gagal start (suara tetap jalan)")
        activeApp = appId
        return envFor(conf, sock, mic)
    }

    private fun envFor(conf: File, sock: String, mic: String) = mapOf(
        "TINY_BIONIC_AUDIODRV" to "direct",
        "ALSA_CONFIG_PATH" to conf.absolutePath,
        "TINYAUDIO_SOCKET" to sock,
        "TINYAUDIO_MIC_SOCKET" to mic,
    )

    // ------------------------------------------------------------------ ALSA-Oboe (Winlator "ALSA (Oboe)")
    private fun copyAsset(ctx: Context, asset: String, dst: File, exec: Boolean = true): Boolean = try {
        ctx.assets.open(asset).use { i ->
            val bytes = i.readBytes()
            if (!dst.isFile || dst.length() != bytes.size.toLong()) {
                dst.parentFile?.mkdirs()
                val tmp = File(dst.parentFile, dst.name + ".tmp")
                tmp.writeBytes(bytes)
                tmp.setReadable(true, false); if (exec) tmp.setExecutable(true, false)
                if (!tmp.renameTo(dst)) { dst.delete(); tmp.renameTo(dst) }
            }
        }
        true
    } catch (e: Exception) { Log.w(TAG, "asset $asset: ${e.message}"); false }

    /** Env API suara Winlator (AudioOutputSettings): ALSA_USE_SLES / ALSA_BUFFER_SIZE untuk Oboe, PULSEAUDIO_API / PULSE_LATENCY_MSEC untuk GN. */
    private fun apiEnv(bc: BionicSettings, kind: String): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        m["TINY_BIONIC_AUDIODRV"] = kind
        when (kind) {
            OBOE -> {
                if (bc.audioApi == "opensles") m["ALSA_USE_SLES"] = "1"
                if (bc.oboeBuffer in 512..65536 && bc.oboeBuffer % 512 == 0) m["ALSA_BUFFER_SIZE"] = bc.oboeBuffer.toString()
            }
            PULSE_GN -> {
                if (bc.audioApi == "opensles") m["PULSEAUDIO_API"] = "1" else if (bc.audioApi == "aaudio") m["PULSEAUDIO_API"] = "0"
                if (bc.pulseLatency in 1..120) m["PULSE_LATENCY_MSEC"] = bc.pulseLatency.toString()
            }
        }
        return m
    }

    /**
     * ALSA-Oboe: plugin `android_alsa` (Oboe -> AAudio/OpenSL ES di dalam proses Wine, tanpa server) dari Winlator-Ludashi.
     * Berkas disalin dari asset bionic/oboe ke files/bionic/oboe; libOpenSLES.so/libtermux-platform-ns.so milik paket itu
     * ditaruh paling depan LD_LIBRARY_PATH oleh skrip (seperti usr/lib imagefs Winlator).
     */
    private fun prepareOboe(ctx: Context, bc: BionicSettings): Map<String, String>? {
        val dir = File(BionicWine.root(ctx), "oboe")
        val module = File(dir, "alsa-lib/libasound_module_pcm_android_alsa.so")
        val ok = copyAsset(ctx, "bionic/oboe/libasound_module_pcm_android_alsa.so", module) &&
            copyAsset(ctx, "bionic/oboe/libOpenSLES.so", File(dir, "lib/libOpenSLES.so")) &&
            copyAsset(ctx, "bionic/oboe/libtermux-platform-ns.so", File(dir, "lib/libtermux-platform-ns.so"))
        if (!ok) return null
        val conf = File(dir, "asound.conf")
        val text = listOf(
            "# Dibuat otomatis oleh Tiny Computer (ALSA-Oboe bionic). Jangan diedit.",
            "pcm_type.android_alsa {", "    lib \"${module.absolutePath}\"", "}",
            "pcm.!default {", "    type android_alsa", "    hint { description \"Android ALSA to Oboe plugin\" }", "}", "",
        ).joinToString("\n")
        if (!conf.isFile || conf.readText() != text) conf.writeText(text)
        conf.setReadable(true, false)
        return apiEnv(bc, OBOE) + mapOf("ALSA_CONFIG_PATH" to conf.absolutePath, "TINY_BIONIC_OBOE_LIB" to File(dir, "lib").absolutePath)
    }

    // ------------------------------------------------------------------ PulseAudio GN (GameNative, modul AAudio)
    @Volatile private var gnProc: Process? = null
    private val GN_LIBS = mapOf(
        "libgn_ltdl.so" to "libltdl.so", "libgn_pulseaudio.so" to "libpulseaudio.so", "libgn_pulse.so" to "libpulse.so",
        "libgn_pulsecommon-13.0.so" to "libpulsecommon-13.0.so", "libgn_pulsecore-13.0.so" to "libpulsecore-13.0.so",
        "libgn_sndfile.so" to "libsndfile.so",
    )
    private val GN_MODULES = listOf("libprotocol-native.so", "module-aaudio-sink.so", "module-native-protocol-unix.so")

    /**
     * PulseAudio GN: daemon Android (modul module-aaudio-sink) dijalankan sebagai proses oleh aplikasi dan mendengarkan soket unix;
     * Wine (winepulse) tersambung lewat PULSE_SERVER=unix:... dengan libpulse varian yang sama (disalin ke files/bionic/pulse-client
     * sebagai libpulse.so dan libpulse.so.0, ditaruh paling depan LD_LIBRARY_PATH oleh skrip). Diport dari PulseAudioComponent Winlator-Ludashi.
     */
    private fun prepareGn(ctx: Context, bc: BionicSettings, start: Boolean): Map<String, String>? {
        val work = File(BionicWine.root(ctx), "pulse-gn").apply { mkdirs() }
        for ((asset, name) in GN_LIBS) if (!copyAsset(ctx, "bionic/pulse-gn/$asset", File(work, name))) return null
        for (m in GN_MODULES) if (!copyAsset(ctx, "bionic/pulse-gn/modules/$m", File(work, "modules/$m"))) return null
        val client = File(BionicWine.root(ctx), "pulse-client").apply { mkdirs() }
        for ((src, dst) in listOf("libpulse.so" to "libpulse.so", "libpulse.so" to "libpulse.so.0",
            "libpulsecommon-13.0.so" to "libpulsecommon-13.0.so", "libsndfile.so" to "libsndfile.so")) {
            runCatching {
                val d = File(client, dst)
                val s = File(work, src)
                if (!d.isFile || d.length() != s.length()) { s.copyTo(d, overwrite = true); d.setReadable(true, false); d.setExecutable(true, false) }
            }.onFailure { Log.w(TAG, "pustaka klien $dst: ${it.message}") }
        }
        val sock = File(TinyEnv.runtimeDir(), ".pulse-gn").absolutePath
        if (start) startGn(ctx, work, sock)
        return apiEnv(bc, PULSE_GN) + mapOf("TINY_BIONIC_PULSE_SERVER" to "unix:$sock", "TINY_BIONIC_PULSE_CLIENT" to client.absolutePath)
    }

    @Synchronized
    private fun startGn(ctx: Context, work: File, sock: String) {
        if (gnProc?.isAlive == true && File(sock).exists()) return
        gnProc?.destroy()
        File(sock).parentFile?.mkdirs()
        File(sock).delete()
        File(work, "default.pa").writeText(
            "load-module module-native-protocol-unix auth-anonymous=1 auth-cookie-enabled=false socket=\"$sock\"\n" +
                "load-module module-aaudio-sink volume=1.0 performance_mode=1 low_latency=true\n",
        )
        File(work, ".config").deleteRecursively()
        val w = work.absolutePath
        gnProc = Shell.spawn(
            "cd '$w' && export HOME='$w' TMPDIR='${TinyEnv.runtimeDir().absolutePath}' " +
                "LD_LIBRARY_PATH=/system/lib64:'$w/modules':'$w' && exec '$w/libpulseaudio.so' --system=false --disable-shm=true " +
                "--fail=false -n --file=default.pa --daemonize=false --use-pid-file=false --exit-idle-time=-1",
        )
        // winepulse tidak mencoba lagi bila soket belum ada saat pertama tersambung: tunggu soket siap (maks 4 dtk)
        val t0 = android.os.SystemClock.elapsedRealtime()
        while (!File(sock).exists() && android.os.SystemClock.elapsedRealtime() - t0 < 4000) Thread.sleep(20)
        Log.i(TAG, "PulseAudio GN soket ${if (File(sock).exists()) "siap" else "TIDAK muncul"} (${android.os.SystemClock.elapsedRealtime() - t0} ms)")
    }

    fun stopGn() { gnProc?.destroy(); gnProc = null }
}
