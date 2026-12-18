package com.example.tiny_computer.core

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Font CJK bawaan APK (assets/tiny/fonts: Noto Sans SC + subset Hangul Noto Sans KR, lisensi OFL). Disalin ke files/tiny/fonts supaya
 * dapat ditautkan dari prefix Wine (bionic_launch.sh, apply_fonts). Salinan dibuat ulang setiap APK diperbarui.
 */
object BionicFonts {
    private const val TAG = "BionicFonts"
    private const val ASSET_DIR = "tiny/fonts"

    /** Folder font siap pakai, atau null bila APK tidak membawa font (skrip lalu memakai font sistem Android). */
    fun install(ctx: Context): File? = runCatching {
        val names = ctx.assets.list(ASSET_DIR)?.filter { it.endsWith(".otf") || it.endsWith(".ttf") || it.endsWith(".ttc") }.orEmpty()
        if (names.isEmpty()) return null
        val dir = File(ctx.filesDir, "tiny/fonts").apply { mkdirs() }
        val stamp = File(dir, ".stamp")
        val apk = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString()
        val fresh = stamp.isFile && stamp.readText() == apk && names.all { File(dir, it).isFile }
        if (!fresh) {
            for (n in names) {
                val tmp = File(dir, "$n.tmp")
                ctx.assets.open("$ASSET_DIR/$n").use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                tmp.setReadable(true, false)
                if (!tmp.renameTo(File(dir, n))) { File(dir, n).delete(); tmp.renameTo(File(dir, n)) }
            }
            stamp.writeText(apk)
        }
        dir.setReadable(true, false); dir.setExecutable(true, false)
        dir
    }.onFailure { Log.w(TAG, "font bawaan tidak dapat disiapkan", it) }.getOrNull()
}
