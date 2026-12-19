package com.example.tiny_computer.core

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * Memasang komponen dari [WinCatalog] ke prefix container: berkas diunduh dan diekstrak di sisi Android, lalu skrip pekerjaan
 * dijalankan oleh skrip bionic setelah prefix siap (installer .exe/.msi berjalan senyap di Wine, DLL disalin, registry ditulis).
 * Kode keluar installer tidak diperiksa; komponen dianggap terpasang bila seluruh skrip selesai.
 */
object WinInstaller {
    const val TAG = "wincomp"
    private const val DB = ".tiny-components"
    private const val WORK = ".components-job"

    fun installed(ctx: Context, bc: BionicSettings): Set<String> =
        runCatching { File(BionicContainers.compatDir(ctx, bc), DB).readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() }.getOrDefault(emptySet())

    /**
     * Melepas [name] dari daftar komponen terpasang container (penanda [DB]) sehingga bisa dipasang ulang dari awal.
     * Berkas yang sudah disalin ke prefix tidak dihapus: tidak ada langkah balik yang aman untuk installer .exe/.msi;
     * "Reset prefix" membersihkan semuanya. Mengembalikan false bila berkas penanda tidak bisa ditulis.
     */
    fun uninstall(ctx: Context, bc: BionicSettings, name: String): Boolean = runCatching {
        val f = File(BionicContainers.compatDir(ctx, bc), DB)
        if (f.isFile) {
            val keep = f.readLines().map { it.trim() }.filter { it.isNotEmpty() && it != name }
            f.writeText(if (keep.isEmpty()) "" else keep.joinToString("\n") + "\n")
        }
        true
    }.getOrDefault(false)

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    /** Dipanggil dari thread latar (lewat [TaskProgress.launch]); melempar bila gagal. */
    fun install(ctx: Context, bc: BionicSettings, item: WinCatalog.Item) {
        if (Launcher.appPhase != Launcher.AppPhase.IDLE) throw IOException("Close the running app before installing components")
        val appId = ExeShortcuts.prepareWfm(ctx, bc.id) ?: throw IOException("Cannot prepare the container")
        val compat = BionicContainers.compatDir(ctx, bc)
        val work = File(compat, WORK).apply { deleteRecursively(); mkdirs() }
        try {
            val order = WinCatalog.order(item, installed(ctx, bc))
            val sh = StringBuilder()
            sh.append(
                """
                J=${q(work.absolutePath)}
                W=${'$'}COMPAT/pfx/drive_c/windows
                cp_dll() { # dir pola arch(win32|win64) sub
                  case ${'$'}3 in win32) t=syswow64 ;; *) t=system32 ;; esac
                  d=${'$'}W/${'$'}t${'$'}{4:+/${'$'}4}; mkdir -p "${'$'}d"
                  s=${'$'}1/${'$'}3; [ -d "${'$'}s" ] || s=${'$'}1
                  find "${'$'}s" -type f -iname "${'$'}2" | while IFS= read -r f; do rm -f "${'$'}d/${'$'}{f##*/}"; cp "${'$'}f" "${'$'}d/"; done
                }
                run_wine() {
                  wine_ "${'$'}@" &
                  p=${'$'}!; n=0
                  while kill -0 ${'$'}p 2>/dev/null && [ ${'$'}n -lt 900 ]; do sleep 1; n=${'$'}((n + 1)); done
                  kill ${'$'}p 2>/dev/null; wait ${'$'}p 2>/dev/null
                  n=0; while [ ${'$'}n -lt 300 ] && programs_left; do sleep 1; n=${'$'}((n + 1)); done
                }
                jstep() { [ -z "${'$'}{TINY_BIONIC_PREPARE_STATUS:-}" ] || printf 'J%s|%s\n' "${'$'}1" "${'$'}2" > "${'$'}TINY_BIONIC_PREPARE_STATUS"; }
                apply_reg() { run_wine regedit /S "${'$'}(winpath "${'$'}1")"; }

                """.trimIndent() + "\n",
            )
            // unduhan: 0..50 persen; pemasangan di Wine: 50..99
            val urls = order.flatMap { c -> c.steps.filter { it.action in setOf("install_exe", "install_msi", "archive_extract") && it.field("url").startsWith("https://") } }
            var fileNo = 0
            val total = urls.size.coerceAtLeast(1)
            val regs = StringBuilder()
            var regN = 0
            fun flushReg(sh: StringBuilder) {
                if (regs.isEmpty()) return
                val f = File(work, "r${regN++}.reg")
                f.writeText("Windows Registry Editor Version 5.00\r\n$regs")
                regs.setLength(0)
                sh.append("apply_reg ${q(f.absolutePath)}\n")
            }
            fun regKey(hive: String, key: String) = "\r\n[$hive\\$key]\r\n"
            fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
            order.forEachIndexed { ci, c ->
                val base = 50 + (ci * 49 / order.size)
                sh.append("jstep $base ${q("${c.name}: installing")}\n")
                val extracted = HashMap<String, File>()
                var source: File? = null
                var overrides = LinkedHashMap<String, String>()
                for (s in c.steps) {
                    when (s.action) {
                        "install_exe", "install_msi" -> {
                            flushReg(sh)
                            val url = s.field("url")
                            val name = url.substringBefore('?').substringAfterLast('/')
                            val f = File(work, "d${fileNo++}-$name")
                            TaskProgress.update("Downloading $name", ((fileNo - 1) * 50 / total))
                            WinDownload.file(url, f) { p -> TaskProgress.update(null, ((fileNo - 1 + p) * 50 / total).toInt()) }
                            val args = WinCatalog.silentArgs(c, s)
                            val env = s.obj.optJSONObject("environment")?.optString("WINEDLLOVERRIDES", "").orEmpty()
                            val pre = if (env.isNotEmpty()) "export WINEDLLOVERRIDES=\"\$WINEDLLOVERRIDES;${env.replace("\"", "")}\"; " else ""
                            val cmd = if (s.action == "install_msi") "run_wine msiexec /i \"\$(winpath ${q(f.absolutePath)})\" $args"
                            else "run_wine \"\$(winpath ${q(f.absolutePath)})\" $args"
                            sh.append("( $pre$cmd )\nrm -f ${q(f.absolutePath)}\n")
                        }
                        "archive_extract" -> {
                            val url = s.str("url")
                            if (url.startsWith("https://")) {
                                val name = url.substringBefore('?').substringAfterLast('/')
                                val dir = extracted.getOrPut(url) {
                                    val f = File(work, "d${fileNo++}-$name")
                                    TaskProgress.update("Downloading $name", ((fileNo - 1) * 50 / total))
                                    WinDownload.file(url, f) { p -> TaskProgress.update(null, ((fileNo - 1 + p) * 50 / total).toInt()) }
                                    File(work, "x${extracted.size}").also { extract(ctx, f, it) }.also { f.delete() }
                                }
                                source = dir
                            }
                        }
                        "copy_dll", "copy_file" -> {
                            val from = source ?: continue
                            val dest = s.str("dest").replace('\\', '/')
                            val arch = when (dest.substringBefore('/').lowercase()) { "win32", "syswow64" -> "win32"; else -> "win64" }
                            val sub = dest.substringAfter('/', "").trimEnd('/')
                            sh.append("cp_dll ${q(from.absolutePath)} ${q(s.str("file_name").ifEmpty { "*" })} $arch ${q(sub)}\n")
                        }
                        "override_dll" -> {
                            fun add(dll: String, type: String) { if (dll.isNotEmpty()) overrides[dll] = type.ifEmpty { "native,builtin" } }
                            add(s.str("dll"), s.str("type"))
                            s.obj.optJSONArray("bundle")?.let { b -> for (i in 0 until b.length()) b.getJSONObject(i).let { add(it.optString("value"), it.optString("data")) } }
                        }
                        "set_windows" -> s.str("version").takeIf { it.isNotEmpty() }?.let {
                            regs.append(regKey("HKEY_CURRENT_USER", "Software\\Wine")).append("\"Version\"=\"${esc(it)}\"\r\n")
                        }
                        "set_register_key" -> {
                            val full = s.str("key").replace("\\\\", "\\").trim('\\')
                            val hive = when (full.substringBefore('\\').uppercase()) { "HKLM", "HKEY_LOCAL_MACHINE" -> "HKEY_LOCAL_MACHINE"; "HKCU", "HKEY_CURRENT_USER" -> "HKEY_CURRENT_USER"; else -> null }
                            val data = s.str("data")
                            val value = s.str("value")
                            if (hive != null && value.isNotEmpty()) {
                                val v = when (s.str("type").uppercase()) {
                                    "REG_DWORD" -> "dword:%08x".format((data.removePrefix("0x").toLongOrNull(if (data.startsWith("0x")) 16 else 10) ?: 0L))
                                    else -> "\"${esc(data)}\""
                                }
                                regs.append(regKey(hive, full.substringAfter('\\', ""))).append("\"${esc(value)}\"=$v\r\n")
                            }
                        }
                        "register_dll" -> {
                            flushReg(sh)
                            s.str("dlls").split(',', ' ').filter { it.isNotBlank() }.forEach { sh.append("run_wine regsvr32 /s ${q(it.trim())}\n") }
                        }
                        // "uninstall" (Wine Mono) dan "delete_dlls" dilewati: berkas bawaan Wine sudah diganti saat DLL disalin
                    }
                }
                overrides.forEach { (dll, type) -> regs.append(regKey("HKEY_CURRENT_USER", "Software\\Wine\\DllOverrides")).append("\"${esc(dll)}\"=\"${esc(type)}\"\r\n") }
                flushReg(sh)
                sh.append("echo ${q(c.name)} >> \"\$COMPAT/$DB\"\n")
            }
            sh.append("jstep 99 'Finishing'\n")
            val job = File(work, "job.sh").apply { writeText(sh.toString()) }
            TaskProgress.update("Installing ${item.name}", 50)
            val ok = BionicWine.runJob(ctx, appId, job)
            if (!ok) throw IOException("The Wine prefix could not be prepared (is a Proton selected for this container?)")
            if (item.name !in installed(ctx, bc)) throw IOException("${item.name} did not finish; see the app log")
        } finally {
            work.deleteRecursively()
        }
    }

    private fun extract(ctx: Context, file: File, dest: File) {
        dest.mkdirs()
        val root = dest.canonicalFile
        val name = file.name.lowercase()
        fun safe(entry: String): File = File(root, entry).canonicalFile.also { if (!it.path.startsWith(root.path + File.separator)) throw IOException("Unsafe path: $entry") }
        if (name.endsWith(".zip")) {
            ZipInputStream(file.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    safe(e.name).apply { parentFile?.mkdirs() }.outputStream().use { z.copyTo(it) }
                }
            }
        } else {
            TarArchiveInputStream(BionicImport.decompress(file.inputStream())).use { tar ->
                while (true) {
                    val e = tar.nextTarEntry ?: break
                    if (!e.isFile) continue
                    safe(e.name.removePrefix("./")).apply { parentFile?.mkdirs() }.outputStream().use { tar.copyTo(it) }
                }
            }
        }
    }
}
