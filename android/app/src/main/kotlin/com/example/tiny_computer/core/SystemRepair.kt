package com.example.tiny_computer.core

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Perbaikan sistem SEKALI JALAN yang ikut tahap pertama kali desktop dijalankan ([ExtraSetup.run], bersama paket
 * Wayland dan mikrofon). Penyebabnya: rootfs hasil import (mis. dari proot-distro/Termux) atau proot Android punya dua
 * gangguan yang membuat `apt install` gagal di skrip postinst, salah satunya saat memasang Flatpak:
 *  - `/usr/bin/perl` (hardlink hasil `proot --link2symlink`, `.l2s`) menunjuk path host lama dan menggantung, sehingga
 *    skrip Perl (adduser, addgroup, update-catalog) gagal "not found";
 *  - `groupadd`/`useradd` berhenti dengan "Cannot open audit interface" karena soket audit netlink diblokir Android.
 * Skrip `assets/tiny/system-repair.sh` memulihkan keduanya dan menulis penanda [MARKER] di rootfs; selama penanda ada,
 * tahap ini tidak dijalankan lagi, jadi peluncuran berikutnya tidak butuh waktu maupun internet.
 */
object SystemRepair {
    private const val TAG = "TinyRepair"

    /** Penanda di rootfs (`/var/lib/tiny/...` di guest); ditulis oleh skrip perbaikan setelah selesai. */
    private const val MARKER = "var/lib/tiny/system-repair-v1.done"

    /** Kode keluar skrip: butuh internet tetapi pengunduhan paket pemulih gagal; penanda tidak ditulis, dicoba lagi nanti. */
    const val EXIT_NEEDS_INTERNET = 3

    private val ASSETS = listOf(
        "system-repair.sh" to "system-repair.sh",
        "tiny-groupadd" to "tiny-groupadd",
        "tiny-useradd" to "tiny-useradd",
    )

    /** Perbaikan belum pernah selesai di kontainer ini. Dibaca langsung dari rootfs, tanpa menjalankan apa pun. */
    fun needed(): Boolean {
        // sistem hasil import yang bukan rootfs Tiny: root, tanpa sudo/desktop Tiny, hanya terminal
        if (Containers.isGeneric(TinyEnv.currentContainer)) return false
        return !File(TinyEnv.containerDir(), MARKER).exists()
    }

    /** Menyalin skrip dari assets ke `$DATA_DIR/tiny` (dimount ke `~/.local/share/tiny` di guest); selalu menimpa. */
    fun stage(ctx: Context): Boolean = try {
        val dir = File(TinyEnv.dataPath, "tiny").apply { mkdirs() }
        for ((asset, name) in ASSETS) {
            val dst = File(dir, name)
            ctx.assets.open("tiny/$asset").use { i -> dst.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
            dst.setReadable(true, false)
            dst.setExecutable(true, false)
        }
        true
    } catch (t: Throwable) {
        Log.e(TAG, "menyalin skrip perbaikan gagal", t)
        false
    }

    /**
     * Menyalin catatan skrip (`~/.local/share/tiny/system-repair.log` di guest) ke log peluncuran
     * (Pengaturan > Log, `Download/Wayland-logs`) supaya kelihatan sampai di mana perbaikan berjalan atau macet.
     */
    fun writeLaunchLog(exitCode: Int) {
        runCatching {
            val log = LaunchLog.begin("system-repair") ?: return
            LaunchLog.write(log, "repair", "kode keluar=$exitCode (-2 = waktu habis / shell mati)")
            File(TinyEnv.dataPath, "tiny/system-repair.log").takeIf { it.isFile }?.readLines()?.forEach { LaunchLog.write(log, "repair", it) }
        }
    }

    /** Perintah untuk terminal kontainer; null bila skrip gagal disiapkan (perbaikan dilewati, desktop tetap jalan). */
    fun command(ctx: Context): String? =
        if (stage(ctx)) "bash ~/.local/share/tiny/system-repair.sh" else null
}
