package com.example.tiny_computer.core

import android.content.Context
import android.util.Log
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import java.io.BufferedInputStream
import java.io.File

/**
 * Driver OpenGL Mesa tambahan untuk Wine bionic (diport dari OpenGLDriverManager Winlator-Ludashi), supaya bisa dipakai di
 * Proton mana pun: pustaka `libGL.so.1` + `libgallium-*.so` (+ `libglapi`) ditaruh paling depan LD_LIBRARY_PATH oleh skrip.
 *  - zink: Mesa Zink (OpenGL di atas Vulkan/Turnip), bawaan Winlator.
 *  - freedreno: Mesa Freedreno lewat kgsl (MESA_LOADER_DRIVER_OVERRIDE=kgsl). Tidak didukung EGL Wayland (butuh DRM render node):
 *    pada jalur grafis Wayland langsung skrip memakai Zink, persis seperti Winlator.
 * Berkas tzst berasal dari CI (assets/bionic/opengl/opengl_<nama>.tzst); tanpa itu driver "auto" (bawaan paket) tetap dipakai.
 */
object BionicOpenGl {
    private const val TAG = "BionicOpenGl"
    const val AUTO = "auto"; const val ZINK = "zink"; const val FREEDRENO = "freedreno"

    private fun asset(name: String) = "bionic/opengl/opengl_$name.tzst"

    fun available(ctx: Context, name: String): Boolean =
        runCatching { ctx.assets.open(asset(name)).close(); true }.getOrDefault(false)

    /** (nama, folder pustaka) untuk driver yang dipilih; null untuk auto atau bila paketnya tidak ada di APK. */
    fun resolve(ctx: Context, name: String): Pair<String, File>? {
        if (name != ZINK && name != FREEDRENO) return null
        val dest = File(BionicWine.root(ctx), "opengl/$name")
        val marker = File(dest, ".ok")
        if (marker.isFile && File(dest, "libGL.so.1").isFile) return name to dest
        if (!available(ctx, name)) { Log.w(TAG, "${asset(name)} tidak ada di APK"); return null }
        val stage = File(dest.parentFile, "$name.tmp").apply { deleteRecursively(); mkdirs() }
        try {
            ctx.assets.open(asset(name)).use { raw ->
                TarArchiveInputStream(ZstdCompressorInputStream(BufferedInputStream(raw, 1 shl 16))).use { tar ->
                    while (true) {
                        val e = tar.nextEntry ?: break
                        if (e.isDirectory || !e.name.startsWith("usr/lib/")) continue
                        val out = File(stage, e.name.removePrefix("usr/lib/"))
                        if (out.parentFile != stage) continue // hanya berkas langsung
                        out.outputStream().use { tar.copyTo(it) }
                        out.setReadable(true, false); out.setExecutable(true, false)
                    }
                }
            }
            var gl = File(stage, "libGL.so.1")
            if (!gl.isFile) gl = File(stage, "libGL.so.1.5.0")
            if (!gl.isFile) error("libGL tidak ada di paket")
            for (a in listOf("libGL.so", "libGL.so.1", "libGL.so.1.5.0")) File(stage, a).let { if (!it.exists()) gl.copyTo(it) }
            File(stage, "libglapi.so.0.0.0").takeIf { it.isFile }?.let { g ->
                for (a in listOf("libglapi.so", "libglapi.so.0")) File(stage, a).let { if (!it.exists()) g.copyTo(it) }
            }
            if (stage.listFiles { f -> f.name.startsWith("libgallium") }.isNullOrEmpty()) error("libgallium tidak ada di paket")
            File(stage, ".ok").writeText(name)
            dest.deleteRecursively()
            if (!stage.renameTo(dest)) error("gagal memindahkan hasil ekstrak")
            Log.i(TAG, "driver OpenGL $name dipasang di $dest")
            return name to dest
        } catch (e: Exception) {
            Log.w(TAG, "pasang driver OpenGL $name gagal: ${e.message}")
            stage.deleteRecursively()
            return null
        }
    }
}
