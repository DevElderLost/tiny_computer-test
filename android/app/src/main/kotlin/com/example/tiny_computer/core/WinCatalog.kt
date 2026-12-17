package com.example.tiny_computer.core

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Katalog komponen Windows yang bisa diunduh (format Bottles, katalog yang sama dengan Winlator-Ludashi):
 * Visual C++, LAV Filters, DirectX, .NET, codec, dan lainnya. Dipasang DI DALAM prefix oleh Wine ([WinInstaller]).
 */
object WinCatalog {
    const val URL = "https://raw.githubusercontent.com/Other-backup/winlator-imagefs-v2/ludashi-components/components.json"

    class Step(val action: String, val obj: JSONObject) {
        fun str(key: String): String = obj.optString(key, "")
        /** Beberapa entri .NET menaruh url/arguments di dalam "environment". */
        fun field(key: String): String = str(key).ifEmpty { obj.optJSONObject("environment")?.optString(key, "").orEmpty() }
    }

    class Item(val name: String, val description: String, val deps: List<String>, val steps: List<Step>)

    @Volatile var items: List<Item> = emptyList()
        private set
    val byName: Map<String, Item> get() = items.associateBy { it.name }

    private val INSTALLERS = setOf("install_exe", "install_msi")
    private val SUPPORTED = INSTALLERS + setOf(
        "archive_extract", "copy_dll", "copy_file", "override_dll", "register_dll", "set_windows", "set_register_key",
        "uninstall", "delete_dlls",
    )

    /** Argumen senyap untuk installer yang katalognya tidak menuliskannya (tanpa layar, installer tanpa argumen akan menggantung). */
    private val SILENT = mapOf(
        "lavfilters702" to "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART",
        "lavfilters741" to "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART",
        "K-Lite" to "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART",
        "ffdshow" to "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART",
        "aairruntime" to "/S",
        "XLiveRedist" to "/quiet /norestart",
    )

    fun silentArgs(item: Item, step: Step): String =
        step.field("arguments").ifBlank { SILENT[item.name] ?: if (step.action == "install_msi") "/qn" else "" }

    /** Hanya langkah yang bisa dijalankan tanpa tampilan; unduhan .exe/.cab (xact, vbrun6), font, dan paket interaktif disembunyikan. */
    fun supported(item: Item): Boolean = item.steps.all { it.action in SUPPORTED } &&
        item.steps.filter { it.action in INSTALLERS }.all { it.field("url").startsWith("https://") && silentArgs(item, it).isNotBlank() }

    private fun cache(ctx: Context) = File(ctx.filesDir, "tiny/win-catalog.json")

    /** Mengunduh katalog; bila gagal memakai salinan terakhir. Panggil dari thread latar. */
    fun load(ctx: Context): List<Item> {
        val text = runCatching { WinDownload.string(URL).also { cache(ctx).apply { parentFile?.mkdirs() }.writeText(it) } }.getOrNull()
            ?: cache(ctx).takeIf { it.isFile }?.readText() ?: return items
        val arr = JSONObject(text).optJSONArray("components") ?: return items
        val out = ArrayList<Item>(arr.length())
        for (i in 0 until arr.length()) {
            val c = arr.getJSONObject(i)
            if (c.optString("status", "ready") != "ready") continue
            val steps = c.optJSONArray("steps")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).let { s -> Step(s.optString("action"), s) } } }.orEmpty()
            val deps = c.optJSONArray("dependencies")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            out += Item(c.optString("name"), c.optString("description"), deps, steps)
        }
        items = out
        return out
    }

    /** Komponen yang bisa dipasang (beserta semua dependensinya); varian *_dll dan bundel kosong tidak ditampilkan. */
    fun installable(): List<Item> {
        val all = byName
        fun ok(i: Item, depth: Int): Boolean = depth < 8 && supported(i) && i.deps.all { d -> all[d]?.let { ok(it, depth + 1) } ?: false }
        return items.filter { !it.name.endsWith("_dll") && it.steps.isNotEmpty() && ok(it, 0) }.sortedBy { it.name.lowercase() }
    }

    /** [item] dan dependensinya yang belum terpasang, dependensi lebih dulu. */
    fun order(item: Item, installed: Set<String>): List<Item> {
        val all = byName
        val out = ArrayList<Item>()
        fun visit(x: Item, depth: Int) {
            if (depth > 8 || out.any { it.name == x.name }) return
            x.deps.mapNotNull { all[it] }.forEach { visit(it, depth + 1) }
            if (x.name == item.name || x.name !in installed) out += x
        }
        visit(item, 0)
        return out
    }
}

internal object WinDownload {
    fun string(url: String): String = open(url).inputStream.use { it.bufferedReader().readText() }

    private fun open(url: String): HttpURLConnection {
        require(url.startsWith("https://")) { "Only https downloads" }
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000; readTimeout = 60_000; instanceFollowRedirects = true
            if (responseCode !in 200..299) throw java.io.IOException("HTTP $responseCode: $url")
        }
    }

    /** Mengunduh ke [target] lewat berkas .part; [progress] 0..1. */
    fun file(url: String, target: File, progress: (Float) -> Unit) {
        val c = open(url)
        val total = c.contentLengthLong
        val part = File(target.path + ".part")
        target.parentFile?.mkdirs()
        try {
            c.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (total > 0) progress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                    if (total > 0 && done != total) throw java.io.IOException("Incomplete download: $url")
                }
            }
            if (!part.renameTo(target)) throw java.io.IOException("Cannot write ${target.name}")
        } finally { part.delete() }
    }
}
