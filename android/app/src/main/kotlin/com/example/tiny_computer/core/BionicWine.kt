package com.example.tiny_computer.core

import android.content.Context
import android.util.Log
import com.example.tiny_computer.display.TurnipLoader
import com.example.tiny_computer.vortek.VortekRenderer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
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

    private const val RELEASES = "https://api.github.com/repos/Droid-Deck/DroidDeck-Proton/releases?per_page=30"
    private val ASSET = Regex("^DroidDeck-Bionic-.*aarch64\\.tar\\.(gz|xz)$")
    private const val WINE_REL = "files/lib/wine/aarch64-unix/wine"
    private const val CORE_MARK = "bionic/desktop.reg"

    /**
     * Bagian paket DroidDeck-Bionic yang TIDAK ikut dipasang (dipilih per container): Wine/Proton + DXVK/VKD3D/FEX bawaan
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
    fun usable(ctx: Context, bc: BionicSettings) = Cfg.bionicWine && toolDir(ctx) != null && wineFor(ctx, bc) != null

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

    class Asset(val tag: String, val name: String, val url: String, val size: Long, val sumUrl: String?)

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", "tiny-computer")
        setRequestProperty("Accept", "application/vnd.github+json")
    }

    private fun text(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} dari $url")
            return c.inputStream.bufferedReader().readText()
        } finally { c.disconnect() }
    }

    /** Rilis DroidDeck-Bionic terbaru (prarilis ikut dihitung, seperti DroidDeck sendiri). */
    fun latestAsset(): Asset {
        val arr = JSONArray(text(RELEASES))
        var best: Asset? = null
        var bestAt = ""
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft")) continue
            val at = r.optString("published_at")
            if (at <= bestAt) continue
            val assets = r.optJSONArray("assets") ?: continue
            val list = (0 until assets.length()).map { assets.getJSONObject(it) }
            val a = list.firstOrNull { ASSET.containsMatchIn(it.optString("name")) } ?: continue
            val stem = a.getString("name").removeSuffix(".tar.xz").removeSuffix(".tar.gz")
            val sum = list.firstOrNull { it.optString("name").startsWith(stem) && it.optString("name").contains("sha512") }
            best = Asset(r.optString("tag_name"), a.getString("name"), a.getString("browser_download_url"), a.optLong("size"),
                sum?.optString("browser_download_url"))
            bestAt = at
        }
        return best ?: throw IOException("Tidak ada rilis DroidDeck-Bionic-*-aarch64 di Droid-Deck/DroidDeck-Proton")
    }

    private fun sha512(f: File): String {
        val md = MessageDigest.getInstance("SHA-512")
        f.inputStream().use { s ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun download(url: String, dest: File, total: Long, progress: (Int) -> Unit) {
        val c = open(url)
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} saat mengunduh")
            val size = if (c.contentLengthLong > 0) c.contentLengthLong else total
            var done = 0L
            var last = -1
            c.inputStream.use { i ->
                dest.outputStream().use { o ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        val pct = if (size > 0) (done * 100 / size).toInt().coerceIn(0, 100) else 0
                        if (pct != last) { last = pct; progress(pct) }
                    }
                }
            }
        } finally { c.disconnect() }
    }

    /**
     * tar milik Android ($DATA/bin/tar, bukan tar di kontainer). Percobaan 1: tar langsung (cepat). Percobaan 2: lewat
     * proot --link2symlink bila hardlink ditolak Android. Lingkungan proot sama dengan [Rootfs.runTar]. Galat kedua
     * percobaan digabung supaya penyebab sebenarnya terlihat.
     */
    private fun extract(archive: File, dest: File, xz: Boolean, coreOnly: Boolean) {
        val data = TinyEnv.dataPath
        if (!Rootfs.bootstrapReady()) throw IOException("proot/tar/busybox belum ada di $data/bin; jalankan kontainer sekali dulu")
        val excl = if (coreOnly) CORE_EXCLUDE.joinToString("") { " --exclude='*/$it'" } else ""
        val tar = "$data/bin/tar x${if (xz) "J" else "z"} --delay-directory-restore --preserve-permissions$excl -C ${dest.absolutePath}"
        val attempts = listOf(
            "langsung" to "$tar -f ${archive.absolutePath}",
            "proot" to "$data/bin/proot --link2symlink sh -c \"$tar\" < ${archive.absolutePath}",
        )
        val errors = ArrayList<String>()
        for ((name, cmd) in attempts) {
            dest.deleteTreeSafe(); dest.mkdirs()
            val pb = ProcessBuilder("/system/bin/sh", "-c", cmd).directory(File(data)).redirectErrorStream(true)
            pb.environment().apply {
                put("PATH", "$data/bin:" + (get("PATH") ?: "/system/bin"))
                put("LD_LIBRARY_PATH", "$data/lib")
                put("PROOT_TMP_DIR", "$data/proot_tmp")
                put("PROOT_LOADER", "$data/applib/libproot-loader.so")
                put("PROOT_LOADER_32", "$data/applib/libproot-loader32.so")
            }
            val p = pb.start()
            val out = p.inputStream.bufferedReader().readText()
            val code = p.waitFor()
            if (code == 0) return
            errors += "$name (exit $code): ${out.trim().lines().takeLast(3).joinToString(" | ").take(240)}"
        }
        throw IOException("tar gagal. " + errors.joinToString(" ;; "))
    }

    /** Mengunduh, memverifikasi sha512, dan memasang paket terbaru. Blokir: panggil dari thread latar. Mengembalikan nama paket. */
    fun install(ctx: Context, progress: (String) -> Unit, coreOnly: Boolean = true): String {
        val asset = latestAsset()
        val sumUrl = asset.sumUrl ?: throw IOException("Rilis ${asset.tag} tanpa berkas checksum sha512; dibatalkan")
        val root = root(ctx).apply { mkdirs() }
        val archive = File(root, "download.tmp")
        val staging = File(root, ".staging")
        try {
            progress("Mengunduh ${asset.name}")
            download(asset.url, archive, asset.size) { progress("Mengunduh ${asset.name}: $it%") }
            progress("Memeriksa checksum")
            val expected = Regex("(?i)\\b[0-9a-f]{128}\\b").find(text(sumUrl))?.value
                ?: throw IOException("Berkas checksum tidak berisi sha512")
            if (!sha512(archive).equals(expected, ignoreCase = true)) throw IOException("Checksum tidak cocok; unduhan dibuang")
            progress(if (coreOnly) "Mengekstrak core (beberapa menit)" else "Mengekstrak (beberapa menit)")
            staging.deleteTreeSafe(); staging.mkdirs()
            extract(archive, staging, asset.name.endsWith(".xz"), coreOnly)
            val top = staging.listFiles()?.singleOrNull { it.isDirectory && File(it, CORE_MARK).isFile }
                ?: throw IOException("Isi paket tidak dikenali (tidak ada $CORE_MARK)")
            // jaring pengaman bila tar tidak menghormati --exclude: buang sisanya
            if (coreOnly) CORE_EXCLUDE.forEach { File(top, it).deleteTreeSafe() }
            root.listFiles()?.filter { it.isDirectory && it.name.startsWith("DroidDeck-Bionic") }?.forEach { it.deleteTreeSafe() }
            if (!top.renameTo(File(root, top.name))) throw IOException("Gagal memindahkan paket ke ${root.path}")
            File(root, top.name).setLastModified(System.currentTimeMillis())
            Log.i(TAG, "terpasang ${top.name}")
            return top.name
        } finally {
            archive.delete()
            staging.deleteTreeSafe()
        }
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
    fun hostScript(ctx: Context, appId: String, xpp: Boolean): String? {
        val tool = toolDir(ctx)?.takeIf { Cfg.bionicWine } ?: return null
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
        if (desktop.isEmpty() && prog[0].endsWith(".exe", ignoreCase = true)) {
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
            env += "TINY_BIONIC_EMULATOR" to "fex"
            runCatching { BionicImport.applyFex(ctx, tool, wineDir, bc) }
                .onFailure { Log.w(TAG, "FEX impor", it) }
        }
        // Lapisan VK_LAYER_TINY_features (CMake: libVkLayer_tiny_features.so di nativeLibraryDir); dipasang skrip bila bukan Vortek
        File(ctx.applicationInfo.nativeLibraryDir, "libVkLayer_tiny_features.so").takeIf { it.isFile }
            ?.let { env += "TINY_BIONIC_VKLAYER" to it.absolutePath }
        env += "TINY_BIONIC_RUNTIME" to TinyEnv.runtimeDir().absolutePath
        env += "TINY_BIONIC_EXE" to exe
        if (desktop.isNotEmpty()) env += "TINY_BIONIC_DESKTOP" to desktop
        logPath()?.let { env += "TINY_BIONIC_LOG" to it }
        env += "TINY_BIONIC_GFX" to gfx
        // env shortcut ditambahkan sesudah ini, jadi TINY_BIONIC_FORCESYNC=0/1 di shortcut menimpa pengaturan global
        if (gfx == GFX_WAYLAND) env += "TINY_BIONIC_FORCESYNC" to if (bc.waylandForceSync) "1" else "0"
        // adapter Vulkan Wayland dari Winlator-Ludashi (KGSL poll, forcesync) menggantikan adapter paket DroidDeck
        if (gfx == GFX_WAYLAND) {
            runCatching { WaylandWrapper.icd(ctx) }.onFailure { Log.w(TAG, "wrapper Wayland", it) }.getOrNull()
                ?.let { env += "TINY_BIONIC_WLWRAPPER_ICD" to it.absolutePath }
        }
        env += dxvkEnv(bc) // sebelum env shortcut: DXVK_FRAME_RATE / DXVK_CONFIG di shortcut menimpa
        env += "TINY_BIONIC_AUDIO" to Cfg.defaultAudioPort.toString()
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
        // preset FEX dari setelan bionic (kosong = bawaan skrip); env shortcut di bawah tetap menimpanya
        if (emuDir == null) env += BionicFex.env(bc) // preset FEX_* hanya berlaku bila FEX yang dipakai
        // env shortcut terakhir: menimpa bawaan di atas (mis. TINY_BIONIC_GFX=zink, FEX_*, WINEDEBUG)
        env += envPairs(ShortcutRunner.effectiveEnv(app, s))

        val sb = StringBuilder()
        for ((k, v) in env) sb.append("export ").append(k).append('=').append(q(v)).append('\n')
        sb.append("exec /system/bin/sh ").append(q(script.absolutePath))
        for (a in prog.drop(1)) sb.append(' ').append(q(a))
        return sb.toString()
    }

    /** Mematikan semua proses Wine bionic prefix kita (wineserver melepas diri dari pohon proses peluncur). */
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
