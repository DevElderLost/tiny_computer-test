package com.example.tiny_computer.x11

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import com.example.tiny_computer.core.TinyEnv
import com.example.tiny_computer.display.DisplayFit
import com.termux.x11.ICmdEntryInterface
import com.termux.x11.LorieView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Display server "Termux:X11": X server Termux:X11 (libXlorie.so) dibundel di APK sebagai library, TANPA aplikasi
 * Termux:X11. Server berjalan di [TermuxX11Service] (proses ":x11"), tampilan digambar server ke Surface milik
 * DisplayActivity, dan masukan dikirim lewat protokol Lorie (LorieView native). Tidak ada app_process, loader,
 * broadcast, ataupun proses `pkill` yang bisa mematikan aplikasi Termux:X11 yang dipasang pengguna.
 *
 * API masukan sengaja sama dengan XppHost supaya SceneInput cukup memilih salah satunya.
 */
object TermuxX11 {
    private const val TAG = "TermuxX11"
    const val DISPLAY_NUM = 4
    private const val BTN_LEFT = 1
    private const val BTN_MIDDLE = 2
    private const val BTN_RIGHT = 3
    private const val BTN_SCROLL = 4

    @Volatile var displayAttached = false
    @Volatile var lastError: String? = null
    @Volatile var size: Pair<Int, Int>? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    @Volatile private var service: ICmdEntryInterface? = null
    /** True setelah server hidup dan klien Lorie terhubung. Surface baru diserahkan ke server hanya sesudahnya. */
    @Volatile private var ready = false
    private var connection: ServiceConnection? = null
    @Volatile private var view: LorieView? = null
    @Volatile private var surface: Surface? = null
    @Volatile private var cursorSurface: Surface? = null
    /** Persegi tempat server menggambar layar di dalam Surface: x, y, lebar, tinggi (piksel View). */
    @Volatile var viewport = intArrayOf(0, 0, 0, 0)
        private set
    private var surfW = 0
    private var surfH = 0
    private var curX = 0
    private var curY = 0
    private var scrollRemV = 0
    private var scrollRemH = 0

    val isRunning: Boolean get() = service?.asBinder()?.isBinderAlive == true

    /** libXlorie.so hanya ada di APK yang dibangun CI dengan job termux_x11. */
    fun available(ctx: Context): Boolean = File(ctx.applicationInfo.nativeLibraryDir, "libXlorie.so").isFile

    fun socketFile(): File = File(TinyEnv.runtimeDir(), ".X11-unix/X$DISPLAY_NUM")

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() === Looper.getMainLooper()) block() else main.post(block)
    }

    /** Dipanggil dari thread latar (bukan thread utama): menunggu service dan koneksi X. */
    fun ensureStarted(ctx: Context, w: Int, h: Int): Boolean {
        check(Looper.myLooper() !== Looper.getMainLooper()) { "ensureStarted must not run on the main thread" }
        synchronized(lock) {
            lastError = null
            if (!available(ctx)) return fail("libXlorie.so is not in this APK (CI build without the termux_x11 job)")
            if (isRunning && size == w to h) return true
            stopLocked()
            val xkb = File(TinyEnv.containerDir(), "usr/share/X11/xkb")
            if (!xkb.isDirectory) return fail("XKB data not found in rootfs: ${xkb.path}")
            val tmp = TinyEnv.runtimeDir().apply { mkdirs() }
            // sisa soket/lock dari server sebelumnya
            runCatching { socketFile().delete() }
            runCatching { File(tmp, ".X$DISPLAY_NUM-lock").delete() }

            val latch = CountDownLatch(1)
            var binder: IBinder? = null
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, b: IBinder?) { binder = b; latch.countDown() }
                override fun onServiceDisconnected(name: ComponentName) {
                    Log.w(TAG, "proses :x11 berhenti")
                    ready = false
                    service = null
                }
                override fun onNullBinding(name: ComponentName) { latch.countDown() }
            }
            val intent = Intent(ctx, TermuxX11Service::class.java)
                .putExtra(TermuxX11Service.EXTRA_TMP, tmp.absolutePath)
                .putExtra(TermuxX11Service.EXTRA_XKB, xkb.absolutePath)
                .putExtra(TermuxX11Service.EXTRA_DISPLAY, ":$DISPLAY_NUM")
            if (!ctx.applicationContext.bindService(intent, conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT))
                return fail("bindService failed")
            connection = conn
            if (!latch.await(15, TimeUnit.SECONDS) || binder == null) {
                stopLocked()
                return fail("X server is not responding (see logcat TermuxX11Service)")
            }
            service = ICmdEntryInterface.Stub.asInterface(binder)

            // server baru boleh dihubungi setelah soketnya ada
            val sock = socketFile()
            var waited = 0
            while (!sock.exists() && waited < 100) { Thread.sleep(100); waited++ }
            if (!sock.exists()) { stopLocked(); return fail("X socket ${sock.path} did not appear") }

            // klien Lorie harus dibuat dan dihubungkan di thread utama (ALooper thread itu dipakai native)
            val done = CountDownLatch(1)
            var err: String? = null
            main.post {
                try {
                    val v = LorieView()
                    val fd = service!!.xConnection ?: throw IllegalStateException("getXConnection null")
                    v.connect(fd.detachFd())
                    @Suppress("DEPRECATION")
                    val hz = (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.refreshRate
                    v.sendWindowChange(w, h, max(hz.roundToInt(), 30), "builtin")
                    view = v
                } catch (t: Throwable) {
                    err = t.message ?: t.javaClass.simpleName
                } finally { done.countDown() }
            }
            if (!done.await(10, TimeUnit.SECONDS) || err != null) { stopLocked(); return fail(err ?: "koneksi klien timeout") }
            size = w to h
            curX = w / 2
            curY = h / 2
            ready = true
            surface?.let { pushSurface(it) }
            cursorSurface?.let { runCatching { service?.cursorWindowChanged(it) } }
            Log.i(TAG, "Termux:X11 server aktif ${w}x$h socket=${sock.path}")
            return true
        }
    }

    private fun fail(msg: String): Boolean {
        lastError = msg
        Log.e(TAG, msg)
        return false
    }

    /**
     * Surface layar desktop; null saat layar ditutup. Dipanggil dari thread UI: TIDAK boleh mengambil [lock], karena
     * [ensureStarted] memegangnya sambil menunggu thread UI (callback service dan pembuatan klien Lorie). Surface hanya
     * disimpan bila server belum siap; [ensureStarted] menyerahkannya begitu siap.
     */
    fun setSurface(s: Surface?, width: Int = surfW, height: Int = surfH) {
        surface = s
        surfW = width
        surfH = height
        if (!ready) return
        if (s != null) pushSurface(s)
        else runCatching { service?.windowChanged(null) }.onFailure { Log.e(TAG, "windowChanged(null)", it) }
    }

    private fun pushSurface(s: Surface) {
        runCatching { service?.windowChanged(s) }.onFailure { Log.e(TAG, "windowChanged", it) }
        cursorSurface?.let { runCatching { service?.cursorWindowChanged(it) } }
        applyViewport()
    }

    /**
     * Surface kecil (SurfaceView transparan) tempat server menggambar kursor X. Seperti di Termux:X11 asli, server TIDAK
     * menggambar kursor di Surface layar; tanpa Surface ini kursor tidak terlihat.
     */
    fun setCursorSurface(s: Surface?) {
        cursorSurface = s
        if (!ready) return
        runCatching { service?.cursorWindowChanged(s) }.onFailure { Log.e(TAG, "cursorWindowChanged", it) }
    }

    /** Isi [out] (6 angka): x, y, hotspot x, hotspot y, lebar, tinggi bitmap kursor. Thread utama. */
    fun cursorState(out: IntArray): Boolean = ready && view?.getCursorState(out) == true

    /** Mode Fit = letterbox dengan rasio asli; Stretch/Soft Stretch = isi seluruh Surface (Soft Stretch tidak didukung server ini). */
    fun applyViewport() {
        val sz = size ?: return
        val vw = surfW
        val vh = surfH
        if (vw <= 0 || vh <= 0) return
        val (x, y, w, h) = if (DisplayFit.mode == DisplayFit.FIT) {
            val s = min(vw / sz.first.toFloat(), vh / sz.second.toFloat())
            val dw = (sz.first * s).roundToInt()
            val dh = (sz.second * s).roundToInt()
            listOf((vw - dw) / 2, (vh - dh) / 2, dw, dh)
        } else listOf(0, 0, vw, vh)
        viewport = intArrayOf(x, y, w, h)
        onMain { view?.setViewport(x, y, w, h, sz.first, sz.second) }
    }

    fun stop() = synchronized(lock) {
        displayAttached = false
        stopLocked()
    }

    private fun stopLocked() {
        // displayAttached sengaja TIDAK diubah di sini: itu milik DisplayActivity (true saat Surface layar ada).
        // ensureStarted memanggil stopLocked() sesudah surfaceCreated; mereset di sini membuat SceneInput membuang
        // semua gerakan jari karena mengira layar Termux:X11 tidak terpasang.
        ready = false
        DisplayFit.softSupported = true
        val v = view
        view = null
        if (v != null) onMain { runCatching { v.connect(-1); v.destroy() } }
        service = null
        connection?.let { c -> runCatching { TinyEnv.app.applicationContext.unbindService(c) } }
        connection = null
        size = null
        scrollRemV = 0; scrollRemH = 0
        runCatching { socketFile().delete() }
    }

    // ------------------------------------------------------------------ Masukan (sama dengan XppHost)

    fun cursor(out: IntArray): Int {
        if (out.size < 2) return 0
        out[0] = curX
        out[1] = curY
        return 2
    }

    fun moveTo(x: Int, y: Int) {
        val sz = size ?: return
        curX = x.coerceIn(0, max(sz.first - 1, 0))
        curY = y.coerceIn(0, max(sz.second - 1, 0))
        val fx = curX.toFloat(); val fy = curY.toFloat()
        onMain { view?.sendMouseEvent(fx, fy, 0, false, false) }
    }

    private var remX = 0
    private var remY = 0

    /** [dx]/[dy] dalam 1/256 piksel scene (satuan gerak relatif compositor). */
    fun moveByFixed(dx: Int, dy: Int) {
        val sz = size ?: return
        remX += dx; remY += dy
        val ix = remX / 256; val iy = remY / 256
        if (ix == 0 && iy == 0) return
        remX -= ix * 256; remY -= iy * 256
        curX = (curX + ix).coerceIn(0, max(sz.first - 1, 0))
        curY = (curY + iy).coerceIn(0, max(sz.second - 1, 0))
        val fx = curX.toFloat(); val fy = curY.toFloat()
        onMain { view?.sendMouseEvent(fx, fy, 0, false, false) }
    }

    /** Kode tombol evdev (BTN_LEFT 272, BTN_RIGHT 273, BTN_MIDDLE 274). */
    fun evdevButton(code: Int, down: Boolean) {
        val b = when (code) { 272 -> BTN_LEFT; 273 -> BTN_RIGHT; 274 -> BTN_MIDDLE; else -> return }
        onMain { view?.sendMouseEvent(0f, 0f, b, down, true) }
    }

    /** [steps] takik roda: positif = gulir ke bawah. Server membagi nilai dengan 120 per takik. */
    fun wheel(steps: Int) {
        val n = steps.coerceIn(-20, 20)
        if (n != 0) onMain { view?.sendMouseEvent(0f, n * 120f, BTN_SCROLL, false, true) }
    }

    /** [axis] 0 vertikal, 1 horizontal; [value] dalam 1/120 takik, positif = bawah/kanan. */
    fun smoothScroll(axis: Int, value: Int) {
        if (value == 0) return
        if (axis == 0) onMain { view?.sendMouseEvent(0f, value.toFloat(), BTN_SCROLL, false, true) }
        else onMain { view?.sendMouseEvent(value.toFloat(), 0f, BTN_SCROLL, false, true) }
    }

    /** [evdev] kode tombol Linux; server menambah 8 sendiri (keycode X11). */
    fun key(evdev: Int, down: Boolean) {
        if (evdev !in 1..247) return
        onMain { view?.sendKeyEvent(evdev, 0, down) }
    }
}
