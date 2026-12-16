package com.example.tiny_computer.core

/**
 * Preset konfigurasi FEX untuk Wine bionic. Nilai dikirim sebagai env FEX_* sebelum env shortcut,
 * jadi FEX_* di shortcut tetap menang. Preset kosong = bawaan DroidDeck (skrip bionic_launch.sh tidak diubah).
 *
 * TSO (Total Store Ordering) menjaga urutan memori x86 dan jadi biaya terbesar di CPU ARM tanpa LSE/LRCPC.
 * Mematikannya mempercepat, tetapi game multithread bisa crash atau membeku karena race.
 */
object BionicFex {
    data class Opts(
        val tso: Boolean, val vectorTso: Boolean, val memcpyTso: Boolean, val halfBarrier: Boolean,
        val x87Reduced: Boolean, val multiblock: Boolean, val maxInst: Int,
    )

    val MAX_INST = listOf(200, 500, 2000, 5000)

    /** Nilai awal DroidDeck (sama dengan bionic_launch.sh). */
    private val DEFAULT = Opts(true, false, false, true, true, true, 500)

    private val PRESETS = mapOf(
        "stability" to Opts(true, true, true, true, false, false, 500),
        "compat" to Opts(true, true, true, true, false, true, 500),
        "performance" to Opts(false, false, false, false, true, true, 5000),
    )

    val CHOICES = listOf(
        "" to "DroidDeck default",
        "stability" to "Stabil",
        "compat" to "Kompatibel",
        "performance" to "Cepat",
        "custom" to "Kustom",
    )

    fun custom(bc: BionicSettings): Opts = parse(bc.fexCustom) ?: DEFAULT

    fun saveCustom(bc: BionicSettings, o: Opts) {
        bc.fexCustom = "tso=${b(o.tso)},vtso=${b(o.vectorTso)},mtso=${b(o.memcpyTso)},hb=${b(o.halfBarrier)}," +
            "x87=${b(o.x87Reduced)},mb=${b(o.multiblock)},max=${o.maxInst}"
    }

    private fun b(v: Boolean) = if (v) "1" else "0"

    private fun parse(s: String): Opts? {
        if (s.isBlank()) return null
        val m = s.split(',').mapNotNull { it.split('=', limit = 2).takeIf { p -> p.size == 2 } }.associate { it[0] to it[1] }
        fun flag(k: String, d: Boolean) = m[k]?.let { it == "1" } ?: d
        return Opts(
            flag("tso", DEFAULT.tso), flag("vtso", DEFAULT.vectorTso), flag("mtso", DEFAULT.memcpyTso),
            flag("hb", DEFAULT.halfBarrier), flag("x87", DEFAULT.x87Reduced), flag("mb", DEFAULT.multiblock),
            m["max"]?.toIntOrNull()?.coerceIn(50, 20000) ?: DEFAULT.maxInst,
        )
    }

    /** Env FEX_* untuk preset terpilih; kosong bila memakai bawaan DroidDeck. */
    fun env(bc: BionicSettings): List<Pair<String, String>> {
        val o = when (val p = bc.fexPreset) {
            "" -> return emptyList()
            "custom" -> custom(bc)
            else -> PRESETS[p] ?: return emptyList()
        }
        return listOf(
            "FEX_TSOENABLED" to b(o.tso),
            "FEX_VECTORTSOENABLED" to b(o.vectorTso),
            "FEX_MEMCPYSETTSOENABLED" to b(o.memcpyTso),
            "FEX_HALFBARRIERTSOENABLED" to b(o.halfBarrier),
            "FEX_X87REDUCEDPRECISION" to b(o.x87Reduced),
            "FEX_MULTIBLOCK" to b(o.multiblock),
            "FEX_MAXINST" to o.maxInst.toString(),
        )
    }
}
