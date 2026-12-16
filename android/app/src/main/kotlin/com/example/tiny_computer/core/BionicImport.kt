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
/**
 * Menghapus pohon folder TANPA mengikuti symlink. Prefix Wine berisi dosdevices/z: -> / (seluruh Android);
 * `File.deleteRecursively` masuk lewat tautan itu dan menghapus isi penyimpanan ponsel (mis. folder Download).
 */
internal fun File.deleteTreeSafe(): Boolean { SystemImport.deleteTree(this); return !exists() }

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
    fun wineFiles(ctx: Context, bc: BionicSettings): File? =
        bc.wineImport.takeIf { it.isNotEmpty() }?.let { File(wineRoot(ctx), "$it/files") }?.takeIf { it.isDirectory }

    private fun fexDir(ctx: Context, bc: BionicSettings): File? =
        bc.fexImport.takeIf { it.isNotEmpty() }?.let { File(fexRoot(ctx), it) }?.takeIf { it.isDirectory }

    const val DXVK = "dxvk"
    const val VKD3D = "vkd3d"
    const val CROSS86 = "cross86"
    // Cross86 (Winlator): menggantikan FEX untuk 64-bit (ARM64EC) dan 32-bit (WoW64) sekaligus; nama berkas tetap
    private const val CROSS86_AMD64 = "cross86-arm64ec.dll"
    private const val CROSS86_X86 = "cross86-wow64.dll"

    const val BOX = "wowbox64"

    private fun layerRoot(ctx: Context, kind: String) = File(BionicWine.root(ctx), "$kind-import")
    fun layerList(ctx: Context, kind: String): List<String> = dirs(layerRoot(ctx, kind))
    private fun layerSelected(kind: String, bc: BionicSettings) = when (kind) {
        DXVK -> bc.dxvkImport
        CROSS86 -> bc.cross86Import
        BOX -> bc.boxImport
        else -> bc.vkd3dImport
    }

    /** (DLL emulator 64-bit untuk registry Wow64\\amd64, DLL emulator 32-bit untuk Wow64\\x86 dan HODLL); kosong = tidak ada. */
    fun emulatorNames(dir: File): Pair<String, String> = runCatching {
        val j = JSONObject(File(dir, "emulator.json").readText())
        j.optString("amd64") to j.optString("x86")
    }.getOrDefault("" to "")

    /** Jumlah instruksi LSE di DLL emulator paket [dir] (dihitung saat impor); 0 bila tidak diketahui. */
    fun emulatorLse(dir: File): Int = runCatching { JSONObject(File(dir, "emulator.json").readText()).optInt("lse", 0) }.getOrDefault(0)

    fun layerLse(ctx: Context, kind: String, name: String): Int = emulatorLse(File(layerRoot(ctx, kind), name))

    /** Folder DXVK/VKD3D impor yang dipilih, atau null = bawaan. */
    fun layerDir(ctx: Context, kind: String, bc: BionicSettings): File? =
        layerSelected(kind, bc).takeIf { it.isNotEmpty() }?.let { File(layerRoot(ctx, kind), it) }?.takeIf { it.isDirectory }

    /**
     * Folder Cross86 yang dipakai sesi ini: yang dipilih di pengaturan, atau (bila [forceLatest], mis. shortcut meminta
     * TINY_BIONIC_EMULATOR=cross86 tanpa pilihan global) paket terakhir yang terpasang. Null = tidak ada.
     */
    fun cross86Dir(ctx: Context, bc: BionicSettings, forceLatest: Boolean): File? =
        layerDir(ctx, CROSS86, bc) ?: if (forceLatest) layerList(ctx, CROSS86).lastOrNull()?.let { File(layerRoot(ctx, CROSS86), it) } else null

    fun deleteLayer(ctx: Context, kind: String, name: String) {
        if (name.isNotEmpty()) File(layerRoot(ctx, kind), name).deleteTreeSafe()
    }

    /** Import DXVK atau VKD3D: hanya berkas .dll yang tujuannya ${system32} / ${syswow64} di profile.json. */
    fun importLayer(ctx: Context, uri: Uri, kind: String): String = staged(layerRoot(ctx, kind)) { tmp ->
        val src = File(tmp, "src").apply { mkdirs() }
        extract(ctx, uri, src)
        val p = profile(src)
        val type = p.optString("type").lowercase()
        val typeOk = type.startsWith(kind)
        if (!typeOk) throw IOException("This is not a .wcp ${kind.uppercase()} (${p.optString("type")})")
        val pkg = File(tmp, "pkg").apply { mkdirs() }
        val files = p.optJSONArray("files") ?: throw IOException("profile.json has no files list")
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
            // Cross86 juga membawa cross86-cache-service.exe di system32
            if (!(name.endsWith(".dll", true) || (kind == CROSS86 && name.endsWith(".exe", true))) || !from.isFile) continue
            if (!from.canonicalPath.startsWith(src.canonicalPath + "/")) throw IOException("Unsafe path: $from")
            from.copyTo(File(pkg, "$arch/${name.lowercase()}"), overwrite = true)
            count++
        }
        if (count == 0) throw IOException("No DLL inside the .wcp")
        if (kind == CROSS86) {
            val have = pkg.walkTopDown().filter { it.isFile }.map { it.name.lowercase() }.toSet()
            if (CROSS86_AMD64 !in have || CROSS86_X86 !in have) throw IOException("A Cross86 package must contain $CROSS86_AMD64 and $CROSS86_X86 in \${system32}")
            val lse = maxOf(countLse(File(pkg, "aarch64-windows/$CROSS86_AMD64")), countLse(File(pkg, "aarch64-windows/$CROSS86_X86")))
            File(pkg, "emulator.json").writeText(JSONObject().put("amd64", CROSS86_AMD64).put("x86", CROSS86_X86).put("lse", lse).toString())
        }
        if (kind == BOX) {
            if (!File(pkg, "aarch64-windows/wowbox64.dll").isFile) throw IOException("A Box package must contain wowbox64.dll in \${system32}")
            File(pkg, "emulator.json").writeText(JSONObject().put("amd64", "libarm64ecfex.dll").put("x86", "wowbox64.dll").toString())
        }
        val name = label(p)
        val dst = File(layerRoot(ctx, kind), name)
        dst.deleteTreeSafe()
        if (!pkg.renameTo(dst)) throw IOException("Failed to move ${kind.uppercase()}")
        name
    }

    fun delete(ctx: Context, fex: Boolean, name: String) {
        if (name.isEmpty()) return
        File(if (fex) fexRoot(ctx) else wineRoot(ctx), name).deleteTreeSafe()
        if (!fex) File(BionicWine.root(ctx), "compat/$name").deleteTreeSafe()
    }

    // ------------------------------------------------------------------ import

    internal fun decompress(input: InputStream): InputStream {
        val b = BufferedInputStream(input, 1 shl 16)
        b.mark(4)
        val first = b.read()
        b.reset()
        return when (first) {
            0x28 -> ZstdCompressorInputStream(b)
            0xFD -> XZCompressorInputStream(b)
            else -> throw IOException("Not a .wcp (must be tar.zst or tar.xz)")
        }
    }

    /** Ukuran berkas [uri] dalam byte, atau -1. */
    private fun sizeOf(ctx: Context, uri: Uri): Long = runCatching {
        ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
    }.getOrDefault(-1L)

    /** Menghitung byte terbaca dari berkas sumber untuk persentase popup progress (0..[span] dari [from]). */
    private class CountingInput(input: InputStream, val total: Long, val label: String, val from: Int, val span: Int) : java.io.FilterInputStream(input) {
        private var done = 0L
        private var last = -1
        private fun add(n: Int) {
            if (n <= 0 || total <= 0) return
            done += n
            val pct = from + (done * span / total).toInt().coerceIn(0, span)
            if (pct != last) { last = pct; TaskProgress.update(label, pct) }
        }
        override fun read(): Int = super.read().also { if (it >= 0) add(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { add(it) }
    }

    private fun extract(ctx: Context, uri: Uri, dest: File) {
        val base = dest.canonicalPath + "/"
        val raw = ctx.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open the file")
        val total = sizeOf(ctx, uri)
        TaskProgress.update("Extracting .wcp package", 0)
        raw.use { input ->
            TarArchiveInputStream(decompress(CountingInput(input, total, "Extracting .wcp package", 0, 80))).use { tar -> untar(tar, dest, base, "") }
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
            if (!parent.startsWith(base) || name.split('/').contains("..")) throw IOException("Unsafe path: ${e.name}")
            when {
                e.isDirectory -> out.mkdirs()
                e.isSymbolicLink -> { out.delete(); Os.symlink(e.linkName, out.path) }
                e.isLink -> File(dest, e.linkName.removePrefix("./").removePrefix(strip)).let { src ->
                    if (!src.canonicalPath.startsWith(base)) throw IOException("Unsafe hardlink: ${e.name}")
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
        tmp.deleteTreeSafe(); tmp.mkdirs()
        try { return block(tmp) } finally { tmp.deleteTreeSafe() }
    }

    private fun profile(dir: File): JSONObject {
        val f = File(dir, "profile.json")
        if (!f.isFile) throw IOException("profile.json is missing; not a .wcp")
        return JSONObject(f.readText())
    }

    private fun label(p: JSONObject) =
        safeName(p.optString("type") + "-" + p.optString("versionName") + "-" + p.optInt("versionCode"))

    /** Mengembalikan nama Proton terpasang. Blokir: panggil dari thread latar. */
    fun importWine(ctx: Context, uri: Uri): String = staged(wineRoot(ctx)) { tmp ->
        val src = File(tmp, "src").apply { mkdirs() }
        extract(ctx, uri, src)
        val p = profile(src)
        if (p.optString("type").lowercase() !in setOf("proton", "wine")) throw IOException("This is not a .wcp Proton/Wine (${p.optString("type")})")
        val wine = p.optJSONObject("wine") ?: p.optJSONObject("proton") ?: throw IOException("profile.json has no wine section")
        val binPath = wine.optString("binPath", "bin")
        val libPath = wine.optString("libPath", "lib")
        val packName = wine.optString("prefixPack", "prefixPack.txz")
        TaskProgress.update("Assembling Proton package", 82)
        // Pohon paket dipindahkan UTUH. Build proton-wayland-test menyimpan berkas aslinya di arm64-v8a/{bin,lib} dan
        // hanya menaruh symlink relatif bin -> arm64-v8a/bin, lib -> arm64-v8a/lib di akar; Wine menghitung jalur
        // data/nls dari tata letak asli itu. Memindahkan symlink bin/lib saja (cara lama) memutus tautannya, dan
        // bin/wine jadi "inaccessible or not found" (kode keluar 127).
        val files = File(tmp, "pkg/files").apply { mkdirs() }
        for (child in src.listFiles().orEmpty()) {
            if (child.name == "profile.json" || child.name == packName) continue
            if (!child.renameTo(File(files, child.name))) throw IOException("Failed to move ${child.name}")
        }
        // profile.json yang memakai jalur lain (mis. binPath = "opt/bin"): sediakan bin/lib/share di akar bila belum ada
        for ((want, have) in listOf("bin" to binPath, "lib" to libPath)) {
            if (File(files, want).exists() || have == want) continue
            if (!File(files, have).exists()) throw IOException("$have is missing from the package")
            Os.symlink(have, File(files, want).path)
        }
        // jalur normal (bin/, lib/) lebih dulu; bila tidak ada/putus, arm64-v8a/ (cadangan yang sama dipakai bionic_launch.sh)
        val libDir = listOf("lib", "arm64-v8a/lib").map { File(files, it) }.firstOrNull { File(it, "wine/aarch64-unix").isDirectory }
            ?: throw IOException("Only arm64ec Proton is supported (lib/wine/aarch64-unix not found in lib/ or arm64-v8a/lib/)")
        val binDir = listOf("bin", "arm64-v8a/bin").map { File(files, it) }.firstOrNull { File(it, "wineserver").exists() }
            ?: throw IOException("bin/wineserver not found in bin/ or arm64-v8a/bin/")
        val loader = listOf(File(libDir, "wine/aarch64-unix/wine"), File(binDir, "wine")).firstOrNull { it.exists() }
            ?: throw IOException("Wine loader missing (lib/wine/aarch64-unix/wine or bin/wine)")
        loader.setExecutable(true, false)
        val pack = File(src, packName)
        if (pack.isFile) {
            TaskProgress.update("Extracting the Proton default prefix", 85)
            val pfx = File(files, "default_pfx").apply { mkdirs() }
            pack.inputStream().use { i ->
                TarArchiveInputStream(decompress(i)).use { untar(it, pfx, pfx.canonicalPath + "/", ".wine/") }
            }
        }
        val name = label(p)
        TaskProgress.update("Installing $name", 97)
        val dst = File(wineRoot(ctx), name)
        dst.deleteTreeSafe()
        File(BionicWine.root(ctx), "compat/$name").deleteTreeSafe()
        if (!File(tmp, "pkg").renameTo(dst)) throw IOException("Failed to move the package")
        name
    }

    /** Mengembalikan (nama, jumlah instruksi LSE di DLL). */
    fun importFex(ctx: Context, uri: Uri): Pair<String, Int> = staged(fexRoot(ctx)) { tmp ->
        val src = File(tmp, "src").apply { mkdirs() }
        extract(ctx, uri, src)
        val p = profile(src)
        if (!p.optString("type").equals("FEXCore", true)) throw IOException("This is not a .wcp FEXCore (${p.optString("type")})")
        val pkg = File(tmp, "pkg").apply { mkdirs() }
        src.walkTopDown().filter { it.isFile && (it.name in FEX_DLLS || it.name in FEX_SOS) }.toList()
            .forEach { it.copyTo(File(pkg, it.name), overwrite = true) }
        if (FEX_DLLS.any { !File(pkg, it).isFile }) throw IOException("libarm64ecfex.dll / libwow64fex.dll incomplete")
        val lse = FEX_DLLS.maxOf { countLse(File(pkg, it)) }
        val name = label(p)
        val dst = File(fexRoot(ctx), name)
        dst.deleteTreeSafe()
        if (!pkg.renameTo(dst)) throw IOException("Failed to move FEX")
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
    fun applyFex(ctx: Context, tool: File, wine: File, bc: BionicSettings) {
        val base = File(tool, "files")
        val imported = wine != base
        val fex = fexDir(ctx, bc)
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
