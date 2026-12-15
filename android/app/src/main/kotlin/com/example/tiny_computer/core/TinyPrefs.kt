package com.example.tiny_computer.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Penyimpanan pengaturan. Memakai berkas dan format yang sama dengan plugin shared_preferences
 * Flutter (`FlutterSharedPreferences`, kunci berawalan `flutter.`), sehingga pengaturan dan daftar
 * kontainer dari versi Flutter tetap terbaca setelah pembaruan ke versi Compose.
 */
object TinyPrefs {
    private const val FILE = "FlutterSharedPreferences"
    private const val PFX = "flutter."
    private const val LIST_JSON = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIGxpc3Qu!"
    private const val DOUBLE_PFX = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBEb3VibGUu"

    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        sp = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    fun contains(key: String) = sp.contains(PFX + key)

    fun getBool(key: String, def: Boolean): Boolean =
        runCatching { sp.getBoolean(PFX + key, def) }.getOrDefault(def)

    fun setBool(key: String, value: Boolean) = sp.edit().putBoolean(PFX + key, value).apply()

    fun getInt(key: String, def: Int): Int =
        runCatching { sp.getLong(PFX + key, def.toLong()).toInt() }.getOrDefault(def)

    fun setInt(key: String, value: Int) = sp.edit().putLong(PFX + key, value.toLong()).apply()

    fun getString(key: String, def: String): String =
        runCatching { sp.getString(PFX + key, null) }.getOrNull() ?: def

    fun setString(key: String, value: String) = sp.edit().putString(PFX + key, value).apply()

    /** Menghapus semua kunci berawalan [prefix] (tanpa awalan internal "flutter."). */
    fun removeKeys(prefix: String) {
        val e = sp.edit()
        sp.all.keys.filter { it.startsWith(PFX + prefix) }.forEach { e.remove(it) }
        e.apply()
    }

    fun getDouble(key: String, def: Double): Double {
        val raw = runCatching { sp.getString(PFX + key, null) }.getOrNull() ?: return def
        return raw.removePrefix(DOUBLE_PFX).toDoubleOrNull() ?: def
    }

    fun setDouble(key: String, value: Double) =
        sp.edit().putString(PFX + key, DOUBLE_PFX + value.toString()).apply()

    fun getStringList(key: String): List<String>? {
        val raw = runCatching { sp.getString(PFX + key, null) }.getOrNull() ?: return null
        if (!raw.startsWith(LIST_JSON)) return null
        return runCatching {
            val arr = JSONArray(raw.removePrefix(LIST_JSON))
            List(arr.length()) { arr.getString(it) }
        }.getOrNull()
    }

    fun setStringList(key: String, value: List<String>) {
        val arr = JSONArray()
        value.forEach { arr.put(it) }
        sp.edit().putString(PFX + key, LIST_JSON + arr.toString()).apply()
    }
}

/** Kunci dan nilai bawaan yang sama dengan `Util.getGlobal` di workflow.dart. */
object Cfg {
    const val DISPLAY_XWAYLAND = "xwayland"
    const val DISPLAY_WAYLAND = "wayland"
    const val DISPLAY_XPP = "xpp"
    /** X server Termux:X11 (libXlorie.so dibundel di APK, tanpa aplikasi Termux:X11). */
    const val DISPLAY_TERMUX = "termuxx11"
    var defaultContainer: Int
        get() = TinyPrefs.getInt("defaultContainer", 0)
        set(v) = TinyPrefs.setInt("defaultContainer", v)
    var defaultAudioPort: Int
        get() = TinyPrefs.getInt("defaultAudioPort", 4718)
        set(v) = TinyPrefs.setInt("defaultAudioPort", v)
    /** Audio native langsung ke Android (AAudio) lewat plugin ALSA di guest; mematikan pulseaudio untuk output. */
    var directAudio: Boolean
        get() = TinyPrefs.getBool("directAudio", true)
        set(v) = TinyPrefs.setBool("directAudio", v)
    /** Paksa SDL (PPSSPP, dll.) dan Wine memakai ALSA langsung, bukan pulse. Bila gagal di guest, matikan: pulse tetap jalan lewat jembatan. */
    var directAudioPreferAlsa: Boolean
        get() = TinyPrefs.getBool("directAudioPreferAlsa", false)
        set(v) = TinyPrefs.setBool("directAudioPreferAlsa", v)
    /** Buffer awal stream AAudio (ms). Naik otomatis bila terjadi xrun (maks 150 ms). */
    var directAudioBufferMs: Int
        get() = TinyPrefs.getInt("directAudioBufferMs", 40)
        set(v) = TinyPrefs.setInt("directAudioBufferMs", v.coerceIn(10, 200))
    /** Kunci lama `autoLaunchVnc`. Tidak dipakai lagi: desktop hanya dibuka lewat tombol Open desktop. */
    var autoLaunchGui: Boolean
        get() = TinyPrefs.getBool("autoLaunchVnc", true)
        set(v) = TinyPrefs.setBool("autoLaunchVnc", v)
    var isTerminalWriteEnabled: Boolean
        get() = TinyPrefs.getBool("isTerminalWriteEnabled", false)
        set(v) = TinyPrefs.setBool("isTerminalWriteEnabled", v)
    var isTerminalCommandsEnabled: Boolean
        get() = TinyPrefs.getBool("isTerminalCommandsEnabled", false)
        set(v) = TinyPrefs.setBool("isTerminalCommandsEnabled", v)
    var termMaxLines: Int
        get() = TinyPrefs.getInt("termMaxLines", 4095)
        set(v) = TinyPrefs.setInt("termMaxLines", v)
    var termFontScale: Double
        get() = TinyPrefs.getDouble("termFontScale", 1.0)
        set(v) = TinyPrefs.setDouble("termFontScale", v)
    var isStickyKey: Boolean
        get() = TinyPrefs.getBool("isStickyKey", true)
        set(v) = TinyPrefs.setBool("isStickyKey", v)
    var reinstallBootstrap: Boolean
        get() = TinyPrefs.getBool("reinstallBootstrap", false)
        set(v) = TinyPrefs.setBool("reinstallBootstrap", v)
    var getifaddrsBridge: Boolean
        get() = TinyPrefs.getBool("getifaddrsBridge", false)
        set(v) = TinyPrefs.setBool("getifaddrsBridge", v)
    var virgl: Boolean
        get() = TinyPrefs.getBool("virgl", false)
        set(v) = TinyPrefs.setBool("virgl", v)
    var turnip: Boolean
        get() = TinyPrefs.getBool("turnip", false)
        set(v) = TinyPrefs.setBool("turnip", v)
    /** Vortek (Winlator): Vulkan guest diteruskan ke renderer di proses aplikasi. Hanya bermakna dengan Display server X++. */
    var vortek: Boolean
        get() = TinyPrefs.getBool("vortek", false)
        set(v) = TinyPrefs.setBool("vortek", v)
    /** Gladio (Winlator): OpenGL guest dijalankan renderer di proses aplikasi. Hanya bermakna dengan Display server X++. */
    var gladio: Boolean
        get() = TinyPrefs.getBool("gladio", false)
        set(v) = TinyPrefs.setBool("gladio", v)
    /**
     * Vortek / Gladio benar-benar dipakai hanya bila sakelarnya menyala DAN Display server = X++. Di Xwayland/Wayland
     * keduanya disembunyikan di Pengaturan; tanpa penjagaan ini sakelar yang tertinggal menyala (mis. setelah pindah
     * dari X++) tetap memasang ICD/libGL Vortek-Gladio ke guest yang tidak punya jembatannya (layar hitam).
     */
    val vortekActive: Boolean get() = vortek

    /** Vortek melaporkan multiViewport tersedia (DXVK bawaan mewajibkannya). Matikan bila build DXVK sudah menjadikannya opsional. */
    var vortekSpoofMultiViewport: Boolean
        get() = TinyPrefs.getBool("vortekSpoofMultiViewport", true)
        set(v) = TinyPrefs.setBool("vortekSpoofMultiViewport", v)
    val gladioActive: Boolean get() = gladio && desktopXpp
    /**
     * Driver OpenGL guest saat GPU (Turnip) menyala, seperti pilihan driver grafis Winlator-Ludashi:
     * "zink" (bawaan; OpenGL di atas Vulkan/Turnip) atau "freedreno" (Gallium freedreno + KGSL langsung, tanpa Vulkan).
     * Tidak berkaitan dengan [gladio].
     */
    var glDriver: String
        get() = TinyPrefs.getString("glDriver", "zink")
        set(v) = TinyPrefs.setString("glDriver", v)
    /** Versi paket Freedreno OpenGL (id di files/freedreno_gl) yang dipakai saat [glDriver] = "freedreno"; kosong = paket pertama yang terpasang. */
    var freedrenoGl: String
        get() = TinyPrefs.getString("freedrenoGl", "")
        set(v) = TinyPrefs.setString("freedrenoGl", v)
    /**
     * Pakai Zink custom (extra/zink-dri3, DRI3) sebagai pengganti Zink rootfs bila ada paket terpasang. Bawaan menyala; bila
     * mati atau tidak ada paket, guest memakai Zink bawaan rootfs (fallback). Hanya bermakna saat [glDriver] = "zink".
     */
    var zinkDri3: Boolean
        get() = TinyPrefs.getBool("zinkDri3", true)
        set(v) = TinyPrefs.setBool("zinkDri3", v)
    /**
     * Ekstensi WSI Mesa untuk Vulkan/DXVK di Turnip kontainer: VK_KHR_present_id, VK_KHR_present_wait,
     * VK_EXT_swapchain_maintenance1, VK_EXT_hdr_metadata. Bawaan menyala (terbukti jalan di Adreno 610). Mati = lapisan
     * VK_LAYER_TINY_features menyembunyikannya lewat TINY_VK_HIDE_EXTENSIONS; tidak berlaku untuk Vortek (ICD-nya diganti).
     */
    var vkWsiExt: Boolean
        get() = TinyPrefs.getBool("vkWsiExt", true)
        set(v) = TinyPrefs.setBool("vkWsiExt", v)
    /** Versi paket Zink custom (id di files/zink_dri3); kosong = paket pertama yang terpasang. */
    var zinkDri3Id: String
        get() = TinyPrefs.getString("zinkDri3Id", "")
        set(v) = TinyPrefs.setString("zinkDri3Id", v)
    /** Program Windows (.exe) dijalankan di Wine bionic (paket DroidDeck-Bionic) tanpa proot, bila paketnya terpasang. */
    var bionicWine: Boolean
        get() = TinyPrefs.getBool("bionicWine", true)
        set(v) = TinyPrefs.setBool("bionicWine", v)
    /** Jalur grafis Wine bionic: wayland (bawaan) | zink | vortek. Lihat [BionicWine]. */
    var bionicGfx: String
        get() = TinyPrefs.getString("bionicGfx", "wayland")
        set(v) = TinyPrefs.setString("bionicGfx", v)
    /** Nama Proton .wcp impor untuk bionic; kosong = bawaan DroidDeck. */
    var bionicWineImport: String
        get() = TinyPrefs.getString("bionicWineImport", "")
        set(v) = TinyPrefs.setString("bionicWineImport", v)
    /** Nama FEXCore .wcp impor untuk bionic; kosong = bawaan. */
    var bionicFexImport: String
        get() = TinyPrefs.getString("bionicFexImport", "")
        set(v) = TinyPrefs.setString("bionicFexImport", v)
    /** Nama DXVK .wcp impor untuk bionic; kosong = bawaan. */
    var bionicDxvkImport: String
        get() = TinyPrefs.getString("bionicDxvkImport", "")
        set(v) = TinyPrefs.setString("bionicDxvkImport", v)
    /** Nama VKD3D .wcp impor untuk bionic; kosong = bawaan. */
    var bionicVkd3dImport: String
        get() = TinyPrefs.getString("bionicVkd3dImport", "")
        set(v) = TinyPrefs.setString("bionicVkd3dImport", v)
    /** Preset FEX bionic: "" = bawaan DroidDeck, stability, compat, performance, custom. */
    var bionicFexPreset: String
        get() = TinyPrefs.getString("bionicFexPreset", "")
        set(v) = TinyPrefs.setString("bionicFexPreset", v)
    /** Opsi FEX untuk preset kustom, format "tso=1,vtso=0,...,max=500". */
    var bionicFexCustom: String
        get() = TinyPrefs.getString("bionicFexCustom", "")
        set(v) = TinyPrefs.setString("bionicFexCustom", v)
    /** Id Turnip Android (adrenotools) khusus Wine bionic; kosong = ikut pilihan shortcut/global. */
    var bionicTurnip: String
        get() = TinyPrefs.getString("bionicTurnip", "")
        set(v) = TinyPrefs.setString("bionicTurnip", v)
    /** Nama paket emulator x86 alternatif (.wcp Cross86) untuk bionic; kosong = FEX. */
    var bionicCross86Import: String
        get() = TinyPrefs.getString("bionicCross86Import", "")
        set(v) = TinyPrefs.setString("bionicCross86Import", v)
    /** Wine bionic Wayland langsung: MESA_VK_WSI_DEBUG=forcesync (WSI menunggu GPU selesai sebelum frame diserahkan). */
    var bionicWaylandForceSync: Boolean
        get() = TinyPrefs.getBool("bionicWaylandForceSync", true)
        set(v) = TinyPrefs.setBool("bionicWaylandForceSync", v)
    /** Wine bionic Wayland langsung: sembunyikan window explorer.exe (desktop virtual, wallpaper, taskbar) agar game jadi satu-satunya window. */
    var bionicHideShell: Boolean
        get() = TinyPrefs.getBool("bionicHideShell", true)
        set(v) = TinyPrefs.setBool("bionicHideShell", v)
    /** Compositor Wayland: Sync Present (tanpa frame ring; setiap scene menunggu GPU, seperti sebelum ring). Bawaan mati = frame ring. */
    var bionicWaylandSyncPresent: Boolean
        get() = TinyPrefs.getBool("bionicWaylandSyncPresent", false)
        set(v) = TinyPrefs.setBool("bionicWaylandSyncPresent", v)
    /** Batas FPS DXVK (DXVK_FRAME_RATE + dxgi/d3d9.maxFrameRate); 0 = tanpa batas. */
    var bionicDxvkFps: Int
        get() = TinyPrefs.getInt("bionicDxvkFps", 0)
        set(v) = TinyPrefs.setInt("bionicDxvkFps", v)
    /** DXVK dxgi.maxFrameLatency = 1 (antrean frame terpendek, input lebih responsif). */
    var bionicDxvkLatency1: Boolean
        get() = TinyPrefs.getBool("bionicDxvkLatency1", false)
        set(v) = TinyPrefs.setBool("bionicDxvkLatency1", v)
    /** DXVK_ASYNC=1 (hanya berpengaruh pada build DXVK async/gplasync). */
    var bionicDxvkAsync: Boolean
        get() = TinyPrefs.getBool("bionicDxvkAsync", false)
        set(v) = TinyPrefs.setBool("bionicDxvkAsync", v)
    /** DXVK_GPLASYNCCACHE=1 (cache pipeline gplasync). */
    var bionicDxvkAsyncCache: Boolean
        get() = TinyPrefs.getBool("bionicDxvkAsyncCache", false)
        set(v) = TinyPrefs.setBool("bionicDxvkAsyncCache", v)
    /** Wine bionic Wayland langsung: buffer gralloc game dipasang langsung di display layer (tanpa salinan compositor). */
    var bionicWaylandZeroCopy: Boolean
        get() = TinyPrefs.getBool("bionicWaylandZeroCopy", true)
        set(v) = TinyPrefs.setBool("bionicWaylandZeroCopy", v)
    /** Driver Android (adrenotools) khusus renderer Vortek; kosong = driver sistem (libvulkan.so), bawaan Winlator. Terpisah dari [androidDriver] compositor. */
    var vortekDriver: String
        get() = TinyPrefs.getString("vortekDriver", "")
        set(v) = TinyPrefs.setString("vortekDriver", v)
    /** Pengaturan renderer Vortek (dialog konfigurasi Vortek Winlator); nilai bawaan sama dengan Winlator. */
    var vortekVkVersion: String
        get() = TinyPrefs.getString("vortekVkVersion", "1.3")
        set(v) = TinyPrefs.setString("vortekVkVersion", v)
    /** 0 immediate, 1 mailbox, 2 fifo. */
    var vortekPresentMode: Int
        get() = TinyPrefs.getInt("vortekPresentMode", 1)
        set(v) = TinyPrefs.setInt("vortekPresentMode", v)
    /** Batas frame rate (0 = tanpa batas). */
    var vortekFramerate: Int
        get() = TinyPrefs.getInt("vortekFramerate", 0)
        set(v) = TinyPrefs.setInt("vortekFramerate", v)
    /** Batas memori perangkat Vulkan dalam MB (0 = tanpa batas). */
    var vortekMaxMemory: Int
        get() = TinyPrefs.getInt("vortekMaxMemory", 0)
        set(v) = TinyPrefs.setInt("vortekMaxMemory", v)
    /** 0 auto, 1 Opaque FD, 2 DMA Buffer, 3 Native Hardware Buffer. */
    var vortekMemType: Int
        get() = TinyPrefs.getInt("vortekMemType", 0)
        set(v) = TinyPrefs.setInt("vortekMemType", v)
    /** Ekstensi device Vulkan yang diekspos Vortek: "all" atau nama dipisah koma. */
    var vortekExtensions: String
        get() = TinyPrefs.getString("vortekExtensions", "all")
        set(v) = TinyPrefs.setString("vortekExtensions", v)
    /** Ukuran cache image dalam MB. */
    var vortekImageCache: Int
        get() = TinyPrefs.getInt("vortekImageCache", 256)
        set(v) = TinyPrefs.setInt("vortekImageCache", v)
    var dri3: Boolean
        get() = TinyPrefs.getBool("dri3", false)
        set(v) = TinyPrefs.setBool("dri3", v)
    /**
     * Mode WSI SW untuk Wine/DXVK di Xwayland/Wayland (seperti `waylandWsiSw` Winlator): presentasi Vulkan lewat jalur
     * software (xcb_put_image, MESA_VK_WSI_DEBUG=sw) walau DRI3 menyala, karena present Vulkan via DRI3 macet pada game Wine.
     * Bawaan menyala; mematikannya mengembalikan aturan lama (WSI SW hanya bila DRI3 mati atau di X++).
     */
    var waylandWsiSw: Boolean
        get() = TinyPrefs.getBool("waylandWsiSw", true)
        set(v) = TinyPrefs.setBool("waylandWsiSw", v)
    /** DRM palsu (extra/fakedrm/libfakedrm.so) supaya glamor Xwayland punya render node. Eksperimental; butuh DRI3 + Turnip. */
    var fakeDrm: Boolean
        get() = TinyPrefs.getBool("fakeDrm", false)
        set(v) = TinyPrefs.setBool("fakeDrm", v)
    /** Desktop (Open desktop): aplikasi SDL/Vulkan memakai WSI Wayland ke compositor (Xwayland tanpa DRI3 gagal di Turnip). */
    var desktopWayland: Boolean
        get() = TinyPrefs.getBool("desktopWayland", true)
        set(v) = TinyPrefs.setBool("desktopWayland", v)
    /**
     * Display server untuk Open desktop: [DISPLAY_XWAYLAND] (Xwayland di atas compositor Wayland), [DISPLAY_WAYLAND]
     * (Xwayland + aplikasi SDL/Vulkan langsung ke compositor, = [desktopWayland]) atau [DISPLAY_XPP] (X++ native X server dari
     * Winlator Ludashi, tanpa Xwayland dan tanpa compositor Wayland). Tanpa nilai tersimpan, pilihan mengikuti [desktopWayland]
     * supaya pengaturan lama tetap berlaku. Memilih Xwayland/Wayland juga menulis [desktopWayland] (dibaca ShortcutRunner).
     */
    var displayServer: String
        get() = TinyPrefs.getString("displayServer", if (desktopWayland) DISPLAY_WAYLAND else DISPLAY_XWAYLAND)
            .let { if (it == DISPLAY_XPP || it == DISPLAY_TERMUX || it == DISPLAY_WAYLAND || it == DISPLAY_XWAYLAND) it else DISPLAY_XWAYLAND }
        set(v) {
            TinyPrefs.setString("displayServer", v)
            if (v != DISPLAY_XPP && v != DISPLAY_TERMUX) desktopWayland = v == DISPLAY_WAYLAND
        }
    /** True bila desktop memakai X++ (lihat [displayServer]). */
    val desktopXpp: Boolean get() = displayServer == DISPLAY_XPP
    /** True bila desktop memakai X server Termux:X11 (lihat [displayServer]); hanya untuk Open desktop. */
    val desktopTermux: Boolean get() = displayServer == DISPLAY_TERMUX
    /**
     * Mode tampilan X++ (sama dengan daftar renderer Winlator Ludashi): [XPP_VULKAN] = Vulkan (swapchain Vulkan),
     * [XPP_EGL] = EGL (GLES, semua perangkat), [XPP_DISPLAYX] = DisplayX (ASurfaceControl, Android 10+),
     * [XPP_OLD_DISPLAY] = Old Display. Seperti di Winlator, Old Display pada X++ memakai backend EGL native
     * dengan tampilan bawaan Fit. Berlaku saat server X++ dibuat.
     */
    const val XPP_VULKAN = 0
    const val XPP_EGL = 1
    const val XPP_DISPLAYX = 2
    const val XPP_OLD_DISPLAY = 3
    var xppBackend: Int
        get() = TinyPrefs.getInt("xppBackend", XPP_EGL).let { if (it in XPP_VULKAN..XPP_OLD_DISPLAY) it else XPP_EGL }
        set(v) = TinyPrefs.setInt("xppBackend", if (v in XPP_VULKAN..XPP_OLD_DISPLAY) v else XPP_EGL)
    /**
     * DisplayX+ (jalur "bypass X11" milik Winlator Ludashi 5.0): pada backend DisplayX, server X++ ikut membuka soket abstrak
     * `displayx` (SOCK_SEQPACKET). Klien Vulkan yang memuat lapisan VK_LAYER_DISPLAYX_display_x mengirim AHardwareBuffer swapchain
     * langsung ke renderer lewat soket itu, tanpa DRI3/Present/PutImage X11. Hanya berlaku bila [xppBackend] = [XPP_DISPLAYX].
     * Bawaan mati; tanpa lapisan di sisi guest tidak ada klien yang tersambung, jadi X11 biasa tetap dipakai.
     */
    var xppDisplayXPlus: Boolean
        get() = TinyPrefs.getBool("xppDisplayXPlus", false)
        set(v) = TinyPrefs.setBool("xppDisplayXPlus", v)

    /**
     * Format warna swapchain Vulkan di semua mode X++ (seperti "Surface format" Winlator): [SURFACE_RGBA] atau [SURFACE_BGRA].
     * Dikirim ke lapisan guest sebagai DISPLAYX_SURFACE_FORMAT (rgba8 / bgra8) dan menentukan urutan format yang diiklankan
     * ke aplikasi Vulkan. [SURFACE_AUTO] (bawaan) tidak mengubah apa pun: DisplayX+ menawarkan RGBA seperti sebelumnya dan
     * mode lain memakai urutan native WSI X11 (BGRA).
     */
    const val SURFACE_RGBA = 0
    const val SURFACE_BGRA = 1
    const val SURFACE_AUTO = 2
    var xppSurfaceFormat: Int
        get() = TinyPrefs.getInt("xppSurfaceFormat", SURFACE_AUTO).let { if (it == SURFACE_RGBA || it == SURFACE_BGRA) it else SURFACE_AUTO }
        set(v) = TinyPrefs.setInt("xppSurfaceFormat", if (v == SURFACE_RGBA || v == SURFACE_BGRA) v else SURFACE_AUTO)
    /**
     * Compositor xfwm4 (blur/transparansi) dibiarkan menyala sesuai setelan XFCE saat Open desktop dimulai. Bawaan mati:
     * compositing dimatikan di awal sesi. Apa pun pilihannya, vblank_mode xfwm4 dipaksa off (lihat assets/tiny/xsession.sh):
     * jalur vblank-lah yang membuat layar hitam di Xwayland tanpa DRM.
     */
    var xfceCompositor: Boolean
        get() = TinyPrefs.getBool("xfceCompositor", false)
        set(v) = TinyPrefs.setBool("xfceCompositor", v)
    /**
     * Shortcut membuka DESKTOP LENGKAP (xfwm4 + panel + wallpaper XFCE, lewat Xsession yang sama dengan Open desktop) tetapi
     * hanya menjalankan aplikasi yang dipilih, bukan satu jendela di atas layar hitam. Bawaan aktif. Mati = perilaku lama
     * (hanya server X + window manager ringan). Berlaku untuk sesi Shortcut berikutnya.
     */
    var shortcutDesktop: Boolean
        get() = TinyPrefs.getBool("shortcutDesktop", true)
        set(v) = TinyPrefs.setBool("shortcutDesktop", v)

    /**
     * Aplikasi Qt di server X++ memakai EGL (QT_XCB_GL_INTEGRATION=xcb_egl) dan Vulkan (QSG_RHI_BACKEND=vulkan) alih-alih GLX.
     * X++ tidak punya DRI3, dan jalur GLX + Zink + Kopper membuat jendela Qt Quick tetap hitam (Audacity 4: tidak ada satu pun
     * frame yang sampai ke server). EGL dan Vulkan langsung ke Turnip terbukti tampil normal tanpa lag. Hanya berlaku bila
     * Turnip (GPU) aktif; variabel buatan pengguna di env Shortcut tetap menimpa. Bawaan aktif.
     */
    var xppQtGpu: Boolean
        get() = TinyPrefs.getBool("xppQtGpu", true)
        set(v) = TinyPrefs.setBool("xppQtGpu", v)
    /** Catat peluncuran aplikasi/.exe (Shortcut + Open desktop) ke Download/Wayland-logs, satu berkas per sesi proot. */
    var launchLog: Boolean
        get() = TinyPrefs.getBool("launchLog", false)
        set(v) = TinyPrefs.setBool("launchLog", v)
    var wakelock: Boolean
        get() = TinyPrefs.getBool("wakelock", false)
        set(v) = TinyPrefs.setBool("wakelock", v)
    var isHidpiEnabled: Boolean
        get() = TinyPrefs.getBool("isHidpiEnabled", false)
        set(v) = TinyPrefs.setBool("isHidpiEnabled", v)
    var isJpEnabled: Boolean
        get() = TinyPrefs.getBool("isJpEnabled", false)
        set(v) = TinyPrefs.setBool("isJpEnabled", v)
    var defaultVirglCommand: String
        get() = TinyPrefs.getString("defaultVirglCommand", "--use-egl-surfaceless --use-gles --socket-path=\$CONTAINER_DIR/tmp/.virgl_test")
        set(v) = TinyPrefs.setString("defaultVirglCommand", v)
    var defaultVirglOpt: String
        get() = TinyPrefs.getString("defaultVirglOpt", "GALLIUM_DRIVER=virpipe")
        set(v) = TinyPrefs.setString("defaultVirglOpt", v)
    var defaultTurnipOpt: String
        get() = TinyPrefs.getString(
            "defaultTurnipOpt",
            "MESA_LOADER_DRIVER_OVERRIDE=zink VK_ICD_FILENAMES=/home/tiny/.local/share/tiny/extra/freedreno_icd.aarch64.json TU_DEBUG=noconform",
        )
        set(v) = TinyPrefs.setString("defaultTurnipOpt", v)
    var defaultHidpiOpt: String
        get() = TinyPrefs.getString("defaultHidpiOpt", "GDK_SCALE=2 QT_FONT_DPI=192")
        set(v) = TinyPrefs.setString("defaultHidpiOpt", v)

    // ---- Baru: layar (compositor DroidDeck) ----
    /** 0 = otomatis (75% layar, seperti pengaturan awal Tiny Computer). */
    var displayWidth: Int
        get() = TinyPrefs.getInt("displayWidth", 0)
        set(v) = TinyPrefs.setInt("displayWidth", v)
    var displayHeight: Int
        get() = TinyPrefs.getInt("displayHeight", 0)
        set(v) = TinyPrefs.setInt("displayHeight", v)
    /** 0 = ikuti refresh rate panel. */
    var fpsLimit: Int
        get() = TinyPrefs.getInt("fpsLimit", 0)
        set(v) = TinyPrefs.setInt("fpsLimit", v)
    /** Present mode swapchain layar compositor: 0 auto (FIFO), 1 FIFO, 2 FIFO relaxed, 3 Mailbox, 4 Immediate. */
    var presentMode: Int
        get() = TinyPrefs.getInt("presentMode", 0)
        set(v) = TinyPrefs.setInt("presentMode", v)
    /**
     * Mode tampilan layar (menu sesi > Effects), berlaku untuk Xwayland, Wayland, dan X++: [FIT_FIT] letterbox rasio asli,
     * [FIT_STRETCH] memenuhi layar, [FIT_SOFT] Stretch dengan pelebaran horizontal non-linear (Soft Stretch Winlator Ludashi).
     */
    const val FIT_FIT = 0
    const val FIT_STRETCH = 1
    const val FIT_SOFT = 2
    var displayFit: Int
        get() = TinyPrefs.getInt("displayFit", FIT_FIT).coerceIn(FIT_FIT, FIT_SOFT)
        set(v) = TinyPrefs.setInt("displayFit", v.coerceIn(FIT_FIT, FIT_SOFT))
    /** Jumlah buffer swapchain layar: 0 otomatis, 2 double, 3 triple, 4 quad buffering. */
    var swapBuffers: Int
        get() = TinyPrefs.getInt("swapBuffers", 0)
        set(v) = TinyPrefs.setInt("swapBuffers", v)
    /** Shader ReShade FX (.fx, jalur relatif terhadap folder Shaders) yang aktif di compositor; kosong = mati. */
    var reshadeShader: String
        get() = TinyPrefs.getString("reshadeShader", "")
        set(v) = TinyPrefs.setString("reshadeShader", v)
    /** Kosong = pilih otomatis menurut GPU; selain itu id driver di files/graphics_driver. */
    var androidDriver: String
        get() = TinyPrefs.getString("androidDriver", "")
        set(v) = TinyPrefs.setString("androidDriver", v)
    /** Id driver Vulkan Linux (glibc) hasil impor yang dipakai di dalam kontainer; kosong = bawaan/otomatis. */
    var linuxDriver: String
        get() = TinyPrefs.getString("linuxDriver", "")
        set(v) = TinyPrefs.setString("linuxDriver", v)
    /** 0 None 1 Linear 2 Nearest 3 SGSR 4 FSR 5 FSR Fit 6 Sharpen 7 NIS 8 SGSR HQ */
    var upscaler: Int
        get() = TinyPrefs.getInt("upscaler", 1)
        set(v) = TinyPrefs.setInt("upscaler", v)

    // ---- Efek layar compositor dan HDR (lihat display/ScreenFx) ----
    /** HDR10 sungguhan: gerbang HDR compositor. Berlaku saat compositor dinyalakan. */
    /** Batas memori Vulkan milik compositor (MiB); 0 = tanpa batas. Berlaku langsung. */
    var compositorMemMb: Int
        get() = TinyPrefs.getInt("compositorMemMb", 0)
        set(v) = TinyPrefs.setInt("compositorMemMb", v)
    /** Batas memori Vulkan per aplikasi guest (MiB); 0 = tanpa batas. Berlaku saat kontainer/Shortcut dijalankan berikutnya. */
    var vulkanMemMb: Int
        get() = TinyPrefs.getInt("vulkanMemMb", 0)
        set(v) = TinyPrefs.setInt("vulkanMemMb", v)
    var hdrOutput: Boolean
        get() = TinyPrefs.getBool("hdrOutput", false)
        set(v) = TinyPrefs.setBool("hdrOutput", v)
    /** Tingkat putih SDR (nit) saat compositor menyusun gambar HDR; 203 = BT.2408. */
    var hdrSdrWhite: Int
        get() = TinyPrefs.getInt("hdrSdrWhite", 203)
        set(v) = TinyPrefs.setInt("hdrSdrWhite", v)
    /** Efek "HDR" laci DroidDeck: filter bloom/kontras pada keluaran SDR (bukan HDR sungguhan). */
    var hdrEffect: Boolean
        get() = TinyPrefs.getBool("hdrEffect", false)
        set(v) = TinyPrefs.setBool("hdrEffect", v)
    /** Ketajaman upscaler 0..100; kunci tidak ada = bawaan compositor. */
    var upscaleSharpness: Int
        get() = TinyPrefs.getInt("upscaleSharpness", 50)
        set(v) = TinyPrefs.setInt("upscaleSharpness", v)
    var casOn: Boolean
        get() = TinyPrefs.getBool("casOn", false)
        set(v) = TinyPrefs.setBool("casOn", v)
    var casLevel: Int
        get() = TinyPrefs.getInt("casLevel", 50)
        set(v) = TinyPrefs.setInt("casLevel", v)
    var debandOn: Boolean
        get() = TinyPrefs.getBool("debandOn", false)
        set(v) = TinyPrefs.setBool("debandOn", v)
    var debandLevel: Int
        get() = TinyPrefs.getInt("debandLevel", 100)
        set(v) = TinyPrefs.setInt("debandLevel", v)
    /** -100..100 (0 = netral). */
    var fxBrightness: Int
        get() = TinyPrefs.getInt("fxBrightness", 0)
        set(v) = TinyPrefs.setInt("fxBrightness", v)
    /** -100..100 (0 = netral). */
    var fxContrast: Int
        get() = TinyPrefs.getInt("fxContrast", 0)
        set(v) = TinyPrefs.setInt("fxContrast", v)
    /** Gamma x100: 50..300 (100 = netral). */
    var fxGamma: Int
        get() = TinyPrefs.getInt("fxGamma", 100)
        set(v) = TinyPrefs.setInt("fxGamma", v)
    /** Saturasi persen 0..200 (100 = netral). */
    var fxSaturation: Int
        get() = TinyPrefs.getInt("fxSaturation", 100)
        set(v) = TinyPrefs.setInt("fxSaturation", v)
    var fxFxaa: Boolean
        get() = TinyPrefs.getBool("fxFxaa", false)
        set(v) = TinyPrefs.setBool("fxFxaa", v)

    /** Id palet: graphite (bawaan), paper, blue, electric. Sama dengan pilihan tema DroidDeck. */
    var theme: String
        get() = TinyPrefs.getString("theme", "graphite")
        set(v) = TinyPrefs.setString("theme", v)

    // ---- Baru: controller ----
    /** "xbox360" (evdev) atau "deck" (hidraw Steam Deck + evdev). */
    var padIdentity: String
        get() = TinyPrefs.getString("padIdentity", "xbox360")
        set(v) = TinyPrefs.setString("padIdentity", v)
    var padOverlay: Boolean
        get() = TinyPrefs.getBool("padOverlay", false)
        set(v) = TinyPrefs.setBool("padOverlay", v)
    /**
     * Mode touchpad (kursor digerakkan relatif) untuk layar desktop/aplikasi; bawaan aktif, false = sentuh langsung.
     * Kunci diganti ke "touchpadModeV2" supaya nilai false lama dari versi sebelumnya tidak menahan mode ini mati:
     * semua pengguna mulai dengan touchpad aktif, lalu pilihan baru disimpan seperti biasa.
     */
    var touchpadMode: Boolean
        get() = TinyPrefs.getBool("touchpadModeV2", true)
        set(v) = TinyPrefs.setBool("touchpadModeV2", v)
    var touchpadSpeed: Double
        get() = TinyPrefs.getDouble("touchpadSpeed", 1.6)
        set(v) = TinyPrefs.setDouble("touchpadSpeed", v)
    /** Kecepatan gulir dua jari dan arahnya (true = isi mengikuti jari, seperti ponsel). */
    var touchpadScroll: Double
        get() = TinyPrefs.getDouble("touchpadScroll", 1.0)
        set(v) = TinyPrefs.setDouble("touchpadScroll", v)
    var touchpadNatural: Boolean
        get() = TinyPrefs.getBool("touchpadNatural", true)
        set(v) = TinyPrefs.setBool("touchpadNatural", v)
    /** Gambar kursor bawaan rootfs (dari wl_pointer.set_cursor) di atas layar. */
    var showCursor: Boolean
        get() = TinyPrefs.getBool("showCursor", true)
        set(v) = TinyPrefs.setBool("showCursor", v)
    var cursorScale: Double
        get() = TinyPrefs.getDouble("cursorScale", 1.0)
        set(v) = TinyPrefs.setDouble("cursorScale", v)
    var padOverlayOpacity: Double
        get() = TinyPrefs.getDouble("padOverlayOpacity", 0.65)
        set(v) = TinyPrefs.setDouble("padOverlayOpacity", v)
    var padOverlayScale: Double
        get() = TinyPrefs.getDouble("padOverlayScale", 1.0)
        set(v) = TinyPrefs.setDouble("padOverlayScale", v)
    var padHaptics: Boolean
        get() = TinyPrefs.getBool("padHaptics", true)
        set(v) = TinyPrefs.setBool("padHaptics", v)
    var padDeckPads: Boolean
        get() = TinyPrefs.getBool("padDeckPads", true)
        set(v) = TinyPrefs.setBool("padDeckPads", v)

    /** Desktop pernah dibuka sekali (Xwayland + sesi X11 dinyalakan); syarat ikon tampil di menu Shortcut. */
    var desktopOpenedOnce: Boolean
        get() = TinyPrefs.getBool("desktopOpenedOnce", false)
        set(v) = TinyPrefs.setBool("desktopOpenedOnce", v)

    /** Layar awal (info pemasangan + izin) sudah dilewati; tidak ditampilkan lagi. */
    var onboardingDone: Boolean
        get() = TinyPrefs.getBool("onboardingDone", false)
        set(v) = TinyPrefs.setBool("onboardingDone", v)
}

/** Satu kontainer di `containersInfo` (JSON): name, boot, vnc, vncUrl, vncUri, commands. */
object Containers {
    fun list(): List<String> = TinyPrefs.getStringList("containersInfo") ?: emptyList()

    fun count() = list().size

    // Sebelum sistem terpasang daftar masih kosong; Beranda/Pengaturan membacanya, jadi jangan melempar.
    fun json(index: Int): JSONObject =
        list().getOrNull(index)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    fun name(index: Int): String = json(index).optString("name", "Debian Trixie")

    /** True untuk sistem hasil import yang bukan rootfs Tiny (root, tanpa desktop Tiny): hanya terminal. */
    fun isGeneric(index: Int): Boolean = json(index).optBoolean("generic", false)

    fun boot(index: Int, defaultBoot: String): String =
        json(index).optString("boot", "").ifEmpty { defaultBoot }

    fun commands(index: Int, fallback: JSONArray): JSONArray =
        json(index).optJSONArray("commands") ?: fallback

    fun put(index: Int, key: String, value: Any) {
        val all = list().toMutableList()
        if (index !in all.indices) return
        val obj = JSONObject(all[index])
        obj.put(key, value)
        all[index] = obj.toString()
        TinyPrefs.setStringList("containersInfo", all)
    }

    fun replaceAll(items: List<String>) = TinyPrefs.setStringList("containersInfo", items)
}
