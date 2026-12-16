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

    /** Pendaftaran filter DirectShow "Wave Audio Renderer" (Winlator WineUtils.setWinComponentRegistryKeys). */
    private fun directSoundReg(on: Boolean): String {
        val clsid = "{E30629D1-27E5-11CE-875D-00608CB78066}"
        val sb = StringBuilder("Windows Registry Editor Version 5.00\r\n")
        for (root in listOf("Software\\Classes", "Software\\Classes\\Wow6432Node")) {
            val key = "HKEY_LOCAL_MACHINE\\$root\\CLSID\\{083863F1-70DE-11D0-BD40-00A0C911CE86}\\Instance\\$clsid"
            if (!on) sb.append("\r\n[-$key]\r\n")
            else sb.append("\r\n[$key]\r\n\"CLSID\"=\"$clsid\"\r\n\"FriendlyName\"=\"Wave Audio Renderer\"\r\n\"FilterData\"=hex:02,00,00,00,00,00,80,00,01,00,00,00,00,00,00,00,30,70,69,33,02,00,00,00,00,00,00,00,01,00,00,00,00,00,00,00,00,00,00,00,30,74,79,33,00,00,00,00,38,00,00,00,48,00,00,00,61,75,64,73,00,00,10,00,80,00,00,aa,00,38,9b,71,01,00,00,00,00,00,10,00,80,00,00,aa,00,38,9b,71\r\n")
        }
        return sb.toString()
    }

    /** Extracts the enabled components; returns the folder for the launch script (it also restores disabled ones). */
    fun prepare(ctx: Context, bc: BionicSettings): File {
        val out = File(BionicWine.root(ctx), "$DIR/${bc.id}")
        val ids = bc.winComponents.split(',').filter { it in available(ctx) }.sorted()
        // direct3d saja >200 MB: ekstrak ulang hanya bila pilihan atau APK berubah
        val stamp = "${ids.joinToString(",")}@${ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime}"
        val stampFile = File(out, "stamp")
        if (stampFile.isFile && stampFile.readText() == stamp) return out
        out.deleteTreeSafe()
        out.mkdirs()
        val names = StringBuilder()
        val index = runCatching { JSONObject(ctx.assets.open("$DIR/$DIR.json").bufferedReader().use { it.readText() }) }.getOrNull()
        for (id in ids) {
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
        File(out, "dsound.reg").writeText(directSoundReg("directsound" in ids))
        stampFile.writeText(stamp) // terakhir: ekstraksi yang terputus akan diulang
        return out
    }
}
