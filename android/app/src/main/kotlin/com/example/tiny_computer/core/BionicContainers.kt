package com.example.tiny_computer.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

/**
 * Setelan satu container Wine bionic (seperti container Winlator): Proton, DXVK/VKD3D, emulator x86, Turnip, preset FEX,
 * dan opsi grafis masing-masing sendiri, dengan prefix Wine sendiri (bionic/compat/<nama>).
 *
 * Container [BionicContainers.DEFAULT] memakai kunci pengaturan lama (bionicGfx, bionicWineImport, ...), jadi pengaturan
 * global yang sudah ada sebelum fitur Containers tetap berlaku untuk container itu. Container lain memakai "bc.<id>.<nama>".
 * Paket Proton/DXVK/VKD3D/FEX/Cross86/Turnip yang diimpor dipakai bersama; container hanya memilih salah satunya.
 */
class BionicSettings(val id: String, private val appId: String? = null) {
    private fun k(legacy: String, name: String) = if (id == BionicContainers.DEFAULT) legacy else "bc.$id.$name"

    // Setelan per Shortcut (bsc.<app>.<nama>) menimpa container. Proton tidak ditimpa: prefix milik container.
    private fun own(name: String) = appId?.takeIf { name != "wine" }?.let { "bsc.$it.$name" }
    private fun rk(legacy: String, name: String) = own(name)?.takeIf { TinyPrefs.contains(it) } ?: k(legacy, name)
    private fun wk(legacy: String, name: String) = own(name) ?: k(legacy, name)

    private inner class StrProp(val legacy: String, val name: String, val def: String) {
        operator fun getValue(thisRef: Any?, p: kotlin.reflect.KProperty<*>): String = TinyPrefs.getString(rk(legacy, name), def)
        operator fun setValue(thisRef: Any?, p: kotlin.reflect.KProperty<*>, v: String) = TinyPrefs.setString(wk(legacy, name), v)
    }
    private inner class BoolProp(val legacy: String, val name: String, val def: Boolean) {
        operator fun getValue(thisRef: Any?, p: kotlin.reflect.KProperty<*>): Boolean = TinyPrefs.getBool(rk(legacy, name), def)
        operator fun setValue(thisRef: Any?, p: kotlin.reflect.KProperty<*>, v: Boolean) = TinyPrefs.setBool(wk(legacy, name), v)
    }
    private fun str(legacy: String, name: String, def: String = "") = StrProp(legacy, name, def)
    private fun bool(legacy: String, name: String, def: Boolean) = BoolProp(legacy, name, def)

    /** Jalur grafis: wayland | zink | vortek. */
    var gfx by str("bionicGfx", "gfx", "wayland")
    /** Nama Proton .wcp impor; kosong = Wine bawaan paket DroidDeck lama (bila terpasang). */
    var wineImport by str("bionicWineImport", "wine")
    var fexImport by str("bionicFexImport", "fex")
    var dxvkImport by str("bionicDxvkImport", "dxvk")
    var vkd3dImport by str("bionicVkd3dImport", "vkd3d")
    var cross86Import by str("bionicCross86Import", "cross86")
    var boxImport by str("bionicBoxImport", "box")
    /** "0,1,2"; empty = all cores. */
    var cpuList by str("bionicCpuList", "cpuList")
    /** normal | essential | aggressive */
    var startup by str("bionicStartup", "startup", "normal")
    /** Drive Wine tambahan seperti tab Drives Winlator: `D:/path|F:/path` (lihat [BionicDrives]). Drive X: selalu ada, Z: = seluruh Android. */
    var drives by str("bionicDrives", "drives", BionicDrives.default())
    /** Locale Wine (LC_ALL) seperti Winlator, mis. ja_JP.UTF-8; kosong = bawaan. Lihat [BionicLocale]. */
    var locale by str("bionicLocale", "locale")
    /** Font CJK sistem Android dipasang sebagai fallback di prefix supaya teks Mandarin/Jepang/Korea tidak jadi kotak-kotak. */
    var cjkFonts by bool("bionicCjkFonts", "cjkFonts", true)
    /** Dekoder video bawaan Wine (seperti Winlator): gstreamer | ffmpeg (winedmo, WINE_USE_DMO=1). */
    var videoDecoder by str("bionicVideoDecoder", "videoDecoder", "gstreamer")
    /** Dekode perangkat lunak: tanpa DXGI device manager (WINE_DO_NOT_CREATE_DXGI_DEVICE_MANAGER=1), untuk video yang hijau/hitam. */
    var softwareDecoding by bool("bionicSoftwareDecoding", "softwareDecoding", false)
    /** Comma-separated ids of native Windows components. */
    var winComponents by str("bionicWinComponents", "winComponents", "direct3d,vcrun2010")
    /** Variabel lingkungan `K=V K=V` (seperti Container Winlator); menimpa bawaan, ditimpa env shortcut. */
    var envVars by str("bionicEnvVars", "envVars", BionicEnv.DEFAULT)
    var fexPreset by str("bionicFexPreset", "fexPreset")
    var fexCustom by str("bionicFexCustom", "fexCustom")
    /** Id Turnip Android; kosong = ikut pilihan shortcut/global. */
    var turnip by str("bionicTurnip", "turnip")
    var waylandForceSync by bool("bionicWaylandForceSync", "forceSync", true)
    var hideShell by bool("bionicHideShell", "hideShell", true)
    var waylandSyncPresent by bool("bionicWaylandSyncPresent", "syncPresent", false)
    var waylandZeroCopy by bool("bionicWaylandZeroCopy", "zeroCopy", true)
    var dxvkFps: Int
        get() = TinyPrefs.getInt(rk("bionicDxvkFps", "dxvkFps"), 0)
        set(v) = TinyPrefs.setInt(wk("bionicDxvkFps", "dxvkFps"), v)
    var dxvkLatency1 by bool("bionicDxvkLatency1", "dxvkLat1", false)
    var dxvkAsync by bool("bionicDxvkAsync", "dxvkAsync", false)
    /** Driver OpenGL: auto (bawaan paket/core: Zink) | zink (Mesa Zink Winlator-Ludashi) | freedreno (Mesa Freedreno/kgsl Winlator-Ludashi). */
    var glDriver by str("bionicGlDriver", "glDrv", "auto")
    /** Sinkronisasi/performa Wine (seperti Winlator): ntsync (esync, fast yield, cek offscreen, GL thread diatur lewat envVars). */
    var ntsync by bool("bionicNtsync", "ntsync", true)
    /** Level log Wine: "" (bawaan) | off | errors | crash. */
    var wineDebug by str("bionicWineDebug", "wineDebug", "")
    /** Driver audio Wine: auto (Direct Sound bila tersedia) | direct (winealsa -> plugin tinyaudio -> AAudio) | pulse (winepulse -> PulseAudio tiny). */
    var audioDriver by str("bionicAudioDriver", "audioDrv", "auto")
    /** API suara untuk Oboe/PulseAudio GN: auto | aaudio | opensles. */
    var audioApi by str("bionicAudioApi", "audioApi", "auto")
    /** Buffer ALSA-Oboe (byte, kelipatan 512); 0 = bawaan. */
    var oboeBuffer: Int
        get() = TinyPrefs.getInt(rk("bionicOboeBuf", "oboeBuf"), 0)
        set(v) = TinyPrefs.setInt(wk("bionicOboeBuf", "oboeBuf"), v)
    /** Latensi PulseAudio GN (ms); 0 = bawaan. */
    var pulseLatency: Int
        get() = TinyPrefs.getInt(rk("bionicPulseLat", "pulseLat"), 0)
        set(v) = TinyPrefs.setInt(wk("bionicPulseLat", "pulseLat"), v)
    /** Buffer Direct Sound (ms); 0 = ikut Pengaturan > Audio. */
    var audioBufferMs: Int
        get() = TinyPrefs.getInt(rk("bionicAudioBuf", "audioBuf"), 0)
        set(v) = TinyPrefs.setInt(wk("bionicAudioBuf", "audioBuf"), v)
    var dxvkAsyncCache by bool("bionicDxvkAsyncCache", "dxvkAsyncCache", false)
    /** Backend pad winebus: auto (bawaan Wine) | evdev (/dev/input) | hidraw (/dev/hidraw*) | sdl (hanya SDL). Env shortcut TINY_BIONIC_PAD_BACKEND menimpa. */
    var padBackend by str("bionicPadBackend", "padBackend", "auto")
    /** false = XInput dimatikan (pad hanya terlihat sebagai HID/DirectInput), seperti "Disable XInput" Winlator. Env shortcut TINY_BIONIC_XINPUT=on/off menimpa. */
    var xinputEnabled by bool("bionicXinput", "xinput", true)
    /** Exclusive XInput Winlator: joystick disembunyikan dari DirectInput supaya game hanya memakai XInput. Env shortcut TINY_BIONIC_XINPUT_EXCLUSIVE=0/1 menimpa. */
    var exclusiveXInput by bool("bionicXinputExclusive", "xinputExcl", false)
}

object BionicContainers {
    const val DEFAULT = "default"

    data class Info(val id: String, val name: String)

    private fun file(ctx: Context) = File(BionicWine.root(ctx), "containers.json")

    private fun stored(ctx: Context): List<Info> = runCatching {
        val arr = JSONObject(file(ctx).readText()).getJSONArray("list")
        (0 until arr.length()).map { arr.getJSONObject(it) }.map { Info(it.getString("id"), it.optString("name", it.getString("id"))) }
    }.getOrDefault(emptyList())

    private fun write(ctx: Context, list: List<Info>, default: Boolean) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name)) }
        file(ctx).apply { parentFile?.mkdirs() }.writeText(JSONObject().put("list", arr).put("default", default).toString())
    }

    private fun save(ctx: Context, list: List<Info>) = write(ctx, list, defaultPresent(ctx))

    /**
     * Apakah container "Default" (pengaturan lama, kunci bionicXxx) ada. Tidak ada container bawaan lagi: container hanya muncul bila
     * dibuat pengguna. Pemasangan lama yang sudah memakai Default (Proton terpilih atau prefix-nya ada) tetap memilikinya sampai
     * dihapus; keputusan itu dicatat sekali di containers.json supaya tidak berubah.
     */
    fun defaultPresent(ctx: Context): Boolean {
        runCatching { JSONObject(file(ctx).readText()) }.getOrNull()?.takeIf { it.has("default") }?.let { return it.optBoolean("default") }
        val legacy = BionicSettings(DEFAULT)
        val inUse = legacy.wineImport.isNotEmpty() || File(BionicWine.root(ctx), "compat/default").isDirectory
        write(ctx, stored(ctx), inUse)
        return inUse
    }

    /** Container buatan pengguna (dan Default lama yang masih dipakai). Kosong pada pemasangan baru. */
    fun list(ctx: Context): List<Info> = (if (defaultPresent(ctx)) listOf(Info(DEFAULT, "Default")) else emptyList()) + stored(ctx)

    fun exists(ctx: Context, id: String) = if (id == DEFAULT) defaultPresent(ctx) else stored(ctx).any { it.id == id }

    fun name(ctx: Context, id: String) = list(ctx).firstOrNull { it.id == id }?.name ?: id

    /** Setelan container [id]; bila tidak ada, container pertama; bila belum ada container sama sekali, penampung kosong (tanpa jalur bionic). */
    fun settings(ctx: Context, id: String): BionicSettings =
        BionicSettings(if (exists(ctx, id)) id else list(ctx).firstOrNull()?.id ?: DEFAULT)

    /** Container yang dipakai shortcut [appId]: pilihan di setelan Shortcut, atau container pertama. */
    fun forApp(ctx: Context, appId: String?): BionicSettings =
        BionicSettings(settings(ctx, appId?.let { ShortcutPrefs.get(it).bionicContainer }.orEmpty()).id, appId)

    fun create(ctx: Context, name: String): Info {
        val rnd = SecureRandom()
        val id = (1..6).map { "0123456789abcdef"[rnd.nextInt(16)] }.joinToString("")
        val info = Info(id, name.trim().ifEmpty { "Container ${stored(ctx).size + 1}" }.take(40))
        save(ctx, stored(ctx) + info)
        return info
    }

    fun rename(ctx: Context, id: String, name: String) {
        if (id == DEFAULT) return
        save(ctx, stored(ctx).map { if (it.id == id) it.copy(name = name.trim().ifEmpty { it.name }.take(40)) else it })
    }

    /** Nama folder prefix: container bawaan mengikuti aturan lama (per Proton), container lain `c-<id>`. */
    fun compatName(id: String, bc: BionicSettings) =
        if (id == DEFAULT) bc.wineImport.ifEmpty { "default" } else "c-$id"

    fun compatDir(ctx: Context, bc: BionicSettings) = File(BionicWine.root(ctx), "compat/${compatName(bc.id, bc)}")

    /** Menghapus container beserta prefix-nya (data game di prefix ikut hilang). Berlaku juga untuk Default lama. */
    fun delete(ctx: Context, id: String) {
        if (!exists(ctx, id)) return
        BionicWine.killAll(ctx)
        runCatching { ExeShortcuts.remove(ExeShortcuts.wfmId(id)) }
        compatDir(ctx, BionicSettings(id)).deleteTreeSafe()
        if (id == DEFAULT) {
            // Default memakai kunci lama: kosongkan pilihan Proton supaya tidak ada container hantu yang masih menjalankan bionic
            BionicSettings(DEFAULT).wineImport = ""
            write(ctx, stored(ctx), false)
        } else {
            TinyPrefs.removeKeys("bc.$id.")
            save(ctx, stored(ctx).filter { it.id != id })
        }
    }

    /** Menghapus hanya prefix container (setelan dipertahankan): dibuat ulang saat peluncuran berikutnya. */
    fun resetPrefix(ctx: Context, id: String) {
        BionicWine.killAll(ctx)
        compatDir(ctx, settings(ctx, id)).deleteTreeSafe()
    }
}
