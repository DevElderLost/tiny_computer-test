package com.example.tiny_computer.core

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Freedreno OpenGL (Gallium freedreno + backend KGSL, presentasi lewat winsys GLX Xlib) untuk guest glibc.
 * Port fitur "Freedreno OpenGL" Winlator-Ludashi (contents/OpenGLDriverManager, core/OpenGLDriverDefaults,
 * XServerDisplayActivity.applyOpenGLDriverEnvVars) ke kontainer Tiny Computer.
 *
 * Seperti di Winlator, ini adalah PILIHAN DRIVER OPENGL: [Cfg.glDriver] memilih antara Zink (bawaan, OpenGL di atas
 * Vulkan/Turnip) dan Freedreno OpenGL (GL langsung ke KGSL). Fitur ini tidak menyentuh Gladio sama sekali.
 *
 * Yang dipasang adalah SATU library: `libGL.so.1` monolitik (driver Freedreno sudah ditautkan ke dalamnya, tidak ada
 * megadriver dan tidak ada `dri/`), dibangun oleh `extra/freedreno-gl` dari StevenMXZ/Freedreno. Folder
 * `files/freedreno_gl/<id>/` terlihat dari guest lewat `--mount=/data` (sama seperti driver Vulkan Linux), jadi guest
 * memuatnya lewat LD_LIBRARY_PATH ke path host yang sama.
 *
 * Beda dengan Winlator (bionic):
 *  - Paket Winlator/Ludashi (zip `Freedreno-DRI3-*.zip`: libGL.so.1 + libgallium*.so, bionic) TIDAK bisa dimuat guest
 *    glibc; [importPackage] menolaknya dengan pesan jelas. Pakai build glibc dari CI Tiny Computer.
 *  - Tidak ada gralloc/AHardwareBuffer di guest, jadi tidak ada jalur DRI3 zero-copy: GPU (KGSL) merender, hasilnya
 *    ditampilkan lewat XPutImage seperti Zink + MESA_VK_WSI_DEBUG=sw. SysV SHM sengaja dimatikan (XLIB_NO_SHM): server
 *    X++ tidak punya layanan SysV SHM untuk guest dan syscall shmget diblokir di proot.
 *
 * Disambungkan lewat [Launcher.turnipOpt], jadi ikut ke semua jalur yang sudah memakainya (desktop, Shortcut),
 * dan berlaku saat opsi GPU (Turnip/Zink) menyala.
 */
object FreedrenoGl {
    private const val TAG = "FreedrenoGl"
    const val DIR_NAME = "freedreno_gl"
    const val DRIVER_ZINK = "zink"
    const val DRIVER_FREEDRENO = "freedreno"
    const val LIB = "libGL.so.1"
    private const val META = "meta.json"
    private const val BUNDLED_DIR = "linux_freedreno_gl"

    fun root(ctx: Context) = File(ctx.filesDir, DIR_NAME)

    private fun validId(id: String) = id.isNotEmpty() && !id.contains('/') && !id.contains("..")

    fun isInstalled(ctx: Context, id: String): Boolean = validId(id) && File(File(root(ctx), id), LIB).isFile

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
        if (Cfg.freedrenoGl == id) Cfg.freedrenoGl = ""
    }

    /**
     * True bila pengguna memilih Freedreno OpenGL sebagai driver OpenGL ([Cfg.glDriver]). Tidak berlaku saat Gladio
     * aktif: Gladio membawa libGL sendiri, jadi keduanya tidak boleh dipasang bersamaan.
     */
    fun selected(appId: String? = null, xpp: Boolean = Cfg.desktopXpp): Boolean =
        ShortcutPrefs.glDriver(appId) == DRIVER_FREEDRENO && !ShortcutPrefs.gladioOn(appId, xpp)

    /**
     * Folder paket Freedreno yang dipakai: [Cfg.freedrenoGl] bila terpasang, kalau kosong/hilang paket pertama yang
     * terpasang (padanan "Bundled" di Winlator). Null bila belum ada paket sama sekali.
     */
    fun activeDir(ctx: Context, appId: String? = null): File? {
        val id = ShortcutPrefs.freedrenoVersion(appId).takeIf { isInstalled(ctx, it) } ?: installed(ctx).firstOrNull() ?: return null
        return File(root(ctx), id)
    }

    /**
     * Variabel lingkungan guest untuk driver Freedreno OpenGL, diawali spasi supaya bisa ditempel ke
     * [Launcher.turnipOpt]. Nilainya mengikuti Winlator-Ludashi (applyOpenGLDriverEnvVars, cabang freedreno);
     * env buatan pengguna (mis. env per Shortcut) diekspor sesudahnya sehingga menimpanya.
     *  - LD_LIBRARY_PATH: libGL.so.1 Freedreno didahulukan.
     *  - GALLIUM_DRIVER=freedreno: wajib; build xlib hanya berisi freedreno dan tidak punya driver implisit.
     *  - MESA_LOADER_DRIVER_OVERRIDE=kgsl (menggantikan zink), MESA_GL_VERSION_OVERRIDE=3.3,
     *    FD_MESA_DEBUG=hiprio,sysmem, vblank_mode=0: sama dengan Winlator. Variabel ZINK_* dibuang ([stripZink]).
     *  - XLIB_NO_SHM=true: lihat catatan di atas (tanpa SysV SHM, langsung XPutImage).
     */
    fun envOpt(ctx: Context, appId: String? = null, xpp: Boolean = Cfg.desktopXpp): String {
        val dir = activeDir(ctx, appId) ?: return ""
        ensureGlvndShims(dir)
        return " LD_LIBRARY_PATH=${dir.absolutePath} GALLIUM_DRIVER=freedreno MESA_LOADER_DRIVER_OVERRIDE=kgsl" +
            " MESA_GL_VERSION_OVERRIDE=3.3 FD_MESA_DEBUG=hiprio,sysmem vblank_mode=0 XLIB_NO_SHM=true" +
            // DRI3 memfd (lihat XppHost/native_extensions.cpp): hanya dipakai bila libGL membawa jalur memfd (glibc-dri3-memfd.patch);
            // libGL lama mengabaikan variabel ini. Hanya bila X++ benar-benar mengiklankan DRI3 (Freedreno OpenGL aktif).
            (if (xpp) " XLIB_DRI3_MEMFD=true" else "")
    }

    /** True bila Freedreno OpenGL dipilih DAN sudah ada paket terpasang (jadi env [envOpt] benar-benar dipakai). */
    fun active(appId: String? = null, xpp: Boolean = Cfg.desktopXpp): Boolean =
        selected(appId, xpp) && runCatching { activeDir(TinyEnv.app, appId) != null }.getOrDefault(false)

    /**
     * Nama library GL milik glvnd Debian yang dimuat Qt6/GTK/aplikasi modern, BUKAN `libGL.so.1`: Qt6 menaut `libOpenGL.so.0`
     * (fungsi gl*) dan `libGLX.so.0` (glX*) milik glvnd. Tanpa pengalih, `LD_LIBRARY_PATH=<freedreno>` hanya menang untuk
     * program yang menaut `libGL.so.1` langsung (mis. gltest.bin), sedangkan kdenlive tetap jatuh ke libGLX_mesa Debian
     * (tanpa driver KGSL, tanpa DRI3/MIT-SHM di X++) dan gagal: "failed to create drawable".
     * Lib Freedreno bersifat monolitik (libGL xlib: gl* + glX*), jadi cukup dua symlink di folder yang sama; pemuat glibc
     * mengenali berkas yang sama (dev/inode) dan hanya memuatnya sekali.
     */
    private val glvndNames = listOf("libGLX.so.0", "libOpenGL.so.0")

    private fun ensureGlvndShims(dir: File) {
        for (name in glvndNames) {
            val link = File(dir, name)
            try {
                if (runCatching { android.system.Os.readlink(link.path) }.getOrNull() == LIB) continue
                link.delete()
                android.system.Os.symlink(LIB, link.path) // relatif: tetap valid di path host maupun path guest
            } catch (e: Exception) {
                Log.w(TAG, "symlink glvnd $name gagal", e)
            }
        }
    }

    /**
     * Env Qt untuk Freedreno OpenGL: GLX + OpenGL RHI. Build libGL Freedreno tidak punya EGL (egl=disabled) dan libEGL Debian
     * tidak punya driver KGSL, jadi `xcb_egl` + `QSG_RHI_BACKEND=vulkan` (bawaan Qt di X++, [Launcher.qtGpuEnv]) membuat Qt
     * gagal ("Xcb EGL gl-integration initialize failed", "DRI3 error: Could not get DRI3 device").
     * QSG_RENDER_LOOP=basic: satu thread GL (libGL xlib tidak dirancang untuk konteks GL lintas-thread Qt Quick).
     */
    const val QT_ENV = "QT_XCB_GL_INTEGRATION=xcb_glx QSG_RHI_BACKEND=opengl QSG_RENDER_LOOP=basic QT_OPENGL=desktop"

    private val zinkVars = Regex("""\s*(?:MESA_LOADER_DRIVER_OVERRIDE|ZINK_[A-Z_]+)=\S+""")

    /** Buang MESA_LOADER_DRIVER_OVERRIDE (zink) dan ZINK_* dari [opt]; dipakai saat Freedreno OpenGL menggantikan Zink. */
    fun stripZink(opt: String): String = zinkVars.replace(opt, "").trim()

    fun displayName(ctx: Context, uri: Uri): String = VulkanDrivers.displayName(ctx, uri)

    /**
     * Pasang paket dari [uri] (zip atau `.tzst`/`.tar.zst`, berisi `libGL.so.1`). Mengembalikan id; melempar
     * [IllegalArgumentException] (pesan siap tampil) bila isinya bukan Freedreno glibc yang bisa dipakai.
     */
    fun importPackage(ctx: Context, uri: Uri): String {
        val name = displayName(ctx, uri)
        val stage = File(ctx.cacheDir, "fdgl-${System.nanoTime()}")
        try {
            stage.mkdirs()
            val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
            VulkanDrivers.extractStream(input, name.endsWith(".tzst", true) || name.endsWith(".tar.zst", true), stage)
            return install(ctx, stage, name.removeSuffix(".zip").removeSuffix(".tzst").removeSuffix(".tar.zst"))
        } finally {
            stage.deleteRecursively()
        }
    }

    /** Pasang Freedreno OpenGL bawaan APK (assets/linux_freedreno_gl); idempoten, dibandingkan lewat SHA-256. */
    fun installBundled(ctx: Context): List<String> {
        val names = ctx.assets.list(BUNDLED_DIR)?.filter { it.endsWith(".tzst") }?.sorted() ?: return emptyList()
        val added = mutableListOf<String>()
        for (n in names) {
            val id = VulkanDrivers.sanitize(n.removeSuffix(".tzst"))
            val sha = runCatching { VulkanDrivers.assetSha256(ctx, "$BUNDLED_DIR/$n") }.getOrNull()
            if (isInstalled(ctx, id) && (sha == null || installedSha(ctx, id) == sha)) continue
            val stage = File(ctx.cacheDir, "fdgl-${System.nanoTime()}")
            try {
                stage.mkdirs()
                ctx.assets.open("$BUNDLED_DIR/$n").use { VulkanDrivers.extractStream(it, true, stage) }
                added += install(ctx, stage, n.removeSuffix(".tzst"), forceId = id, bundledSha = sha)
            } catch (e: Exception) {
                Log.w(TAG, "Freedreno OpenGL bawaan $n gagal dipasang", e)
            } finally {
                stage.deleteRecursively()
            }
        }
        if (added.isNotEmpty()) Log.i(TAG, "Freedreno OpenGL bawaan terpasang: $added")
        // build baru bernama beda (hash commit); yang bawaan lama dibuang, pilihan pengguna dipindah ke yang terbaru
        val gone = VulkanDrivers.pruneSupersededBundled(root(ctx), names.map { VulkanDrivers.sanitize(it.removeSuffix(".tzst")) }) { isInstalled(ctx, it) }
        if (gone.isNotEmpty()) {
            Log.i(TAG, "Freedreno OpenGL bawaan lama dihapus: $gone")
            gone[Cfg.freedrenoGl]?.let { Cfg.freedrenoGl = it }
        }
        return added
    }

    private fun installedSha(ctx: Context, id: String): String? = runCatching {
        JSONObject(File(File(root(ctx), id), META).readText()).optString("bundledSha256", "").ifEmpty { null }
    }.getOrNull()

    private fun install(ctx: Context, stage: File, displayName: String, forceId: String? = null, bundledSha: String? = null): String {
        // Paket Winlator menaruh libGL.so.1 di akar, paket opengl_*.tzst di usr/lib/libGL.so.1.5.0: cari di mana saja.
        val files = stage.walkTopDown().filter { it.isFile }.toList()
        val lib = files.firstOrNull { it.name == LIB }
            ?: files.firstOrNull { it.name == "libGL.so.1.5.0" || it.name == "libGL.so" }
            ?: throw IllegalArgumentException("No libGL.so.1 in the package.")
        if (!VulkanDrivers.isAarch64Elf(lib)) throw IllegalArgumentException("libGL is not an aarch64 ELF.")
        // bionic menaut "libc.so"; glibc menaut "libc.so.6" (sama seperti pembeda driver Linux vs Android di VulkanDrivers)
        if (!VulkanDrivers.containsAscii(lib, "libc.so.6"))
            throw IllegalArgumentException("Android (bionic) builds from Winlator cannot be loaded by the glibc container. Use the glibc build from Tiny Computer CI (extra/freedreno-gl).")
        if (files.any { it.name.startsWith("libgallium") && it.name.endsWith(".so") })
            throw IllegalArgumentException("Split packages (libGL + libgallium) are not supported yet; a monolithic libGL.so.1 (glx=xlib) is required.")
        if (!VulkanDrivers.containsAscii(lib, "/dev/kgsl-3d0"))
            throw IllegalArgumentException("This libGL does not contain the Freedreno KGSL driver.")

        val zipMeta = files.firstOrNull { it.name == META }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val name = zipMeta?.optString("name", "").orEmpty().ifEmpty { displayName }
        val root = root(ctx).apply { mkdirs() }
        val id = forceId ?: VulkanDrivers.uniqueId(root, VulkanDrivers.sanitize(name))
        if (forceId != null) File(root, id).deleteRecursively()
        val tmp = File(root, ".tmp-${System.nanoTime()}").apply { mkdirs() }
        try {
            lib.copyTo(File(tmp, LIB), overwrite = true)
            File(tmp, META).writeText(
                JSONObject().put("kind", "freedreno-gl").put("name", name)
                    .put("driverVersion", zipMeta?.optString("driverVersion", "").orEmpty())
                    .put("libc", "glibc").put("importedAt", System.currentTimeMillis())
                    .apply { if (bundledSha != null) put("bundledSha256", bundledSha) }.toString(2),
            )
            val target = File(root, id)
            if (!tmp.renameTo(target)) throw IOException("cannot move to $target")
            // proses guest berjalan sebagai uid yang sama, tapi tetap buat dapat dibaca/dieksekusi
            target.setExecutable(true, false); target.setReadable(true, false)
            File(target, LIB).apply { setReadable(true, false); setExecutable(true, false) }
            ensureGlvndShims(target)
            return id
        } finally {
            tmp.deleteRecursively()
        }
    }
}
