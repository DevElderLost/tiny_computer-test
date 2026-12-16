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
class BionicSettings(val id: String) {
    private fun k(legacy: String, name: String) = if (id == BionicContainers.DEFAULT) legacy else "bc.$id.$name"

    private inner class StrProp(val legacy: String, val name: String, val def: String) {
        operator fun getValue(thisRef: Any?, p: kotlin.reflect.KProperty<*>): String = TinyPrefs.getString(k(legacy, name), def)
        operator fun setValue(thisRef: Any?, p: kotlin.reflect.KProperty<*>, v: String) = TinyPrefs.setString(k(legacy, name), v)
    }
    private inner class BoolProp(val legacy: String, val name: String, val def: Boolean) {
        operator fun getValue(thisRef: Any?, p: kotlin.reflect.KProperty<*>): Boolean = TinyPrefs.getBool(k(legacy, name), def)
        operator fun setValue(thisRef: Any?, p: kotlin.reflect.KProperty<*>, v: Boolean) = TinyPrefs.setBool(k(legacy, name), v)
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
        get() = TinyPrefs.getInt(k("bionicDxvkFps", "dxvkFps"), 0)
        set(v) = TinyPrefs.setInt(k("bionicDxvkFps", "dxvkFps"), v)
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
        get() = TinyPrefs.getInt(k("bionicOboeBuf", "oboeBuf"), 0)
        set(v) = TinyPrefs.setInt(k("bionicOboeBuf", "oboeBuf"), v)
    /** Latensi PulseAudio GN (ms); 0 = bawaan. */
    var pulseLatency: Int
        get() = TinyPrefs.getInt(k("bionicPulseLat", "pulseLat"), 0)
        set(v) = TinyPrefs.setInt(k("bionicPulseLat", "pulseLat"), v)
    /** Buffer Direct Sound (ms); 0 = ikut Pengaturan > Audio. */
    var audioBufferMs: Int
        get() = TinyPrefs.getInt(k("bionicAudioBuf", "audioBuf"), 0)
        set(v) = TinyPrefs.setInt(k("bionicAudioBuf", "audioBuf"), v)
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

    private fun save(ctx: Context, list: List<Info>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name)) }
        file(ctx).apply { parentFile?.mkdirs() }.writeText(JSONObject().put("list", arr).toString())
    }

    /** Container bawaan lebih dulu, lalu buatan pengguna. */
    fun list(ctx: Context): List<Info> = listOf(Info(DEFAULT, "Default")) + stored(ctx)

    fun exists(ctx: Context, id: String) = id == DEFAULT || stored(ctx).any { it.id == id }

    fun name(ctx: Context, id: String) = list(ctx).firstOrNull { it.id == id }?.name ?: id

    fun settings(ctx: Context, id: String): BionicSettings = BionicSettings(if (exists(ctx, id)) id else DEFAULT)

    /** Container yang dipakai shortcut [appId]: pilihan di setelan Shortcut, atau container bawaan. */
    fun forApp(ctx: Context, appId: String?): BionicSettings =
        settings(ctx, appId?.let { ShortcutPrefs.get(it).bionicContainer }.orEmpty().ifEmpty { DEFAULT })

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

    /** Menghapus container beserta prefix-nya (data game di prefix ikut hilang). Container bawaan tidak bisa dihapus. */
    fun delete(ctx: Context, id: String) {
        if (id == DEFAULT || !exists(ctx, id)) return
        BionicWine.killAll(ctx)
        runCatching { ExeShortcuts.remove(ExeShortcuts.wfmId(id)) }
        compatDir(ctx, BionicSettings(id)).deleteTreeSafe()
        TinyPrefs.removeKeys("bc.$id.")
        save(ctx, stored(ctx).filter { it.id != id })
    }

    /** Menghapus hanya prefix container (setelan dipertahankan): dibuat ulang saat peluncuran berikutnya. */
    fun resetPrefix(ctx: Context, id: String) {
        BionicWine.killAll(ctx)
        compatDir(ctx, settings(ctx, id)).deleteTreeSafe()
    }
}
