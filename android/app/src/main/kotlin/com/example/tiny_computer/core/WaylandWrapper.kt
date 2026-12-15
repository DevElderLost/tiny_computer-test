package com.example.tiny_computer.core

import android.content.Context
import android.util.Log
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import java.io.BufferedInputStream
import java.io.File

/**
 * Adapter Vulkan Wayland untuk jalur grafis `wayland` Wine bionic: wrapper buatan Winlator-Ludashi
 * (extra/wrapper-wayland/build.sh: Pipetto wrapper-25 + WSI Wayland, patch KGSL poll, modifier DRM, banner_ahb_v1).
 * Dibangun CI jadi assets/graphics_driver/wrapper-wayland.tzst dan menggantikan adapter bawaan paket DroidDeck-Bionic
 * (runtime/adapter). Bila asset tidak ada, peluncur jatuh ke adapter paket.
 */
object WaylandWrapper {
    private const val TAG = "WaylandWrapper"
    private const val ASSET = "graphics_driver/wrapper-wayland.tzst"
    private const val SO_REL = "usr/lib/wayland-wrapper/libvulkan_wrapper.so"

    fun dir(ctx: Context) = File(BionicWine.root(ctx), "wayland-wrapper")

    /** Manifest ICD wrapper (diekstrak dari APK bila belum ada atau APK baru diperbarui); null bila asset tidak ada. */
    fun icd(ctx: Context): File? {
        val d = dir(ctx)
        val so = File(d, SO_REL)
        val stamp = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString() }
            .getOrDefault("0")
        val marker = File(d, ".stamp")
        if (!so.isFile || !marker.isFile || runCatching { marker.readText() }.getOrNull() != stamp) {
            d.deleteRecursively(); d.mkdirs()
            if (!extract(ctx, d)) { d.deleteRecursively(); return null }
            marker.writeText(stamp)
        }
        if (!so.isFile) return null
        so.setReadable(true, false)
        val icd = File(d, "wayland_wrapper_icd.json")
        val json = "{\"file_format_version\":\"1.0.0\",\"ICD\":{\"library_path\":\"${so.absolutePath}\",\"api_version\":\"1.3.289\"}}"
        if (!icd.isFile || icd.readText() != json) icd.writeText(json)
        return icd
    }

    private fun extract(ctx: Context, dest: File): Boolean = try {
        ctx.assets.open(ASSET).use { raw ->
            TarArchiveInputStream(ZstdCompressorInputStream(BufferedInputStream(raw, 1 shl 16))).use { tar ->
                var e = tar.nextTarEntry
                while (e != null) {
                    val out = File(dest, e.name).canonicalFile
                    if (out.path.startsWith(dest.canonicalPath + File.separator)) {
                        if (e.isDirectory) out.mkdirs()
                        else if (e.isFile) {
                            out.parentFile?.mkdirs()
                            out.outputStream().use { tar.copyTo(it) }
                            out.setReadable(true, false)
                        }
                    }
                    e = tar.nextTarEntry
                }
            }
        }
        true
    } catch (e: Exception) {
        Log.w(TAG, "asset $ASSET tidak bisa diekstrak (APK tanpa wrapper Wayland?)", e)
        false
    }
}
