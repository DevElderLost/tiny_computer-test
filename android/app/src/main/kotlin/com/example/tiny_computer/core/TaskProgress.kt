package com.example.tiny_computer.core

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Status satu tugas panjang (impor Proton/DXVK/FEX, pasang core, menyiapkan prefix) untuk popup progress
 * ([com.example.tiny_computer.ui.TaskProgressDialog]). Satu tugas aktif sekaligus. [percent] < 0 = tak tentu (bar berputar).
 * Popup baru tampil setelah [delayMs] supaya tugas yang selesai seketika tidak berkedip.
 */
object TaskProgress {
    var active by mutableStateOf(false)
        private set
    var shown by mutableStateOf(false)
        private set
    var title by mutableStateOf("")
        private set
    var step by mutableStateOf("")
        private set
    var percent by mutableIntStateOf(-1)
        private set

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var token = 0

    fun begin(title: String, delayMs: Long = 0) {
        val t = ++token
        main.post {
            if (t != token) return@post
            this.title = title; step = ""; percent = -1; active = true; shown = delayMs <= 0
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

    /** Menjalankan [block] (di thread pemanggil) dengan popup; selalu menutup popup. */
    inline fun <T> run(title: String, delayMs: Long = 0, block: () -> T): T {
        begin(title, delayMs)
        try { return block() } finally { end() }
    }
}
