package com.example.tiny_computer.core

import android.content.Context
import android.util.Log
import com.example.tiny_computer.display.TurnipLoader
import com.example.tiny_computer.vortek.VortekRenderer
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Wine/Proton bionic (paket DroidDeck-Bionic, tools/bionic-runtime di DroidDeck) untuk program Windows (.exe).
 * Berbeda dari Wine glibc di kontainer, prosesnya dijalankan langsung di Android lewat /system/bin/sh + linker64,
 * tanpa proot (tanpa biaya ptrace per syscall). Kontainer tetap menyediakan Xwayland dan compositor; Wine bionic
 * hanya memakai soketnya di folder tmp kontainer.
 *
 * Jalur grafis ([BionicSettings.gfx] milik container shortcut, bisa ditimpa per shortcut dengan baris env TINY_BIONIC_GFX=...):
 *  - [GFX_WAYLAND] (bawaan): winewayland.drv langsung ke compositor aplikasi, Vulkan lewat adapter Wayland di atas Turnip.
 *  - [GFX_ZINK]: X11 lewat Xwayland, Direct3D 8-11 lewat WineD3D (OpenGL) di Mesa Zink.
 *  - [GFX_VORTEK]: Vulkan lewat renderer Vortek yang sudah ada. Butuh klien Vortek versi bionic (lihat [vortekIcd]);
 *    tanpa itu skrip jatuh ke jalur Wayland.
 */
object BionicWine {
    private const val TAG = "BionicWine"
    const val GFX_WAYLAND = "wayland"
    const val GFX_ZINK = "zink"
    const val GFX_VORTEK = "vortek"
    val GFX_ALL = listOf(GFX_WAYLAND, GFX_ZINK, GFX_VORTEK)

    private const val WINE_REL = "files/lib/wine/aarch64-unix/wine"
    private const val CORE_MARK = "bionic/desktop.reg"

    /**
     * Bagian paket DroidDeck-Bionic yang TIDAK ikut dibungkus ke APK/dipasang (dipilih per container): Wine/Proton + DXVK/VKD3D/FEX bawaan
     * (files/lib, files/bin), driver Vulkan (files/lib/libvulkan_freedreno*), prefix templat (files/default_pfx), dan data
     * Wine (files/share/wine). Pola dipakai `tar --exclude`; hasilnya diperiksa dan dibersihkan lagi setelah ekstrak.
     */
    private val CORE_EXCLUDE = listOf("files/lib", "files/bin", "files/default_pfx", "files/share/wine")

    fun root(ctx: Context) = File(ctx.filesDir, "bionic")

    /**
     * Folder core terpasang (yang terbaru bila ada beberapa), atau null. Core = runtime, adapter Vulkan, preload, skrip dan
     * desktop.reg dari paket DroidDeck-Bionic, TANPA Proton, driver, prefix, DXVK/VKD3D: itu dipilih per container.
     * Paket lengkap hasil pemasangan lama (dengan Wine di dalamnya) tetap dikenali.
     */
    fun toolDir(ctx: Context): File? =
        root(ctx).listFiles { f -> f.isDirectory && f.name.startsWith("DroidDeck-Bionic") && File(f, CORE_MARK).isFile }
            ?.maxByOrNull { it.lastModified() }

    /** true bila [tool] masih paket lengkap lama (membawa Wine, prefix templat, DXVK/VKD3D bawaan). */
    fun hasBundledWine(tool: File) = File(tool, WINE_REL).isFile

    /** Wine yang dipakai container [bc]: Proton impor, atau Wine bawaan paket lengkap lama; null = container belum punya Proton. */
    fun wineFor(ctx: Context, bc: BionicSettings): File? =
        BionicImport.wineFiles(ctx, bc) ?: toolDir(ctx)?.takeIf { hasBundledWine(it) }?.let { File(it, "files") }

    /** Core terpasang, saklar global menyala, dan container [bc] punya Wine untuk dijalankan. */
    fun usable(ctx: Context, bc: BionicSettings) =
        Cfg.bionicWine && toolDir(ctx) != null && BionicContainers.exists(ctx, bc.id) && wineFor(ctx, bc) != null

    fun installed(ctx: Context) = toolDir(ctx) != null

    /** Dipakai untuk shortcut .exe: saklar menyala dan paket terpasang. */
    fun ready(ctx: Context) = Cfg.bionicWine && installed(ctx) &&
        BionicContainers.list(ctx).any { wineFor(ctx, BionicContainers.settings(ctx, it.id)) != null }

    /** Manifest ICD klien Vortek bionic bila ada (bionic/vortek/libvulkan_vortek.so); null bila tidak terpasang. */
    fun vortekIcd(ctx: Context): File? {
        val lib = File(root(ctx), "vortek/libvulkan_vortek.so")
        if (!lib.isFile) return null
        val icd = File(root(ctx), "vortek/vortek_icd.json")
        val json = """{"file_format_version":"1.0.0","ICD":{"library_path":"${lib.absolutePath}","api_version":"1.3.0"}}"""
        if (!icd.isFile || icd.readText() != json) icd.writeText(json)
        return icd
    }

    // ------------------------------------------------------------------ pasang / hapus

    /** Core sudah dibungkus di APK oleh CI (extra/bionic-core/build_core.py): hanya runtime/adapter/preload/skrip, tanpa Wine. */
    private const val CORE_ASSET = "bionic/bionic-core.tzst"

    /** true bila APK ini membawa core (build CI tanpa langkah core = false). */
    fun bundledCoreAvailable(ctx: Context): Boolean =
        runCatching { ctx.assets.open(CORE_ASSET).use { true } }.getOrDefault(false)

    /**
     * Memasang core dari asset APK (tar + zstd), tanpa unduhan dan tanpa proot/tar eksternal. Menggantikan core terpasang
     * (prefix dan impor tetap). Blokir: panggil dari thread latar. Mengembalikan nama folder core.
     */
    fun install(ctx: Context, progress: (String) -> Unit): String {
        val root = root(ctx).apply { mkdirs() }
        val staging = File(root, ".staging")
        try {
            staging.deleteTreeSafe(); staging.mkdirs()
            progress("Extracting core from the APK")
            val n = try {
                ctx.assets.open(CORE_ASSET).use { extractCore(it, staging, progress) }
            } catch (e: java.io.FileNotFoundException) {
                throw IOException("This APK has no bionic core ($CORE_ASSET). Rebuild it through CI with the core step.")
            }
            val top = staging.listFiles()?.singleOrNull { it.isDirectory && File(it, CORE_MARK).isFile }
                ?: throw IOException("Core contents not recognized ($CORE_MARK missing; $n files)")
            // jaring pengaman: bagian yang dipilih per container tidak boleh ikut
            CORE_EXCLUDE.forEach { File(top, it).deleteTreeSafe() }
            root.listFiles()?.filter { it.isDirectory && it.name.startsWith("DroidDeck-Bionic") }?.forEach { it.deleteTreeSafe() }
            if (!top.renameTo(File(root, top.name))) throw IOException("Failed to move core to ${root.path}")
            File(root, top.name).setLastModified(System.currentTimeMillis())
            Log.i(TAG, "core terpasang ${top.name} ($n berkas)")
            return top.name
        } finally {
            staging.deleteTreeSafe()
        }
    }

    /** Ekstrak tar+zstd ke [dest]: folder, berkas (bit eksekusi dipertahankan), symlink, dan hardlink (disalin). Mengembalikan jumlah berkas. */
    private fun extractCore(input: java.io.InputStream, dest: File, progress: (String) -> Unit): Int {
        val base = dest.canonicalPath + File.separator
        var count = 0
        org.apache.commons.compress.archivers.tar.TarArchiveInputStream(
            org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream(java.io.BufferedInputStream(input, 1 shl 16)),
        ).use { tar ->
            var e = tar.nextTarEntry
            while (e != null) {
                val out = File(dest, e.name).let { File(it.parentFile?.canonicalFile ?: dest, it.name) }
                if (!(out.path + File.separator).startsWith(base) && out.path != base.trimEnd(File.separatorChar))
                    throw IOException("Tar entry outside the target folder: ${e.name}")
                when {
                    e.isDirectory -> out.mkdirs()
                    e.isSymbolicLink -> {
                        out.parentFile?.mkdirs()
                        out.delete()
                        android.system.Os.symlink(e.linkName, out.path)
                    }
                    e.isLink -> {
                        out.parentFile?.mkdirs()
                        File(dest, e.linkName).copyTo(out, overwrite = true)
                        if (e.mode and 0x49 != 0) out.setExecutable(true, false)
                    }
                    e.isFile -> {
                        out.parentFile?.mkdirs()
                        out.delete()
                        out.outputStream().use { tar.copyTo(it) }
                        out.setReadable(true, false)
                        if (e.mode and 0x49 != 0) out.setExecutable(true, false)
                    }
                }
                count++
                if (count % 500 == 0) progress("Extracting core from the APK: $count files")
                e = tar.nextTarEntry
            }
        }
        return count
    }

    /** Menghapus core dan semua prefix container (data game di prefix ikut hilang); Proton/DXVK impor dan daftar container tetap. */
    fun remove(ctx: Context) {
        killAll(ctx)
        root(ctx).listFiles()?.filter { it.name.startsWith("DroidDeck-Bionic") }?.forEach { it.deleteTreeSafe() }
        File(root(ctx), "compat").deleteTreeSafe()
    }

    // ------------------------------------------------------------------ jalankan

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    /** Path guest (di dalam proot) -> path host Android, sesuai --mount pada perintah boot kontainer. */
    fun hostPath(guest: String): String {
        val data = TinyEnv.dataPath
        val sd = "/storage/self/primary"
        val maps = listOf(
            "/media/sd" to sd,
            "/home/tiny/Public" to "$data/share",
            "/home/tiny/Pictures" to "$sd/Pictures",
            "/home/tiny/Music" to "$sd/Music",
            "/home/tiny/Videos" to "$sd/Movies",
            "/home/tiny/Downloads" to "$sd/Download",
            "/home/tiny/Photos" to "$sd/DCIM",
            "/home/tiny/Documents" to "$sd/Documents",
            "/home/tiny/.local/share/tiny" to "$data/tiny",
        )
        for ((g, h) in maps) if (guest == g || guest.startsWith("$g/")) return h + guest.removePrefix(g)
        if (listOf("/storage/", "/sdcard", "/data/", "/system/").any { guest.startsWith(it) }) return guest
        return File(TinyEnv.containerDir(), guest.removePrefix("/")).path
    }

    private fun words(cmd: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < cmd.length) {
            while (i < cmd.length && cmd[i].isWhitespace()) i++
            if (i >= cmd.length) break
            val (e, t) = ShortcutRunner.shToken(cmd, i)
            out += t
            i = e
        }
        return out
    }

    /** Log peluncur di folder yang sama dengan log lain (Download/Wayland-logs); null bila log mati atau folder tidak bisa ditulis. */
    private fun logPath(): String? = runCatching {
        if (!LaunchLog.enabled) return@runCatching null
        val dir = File(LaunchLog.DIR)
        if (!dir.isDirectory) dir.mkdirs()
        if (!dir.isDirectory) return@runCatching null
        dir.listFiles { f -> f.name.startsWith("bionic-") && f.name.endsWith(".log") }
            ?.sortedByDescending { it.name }?.drop(9)?.forEach { it.delete() }
        File(dir, "bionic-" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date()) + ".log").path
    }.getOrNull()

    private val WINE_BINS = setOf("wine", "wine64")
    private val ENV_KEY = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    /** `K=V K=V` (spasi atau baris baru) -> pasangan; sama dengan cara ShortcutRunner membaca env shortcut. */
    private fun envPairs(env: String): List<Pair<String, String>> =
        env.trim().split(Regex("\\s+")).mapNotNull { t ->
            val i = t.indexOf('=')
            if (i > 0 && ENV_KEY.matches(t.substring(0, i))) t.substring(0, i) to t.substring(i + 1) else null
        }

    /** Cross86 untuk sesi ini, atau null = pakai FEX. Lihat komentar di tempat pemanggilan. */
    private fun pickCross86(ctx: Context, bc: BionicSettings, shortcutEnv: String): File? {
        val want = envPairs(shortcutEnv).lastOrNull { it.first == "TINY_BIONIC_EMULATOR" }?.second?.lowercase()
        if (want == "fex") return null
        val dir = BionicImport.cross86Dir(ctx, bc, forceLatest = want == "cross86") ?: return null
        if (BionicImport.emulatorLse(dir) > 20 && !BionicImport.cpuHasLse()) {
            Log.w(TAG, "Cross86 ${dir.name} memakai instruksi LSE tetapi CPU tanpa 'atomics'; memakai FEX")
            return null
        }
        val (amd64, x86) = BionicImport.emulatorNames(dir)
        if (amd64.isEmpty() || x86.isEmpty()) {
            Log.w(TAG, "Cross86 ${dir.name} tanpa emulator.json lengkap; memakai FEX")
            return null
        }
        return dir
    }

    /**
     * Jalur grafis yang benar-benar dipakai: env shortcut `TINY_BIONIC_GFX` menimpa pengaturan. Jalur Wayland langsung butuh
     * compositor Wayland sebagai satu-satunya layar, jadi di sesi X++, desktop XFCE, atau desktop yang menyala ([xSession])
     * dipakai zink (X11 :4). Vortek tanpa ICD bionic jatuh ke Wayland, sama dengan skrip peluncur.
     */
    private fun effectiveGfx(ctx: Context, env: String, xSession: Boolean, bc: BionicSettings): String {
        var g = envPairs(env).lastOrNull { it.first == "TINY_BIONIC_GFX" }?.second ?: bc.gfx
        if (g !in GFX_ALL) g = GFX_WAYLAND
        if (g == GFX_VORTEK && vortekIcd(ctx) == null) g = GFX_WAYLAND
        if (g == GFX_WAYLAND && xSession) g = GFX_ZINK
        return g
    }

    /**
     * true bila [appId] akan jalan lewat bionic dengan Wayland langsung. Sesi Shortcut seperti itu TIDAK boleh menyalakan
     * Xwayland: jendela Xwayland layar penuh (hitam) menjadi "jendela terbesar" compositor, mengatur ukuran scene, dan
     * menutupi jendela Wine; layar hanya hitam. Dipakai Launcher untuk membuat sesi tanpa Xwayland.
     */
    fun usesDirectWayland(ctx: Context, appId: String?, xpp: Boolean, deskMode: Boolean): Boolean {
        if (appId == null) return false
        val bc = BionicContainers.forApp(ctx, appId)
        if (!usable(ctx, bc)) return false
        val app = DesktopApps.find(appId) ?: return false
        val s = ShortcutPrefs.get(appId)
        val w = words(ShortcutRunner.effectiveCommand(app, s))
        if (w.size < 2 || w[0].substringAfterLast('/') !in WINE_BINS) return false
        val xSession = xpp || deskMode || Launcher.guiStarted
        return effectiveGfx(ctx, ShortcutRunner.effectiveEnv(app, s), xSession, bc) == GFX_WAYLAND
    }

    /**
     * true bila [appId] jalan lewat bionic dengan Wayland langsung DAN zero-copy diinginkan: pengaturan global
     * [Cfg.bionicWaylandZeroCopy], ditimpa env shortcut `TINY_BIONIC_ZEROCOPY=0/1`. Dipanggil DisplayActivity sebelum
     * compositor dipasang ke layar (jalur X++ / Termux:X11 sudah keluar lebih awal, jadi tidak perlu diperiksa di sini).
     */
    fun waylandZeroCopy(ctx: Context, appId: String?): Boolean {
        if (appId == null) return false
        val bc = BionicContainers.forApp(ctx, appId)
        if (!usable(ctx, bc)) return false
        val app = DesktopApps.find(appId) ?: return false
        val s = ShortcutPrefs.get(appId)
        val w = words(ShortcutRunner.effectiveCommand(app, s))
        if (w.size < 2 || w[0].substringAfterLast('/') !in WINE_BINS) return false
        val env = ShortcutRunner.effectiveEnv(app, s)
        if (effectiveGfx(ctx, env, Launcher.guiStarted || Launcher.appSessionDesktop, bc) != GFX_WAYLAND) return false
        val opt = envPairs(env).lastOrNull { it.first == "TINY_BIONIC_ZEROCOPY" }?.second
        return if (opt != null) opt != "0" else bc.waylandZeroCopy
    }

    /**
     * Sync Present compositor untuk peluncuran ini: [Cfg.bionicWaylandSyncPresent], ditimpa env shortcut
     * `TINY_BIONIC_SYNCPRESENT=0/1`. true = tanpa frame ring (tiap scene menunggu GPU). Dipanggil DisplayActivity
     * di setiap peluncuran karena compositor hidup lebih lama dari sesi.
     */
    fun waylandSyncPresent(appId: String?): Boolean {
        val base = BionicContainers.forApp(TinyEnv.app, appId).waylandSyncPresent
        val app = appId?.let { DesktopApps.find(it) } ?: return base
        val opt = envPairs(ShortcutRunner.effectiveEnv(app, ShortcutPrefs.get(appId))).lastOrNull { it.first == "TINY_BIONIC_SYNCPRESENT" }?.second
        return if (opt != null) opt != "0" else base
    }

    /**
     * Sembunyikan shell Wine (explorer.exe: desktop virtual, wallpaper, taskbar) untuk peluncuran ini, seperti Winlator-Ludashi untuk
     * game dari Shortcut. Tanpa itu scene = desktop virtual (mis. 960x544) dan frame game (960x540 / jendela berbingkai) tidak persis
     * menutupinya, sehingga zero-copy tidak pernah dipakai. Hanya untuk Wine bionic Wayland langsung; selain itu false (mengembalikan
     * compositor ke normal). Pengaturan [Cfg.bionicHideShell], ditimpa env shortcut `TINY_BIONIC_HIDESHELL=0/1`.
     */
    fun waylandHideShell(ctx: Context, appId: String?): Boolean {
        if (appId == null) return false
        val bc = BionicContainers.forApp(ctx, appId)
        if (!usable(ctx, bc)) return false
        val app = DesktopApps.find(appId) ?: return false
        val s = ShortcutPrefs.get(appId)
        val w = words(ShortcutRunner.effectiveCommand(app, s))
        if (w.size < 2 || w[0].substringAfterLast('/') !in WINE_BINS) return false
        val env = ShortcutRunner.effectiveEnv(app, s)
        if (effectiveGfx(ctx, env, Launcher.guiStarted || Launcher.appSessionDesktop, bc) != GFX_WAYLAND) return false
        val opt = envPairs(env).lastOrNull { it.first == "TINY_BIONIC_HIDESHELL" }?.second
        return if (opt != null) opt != "0" else bc.hideShell
    }

    /** Env DXVK dari pengaturan (seperti DXVKConfigDialog.setEnvVars Winlator-Ludashi): batas FPS, maxFrameLatency, async. */
    private fun dxvkEnv(bc: BionicSettings): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val conf = ArrayList<String>()
        val fps = bc.dxvkFps
        if (fps > 0) {
            out += "DXVK_FRAME_RATE" to fps.toString()
            conf += "dxgi.maxFrameRate = $fps"
            conf += "d3d9.maxFrameRate = $fps"
        }
        if (bc.dxvkLatency1) conf += "dxgi.maxFrameLatency = 1"
        if (bc.dxvkAsync) out += "DXVK_ASYNC" to "1"
        if (bc.dxvkAsyncCache) out += "DXVK_GPLASYNCCACHE" to "1"
        if (conf.isNotEmpty()) out += "DXVK_CONFIG" to conf.joinToString("; ")
        return out
    }

    /**
     * Skrip sh host untuk [appId], atau null bila shortcut ini tidak lewat jalur bionic (saklar mati, paket belum
     * terpasang, atau perintahnya bukan `wine ...`). Dipakai Launcher sebagai pengganti proot aplikasi.
     */
    fun hostScript(ctx: Context, appId: String, xpp: Boolean, prepareStatus: File? = null, job: File? = null): String? {
        val tool = toolDir(ctx)?.takeIf { Cfg.bionicWine } ?: return null
        // tidak ada container sama sekali (belum dibuat pengguna): bukan jalur bionic
        if (BionicContainers.list(ctx).isEmpty()) return null
        val bc = BionicContainers.forApp(ctx, appId)
        // container tanpa Proton (dan tanpa paket lengkap lama): bukan jalur bionic, shortcut memakai Wine di kontainer
        val wineDir = wineFor(ctx, bc)
        if (wineDir == null) {
            Log.w(TAG, "container ${bc.id} belum punya Proton; pilih Proton di tab Containers")
            return null
        }
        val app = DesktopApps.find(appId) ?: return null
        val s = ShortcutPrefs.get(appId)
        var cmd = ShortcutRunner.effectiveCommand(app, s)
        if (s.args.isNotBlank()) cmd += " " + s.args.trim()
        val w = words(cmd)
        if (w.size < 2 || w[0].substringAfterLast('/') !in WINE_BINS) return null
        // `wine [explorer] [/desktop=NAMA,LxT] program.exe args`: opsi desktop virtual bukan program. Sebelumnya "/desktop=..."
        // dibaca sebagai path program sehingga .exe aslinya hanya jadi argumen dan Wine tidak pernah menjalankannya.
        var prog = w.drop(1)
        if (prog.isNotEmpty() && prog[0].lowercase() in setOf("explorer", "explorer.exe")) prog = prog.drop(1)
        var desktop = ""
        if (prog.isNotEmpty() && prog[0].startsWith("/desktop=")) { desktop = prog[0].removePrefix("/desktop="); prog = prog.drop(1) }
        if (prog.isEmpty()) return null
        // Seperti Winlator: program .exe TIDAK dijalankan langsung oleh wine, tetapi lewat `explorer /desktop=shell,LxT`. Ukuran
        // desktop = ukuran layar per shortcut (Setting shortcut > Screen) atau, bila kosong, ukuran Open Desktop (Pengaturan
        // Output resolution); desktop yang menyala / sesi yang berjalan memakai ukurannya ([Launcher.sessionSize]). "/desktop=..."
        // yang sudah ditulis di perintah shortcut menang; TINY_BIONIC_DESKTOP=0 di env shortcut menjalankan langsung tanpa explorer.
        // Ukuran layar yang dipilih di setelan Shortcut juga menang atas "shell,LxT" yang tertulis di perintah
        val screenSet = ShortcutPrefs.screenSize(appId) != null && desktop.startsWith("shell,")
        if (screenSet || (desktop.isEmpty() && prog[0].endsWith(".exe", ignoreCase = true))) {
            val (dw, dh) = Launcher.sessionSize(ctx, appId)
            desktop = "shell,${dw}x${dh}"
        }
        val exe = if (prog[0].startsWith("/")) hostPath(prog[0]) else prog[0]
        val dir = s.workDir.trim().ifEmpty { app.path }
        val work = if (dir.startsWith("/")) hostPath(dir) else ""

        val script = File(ctx.filesDir, "tiny/bionic_launch.sh").apply { parentFile?.mkdirs() }
        val body = Rootfs.asset(ctx, "tiny/bionic_launch.sh")
        if (!script.isFile || script.readText() != body) script.writeText(body)
        script.setReadable(true, false)

        val gfx = effectiveGfx(ctx, ShortcutRunner.effectiveEnv(app, s), xpp || Launcher.guiStarted || Launcher.appSessionDesktop, bc)
        val env = ArrayList<Pair<String, String>>()
        env += "TINY_BIONIC_TOOL" to tool.absolutePath
        val imported = BionicImport.wineFiles(ctx, bc)
        env += "TINY_BIONIC_COMPAT" to BionicContainers.compatDir(ctx, bc).absolutePath
        env += "TINY_BIONIC_CONTAINER" to bc.id
        if (imported != null) {
            env += "TINY_BIONIC_WINE_DIR" to imported.absolutePath
            env += "TINY_BIONIC_WINE_NAME" to bc.wineImport
        }
        BionicImport.layerDir(ctx, BionicImport.DXVK, bc)?.let { env += "TINY_BIONIC_DXVK_DIR" to it.absolutePath }
        BionicImport.layerDir(ctx, BionicImport.VKD3D, bc)?.let { env += "TINY_BIONIC_VKD3D_DIR" to it.absolutePath }
        // Emulator x86: FEX ATAU Cross86 (bergantian seperti Winlator, tidak pernah keduanya). Cross86 dipakai bila dipilih di
        // pengaturan (atau env shortcut TINY_BIONIC_EMULATOR=cross86), paketnya lengkap, dan CPU sanggup; selain itu FEX.
        // TINY_BIONIC_EMULATOR=fex di env shortcut memaksa FEX walau Cross86 dipilih global.
        val emuDir = pickCross86(ctx, bc, ShortcutRunner.effectiveEnv(app, s))
        if (emuDir != null) {
            val (amd64, x86) = BionicImport.emulatorNames(emuDir)
            env += "TINY_BIONIC_EMULATOR" to "cross86"
            env += "TINY_BIONIC_X86EMU_DIR" to emuDir.absolutePath
            env += "TINY_BIONIC_EMU_AMD64" to amd64
            env += "TINY_BIONIC_EMU_X86" to x86
        } else {
            val box = BionicImport.layerDir(ctx, BionicImport.BOX, bc)
            if (box != null) env += "TINY_BIONIC_X86EMU_DIR" to box.absolutePath
            env += "TINY_BIONIC_EMULATOR" to if (box != null) "box" else "fex"
            runCatching { BionicImport.applyFex(ctx, tool, wineDir, bc) }
                .onFailure { Log.w(TAG, "FEX impor", it) }
        }
        // Lapisan VK_LAYER_TINY_features (CMake: libVkLayer_tiny_features.so di nativeLibraryDir); dipasang skrip bila bukan Vortek
        File(ctx.applicationInfo.nativeLibraryDir, "libVkLayer_tiny_features.so").takeIf { it.isFile }
            ?.let { env += "TINY_BIONIC_VKLAYER" to it.absolutePath }
        env += "TINY_BIONIC_RUNTIME" to TinyEnv.runtimeDir().absolutePath
        env += "TINY_BIONIC_EXE" to exe
        if (bc.cpuList.isNotEmpty()) {
            val cores = bc.cpuList.split(',').mapNotNull { it.toIntOrNull() }
            env += "TINY_BIONIC_CPU_MASK" to Integer.toHexString(cores.fold(0) { m, c -> m or (1 shl c) })
            env += "WINE_CPU_TOPOLOGY" to "${cores.size}:${bc.cpuList}"
        }
        env += "TINY_BIONIC_STARTUP" to bc.startup
        // locale Wine seperti Winlator (LC_ALL); variabel LC_ALL di editor Environment tetap menimpanya (envPairs di bawah)
        BionicLocale.normalize(bc.locale).takeIf { it.isNotEmpty() }?.let { env += "LC_ALL" to it }
        env += "TINY_BIONIC_CJKFONTS" to if (bc.cjkFonts) "1" else "0"
        if (bc.cjkFonts) BionicFonts.install(ctx)?.let { env += "TINY_BIONIC_CJKFONT_DIR" to it.absolutePath }
        // drive tambahan (storage seperti Winlator); env shortcut TINY_BIONIC_DRIVES=... di bawah menimpanya
        env += "TINY_BIONIC_DRIVES" to BionicDrives.serialize(BionicDrives.parse(bc.drives))
        runCatching { WinComponents.prepare(ctx, bc) }.onFailure { Log.w(TAG, "wincomponents", it) }.getOrNull()
            ?.let { env += "TINY_BIONIC_WINCOMP_DIR" to it.absolutePath }
        if (desktop.isNotEmpty()) env += "TINY_BIONIC_DESKTOP" to desktop
        if (prepareStatus == null) logPath()?.let { env += "TINY_BIONIC_LOG" to it }
        else {
            // hanya menyiapkan prefix (tanpa menjalankan program): skrip berhenti setelah "prefix siap dipakai"
            env += "TINY_BIONIC_PREPARE_ONLY" to "1"
            env += "TINY_BIONIC_PREPARE_STATUS" to prepareStatus.absolutePath
            // skrip pekerjaan pemasangan komponen: dijalankan skrip bionic setelah prefix siap (lihat WinInstaller)
            if (job != null) env += "TINY_BIONIC_JOB" to job.absolutePath
        }
        env += "TINY_BIONIC_GFX" to gfx
        // pad (logika Winlator): backend winebus, XInput mati/nyala, XInput eksklusif; env shortcut di bawah menimpanya
        env += "TINY_BIONIC_PAD_BACKEND" to bc.padBackend
        env += "TINY_BIONIC_XINPUT" to if (bc.xinputEnabled) "on" else "off"
        env += "TINY_BIONIC_XINPUT_EXCLUSIVE" to if (bc.exclusiveXInput) "1" else "0"
        // env shortcut ditambahkan sesudah ini, jadi TINY_BIONIC_FORCESYNC=0/1 di shortcut menimpa pengaturan global
        if (gfx == GFX_WAYLAND) env += "TINY_BIONIC_FORCESYNC" to if (bc.waylandForceSync) "1" else "0"
        // adapter Vulkan Wayland dari Winlator-Ludashi (KGSL poll, forcesync) menggantikan adapter paket DroidDeck
        if (gfx == GFX_WAYLAND) {
            runCatching { WaylandWrapper.icd(ctx) }.onFailure { Log.w(TAG, "wrapper Wayland", it) }.getOrNull()
                ?.let { env += "TINY_BIONIC_WLWRAPPER_ICD" to it.absolutePath }
        }
        env += perfEnv(bc)
        runCatching { BionicOpenGl.resolve(ctx, bc.glDriver) }.onFailure { Log.w(TAG, "driver OpenGL", it) }.getOrNull()?.let { (name, dir) ->
            env += "TINY_BIONIC_GL" to name
            env += "TINY_BIONIC_GL_DIR" to dir.absolutePath
            // Freedreno tidak jalan di EGL Wayland: siapkan Zink sebagai cadangan yang dipakai skrip pada jalur Wayland langsung
            if (name == BionicOpenGl.FREEDRENO) runCatching { BionicOpenGl.resolve(ctx, BionicOpenGl.ZINK) }.getOrNull()
                ?.let { env += "TINY_BIONIC_GL_ZINK_DIR" to it.second.absolutePath }
        }
        env += dxvkEnv(bc) // sebelum env shortcut: DXVK_FRAME_RATE / DXVK_CONFIG di shortcut menimpa
        env += "TINY_BIONIC_AUDIO" to Cfg.defaultAudioPort.toString()
        // Direct Sound (winealsa -> tinyaudio -> AAudio) + mik; tanpa itu (pulse/gagal) skrip memakai PulseAudio tiny
        run {
            val audio = runCatching { BionicAudio.prepare(ctx, appId, bc, start = prepareStatus == null) }
                .onFailure { Log.w(TAG, "audio bionic", it) }.getOrNull()
            if (audio != null) env += audio.toList() else env += "TINY_BIONIC_AUDIODRV" to "pulse"
        }
        env += "TINY_BIONIC_DISPLAY" to ":4"
        if (work.isNotEmpty()) env += "TINY_BIONIC_WORKDIR" to work
        runCatching {
            val loader = TurnipLoader(ctx)
            loader.install(bc.turnip.ifEmpty { ShortcutPrefs.androidDriver(appId) })?.let { id ->
                env += "TINY_BIONIC_DRV" to loader.driverPath(id)
                loader.libraryName(id)?.let { env += "TINY_BIONIC_DRVLIB" to it }
            }
        }.onFailure { Log.w(TAG, "driver Turnip", it) }
        if (gfx == GFX_VORTEK) {
            vortekIcd(ctx)?.let { icd ->
                if (VortekRenderer.ensureStarted(ctx, xpp)) {
                    env += "TINY_BIONIC_VORTEK_ICD" to icd.absolutePath
                    env += "TINY_BIONIC_VORTEK_SOCK" to VortekRenderer.socketFile().absolutePath
                }
            }
        }
        // controller virtual (libfakeinput): variabel yang sama dengan guest, path-nya path host sehingga berlaku apa adanya
        runCatching { Launcher.padResult(ctx).env }.getOrDefault(emptyList()).forEach { kv ->
            val i = kv.indexOf('=')
            if (i > 0) env += kv.substring(0, i) to kv.substring(i + 1)
        }
        // sysfs palsu untuk backend evdev winebus (tanpa proot tidak ada --mount), dilayani libtinydevdir
        com.example.tiny_computer.display.EvdevSysfs.prepareBionic(com.example.tiny_computer.display.PadSetup.sessionRoot(ctx))
            ?.let { env += "FAKE_EVDEV_SYSFS_DIR" to it }
        File(ctx.applicationInfo.nativeLibraryDir, "libtinysysfs.so").takeIf { it.isFile }
            ?.let { env += "TINY_BIONIC_SYSFS_LIB" to it.absolutePath }
        // lib kecil pengalihan opendir/inotify /dev/input + /dev seperti Winlator; skrip mem-preload-nya setelah libfakeinput paket core
        File(ctx.applicationInfo.nativeLibraryDir, "libtinydevdir.so").takeIf { it.isFile }
            ?.let { env += "TINY_BIONIC_DEVDIR_LIB" to it.absolutePath }
        // preset FEX dari setelan bionic (kosong = bawaan skrip); env shortcut di bawah tetap menimpanya
        if (emuDir == null) env += BionicFex.env(bc) // preset FEX_* hanya berlaku bila FEX yang dipakai
        // env container (seperti Winlator); TINY_* dilewati karena sisi aplikasi hanya membacanya dari env shortcut
        env += envPairs(bc.envVars).filterNot { it.first.startsWith("TINY_") }
        // env shortcut terakhir: menimpa bawaan di atas (mis. TINY_BIONIC_GFX=zink, FEX_*, WINEDEBUG)
        env += envPairs(ShortcutRunner.effectiveEnv(app, s))

        val sb = StringBuilder()
        for ((k, v) in env) sb.append("export ").append(k).append('=').append(q(v)).append('\n')
        sb.append("exec /system/bin/sh ").append(q(script.absolutePath))
        for (a in prog.drop(1)) sb.append(' ').append(q(a))
        return sb.toString()
    }

    /** true bila [appId] akan dijalankan lewat Wine bionic (core terpasang, container punya Proton, perintahnya `wine ...`). */
    fun isBionicApp(ctx: Context, appId: String): Boolean {
        val bc = BionicContainers.forApp(ctx, appId)
        if (!usable(ctx, bc)) return false
        val app = DesktopApps.find(appId) ?: return false
        val w = words(ShortcutRunner.effectiveCommand(app, ShortcutPrefs.get(appId)))
        return w.size >= 2 && w[0].substringAfterLast('/') in WINE_BINS
    }

    /**
     * Menyiapkan prefix (salin templat, tautkan DLL, registry, emulator x86) SEBELUM layar aplikasi dibuka, dengan popup progress.
     * Bila prefix sudah siap, skrip selesai dalam sekejap dan popup tidak sempat tampil. Blokir: panggil dari thread latar.
     * Mengembalikan false bila persiapan gagal (layar tetap dibuka; galatnya terbaca di log peluncuran).
     */
    fun preparePrefix(ctx: Context, appId: String): Boolean = runPrepare(ctx, appId, null)

    /** Menjalankan skrip pekerjaan [job] (pemasangan komponen) di prefix container [appId]; progres lewat [TaskProgress]. */
    fun runJob(ctx: Context, appId: String, job: File): Boolean = runPrepare(ctx, appId, job)

    private fun runPrepare(ctx: Context, appId: String, job: File?): Boolean {
        val status = File(ctx.cacheDir, "bionic-prepare.status").apply { delete() }
        val script = hostScript(ctx, appId, false, status, job) ?: return job == null
        if (job == null) TaskProgress.begin("Preparing Wine prefix", delayMs = 400, tag = TaskProgress.PREFIX)
        try {
            val p = ProcessBuilder("/system/bin/sh", "-c", script).redirectErrorStream(true).start()
            // keluaran skrip dibuang (log ada di berkas log skrip); dibaca terus supaya pipa tidak penuh
            Thread { runCatching { p.inputStream.copyTo(java.io.OutputStream.nullOutputStream()) } }.apply { isDaemon = true }.start()
            var last = ""
            while (true) {
                runCatching { status.readText().trim() }.getOrNull()?.takeIf { it != last }?.let { line ->
                    last = line
                    if (job != null) {
                        // saat pekerjaan komponen: hanya baris "J<persen>|teks" dari skrip pekerjaan yang ditampilkan
                        if (line.startsWith("J")) TaskProgress.update(line.substringAfter('|'), line.substringBefore('|').drop(1).toIntOrNull() ?: -1)
                    } else {
                        val pct = line.substringBefore('|').toIntOrNull()
                        TaskProgress.update(line.substringAfter('|'), pct ?: -1)
                    }
                }
                if (runCatching { p.exitValue() }.isSuccess) break
                Thread.sleep(150)
            }
            val code = p.exitValue()
            if (code != 0) Log.w(TAG, "persiapan prefix keluar dengan kode $code")
            return code == 0
        } finally {
            if (job == null) TaskProgress.end()
            status.delete()
        }
    }

    /** Mematikan semua proses Wine bionic prefix kita (wineserver melepas diri dari pohon proses peluncur). */
    /** Opsi performa Wine ala Winlator; env shortcut (ditambahkan sesudahnya) tetap menimpa. */
    private fun perfEnv(bc: BionicSettings): List<Pair<String, String>> {
        val e = ArrayList<Pair<String, String>>()
        e += "WINENTSYNC" to if (bc.ntsync) "1" else "0"
        // bawaan Winlator bila tidak ada di env container (env container ditambahkan sesudahnya dan menimpa)
        e += "WINE_FAST_YIELD" to "1"
        e += "WINE_OFFSCREEN_CHECK_MS" to "100"
        // codec video seperti Winlator: ffmpeg (winedmo) menggantikan GStreamer; dekode perangkat lunak mematikan DXGI device manager
        if (bc.videoDecoder == "ffmpeg") e += "WINE_USE_DMO" to "1"
        if (bc.softwareDecoding) e += "WINE_DO_NOT_CREATE_DXGI_DEVICE_MANAGER" to "1"
        when (bc.wineDebug) {
            "off" -> e += "WINEDEBUG" to "-all"
            "errors" -> e += "WINEDEBUG" to "err+all"
            "crash" -> e += "WINEDEBUG" to "err+all,fixme-all,+seh,+loaddll"
        }
        return e
    }

    fun killAll(ctx: Context = TinyEnv.app) {
        val mark = "WINEPREFIX=${File(root(ctx), "compat").absolutePath}/"
        val me = android.os.Process.myPid()
        File("/proc").listFiles()?.forEach { d ->
            val pid = d.name.toIntOrNull() ?: return@forEach
            if (pid == me) return@forEach
            val hit = runCatching { File(d, "environ").readBytes().toString(Charsets.ISO_8859_1).split('\u0000').any { it.startsWith(mark) } }.getOrDefault(false)
            if (hit) runCatching { android.system.Os.kill(pid, android.system.OsConstants.SIGKILL) }
        }
    }
}
