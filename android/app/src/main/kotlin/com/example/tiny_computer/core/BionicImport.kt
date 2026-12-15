package com.example.tiny_computer.core

import android.content.Context
import android.net.Uri
import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Import .wcp (tar.zst / tar.xz + profile.json) untuk menimpa bawaan paket DroidDeck-Bionic:
 *  - Proton/Wine (mis. hasil build proton-wayland-test) -> bionic/wine-import/<nama>/files
 *  - FEXCore -> bionic/fex-import/<nama>
 *  - DXVK / VKD3D -> bionic/{dxvk,vkd3d}-import/<nama>/{aarch64-windows,i386-windows}
 * Runtime (Vulkan adapter, preload, pustaka) tetap dari DroidDeck-Bionic.
 */
object BionicImport {
    private val FEX_DLLS = listOf("libarm64ecfex.dll", "libwow64fex.dll")
    private val FEX_SOS = listOf("libarm64ecfex.so", "libwow64fex.so")

    private fun wineRoot(ctx: Context) = File(BionicWine.root(ctx), "wine-import")
    private fun fexRoot(ctx: Context) = File(BionicWine.root(ctx), "fex-import")

    fun wineList(ctx: Context): List<String> = dirs(wineRoot(ctx))
    fun fexList(ctx: Context): List<String> = dirs(fexRoot(ctx))
    private fun dirs(root: File) =
        root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.map { it.name }?.sorted() ?: emptyList()

    /** Folder `files` Proton yang dipilih, atau null = bawaan DroidDeck. */
    fun wineFiles(ctx: Context): File? =
        Cfg.bionicWineImport.takeIf { it.isNotEmpty() }?.let { File(wineRoot(ctx), "$it/files") }?.takeIf { it.isDirectory }

    private fun fexDir(ctx: Context): File? =
        Cfg.bionicFexImport.takeIf { it.isNotEmpty() }?.let { File(fexRoot(ctx), it) }?.takeIf { it.isDirectory }

    const val DXVK = "dxvk"
    const val VKD3D = "vkd3d"

    private fun layerRoot(ctx: Context, kind: String) = File(BionicWine.root(ctx), "$kind-import")
    fun layerList(ctx: Context, kind: String): List<String> = dirs(layerRoot(ctx, kind))
    private fun layerSelected(kind: String) = if (kind == DXVK) Cfg.bionicDxvkImport else Cfg.bionicVkd3dImport

    /** Folder DXVK/VKD3D impor yang dipilih, atau null = bawaan. */
    fun layerDir(ctx: Context, kind: String): File? =
        layerSelected(kind).takeIf { it.isNotEmpty() }?.let { File(layerRoot(ctx, kind), it) }?.takeIf { it.isDirectory }

    fun deleteLayer(ctx: Context, kind: String, name: String) {
        if (name.isNotEmpty()) File(layerRoot(ctx, kind), name).deleteRecursively()
    }

    /** Import DXVK atau VKD3D: hanya berkas .dll yang tujuannya ${system32} / ${syswow64} di profile.json. */
    fun importLayer(ctx: Context, uri: Uri, kind: String): String = staged(layerRoot(ctx, kind)) { tmp ->
        val src = File(tmp, "src").apply { mkdirs() }
        extract(ctx, uri, src)
        val p = profile(src)
        val type = p.optString("type").lowercase()
        if (!type.startsWith(kind)) throw IOException("Ini bukan .wcp ${kind.uppercase()} (${p.optString("type")})")
        val pkg = File(tmp, "pkg").apply { mkdirs() }
        val files = p.optJSONArray("files") ?: throw IOException("profile.json tanpa daftar files")
        var count = 0
        for (i in 0 until files.length()) {
            val item = files.getJSONObject(i)
            val target = item.optString("target")
            val arch = when {
                target.startsWith("\${system32}/") -> "aarch64-windows"
                target.startsWith("\${syswow64}/") -> "i386-windows"
                else -> continue
            }
            val name = target.substringAfterLast('/')
            val from = File(src, item.optString("source"))
            if (!name.endsWith(".dll", true) || !from.isFile) continue
            if (!from.canonicalPath.startsWith(src.canonicalPath + "/")) throw IOException("Jalur tidak aman: $from")
            from.copyTo(File(pkg, "$arch/${name.lowercase()}"), overwrite = true)
            count++
        }
        if (count == 0) throw IOException("Tidak ada DLL di dalam .wcp")
        val name = label(p)
        val dst = File(layerRoot(ctx, kind), name)
        dst.deleteRecursively()
        if (!pkg.renameTo(dst)) throw IOException("Gagal memindahkan ${kind.uppercase()}")
        name
    }

    fun delete(ctx: Context, fex: Boolean, name: String) {
        if (name.isEmpty()) return
        File(if (fex) fexRoot(ctx) else wineRoot(ctx), name).deleteRecursively()
        if (!fex) File(BionicWine.root(ctx), "compat/$name").deleteRecursively()
    }

    // ------------------------------------------------------------------ import

    private fun decompress(input: InputStream): InputStream {
        val b = BufferedInputStream(input, 1 shl 16)
        b.mark(4)
        val first = b.read()
        b.reset()
        return when (first) {
            0x28 -> ZstdCompressorInputStream(b)
            0xFD -> XZCompressorInputStream(b)
            else -> throw IOException("Bukan .wcp (harus tar.zst atau tar.xz)")
        }
    }

    private fun extract(ctx: Context, uri: Uri, dest: File) {
        val base = dest.canonicalPath + "/"
        val raw = ctx.contentResolver.openInputStream(uri) ?: throw IOException("Berkas tidak bisa dibuka")
        raw.use { input ->
            TarArchiveInputStream(decompress(input)).use { tar -> untar(tar, dest, base, "") }
        }
    }

    private fun untar(tar: TarArchiveInputStream, dest: File, base: String, strip: String) {
        while (true) {
            val e = tar.nextEntry ?: break
            val name = e.name.removePrefix("./").removePrefix(strip).trimEnd('/')
            if (name.isEmpty()) continue
            val out = File(dest, name)
            // tolak jalur yang keluar dari folder tujuan (termasuk lewat symlink induk)
            val parent = out.parentFile!!.apply { mkdirs() }.canonicalPath + "/"
            if (!parent.startsWith(base) || name.split('/').contains("..")) throw IOException("Jalur tidak aman: ${e.name}")
            when {
                e.isDirectory -> out.mkdirs()
                e.isSymbolicLink -> { out.delete(); Os.symlink(e.linkName, out.path) }
                e.isLink -> File(dest, e.linkName.removePrefix("./").removePrefix(strip)).let { src ->
                    if (!src.canonicalPath.startsWith(base)) throw IOException("Hardlink tidak aman: ${e.name}")
                    src.copyTo(out, overwrite = true)
                    Os.chmod(out.path, e.mode and 511)
                }
                else -> {
                    out.delete()
                    out.outputStream().use { tar.copyTo(it) }
                    Os.chmod(out.path, (e.mode and 511) or 384)
                }
            }
        }
    }

    private fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_').take(60)

    private fun <T> staged(root: File, block: (File) -> T): T {
        root.mkdirs()
        val tmp = File(root, ".staging")
        tmp.deleteRecursively(); tmp.mkdirs()
        try { return block(tmp) } finally { tmp.deleteRecursively() }
    }

    private fun profile(dir: File): JSONObject {
        val f = File(dir, "profile.json")
        if (!f.isFile) throw IOException("profile.json tidak ada; bukan .wcp")
        return JSONObject(f.readText())
    }

    private fun label(p: JSONObject) =
        safeName(p.optString("type") + "-" + p.optString("versionName") + "-" + p.optInt("versionCode"))

    /** Mengembalikan nama Proton terpasang. Blokir: panggil dari thread latar. */
    fun importWine(ctx: Context, uri: Uri): String = staged(wineRoot(ctx)) { tmp ->
        val src = File(tmp, "src").apply { mkdirs() }
        extract(ctx, uri, src)
        val p = profile(src)
        if (p.optString("type").lowercase() !in setOf("proton", "wine")) throw IOException("Ini bukan .wcp Proton/Wine (${p.optString("type")})")
        val wine = p.optJSONObject("wine") ?: p.optJSONObject("proton") ?: throw IOException("profile.json tanpa bagian wine")
        val bin = File(src, wine.optString("binPath", "bin"))
        val lib = File(src, wine.optString("libPath", "lib"))
        if (!File(lib, "wine/aarch64-unix").isDirectory) throw IOException("Hanya Proton arm64ec (lib/wine/aarch64-unix tidak ada)")
        val files = File(tmp, "pkg/files").apply { mkdirs() }
        val share = File(src, "share")
        if (!bin.renameTo(File(files, "bin")) || !lib.renameTo(File(files, "lib"))) throw IOException("bin/ atau lib/ tidak ada")
        if (share.isDirectory) share.renameTo(File(files, "share"))
        val pack = File(src, wine.optString("prefixPack", "prefixPack.txz"))
        if (pack.isFile) {
            val pfx = File(files, "default_pfx").apply { mkdirs() }
            pack.inputStream().use { i ->
                TarArchiveInputStream(decompress(i)).use { untar(it, pfx, pfx.canonicalPath + "/", ".wine/") }
            }
        }
        val name = label(p)
        val dst = File(wineRoot(ctx), name)
        dst.deleteRecursively()
        File(BionicWine.root(ctx), "compat/$name").deleteRecursively()
        if (!File(tmp, "pkg").renameTo(dst)) throw IOException("Gagal memindahkan paket")
        name
    }

    /** Mengembalikan (nama, jumlah instruksi LSE di DLL). */
    fun importFex(ctx: Context, uri: Uri): Pair<String, Int> = staged(fexRoot(ctx)) { tmp ->
        val src = File(tmp, "src").apply { mkdirs() }
        extract(ctx, uri, src)
        val p = profile(src)
        if (!p.optString("type").equals("FEXCore", true)) throw IOException("Ini bukan .wcp FEXCore (${p.optString("type")})")
        val pkg = File(tmp, "pkg").apply { mkdirs() }
        src.walkTopDown().filter { it.isFile && (it.name in FEX_DLLS || it.name in FEX_SOS) }.toList()
            .forEach { it.copyTo(File(pkg, it.name), overwrite = true) }
        if (FEX_DLLS.any { !File(pkg, it).isFile }) throw IOException("libarm64ecfex.dll / libwow64fex.dll tidak lengkap")
        val lse = FEX_DLLS.maxOf { countLse(File(pkg, it)) }
        val name = label(p)
        val dst = File(fexRoot(ctx), name)
        dst.deleteRecursively()
        if (!pkg.renameTo(dst)) throw IOException("Gagal memindahkan FEX")
        name to lse
    }

    /** Hitung opcode CAS / LDADD / SWP (ARMv8.1 LSE) di section kode PE. */
    private fun countLse(dll: File): Int {
        val d = java.nio.ByteBuffer.wrap(dll.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        return runCatching {
            val pe = d.getInt(0x3C)
            val count = d.getShort(pe + 6).toInt()
            var sec = pe + 24 + d.getShort(pe + 20)
            var n = 0
            repeat(count) {
                if (d.getInt(sec + 36) and 0x20000000 != 0) {
                    var o = d.getInt(sec + 20)
                    val end = minOf(o + minOf(d.getInt(sec + 8), d.getInt(sec + 16)), d.limit() - 3)
                    while (o < end) {
                        val w = d.getInt(o)
                        if (w and 0x3FA07C00 == 0x08A07C00 || w and 0x3F200C00 == 0x38200000) n++
                        o += 4
                    }
                }
                sec += 40
            }
            n
        }.getOrDefault(0)
    }

    fun cpuHasLse(): Boolean = runCatching {
        File("/proc/cpuinfo").readLines().filter { it.startsWith("Features") }
            .all { "atomics" in it.substringAfter(':').split(' ') }
    }.getOrDefault(true)

    // ------------------------------------------------------------------ terapkan

    /**
     * Pasang FEX terpilih ke paket Wine yang akan dijalankan. File asli dicadangkan di <paket>/fex-orig sehingga
     * pilihan "Bawaan" mengembalikannya. [tool] = folder DroidDeck-Bionic, [wine] = folder `files` yang dipakai.
     * Penanda ".set" berarti berkas di target ditulis oleh fungsi ini (bukan bawaan paket).
     */
    fun applyFex(ctx: Context, tool: File, wine: File) {
        val base = File(tool, "files")
        val imported = wine != base
        val fex = fexDir(ctx)
        val rels = FEX_DLLS.map { "lib/wine/aarch64-windows/$it" } + FEX_SOS.map { "lib/wine/aarch64-unix/$it" }
        for (rel in rels) {
            val target = File(wine, rel)
            val saved = File(wine.parentFile, "fex-orig/$rel")
            val set = File(wine.parentFile, "fex-orig/$rel.set")
            val override = fex?.let { File(it, target.name) }?.takeIf { it.isFile }
            val source: File? = when {
                override != null -> {
                    if (!set.exists() && target.isFile) target.copyTo(saved.apply { parentFile?.mkdirs() }, overwrite = true)
                    override
                }
                saved.isFile -> saved
                // Proton impor tanpa FEX sendiri: pinjam bawaan DroidDeck (versi aslinya bila sedang tertimpa)
                imported && (set.exists() || !target.isFile) ->
                    File(tool, "fex-orig/$rel").takeIf { it.isFile } ?: File(base, rel)
                else -> null
            }
            if (source == null || !source.isFile) continue
            target.parentFile?.mkdirs()
            target.delete()
            source.copyTo(target)
            target.setExecutable(true, false)
            set.parentFile?.mkdirs()
            if (override != null || (imported && !saved.isFile)) set.createNewFile() else set.delete()
        }
    }
}
