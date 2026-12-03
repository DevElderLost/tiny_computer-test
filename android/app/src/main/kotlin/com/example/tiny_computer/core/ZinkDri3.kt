package com.example.tiny_computer.core

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Zink custom (Mesa GLX + EGL + libgallium, glibc aarch64) yang dibangun oleh `extra/zink-dri3` dan dipakai MENGGANTIKAN
 * Zink bawaan rootfs. Zink bawaan rootfs TIDAK dihapus atau diubah: bila tidak ada paket terpasang, paketnya dimatikan
 * lewat [Cfg.zinkDri3], atau dipilih Freedreno OpenGL / Gladio, [envOpt] kosong dan guest tetap memakai Zink rootfs.
 *
 * Yang dipasang adalah tiga library dalam satu folder `files/zink_dri3/<id>/` (terlihat dari guest lewat `--mount=/data`,
 * seperti paket Freedreno OpenGL dan driver Vulkan Linux):
 *  - `libGLX_mesa.so.0` dan `libEGL_mesa.so.0`: vendor glvnd. Sejak Mesa 25/26 keduanya menaut langsung ke megadriver
 *    `libgallium-<versi>.so` (tidak ada lagi dlopen dri/zink_dri.so), jadi cukup LD_LIBRARY_PATH.
 *  - `libgallium-<versi>.so`: Gallium (hanya Zink) + Kopper. Nama berversi, jadi tidak bentrok dengan libgallium rootfs.
 *
 * Bedanya dengan Mesa rootfs: patch `extra/zink-dri3/zink-dri3.patch` membuat EGL di atas X11 tidak lagi gagal saat server
 * menolak DRI3Open (Xwayland tanpa DRM). Karena itu, bila paket ini dipakai DAN server benar-benar punya DRI3
 * ([Launcher.dri3XwaylandActive]), `LIBGL_KOPPER_DRI2=true` tidak perlu dipasang lagi. Presentasi frame tetap lewat WSI
 * Vulkan milik driver Vulkan (Turnip), yang memakai DRI3 selama MESA_VK_WSI_DEBUG=sw tidak dipasang.
 *
 * Disambungkan lewat [Launcher.turnipOpt] (desktop, Shortcut, Flatpak ikut), sama seperti [FreedrenoGl].
 */
object ZinkDri3 {
    private const val TAG = "ZinkDri3"
    const val DIR_NAME = "zink_dri3"
    const val LIB_GLX = "libGLX_mesa.so.0"
    const val LIB_EGL = "libEGL_mesa.so.0"
    private const val META = "meta.json"
    private const val BUNDLED_DIR = "linux_zink_dri3"

    fun root(ctx: Context) = File(ctx.filesDir, DIR_NAME)

    private fun validId(id: String) = id.isNotEmpty() && !id.contains('/') && !id.contains("..")

    private fun galliumOf(dir: File): File? =
        dir.listFiles()?.firstOrNull { it.isFile && it.name.startsWith("libgallium") && it.name.endsWith(".so") }

    fun isInstalled(ctx: Context, id: String): Boolean {
        if (!validId(id)) return false
        val dir = File(root(ctx), id)
        return File(dir, LIB_GLX).isFile && File(dir, LIB_EGL).isFile && galliumOf(dir) != null
    }

    fun installed(ctx: Context): List<String> =
        root(ctx).listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") && isInstalled(ctx, it.name) }
            ?.map { it.name }?.sorted() ?: emptyList()

    fun label(ctx: Context, id: String): String {
        val meta = runCatching { JSONObject(File(File(root(ctx), id), META).readText()) }.getOrNull()
        val name = meta?.optString("name", "").orEmpty().ifEmpty { id }
        val ver = meta?.optString("driverVersion", "").orEmpty()
        return if (ver.isEmpty() || name.contains(ver)) name else "$name $ver"
    }

    fun remove(ctx: Context, id: String) {
        if (!validId(id)) return
        File(root(ctx), id).deleteRecursively()
        if (Cfg.zinkDri3Id == id) Cfg.zinkDri3Id = ""
    }

    /** Folder paket yang dipakai: [Cfg.zinkDri3Id] bila terpasang, kalau kosong/hilang paket pertama. Null bila belum ada. */
    fun activeDir(ctx: Context, appId: String? = null): File? {
        val id = ShortcutPrefs.zinkVersion(appId).takeIf { isInstalled(ctx, it) } ?: installed(ctx).firstOrNull() ?: return null
        return File(root(ctx), id)
    }

    /**
     * True bila Zink custom benar-benar akan dipakai: sakelar menyala, ada paket terpasang, dan driver OpenGL-nya Zink
     * (bukan Freedreno OpenGL, bukan Gladio yang memasang libGL-nya sendiri lewat LD_LIBRARY_PATH).
     *
     * Tidak dipakai saat Vortek aktif: paket ini dibuat untuk Zink di atas Turnip di dalam kontainer (WSI Turnip + DRI3 /
     * penolakan DRI3Open). Dengan Vortek, ICD guest meneruskan Vulkan ke renderer host dan frame dipresentasikan lewat
     * surface xlib milik ICD ke window X++, jadi Zink rootfs (Mesa bawaan, jalur Kopper DRI2) yang dipakai. Uji di terminal:
     * `env -u LD_LIBRARY_PATH ... glxinfo -B` dengan Vortek -> "zink Vulkan 1.3(Vortek ...)", Accelerated: yes.
     */
    fun inUse(ctx: Context, appId: String? = null, xpp: Boolean = Cfg.desktopXpp): Boolean =
        ShortcutPrefs.zinkCustom(appId) && !ShortcutPrefs.gladioOn(appId, xpp) && !FreedrenoGl.selected(appId, xpp) &&
            !ShortcutPrefs.vortekOn(appId, xpp) && activeDir(ctx, appId) != null

    /** Varian tanpa Context untuk kode yang sudah memegang [TinyEnv.app]. */
    fun inUse(): Boolean = runCatching { inUse(TinyEnv.app) }.getOrDefault(false)

    /**
     * Variabel lingkungan guest, diawali spasi supaya bisa ditempel ke [Launcher.turnipOpt]. Kosong bila [inUse] false,
     * sehingga guest memakai Zink rootfs (fallback). Hanya LD_LIBRARY_PATH: MESA_LOADER_DRIVER_OVERRIDE=zink dan ICD Vulkan
     * sudah ada di opsi Turnip. Env buatan pengguna (mis. env per Shortcut) diekspor sesudahnya sehingga menimpanya.
     */
    fun envOpt(ctx: Context, appId: String? = null, xpp: Boolean = Cfg.desktopXpp): String {
        if (!inUse(ctx, appId, xpp)) return ""
        val dir = activeDir(ctx, appId) ?: return ""
        return " LD_LIBRARY_PATH=${dir.absolutePath}"
    }

    fun displayName(ctx: Context, uri: Uri): String = VulkanDrivers.displayName(ctx, uri)

    /**
     * Pasang paket dari [uri] (zip atau `.tzst`/`.tar.zst`, berisi libGLX_mesa.so.0, libEGL_mesa.so.0, libgallium-*.so).
     * Mengembalikan id; melempar [IllegalArgumentException] (pesan siap tampil) bila isinya tidak bisa dipakai.
     */
    fun importPackage(ctx: Context, uri: Uri): String {
        val name = displayName(ctx, uri)
        val stage = File(ctx.cacheDir, "zink3-${System.nanoTime()}")
        try {
            stage.mkdirs()
            val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("tidak bisa membuka $uri")
            VulkanDrivers.extractStream(input, name.endsWith(".tzst", true) || name.endsWith(".tar.zst", true), stage)
            return install(ctx, stage, name.removeSuffix(".zip").removeSuffix(".tzst").removeSuffix(".tar.zst"))
        } finally {
            stage.deleteRecursively()
        }
    }

    /** Pasang Zink custom bawaan APK (assets/linux_zink_dri3); idempoten, dibandingkan lewat SHA-256. */
    fun installBundled(ctx: Context): List<String> {
        val names = ctx.assets.list(BUNDLED_DIR)?.filter { it.endsWith(".tzst") }?.sorted() ?: return emptyList()
        val added = mutableListOf<String>()
        for (n in names) {
            val id = VulkanDrivers.sanitize(n.removeSuffix(".tzst"))
            val sha = runCatching { VulkanDrivers.assetSha256(ctx, "$BUNDLED_DIR/$n") }.getOrNull()
            if (isInstalled(ctx, id) && (sha == null || installedSha(ctx, id) == sha)) continue
            val stage = File(ctx.cacheDir, "zink3-${System.nanoTime()}")
            try {
                stage.mkdirs()
                ctx.assets.open("$BUNDLED_DIR/$n").use { VulkanDrivers.extractStream(it, true, stage) }
                added += install(ctx, stage, n.removeSuffix(".tzst"), forceId = id, bundledSha = sha)
            } catch (e: Exception) {
                Log.w(TAG, "Zink custom bawaan $n gagal dipasang", e)
            } finally {
                stage.deleteRecursively()
            }
        }
        if (added.isNotEmpty()) Log.i(TAG, "Zink custom bawaan terpasang: $added")
        // rilis Mesa baru bernama beda; yang bawaan lama dibuang, pilihan pengguna dipindah ke yang terbaru
        val gone = VulkanDrivers.pruneSupersededBundled(root(ctx), names.map { VulkanDrivers.sanitize(it.removeSuffix(".tzst")) }) { isInstalled(ctx, it) }
        if (gone.isNotEmpty()) {
            Log.i(TAG, "Zink custom bawaan lama dihapus: $gone")
            gone[Cfg.zinkDri3Id]?.let { Cfg.zinkDri3Id = it }
        }
        return added
    }

    private fun installedSha(ctx: Context, id: String): String? = runCatching {
        JSONObject(File(File(root(ctx), id), META).readText()).optString("bundledSha256", "").ifEmpty { null }
    }.getOrNull()

    private fun install(ctx: Context, stage: File, displayName: String, forceId: String? = null, bundledSha: String? = null): String {
        val files = stage.walkTopDown().filter { it.isFile }.toList()
        // Berkas asli boleh bernama libGLX_mesa.so.0 atau libGLX_mesa.so.0.0.0 (symlink tidak selalu ikut terekstrak).
        fun find(vararg names: String): File? = names.firstNotNullOfOrNull { n -> files.firstOrNull { it.name == n } }
        val glx = find(LIB_GLX, "libGLX_mesa.so.0.0.0") ?: throw IllegalArgumentException("Tidak ada $LIB_GLX di dalam paket.")
        val egl = find(LIB_EGL, "libEGL_mesa.so.0.0.0") ?: throw IllegalArgumentException("Tidak ada $LIB_EGL di dalam paket.")
        val gallium = files.firstOrNull { it.name.startsWith("libgallium") && it.name.endsWith(".so") }
            ?: throw IllegalArgumentException("Tidak ada libgallium-*.so di dalam paket (butuh Mesa 25.1 atau lebih baru).")
        for (f in listOf(glx, egl, gallium)) {
            if (!VulkanDrivers.isAarch64Elf(f)) throw IllegalArgumentException("${f.name} bukan ELF aarch64.")
            // bionic menaut "libc.so"; glibc menaut "libc.so.6" (sama seperti pembeda driver Linux vs Android di VulkanDrivers)
            if (!VulkanDrivers.containsAscii(f, "libc.so.6"))
                throw IllegalArgumentException("${f.name} bukan build glibc; kontainer tidak bisa memuatnya.")
        }
        if (!VulkanDrivers.containsAscii(gallium, "zink"))
            throw IllegalArgumentException("libgallium ini tidak berisi driver Zink.")

        val zipMeta = files.firstOrNull { it.name == META }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val name = zipMeta?.optString("name", "").orEmpty().ifEmpty { displayName }
        val root = root(ctx).apply { mkdirs() }
        val id = forceId ?: VulkanDrivers.uniqueId(root, VulkanDrivers.sanitize(name))
        if (forceId != null) File(root, id).deleteRecursively()
        val tmp = File(root, ".tmp-${System.nanoTime()}").apply { mkdirs() }
        try {
            glx.copyTo(File(tmp, LIB_GLX), overwrite = true)
            egl.copyTo(File(tmp, LIB_EGL), overwrite = true)
            gallium.copyTo(File(tmp, gallium.name), overwrite = true)
            // glapi terpisah hanya ada di Mesa lama (di 26.x sudah menyatu di libgallium); ikut dibawa bila ada
            files.firstOrNull { it.name == "libglapi.so.0" || it.name == "libglapi.so.0.0.0" }
                ?.copyTo(File(tmp, "libglapi.so.0"), overwrite = true)
            File(tmp, META).writeText(
                JSONObject().put("kind", "zink-dri3").put("name", name)
                    .put("driverVersion", zipMeta?.optString("driverVersion", "").orEmpty())
                    .put("libc", "glibc").put("importedAt", System.currentTimeMillis())
                    .apply { if (bundledSha != null) put("bundledSha256", bundledSha) }.toString(2),
            )
            val target = File(root, id)
            if (!tmp.renameTo(target)) throw IOException("tidak bisa memindahkan ke $target")
            // proses guest berjalan sebagai uid yang sama, tapi tetap buat dapat dibaca/dieksekusi
            target.setExecutable(true, false); target.setReadable(true, false)
            target.listFiles()?.forEach { it.setReadable(true, false); it.setExecutable(true, false) }
            return id
        } finally {
            tmp.deleteRecursively()
        }
    }
}
