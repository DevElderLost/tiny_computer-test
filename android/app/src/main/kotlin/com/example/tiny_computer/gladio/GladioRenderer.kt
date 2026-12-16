package com.example.tiny_computer.gladio

import android.content.Context
import android.util.Log
import com.example.tiny_computer.core.TinyEnv
import com.example.tiny_computer.vortek.VortekRenderer
import com.example.tiny_computer.xpp.NativeX11
import com.example.tiny_computer.xpp.XppHost
import java.io.File
import java.util.concurrent.Executors

/**
 * Gladio (dari Winlator): libGL guest (libGL.so.1 Gladio, glibc) mengirim perintah OpenGL lewat ring buffer ashmem ke
 * renderer native di proses aplikasi (libgladiorenderer.so, OpenGL ES). Ring buffer dibuat saat guest mengirim request
 * GLX privat ke X++ ([NativeX11.nativeSetGladioHandler]); hasil render di-blit ke AHardwareBuffer window X++ dan
 * ditampilkan lewat jalur Present. Hanya jalan dengan Display server X++.
 *
 * Nama method callback (dipakai native) dan method handler (dipakai X++) dicari lewat nama: jangan diubah.
 */
class GladioRenderer private constructor() {
    // ---- JNI (libgladiorenderer.so) ----
    private external fun createGLContext(clientFd: Int): Long
    private external fun destroyGLContext(contextPtr: Long)
    private external fun createGLXContext(contextId: Int, sharedContextPtr: Long): Long
    private external fun destroyGLXContext(contextPtr: Long)

    private val glContexts = HashMap<Int, HashMap<Int, Long>>()   // clientFd -> contextId -> GLContext*
    private val glxContexts = HashMap<Int, HashMap<Int, Long>>()  // clientFd -> contextId -> GLXContext*
    // Penghancuran dijalankan di thread terpisah: pthread_join di destroyGLContext tidak boleh memblokir thread X++
    // (thread renderer bisa sedang menunggu kunci server X++ di callback ukuran/buffer window).
    private val cleanup = Executors.newSingleThreadExecutor { r -> Thread(r, "Gladio-cleanup") }

    // ---- Callback dari native (GetMethodID) ----
    private fun getWindowSize(windowId: Int): ShortArray {
        val h = XppHost.nativeHandle
        return shortArrayOf(NativeX11.nativeVortekWindowWidth(h, windowId).toShort(), NativeX11.nativeVortekWindowHeight(h, windowId).toShort())
    }
    // Sengaja kosong: mengosongkan isi window di X++ tidak diperlukan (buffer window diganti lewat Present).
    private fun clearWindowContent(windowId: Int) {}
    private fun getWindowHardwareBuffer(windowId: Int, bgra: Boolean): Long =
        NativeX11.nativeVortekWindowBuffer(XppHost.nativeHandle, windowId, bgra)
    private fun presentWindowContent(windowId: Int) = NativeX11.nativeVortekWindowUpdate(XppHost.nativeHandle, windowId)
    private fun getGLXContextPtr(clientFd: Int, id: Int): Long = synchronized(glxContexts) { glxContexts[clientFd]?.get(id) ?: 0L }

    // ---- Handler untuk X++ (dipanggil dari thread klien X++) ----
    fun createGlContext(clientFd: Int, contextId: Int) {
        val ptr = createGLContext(clientFd)
        VortekRenderer.vlog("gladio: createGLContext fd=$clientFd id=$contextId -> $ptr")
        if (ptr == 0L) return
        synchronized(glContexts) { glContexts.getOrPut(clientFd) { HashMap() }[contextId] = ptr }
    }

    fun destroyGlContext(clientFd: Int, contextId: Int) {
        val ptr = synchronized(glContexts) { glContexts[clientFd]?.remove(contextId) } ?: return
        cleanup.execute { runCatching { destroyGLContext(ptr) } }
    }

    fun createGlxContext(clientFd: Int, contextId: Int, shareId: Int) {
        val shared = if (shareId != 0) getGLXContextPtr(clientFd, shareId) else 0L
        val ptr = createGLXContext(contextId, shared)
        VortekRenderer.vlog("gladio: createGLXContext fd=$clientFd id=$contextId share=$shareId -> $ptr")
        if (ptr == 0L) return
        synchronized(glxContexts) { glxContexts.getOrPut(clientFd) { HashMap() }[contextId] = ptr }
    }

    fun destroyGlxContext(clientFd: Int, contextId: Int) {
        val ptr = synchronized(glxContexts) { glxContexts[clientFd]?.remove(contextId) } ?: return
        cleanup.execute { runCatching { destroyGLXContext(ptr) } }
    }

    fun clientGone(clientFd: Int) {
        val gl = synchronized(glContexts) { glContexts.remove(clientFd) }
        val glx = synchronized(glxContexts) { glxContexts.remove(clientFd) }
        if (gl == null && glx == null) return
        cleanup.execute {
            gl?.values?.forEach { runCatching { destroyGLContext(it) } }
            glx?.values?.forEach { runCatching { destroyGLXContext(it) } }
        }
    }

    companion object {
        private const val TAG = "Gladio"
        /** libGL Gladio ditaruh di folder sendiri dan baru dipakai bila folder ini masuk LD_LIBRARY_PATH (sesi dengan Gladio aktif). */
        const val GUEST_LIB_DIR = "/usr/lib/gladio"

        @Volatile private var instance: GladioRenderer? = null

        /**
         * libGL Gladio hasil build Winlator menanam path soket X server sebagai string tetap (`WINLATOR_X11_PATH`) dan
         * membuka koneksi X sendiri ke path itu saat init. Di Tiny Computer path tersebut tidak ada, sehingga koneksi
         * gagal diam-diam dan glXQueryExtension/glXQueryVersion mengembalikan 0, glXGetFBConfigs nil, glXCreateContext
         * gagal. Soket X++ di dalam kontainer adalah /tmp/.X11-unix/X4 ([XppHost.socketFile]); string diganti di tempat
         * (lebih pendek, sisanya diisi NUL) sehingga ukuran dan offset biner tidak berubah.
         */
        private const val WINLATOR_X11_PATH = "/data/data/com.winlator/files/rootfs/tmp/.X11-unix/X0"
        private const val TINY_X11_PATH = "/tmp/.X11-unix/X4"

        /** Mengembalikan salinan [raw] dengan path soket Winlator diganti path X++; [patched] diisi jumlah penggantian. */
        internal fun patchGuest(raw: ByteArray, patched: IntArray? = null): ByteArray {
            val from = WINLATOR_X11_PATH.toByteArray(Charsets.US_ASCII)
            val to = TINY_X11_PATH.toByteArray(Charsets.US_ASCII)
            val out = raw.copyOf()
            var count = 0
            var i = 0
            val last = out.size - from.size - 1 // satu byte lagi untuk NUL penutup
            while (i <= last) {
                var hit = out[i] == from[0] && out[i + from.size] == 0.toByte()
                var k = 1
                while (hit && k < from.size) { if (out[i + k] != from[k]) hit = false; k++ }
                if (hit) {
                    to.copyInto(out, i)
                    for (z in to.size..from.size) out[i + z] = 0
                    count++
                    i += from.size + 1
                } else i++
            }
            if (patched != null && patched.isNotEmpty()) patched[0] = count
            return out
        }

        /** Salin libGL Gladio (sudah dipatch path soketnya) ke rootfs kontainer aktif (hanya bila berbeda). */
        fun installGuest(ctx: Context) {
            val raw = ctx.assets.open("gladio/libGL.so.1").use { it.readBytes() }
            val count = IntArray(1)
            val bytes = patchGuest(raw, count)
            val dest = File(TinyEnv.containerDir(), "usr/lib/gladio/libGL.so.1")
            if (dest.isFile && dest.length() == bytes.size.toLong() && dest.readBytes().contentEquals(bytes)) return
            dest.parentFile?.mkdirs(); dest.writeBytes(bytes); dest.setReadable(true, false)
            VortekRenderer.vlog("gladio: guest libGL installed, X socket path changed to $TINY_X11_PATH (${count[0]}x)")
            if (count[0] == 0) Log.w(TAG, "path soket Winlator tidak ditemukan di libGL Gladio; biner mungkin berbeda")
        }

        @Synchronized fun ensureStarted(ctx: Context): Boolean {
            if (instance != null) { installGuestQuietly(ctx); return true }
            return try {
                System.loadLibrary("gladiorenderer")
                installGuest(ctx)
                val r = GladioRenderer()
                NativeX11.nativeSetGladioHandler(r)
                instance = r
                VortekRenderer.vlog("Gladio ready (guest libGL in $GUEST_LIB_DIR)")
                true
            } catch (t: Throwable) {
                VortekRenderer.vlog("Gladio failed to start: ${t.javaClass.simpleName}: ${t.message}")
                Log.e(TAG, "Gladio gagal start", t)
                false
            }
        }

        private fun installGuestQuietly(ctx: Context) { runCatching { installGuest(ctx) } }

        @Synchronized fun stop() {
            if (instance == null) return
            runCatching { NativeX11.nativeSetGladioHandler(null) }
            instance = null
        }
    }
}
