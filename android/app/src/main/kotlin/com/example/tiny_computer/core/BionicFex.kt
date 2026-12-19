package com.example.tiny_computer.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Preset konfigurasi FEX untuk Wine bionic, seperti preset FEXCore Winlator: lima preset bawaan (hanya baca) dan preset
 * buatan pengguna yang bisa dibuat, diedit, disalin (clone), dihapus, diimpor, dan diekspor (berkas .wbp Winlator).
 *
 * Nilai dikirim sebagai env FEX_* sebelum env shortcut, jadi FEX_* di shortcut tetap menang. Preset [DEFAULT] (kosong) =
 * bawaan DroidDeck: skrip bionic_launch.sh tidak diubah. Preset buatan pengguna disimpan global (dipakai semua container),
 * container hanya menyimpan id preset yang dipilih ([BionicSettings.fexPreset]).
 *
 * TSO (Total Store Ordering) menjaga urutan memori x86 dan jadi biaya terbesar di CPU ARM tanpa LSE/LRCPC.
 * Mematikannya mempercepat, tetapi game multithread bisa crash atau membeku karena race.
 */
object BionicFex {
    const val DEFAULT = ""
    const val STABILITY = "STABILITY"
    const val COMPATIBILITY = "COMPATIBILITY"
    const val INTERMEDIATE = "INTERMEDIATE"
    const val PERFORMANCE = "PERFORMANCE"
    const val EXTREME = "EXTREME"
    const val CUSTOM = "CUSTOM"

    private const val KEY = "bionicFexPresets"
    private const val MAX_IMPORT_BYTES = 64 * 1024

    class Preset(val id: String, val name: String) {
        val isCustom get() = id.startsWith(CUSTOM)
        val isDefault get() = id == DEFAULT
    }

    /** Satu variabel FEX_* yang bisa diedit di dialog preset (daftar sama dengan fexcore_env_vars.json Winlator). */
    class Var(val name: String, val values: List<String>, val toggle: Boolean, val editText: Boolean, val default: String, val help: String)

    private val ONOFF = listOf("0", "1")

    val VARS = listOf(
        Var("FEX_TSOENABLED", ONOFF, true, false, "1", "Enables TSO IR ops (required for multithreaded apps)."),
        Var("FEX_VECTORTSOENABLED", ONOFF, true, false, "0", "Makes vector load/stores atomic when TSO is enabled."),
        Var("FEX_HALFBARRIERTSOENABLED", ONOFF, true, false, "1", "Uses half-barrier atomics for unaligned loads/stores under TSO."),
        Var("FEX_MEMCPYSETTSOENABLED", ONOFF, true, false, "0", "Makes REP MOVS / REP STOS atomic under TSO."),
        Var("FEX_X87REDUCEDPRECISION", ONOFF, true, false, "0", "Emulates X87 floating point using 64-bit precision. This reduces emulation accuracy and may result in rendering bugs."),
        Var("FEX_MULTIBLOCK", ONOFF, true, false, "1", "Enables multiblock code compilation. Can cause longer JIT compilation and stutter."),
        Var("FEX_MAXINST", listOf("5000"), false, true, "5000", "Maximum number of x86 instructions per JIT block. Smaller = more stable, larger = faster."),
        Var("FEX_HOSTFEATURES", listOf("enablesve", "disablesve", "enableavx", "disableavx", "off"), false, false, "off", "Controls CPU feature forcing."),
        Var("FEX_SMALLTSCSCALE", ONOFF, true, false, "1", "Scales TSC on low-frequency systems."),
        Var("FEX_SMCCHECKS", listOf("none", "mtrack", "full"), false, false, "mtrack", "Self-Modifying Code checks."),
        Var("FEX_VOLATILEMETADATA", ONOFF, true, false, "1", "Uses volatile metadata from PE files for TSO when available."),
        Var("FEX_MONOHACKS", ONOFF, true, false, "1", "Special SMC + JIT block hacks for Mono detection."),
        Var("FEX_HIDEHYPERVISORBIT", ONOFF, true, false, "0", "Hides CPUID hypervisor bit (useful for apps that crash with it)."),
        Var("FEX_DISABLEL2CACHE", ONOFF, true, false, "0", "Disables FEXCore JIT L2 cache lookup, saving memory but introducing stutters."),
        Var("FEX_DYNAMICL1CACHE", ONOFF, true, false, "0", "Switches FEXCore JIT L1 cache to be dynamically sized, saving memory but introducing stutters."),
    )

    private fun ordered(vararg p: Pair<String, String>) = linkedMapOf(*p)

    private val STABILITY_ENV = ordered(
        "FEX_TSOENABLED" to "1", "FEX_VECTORTSOENABLED" to "1", "FEX_MEMCPYSETTSOENABLED" to "1", "FEX_HALFBARRIERTSOENABLED" to "1",
        "FEX_X87REDUCEDPRECISION" to "0", "FEX_MULTIBLOCK" to "0", "FEX_MAXINST" to "500",
    )
    private val COMPATIBILITY_ENV = LinkedHashMap(STABILITY_ENV).apply { put("FEX_MULTIBLOCK", "1") }
    /** Sama dengan nilai bawaan bionic_launch.sh, jadi juga dasar untuk Clone/Edit preset Default. */
    private val INTERMEDIATE_ENV = ordered(
        "FEX_TSOENABLED" to "1", "FEX_VECTORTSOENABLED" to "0", "FEX_MEMCPYSETTSOENABLED" to "0", "FEX_HALFBARRIERTSOENABLED" to "1",
        "FEX_X87REDUCEDPRECISION" to "1", "FEX_MULTIBLOCK" to "1", "FEX_MAXINST" to "500",
    )
    private val PERFORMANCE_ENV = ordered(
        "FEX_TSOENABLED" to "0", "FEX_VECTORTSOENABLED" to "0", "FEX_MEMCPYSETTSOENABLED" to "0", "FEX_HALFBARRIERTSOENABLED" to "0",
        "FEX_X87REDUCEDPRECISION" to "1", "FEX_MULTIBLOCK" to "1", "FEX_MAXINST" to "5000",
    )
    private val EXTREME_ENV = LinkedHashMap(PERFORMANCE_ENV).apply {
        put("FEX_DYNAMICL1CACHE", "1"); put("FEX_DISABLEL2CACHE", "0"); put("FEX_SMCCHECKS", "none")
    }

    private val BUILTIN = listOf(
        Preset(STABILITY, "Stability") to STABILITY_ENV,
        Preset(COMPATIBILITY, "Compatibility") to COMPATIBILITY_ENV,
        Preset(INTERMEDIATE, "Intermediate") to INTERMEDIATE_ENV,
        Preset(PERFORMANCE, "Performance") to PERFORMANCE_ENV,
        Preset(EXTREME, "Extreme") to EXTREME_ENV,
    )

    // ---- penyimpanan preset buatan pengguna (JSON: [{id, name, env:{FEX_*:v}}])

    private class Custom(val id: String, val name: String, val env: Map<String, String>)

    private fun load(): List<Custom> = runCatching {
        val arr = JSONArray(TinyPrefs.getString(KEY, "[]"))
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val id = o.optString("id")
            if (!id.startsWith("$CUSTOM-")) return@mapNotNull null
            val e = o.optJSONObject("env") ?: JSONObject()
            Custom(id, o.optString("name"), e.keys().asSequence().associateWith { e.optString(it) })
        }
    }.getOrDefault(emptyList())

    private fun store(list: List<Custom>) {
        val arr = JSONArray()
        list.forEach { c -> arr.put(JSONObject().put("id", c.id).put("name", c.name).put("env", JSONObject(c.env))) }
        TinyPrefs.setString(KEY, arr.toString())
    }

    /** Preset yang tampil di pilihan: Default, lima bawaan, lalu buatan pengguna. */
    fun presets(): List<Preset> =
        listOf(Preset(DEFAULT, "Default")) + BUILTIN.map { it.first } + load().map { Preset(it.id, it.name) }

    fun preset(id: String): Preset? = presets().firstOrNull { it.id == id }

    /** Env FEX_* satu preset (Default memakai nilai bawaan skrip, yaitu Intermediate); null bila id tidak dikenal. */
    fun envOf(id: String): Map<String, String>? = when (id) {
        DEFAULT -> INTERMEDIATE_ENV
        else -> BUILTIN.firstOrNull { it.first.id == id }?.second ?: load().firstOrNull { it.id == id }?.env
    }

    private fun nextNumber(): Int = (load().maxOfOrNull { it.id.removePrefix("$CUSTOM-").toIntOrNull() ?: 0 } ?: 0) + 1

    /** Nama awal untuk preset baru, seperti Winlator ("Preset-N"). */
    fun newName(): String = "Preset-${nextNumber()}"

    private fun cleanName(s: String) = s.replace(Regex("[,|\\r\\n]+"), " ").trim()

    private fun uniqueName(base: String): String {
        val names = presets().map { it.name }.toSet()
        if (base !in names) return base
        var i = 1
        while ("$base ($i)" in names) i++
        return "$base ($i)"
    }

    // env dikutip saat dipakai, tetapi format `K=V K=V` dipisah spasi: tolak kunci selain FEX_* dan nilai berspasi/aneh
    private val SAFE_KEY = Regex("^FEX_[A-Z0-9_]+$")
    private val SAFE_VALUE = Regex("^[A-Za-z0-9_.,:+-]{0,64}$")
    private fun safe(env: Map<String, String>) = env.filter { SAFE_KEY.matches(it.key) && SAFE_VALUE.matches(it.value) }

    /** Membuat (id null) atau menimpa preset buatan pengguna; mengembalikan id-nya. Preset bawaan tidak bisa ditimpa. */
    fun save(id: String?, name: String, env: Map<String, String>): String {
        val n = cleanName(name)
        require(n.isNotEmpty()) { "Preset name is empty" }
        val list = load().toMutableList()
        val clean = safe(env)
        if (id != null) {
            val i = list.indexOfFirst { it.id == id }
            require(i >= 0) { "Only custom presets can be edited" }
            list[i] = Custom(id, n, clean)
            store(list)
            return id
        }
        val newId = "$CUSTOM-${nextNumber()}"
        list += Custom(newId, uniqueName(n), clean)
        store(list)
        return newId
    }

    /** Salin (clone) preset apa pun menjadi preset buatan pengguna bernama "<nama> (n)"; mengembalikan id baru. */
    fun duplicate(id: String): String? {
        val p = preset(id) ?: return null
        val env = envOf(id) ?: return null
        return save(null, uniqueName(p.name), env)
    }

    fun remove(id: String) {
        if (!id.startsWith(CUSTOM)) return
        store(load().filter { it.id != id })
    }

    // ---- impor / ekspor: format .wbp Winlator (ID:, Name:, EnvVars:)

    fun exportFileName(id: String): String = "fexcore_${preset(id)?.name.orEmpty().ifEmpty { "preset" }.replace(Regex("[^A-Za-z0-9._ -]"), "_")}.wbp"

    fun exportText(id: String): String {
        val p = preset(id) ?: throw IOException("Unknown preset")
        val env = envOf(id) ?: throw IOException("Unknown preset")
        return "ID:${p.id}\nName:${p.name}\nEnvVars:${env.entries.joinToString(" ") { "${it.key}=${it.value}" }}\n"
    }

    /** Membaca teks .wbp (atau berkas serupa) menjadi preset buatan pengguna baru; melempar IOException bila bukan preset FEX. */
    fun importText(bytes: ByteArray): Preset {
        if (bytes.size > MAX_IMPORT_BYTES) throw IOException("File is too large")
        var name = ""
        var vars = ""
        for (line in bytes.toString(Charsets.UTF_8).lineSequence()) {
            val i = line.indexOf(':')
            if (i <= 0) continue
            when (line.substring(0, i).trim()) {
                "Name" -> name = line.substring(i + 1).trim()
                "EnvVars" -> vars = line.substring(i + 1).trim()
            }
        }
        val env = LinkedHashMap<String, String>()
        vars.split(Regex("\\s+")).filter { it.isNotEmpty() }.forEach { t ->
            val j = t.indexOf('=')
            if (j > 0) env[t.substring(0, j)] = t.substring(j + 1)
        }
        val clean = safe(env)
        if (clean.isEmpty()) throw IOException("Not a FEXCore preset")
        val id = save(null, name.ifBlank { "Imported" }, clean)
        return preset(id) ?: throw IOException("Import failed")
    }

    // ---- id lama (sebelum preset ala Winlator): stability | compat | performance | custom (+ bc.fexCustom per container)

    private fun legacyEnv(bc: BionicSettings, id: String): Map<String, String>? = when (id) {
        "stability" -> STABILITY_ENV
        "compat" -> COMPATIBILITY_ENV
        "performance" -> PERFORMANCE_ENV
        "custom" -> {
            val m = bc.fexCustom.split(',').mapNotNull { it.split('=', limit = 2).takeIf { p -> p.size == 2 } }.associate { it[0] to it[1] }
            fun flag(k: String, d: String) = if (m[k] != null) (if (m[k] == "1") "1" else "0") else d
            ordered(
                "FEX_TSOENABLED" to flag("tso", "1"), "FEX_VECTORTSOENABLED" to flag("vtso", "0"),
                "FEX_MEMCPYSETTSOENABLED" to flag("mtso", "0"), "FEX_HALFBARRIERTSOENABLED" to flag("hb", "1"),
                "FEX_X87REDUCEDPRECISION" to flag("x87", "1"), "FEX_MULTIBLOCK" to flag("mb", "1"),
                "FEX_MAXINST" to ((m["max"]?.toIntOrNull()?.coerceIn(50, 20000) ?: 500).toString()),
            )
        }
        else -> null
    }

    /**
     * Mengubah id lama pada [bc] menjadi id baru dan mengembalikan id yang berlaku. "custom" lama menjadi preset buatan
     * pengguna "Custom" berisi nilai container itu. Dipanggil saat layar setelan dibuka; saat peluncuran [env] membaca id lama langsung.
     */
    fun migrate(bc: BionicSettings): String {
        val id = bc.fexPreset
        val mapped = when (id) {
            "stability" -> STABILITY
            "compat" -> COMPATIBILITY
            "performance" -> PERFORMANCE
            "custom" -> legacyEnv(bc, id)?.let { save(null, "Custom", it) } ?: DEFAULT
            else -> return id
        }
        bc.fexPreset = mapped
        return mapped
    }

    /** Env FEX_* untuk preset terpilih; kosong bila memakai bawaan DroidDeck atau id tidak dikenal. */
    fun env(bc: BionicSettings): List<Pair<String, String>> {
        val id = bc.fexPreset
        if (id == DEFAULT) return emptyList()
        val e = legacyEnv(bc, id) ?: envOf(id) ?: return emptyList()
        return e.map { it.key to it.value }
    }
}
