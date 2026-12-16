package com.example.tiny_computer.core

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Native Windows components (from Winlator's assets/wincomponents), selected per container. */
object WinComponents {
    private const val DIR = "wincomponents"

    fun available(ctx: Context): List<String> = ctx.assets.list(DIR).orEmpty()
        .filter { it.endsWith(".tzst") }.map { it.removeSuffix(".tzst") }.sorted()

    /** Extracts the enabled components; returns the folder for the launch script (it also restores disabled ones). */
    fun prepare(ctx: Context, bc: BionicSettings): File {
        val out = File(BionicWine.root(ctx), "$DIR/${bc.id}")
        out.deleteTreeSafe()
        out.mkdirs()
        val names = StringBuilder()
        val index = runCatching { JSONObject(ctx.assets.open("$DIR/$DIR.json").bufferedReader().use { it.readText() }) }.getOrNull()
        for (id in bc.winComponents.split(',').filter { it in available(ctx) }) {
            TarArchiveInputStream(BionicImport.decompress(ctx.assets.open("$DIR/$id.tzst"))).use { tar ->
                while (true) {
                    val e = tar.nextTarEntry ?: break
                    val f = File(out, e.name.removePrefix("./"))
                    if (!f.canonicalPath.startsWith(out.canonicalPath + "/")) throw IOException("Unsafe path: ${e.name}")
                    if (e.isFile) {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { tar.copyTo(it) }
                    }
                }
            }
            index?.optJSONArray(id)?.let { a ->
                for (i in 0 until a.length()) if (!a.getString(i).endsWith(".exe")) names.append(a.getString(i)).append(',')
            }
        }
        File(out, "overrides").writeText(names.toString().trimEnd(','))
        return out
    }
}
