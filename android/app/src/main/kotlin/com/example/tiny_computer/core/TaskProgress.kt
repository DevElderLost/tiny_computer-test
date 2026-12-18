package com.example.tiny_computer.core

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Status satu tugas panjang (impor Proton/DXVK/FEX, menyiapkan prefix), ditampilkan di dalam layar (bukan popup):
 * persiapan prefix tampil sebagai tahap pertama layar progres aplikasi ([com.example.tiny_computer.ui.AppProgressOverlay]), impor tampil sebagai
 * baris di layar Components. Satu tugas aktif sekaligus. [percent] < 0 = tak tentu.
 * [shown] baru true setelah [delayMs] supaya tugas yang selesai seketika tidak berkedip.
 */
object TaskProgress {
    /** Tag tugas persiapan prefix Wine. */
    const val PREFIX = "prefix"

    var active by mutableStateOf(false)
        private set
    var shown by mutableStateOf(false)
        private set
    var tag by mutableStateOf("")
        private set
    var title by mutableStateOf("")
        private set
    var step by mutableStateOf("")
        private set
    var percent by mutableIntStateOf(-1)
        private set
    /** Galat tugas terakhir dari [launch] beserta tag-nya; null = berhasil. */
    var error by mutableStateOf<String?>(null)
        private set
    /** Naik setiap tugas [launch] selesai, supaya layar membaca ulang daftar paket. */
    var finished by mutableIntStateOf(0)
        private set

    // hidup selama proses: impor tetap selesai dan terlacak walau pengguna pindah layar
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var token = 0

    fun begin(title: String, delayMs: Long = 0, tag: String = "") {
        val t = ++token
        main.post {
            if (t != token) return@post
            this.tag = tag; this.title = title; step = ""; percent = -1; active = true; shown = delayMs <= 0
            if (delayMs > 0) main.postDelayed({ if (t == token && active) shown = true }, delayMs)
        }
    }

    fun update(step: String? = null, percent: Int? = null) {
        val t = token
        main.post {
            if (t != token) return@post
            if (step != null) this.step = step
            if (percent != null) this.percent = percent
        }
    }

    fun end() {
        val t = ++token
        main.post { if (t == token) { active = false; shown = false } }
    }

    /** Menjalankan [block] di latar (panggil dari thread utama). False bila masih ada tugas lain. */
    fun launch(tag: String, title: String, block: () -> Unit): Boolean {
        if (active) return false
        val t = ++token
        this.tag = tag; this.title = title; step = ""; percent = -1; error = null; active = true; shown = true
        scope.launch {
            val result = runCatching { block() }
            main.post {
                error = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
                if (t == token) { active = false; shown = false }
                finished++
            }
        }
        return true
    }
}
