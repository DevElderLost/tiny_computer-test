package com.example.tiny_computer.core

/**
 * Locale Wine (LC_ALL) seperti kolom Locale Winlator (Container.lc_all + array some_lc_all). Kosong = bawaan (LANG=en_US.UTF-8).
 * Locale CJK (ja_JP, ko_KR, zh_*) membuat Wine memakai code page ANSI yang sesuai untuk program non-Unicode.
 */
object BionicLocale {
    /** Daftar yang sama dengan some_lc_all di Winlator. */
    val LIST: List<String> = listOf(
        "ar_EG", "ar_SA", "de_AT", "de_CH", "de_DE", "de_LU", "en_AU", "en_CA", "en_GB", "en_IN", "en_US",
        "es_AR", "es_ES", "es_MX", "fr_BE", "fr_CA", "fr_CH", "fr_FR", "it_CH", "it_IT", "ja_JP", "ko_KR",
        "pt_BR", "pt_PT", "ru_RU", "ru_UA", "zh_CN", "zh_HK", "zh_SG", "zh_TW",
    )

    /** Nilai tersimpan -> nilai LC_ALL: "Default"/kosong = "", tanpa charset ditambah ".UTF-8" (seperti normalizeLocaleValue Winlator). */
    fun normalize(value: String): String {
        val v = value.trim()
        if (v.isEmpty() || v.equals("Default", ignoreCase = true)) return ""
        if (!v.all { it.isLetterOrDigit() || it == '_' || it == '.' || it == '@' || it == '-' }) return ""
        return if ('.' in v) v else "$v.UTF-8"
    }

    fun display(value: String): String = value.removeSuffix(".UTF-8").removeSuffix(".utf8").ifBlank { "Default" }
}
