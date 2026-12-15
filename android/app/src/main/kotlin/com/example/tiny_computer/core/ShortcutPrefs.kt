package com.example.tiny_computer.core

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

/**
 * Pengaturan per aplikasi di menu Shortcut (tekan lama pada ikon). Disimpan di berkas
 * SharedPreferences tersendiri, TERPISAH dari [TinyPrefs]/[Cfg]: tidak ada yang mengubah pengaturan
 * desktop utama, dan pengaturan desktop utama tidak ikut terbawa ke aplikasi.
 */
object ShortcutPrefs {
    const val DEFAULT = "default"
    const val ON = "on"
    const val OFF = "off"
    const val GPU_SOFTWARE = "software"
    const val GPU_TURNIP = "turnip"
    const val DISPLAY_XWAYLAND = "xwayland"
    const val DISPLAY_WAYLAND = "wayland"
    const val DISPLAY_XPP = "xpp"
    const val SOUND_PULSE = "pulse"
    const val CONTROLLER_DECK = "deck"
    const val CONTROLLER_WINLATOR = "winlator"
    const val CONTROLLER_NONE = "none"
    const val SOUND_ALSA = "alsa"
    /** Nilai "otomatis" untuk pilihan driver (berbeda dari kosong = ikut Settings). */
    const val AUTO = "auto"
    const val VK_TURNIP = "turnip"
    const val VK_VORTEK = "vortek"
    const val GL_ZINK = "zink"
    const val GL_FREEDRENO = "freedreno"
    const val GL_GLADIO = "gladio"

    data class Settings(
        /** Nama tampilan; kosong = nama dari berkas .desktop. */
        val name: String = "",
        /** Perintah peluncuran pengganti baris Exec; kosong = Exec dari berkas .desktop (tanpa awalan `env KEY=VALUE`). */
        val command: String = "",
        /** Argumen tambahan di belakang perintah Exec. */
        val args: String = "",
        /** Variabel lingkungan, satu `KEY=VALUE` per baris. */
        val env: String = "",
        /** Direktori kerja di dalam kontainer; kosong = `Path=` dari .desktop, lalu rumah pengguna. */
        val workDir: String = "",
        /** default | software | turnip */
        val gpu: String = DEFAULT,
        /** default | on | off */
        val hidpi: String = DEFAULT,
        /** Controller di layar saat aplikasi ini berjalan: default (ikut global) | on | off */
        val pad: String = DEFAULT,
        /** Ukuran layar sesi aplikasi `LEBARxTINGGI`; kosong = ikuti pengaturan global (Settings > Output resolution). */
        val screen: String = "",
        /** Display server khusus aplikasi ini: default (ikut Settings desktop) | xwayland | wayland | xpp */
        val display: String = DEFAULT,
        /** Mode tampilan X++ khusus aplikasi ini: default | vulkan | egl | displayx | old */
        val xppBackend: String = DEFAULT,
        /** DisplayX+ di X++ (hanya bermakna pada backend DisplayX): default | on | off */
        val displayXPlus: String = DEFAULT,
        /** Format warna swapchain DisplayX+: default | rgba | bgra */
        val surfaceFormat: String = DEFAULT,
        /** Compositor xfwm4 di desktop sesi Shortcut: default | on | off */
        val compositor: String = DEFAULT,
        /** Shortcut membuka desktop XFCE lengkap atau sesi minimal: default | on | off */
        val desktopMode: String = DEFAULT,
        /** Qt memakai EGL + Vulkan di X++: default | on | off */
        val qtGpu: String = DEFAULT,
        /** Batas FPS (0 = laju panel); -1 = ikut Settings. */
        val fps: Int = -1,
        /** Present mode layar/X++ (0 auto, 1 FIFO, 2 FIFO relaxed, 3 Mailbox, 4 Immediate); -1 = ikut Settings. */
        val presentMode: Int = -1,
        /** Jumlah buffer swapchain compositor Wayland (0 auto, 2, 3, 4); -1 = ikut Settings. */
        val buffering: Int = -1,
        /** Batas memori Vulkan compositor Wayland (MiB, 0 = tanpa batas); -1 = ikut Settings. */
        val compositorMem: Int = -1,
        /** Batas memori Vulkan aplikasi ini (MiB, 0 = tanpa batas); -1 = ikut Settings. */
        val vulkanMem: Int = -1,
        /** Sound mode khusus aplikasi ini: default (ikut Settings) | pulse (PulseAudio) | alsa (ALSA langsung ke suara Android). */
        val sound: String = DEFAULT,
        /** Controller layar khusus aplikasi ini: default (ikut Settings) | deck (DroidDeck) | winlator | none. */
        val controller: String = DEFAULT,
        /** Id profil kontrol gaya Winlator untuk aplikasi ini; -1 = ikut profil aktif di Pengaturan > Controller. */
        val profile: Int = -1,
        /** Algoritma upscaler compositor Wayland (indeks seperti Settings > Display > Upscaler); -1 = ikut Settings. */
        val upscaler: Int = -1,
        /** Variabel HiDPI khusus aplikasi ini (dipakai saat hidpi = on); kosong = [Cfg.defaultHidpiOpt]. */
        val hidpiOpt: String = "",
        /** Variabel Turnip tambahan `KEY=VALUE` untuk aplikasi ini, diekspor setelah variabel Turnip utama (yang terakhir menang). */
        val turnipOpt: String = "",
        /** DRI3 khusus aplikasi ini (hanya memilih WSI Vulkan hardware atau software): default (ikut Settings) | on | off */
        val dri3: String = DEFAULT,
        /** Mode WSI SW untuk Wine/DXVK di Xwayland/Wayland khusus aplikasi ini: default (ikut Settings) | on | off */
        val waylandWsiSw: String = DEFAULT,
        /** Paksa driver ALSA (SDL_AUDIODRIVER=alsa) khusus aplikasi ini: default (ikut Settings; mode suara ALSA = paksa) | on | off */
        val preferAlsa: String = DEFAULT,
        /** Buffer awal Direct audio khusus aplikasi ini (ms, 10-200); -1 = ikut Settings. */
        val audioBuffer: Int = -1,
        /** HDR10 output compositor: default | on | off. Dibaca saat compositor dinyalakan. */
        val hdr: String = DEFAULT,
        /** Driver Android (adrenotools) compositor: kosong = ikut Settings | [AUTO] | id. Dibaca saat compositor dinyalakan. */
        val androidDriver: String = "",
        /** Vulkan renderer guest: default | [VK_TURNIP] | [VK_VORTEK] (Vortek hanya bermakna di X++). */
        val vulkanRenderer: String = DEFAULT,
        /** Driver Vulkan Linux di kontainer: kosong = ikut Settings | [AUTO] | id. Diabaikan bila Vortek dipakai. */
        val linuxDriver: String = "",
        /** Renderer OpenGL guest: default | [GL_ZINK] | [GL_FREEDRENO] | [GL_GLADIO] (Gladio hanya bermakna di X++). */
        val glRenderer: String = DEFAULT,
        /** Zink custom (DRI3) saat renderer OpenGL = Zink: default | on | off. */
        val zinkCustom: String = DEFAULT,
        /** Versi paket Zink custom: kosong = ikut Settings | id. */
        val zinkVersion: String = "",
        /** Versi paket Freedreno OpenGL: kosong = ikut Settings | id. */
        val freedrenoVersion: String = "",
        /** Container Wine bionic untuk shortcut .exe ini: kosong = container Default. Lihat [BionicContainers]. */
        val bionicContainer: String = "",
        val hidden: Boolean = false,
    )

    private const val FILE = "tiny_shortcuts"
    private val sp: SharedPreferences by lazy { TinyEnv.app.getSharedPreferences(FILE, Context.MODE_PRIVATE) }

    /** Naik setiap ada perubahan supaya layar Shortcut yang membacanya ikut menyusun ulang. */
    var version by mutableIntStateOf(0)
        private set

    fun get(id: String): Settings {
        val raw = sp.getString("app.$id", null) ?: return Settings()
        return runCatching {
            val o = JSONObject(raw)
            Settings(
                name = o.optString("name"), command = o.optString("command"), args = o.optString("args"), env = o.optString("env"),
                workDir = o.optString("workDir"), gpu = o.optString("gpu", DEFAULT), hidpi = o.optString("hidpi", DEFAULT),
                pad = o.optString("pad", DEFAULT), screen = o.optString("screen"),
                display = o.optString("display", DEFAULT), xppBackend = o.optString("xppBackend", DEFAULT),
                displayXPlus = o.optString("displayXPlus", DEFAULT), surfaceFormat = o.optString("surfaceFormat", DEFAULT),
                compositor = o.optString("compositor", DEFAULT), desktopMode = o.optString("desktopMode", DEFAULT),
                qtGpu = o.optString("qtGpu", DEFAULT),
                fps = o.optInt("fps", -1), presentMode = o.optInt("presentMode", -1), buffering = o.optInt("buffering", -1),
                compositorMem = o.optInt("compositorMem", -1), vulkanMem = o.optInt("vulkanMem", -1),
                sound = o.optString("sound", DEFAULT),
                // pilihan lama "pad = ON" (DroidDeck dipaksa nyala) otomatis menjadi controller = deck
                controller = o.optString("controller", if (o.optString("pad", DEFAULT) == ON) CONTROLLER_DECK else DEFAULT),
                profile = o.optInt("profile", -1),
                upscaler = o.optInt("upscaler", -1), hidpiOpt = o.optString("hidpiOpt"), turnipOpt = o.optString("turnipOpt"),
                dri3 = o.optString("dri3", DEFAULT), waylandWsiSw = o.optString("waylandWsiSw", DEFAULT),
                preferAlsa = o.optString("preferAlsa", DEFAULT), audioBuffer = o.optInt("audioBuffer", -1),
                hdr = o.optString("hdr", DEFAULT), androidDriver = o.optString("androidDriver"),
                vulkanRenderer = o.optString("vulkanRenderer", DEFAULT), linuxDriver = o.optString("linuxDriver"),
                glRenderer = o.optString("glRenderer", DEFAULT), zinkCustom = o.optString("zinkCustom", DEFAULT),
                zinkVersion = o.optString("zinkVersion"), freedrenoVersion = o.optString("freedrenoVersion"),
                bionicContainer = o.optString("bionicContainer"),
                hidden = o.optBoolean("hidden", false),
            )
        }.getOrDefault(Settings())
    }

    fun save(id: String, s: Settings) {
        if (s == Settings()) sp.edit().remove("app.$id").apply()
        else {
            val o = JSONObject()
                .put("name", s.name).put("command", s.command).put("args", s.args).put("env", s.env).put("workDir", s.workDir)
                .put("gpu", s.gpu).put("hidpi", s.hidpi).put("pad", s.pad).put("screen", s.screen)
                .put("display", s.display).put("xppBackend", s.xppBackend).put("displayXPlus", s.displayXPlus).put("surfaceFormat", s.surfaceFormat)
                .put("compositor", s.compositor)
                .put("desktopMode", s.desktopMode).put("qtGpu", s.qtGpu)
                .put("fps", s.fps).put("presentMode", s.presentMode).put("buffering", s.buffering)
                .put("compositorMem", s.compositorMem).put("vulkanMem", s.vulkanMem).put("sound", s.sound)
                .put("controller", s.controller).put("profile", s.profile)
                .put("upscaler", s.upscaler).put("hidpiOpt", s.hidpiOpt).put("turnipOpt", s.turnipOpt).put("dri3", s.dri3)
                .put("waylandWsiSw", s.waylandWsiSw)
                .put("preferAlsa", s.preferAlsa).put("audioBuffer", s.audioBuffer)
                .put("hdr", s.hdr).put("androidDriver", s.androidDriver).put("bionicContainer", s.bionicContainer).put("vulkanRenderer", s.vulkanRenderer)
                .put("linuxDriver", s.linuxDriver).put("glRenderer", s.glRenderer).put("zinkCustom", s.zinkCustom)
                .put("zinkVersion", s.zinkVersion).put("freedrenoVersion", s.freedrenoVersion)
                .put("hidden", s.hidden)
            sp.edit().putString("app.$id", o.toString()).apply()
        }
        version++
    }

    fun reset(id: String) = save(id, Settings())

    /** on -> true, off -> false, lainnya (default) -> null. */
    fun triState(v: String): Boolean? = when (v) { ON -> true; OFF -> false; else -> null }

    /**
     * Pengaturan desktop EFEKTIF sebuah aplikasi: pilihan khusus Shortcut bila ada, kalau tidak pengaturan desktop
     * kontainer utama ([Cfg]). Dengan begitu pengaturan desktop bisa dibedakan per Shortcut tanpa bolak-balik ke
     * Settings. [id] null = tanpa pilihan khusus (pengaturan utama).
     */
    fun displayServer(id: String?): String = when (id?.let { get(it).display }) {
        DISPLAY_XWAYLAND -> Cfg.DISPLAY_XWAYLAND
        DISPLAY_WAYLAND -> Cfg.DISPLAY_WAYLAND
        DISPLAY_XPP -> Cfg.DISPLAY_XPP
        else -> Cfg.displayServer
    }

    fun xppBackend(id: String?): Int = when (id?.let { get(it).xppBackend }) {
        "vulkan" -> Cfg.XPP_VULKAN
        "egl" -> Cfg.XPP_EGL
        "displayx" -> Cfg.XPP_DISPLAYX
        "old" -> Cfg.XPP_OLD_DISPLAY
        else -> Cfg.xppBackend
    }

    /** DisplayX+ untuk aplikasi ini: pilihan khusus Shortcut atau pengaturan Display server utama ([Cfg.xppDisplayXPlus]). */
    fun xppDisplayXPlus(id: String?): Boolean = id?.let { triState(get(it).displayXPlus) } ?: Cfg.xppDisplayXPlus

    /** Format warna swapchain DisplayX+ ([Cfg.SURFACE_RGBA] / [Cfg.SURFACE_BGRA]) untuk aplikasi ini. */
    fun xppSurfaceFormat(id: String?): Int = when (id?.let { get(it).surfaceFormat }) {
        "rgba" -> Cfg.SURFACE_RGBA
        "bgra" -> Cfg.SURFACE_BGRA
        else -> Cfg.xppSurfaceFormat
    }

    fun compositor(id: String?): Boolean = id?.let { triState(get(it).compositor) } ?: Cfg.xfceCompositor
    fun desktopMode(id: String?): Boolean = id?.let { triState(get(it).desktopMode) } ?: Cfg.shortcutDesktop
    fun qtGpu(id: String?): Boolean = id?.let { triState(get(it).qtGpu) } ?: Cfg.xppQtGpu

    // Present / FPS / memori: pilihan khusus Shortcut (>= 0) atau pengaturan Display dan Batas memori utama.
    // Berlaku untuk compositor Wayland (Xwayland/Wayland) dan server X++.
    fun fpsLimit(id: String?): Int = id?.let { get(it).fps }?.takeIf { it >= 0 } ?: Cfg.fpsLimit
    fun presentMode(id: String?): Int = id?.let { get(it).presentMode }?.takeIf { it >= 0 } ?: Cfg.presentMode
    fun swapBuffers(id: String?): Int = id?.let { get(it).buffering }?.takeIf { it >= 0 } ?: Cfg.swapBuffers
    fun compositorMemMb(id: String?): Int = id?.let { get(it).compositorMem }?.takeIf { it >= 0 } ?: Cfg.compositorMemMb

    /** Upscaler compositor Wayland untuk aplikasi ini: pilihan khusus Shortcut (>= 0) atau [Cfg.upscaler]. */
    fun upscaler(id: String?): Int = id?.let { get(it).upscaler }?.takeIf { it >= 0 } ?: Cfg.upscaler

    /** DRI3 untuk aplikasi ini: pilihan khusus Shortcut atau [Cfg.dri3]. */
    fun dri3(id: String?): Boolean = id?.let { triState(get(it).dri3) } ?: Cfg.dri3

    /** Mode WSI SW (Wine/DXVK di Xwayland/Wayland) untuk aplikasi ini: pilihan khusus Shortcut atau [Cfg.waylandWsiSw]. */
    fun waylandWsiSw(id: String?): Boolean = id?.let { triState(get(it).waylandWsiSw) } ?: Cfg.waylandWsiSw

    // ---- Driver per aplikasi: pilihan khusus Shortcut atau pengaturan utama ([Cfg]); [id] null = pengaturan utama.

    /** Kosong di Settings = otomatis; di Shortcut kosong = ikut Settings dan [AUTO] = otomatis. */
    private fun pickId(sel: String?, global: String): String = when (sel) { null, "" -> global; AUTO -> ""; else -> sel }

    fun hdrOutput(id: String?): Boolean = id?.let { triState(get(it).hdr) } ?: Cfg.hdrOutput
    fun androidDriver(id: String?): String = pickId(id?.let { get(it).androidDriver }, Cfg.androidDriver)
    fun linuxDriver(id: String?): String = pickId(id?.let { get(it).linuxDriver }, Cfg.linuxDriver)
    fun zinkVersion(id: String?): String = pickId(id?.let { get(it).zinkVersion }, Cfg.zinkDri3Id)
    fun freedrenoVersion(id: String?): String = pickId(id?.let { get(it).freedrenoVersion }, Cfg.freedrenoGl)
    fun zinkCustom(id: String?): Boolean = id?.let { triState(get(it).zinkCustom) } ?: Cfg.zinkDri3

    /** Vortek berlaku untuk aplikasi ini: di X++ dan Xwayland ([xpp] hanya memilih jembatan window); pilihan Shortcut atau [Cfg.vortek]. */
    fun vortekOn(id: String?, xpp: Boolean): Boolean = when (id?.let { get(it).vulkanRenderer }) {
        VK_VORTEK -> true
        VK_TURNIP -> false
        else -> Cfg.vortek
    }

    /** Gladio berlaku untuk aplikasi ini: hanya di X++ ([xpp]); Zink/Freedreno pilihan Shortcut mematikannya. */
    fun gladioOn(id: String?, xpp: Boolean): Boolean = xpp && when (id?.let { get(it).glRenderer }) {
        GL_GLADIO -> true
        GL_ZINK, GL_FREEDRENO -> false
        else -> Cfg.gladio
    }

    /** Driver OpenGL non-Gladio untuk aplikasi ini ([GL_ZINK] / [GL_FREEDRENO]). */
    fun glDriver(id: String?): String = when (id?.let { get(it).glRenderer }) {
        GL_ZINK -> GL_ZINK
        GL_FREEDRENO -> GL_FREEDRENO
        else -> Cfg.glDriver
    }

    /** True bila aplikasi punya pilihan driver sendiri yang harus diekspor ulang di skripnya (bukan hanya mewarisi env sesi). */
    fun hasDriverOverride(s: Settings): Boolean =
        s.vulkanRenderer != DEFAULT || s.linuxDriver.isNotEmpty() || s.glRenderer != DEFAULT ||
            s.zinkCustom != DEFAULT || s.zinkVersion.isNotEmpty() || s.freedrenoVersion.isNotEmpty()

    /** Buffer awal Direct audio untuk aplikasi ini: pilihan khusus Shortcut (10..200) atau [Cfg.directAudioBufferMs]. */
    fun audioBufferMs(id: String?): Int = id?.let { get(it).audioBuffer }?.takeIf { it in 10..200 } ?: Cfg.directAudioBufferMs

    /** Controller di layar untuk aplikasi ini; null = ikuti pengaturan global. */
    fun padOverlay(id: String?): Boolean? {
        if (id == null) return null
        return when (get(id).pad) { ON -> true; OFF -> false; else -> null }
    }

    fun setPadOverlay(id: String, on: Boolean) = save(id, get(id).copy(pad = if (on) ON else OFF))

    /** Mode controller khusus aplikasi ([CONTROLLER_DECK], [CONTROLLER_WINLATOR], [CONTROLLER_NONE]); [DEFAULT] = ikut Settings. */
    fun controllerMode(id: String?): String = id?.let { get(it).controller } ?: DEFAULT

    /** Memilih mode controller aplikasi; pilihan lama `pad` dihapus supaya hanya satu sumber yang menentukan. */
    fun setController(id: String, mode: String) = save(id, get(id).copy(controller = mode, pad = DEFAULT))

    /** Id profil kontrol Winlator khusus aplikasi; -1 = ikut profil aktif. */
    fun profileId(id: String?): Int = id?.let { get(it).profile } ?: -1

    fun setProfile(id: String, profile: Int) = save(id, get(id).copy(profile = profile))

    /** `1280x720` (huruf x kecil/besar, boleh spasi) -> (1280, 720); null bila bukan ukuran yang wajar. */
    fun parseSize(text: String): Pair<Int, Int>? {
        val m = Regex("""^\s*(\d{3,5})\s*[xX×]\s*(\d{3,5})\s*$""").matchEntire(text) ?: return null
        val w = m.groupValues[1].toInt()
        val h = m.groupValues[2].toInt()
        return if (w in 320..7680 && h in 240..4320) w to h else null
    }

    /** Ukuran layar khusus aplikasi ini; null = ikuti pengaturan global. */
    fun screenSize(id: String?): Pair<Int, Int>? = if (id == null) null else parseSize(get(id).screen)
}
