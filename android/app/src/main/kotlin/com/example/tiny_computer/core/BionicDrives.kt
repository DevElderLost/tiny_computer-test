package com.example.tiny_computer.core

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract

/**
 * Drive Wine tambahan untuk container bionic, seperti tab "Drives" Winlator: huruf drive (D:..W:, Y:) menunjuk ke folder
 * Android. Drive C: (prefix), X: (folder drive_x di dalam prefix, seperti Winlator) dan Z: (seluruh Android) tetap milik sistem.
 *
 * Disimpan sebagai teks `D:/path|F:/path` (pemisah `|`, bukan penggabungan tanpa pemisah ala Winlator, supaya path yang memuat
 * titik dua tidak ambigu). Skrip bionic_launch.sh membaca nilai yang sama lewat TINY_BIONIC_DRIVES dan membuat symlink dosdevices.
 */
object BionicDrives {
    const val SEP = "|"

    /** Huruf yang boleh dipakai pengguna. C: Z: dan X: dikelola sistem. */
    val LETTERS: List<String> = ('D'..'W').map { it.toString() } + "Y"

    data class Drive(val letter: String, val path: String)

    /** Bawaan seperti Winlator (Container.DEFAULT_DRIVES): F: = penyimpanan internal, D: = folder Download. */
    @Suppress("DEPRECATION")
    fun default(): String = serialize(
        listOf(
            Drive("F", Environment.getExternalStorageDirectory().absolutePath),
            Drive("D", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath),
        )
    )

    fun parse(text: String): List<Drive> {
        val byLetter = LinkedHashMap<String, Drive>()
        for (raw in text.split(SEP)) {
            val e = raw.trim()
            if (e.length < 3 || e[1] != ':') continue
            val letter = e[0].uppercaseChar().toString()
            val path = e.substring(2).trim().trimEnd('/').ifEmpty { "/" }
            if (letter !in LETTERS || !path.startsWith("/")) continue
            byLetter[letter] = Drive(letter, path) // huruf sama: yang terakhir menang
        }
        return byLetter.values.toList()
    }

    fun serialize(list: List<Drive>): String = list
        .filter { it.letter in LETTERS && it.path.trim().startsWith("/") }
        .joinToString(SEP) { "${it.letter}:${it.path.trim()}" }

    /** Path folder dari hasil OpenDocumentTree (penyimpanan internal, kartu SD, atau path mentah); null bila tidak dikenali. */
    @Suppress("DEPRECATION")
    fun pathFromTreeUri(uri: Uri): String? = runCatching {
        val id = DocumentsContract.getTreeDocumentId(uri)
        val vol = id.substringBefore(':')
        val rel = id.substringAfter(':', "").trim('/')
        when {
            vol == "raw" -> rel.takeIf { it.isNotEmpty() }?.let { "/$it" }
            vol == "primary" -> Environment.getExternalStorageDirectory().absolutePath.let { if (rel.isEmpty()) it else "$it/$rel" }
            vol.isNotEmpty() && id.contains(':') -> "/storage/$vol".let { if (rel.isEmpty()) it else "$it/$rel" }
            else -> null
        }
    }.getOrNull()
}
