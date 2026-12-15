package com.example.tiny_computer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.tiny_computer.core.BionicImport
import com.example.tiny_computer.core.BionicWine
import com.example.tiny_computer.core.Cfg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Wine bionic (DroidDeck-Bionic) untuk shortcut .exe: pasang/hapus paket, saklar, dan pilihan jalur grafis.
 * Berlaku pada peluncuran berikutnya. Per shortcut, jalur grafis bisa ditimpa dengan baris env TINY_BIONIC_GFX=...
 */
@Composable
fun BionicGroup() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tool by remember { mutableStateOf(BionicWine.toolDir(ctx)?.name) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var gfx by remember { mutableStateOf(Cfg.bionicGfx) }
    val vortekOk = remember(tool) { BionicWine.vortekIcd(ctx) != null }

    var wineSel by remember { mutableStateOf(Cfg.bionicWineImport) }
    var fexSel by remember { mutableStateOf(Cfg.bionicFexImport) }
    var rev by remember { mutableStateOf(0) }
    var note by remember { mutableStateOf<String?>(null) }
    val wines = remember(rev) { BionicImport.wineList(ctx) }
    val fexes = remember(rev) { BionicImport.fexList(ctx) }

    var dxvkSel by remember { mutableStateOf(Cfg.bionicDxvkImport) }
    var vkd3dSel by remember { mutableStateOf(Cfg.bionicVkd3dImport) }
    val dxvks = remember(rev) { BionicImport.layerList(ctx, BionicImport.DXVK) }
    val vkd3ds = remember(rev) { BionicImport.layerList(ctx, BionicImport.VKD3D) }

    fun selectLayer(kind: String, name: String) {
        if (kind == BionicImport.DXVK) { dxvkSel = name; Cfg.bionicDxvkImport = name }
        else { vkd3dSel = name; Cfg.bionicVkd3dImport = name }
    }

    fun importLayer(kind: String, uri: android.net.Uri) {
        if (busy != null) return
        error = null
        busy = "mengimpor .wcp…"
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { BionicWine.killAll(ctx); BionicImport.importLayer(ctx, uri, kind) }
            }
            r.onSuccess { selectLayer(kind, it); rev++ }.onFailure { error = it.message ?: it.javaClass.simpleName }
            busy = null
        }
    }
    val dxvkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) importLayer(BionicImport.DXVK, u) }
    val vkd3dPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) importLayer(BionicImport.VKD3D, u) }

    fun import(fex: Boolean, uri: android.net.Uri) {
        if (busy != null) return
        error = null
        note = null
        busy = "mengimpor .wcp…"
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    BionicWine.killAll(ctx)
                    if (fex) BionicImport.importFex(ctx, uri) else BionicImport.importWine(ctx, uri) to 0
                }
            }
            r.onSuccess { (name, lse) ->
                if (fex) { fexSel = name; Cfg.bionicFexImport = name } else { wineSel = name; Cfg.bionicWineImport = name }
                if (lse > 20 && !BionicImport.cpuHasLse()) {
                    note = "Peringatan: FEX ini berisi $lse instruksi LSE, sedangkan CPU perangkat tidak mendukung LSE. Kemungkinan crash (c000001d)."
                }
                rev++
            }.onFailure { error = it.message ?: it.javaClass.simpleName }
            busy = null
        }
    }
    val winePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) import(false, u) }
    val fexPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) import(true, u) }

    DeckGroup(
        "Wine bionic (tanpa proot)",
        help = "Menjalankan program Windows (.exe) dengan Wine/Proton bionic dari paket DroidDeck-Bionic langsung di Android, " +
            "tanpa proot. Xwayland dan compositor tetap dari kontainer. Paket diunduh dari rilis Droid-Deck/DroidDeck-Proton " +
            "dan diperiksa sha512-nya. Jalur grafis: Wayland langsung (bawaan), Zink (WineD3D/OpenGL di Xwayland), " +
            "atau Vortek (butuh klien Vortek bionic).",
    ) {
        DeckInfoRow("Paket", busy ?: tool ?: "belum terpasang")
        DeckActionRow(
            if (tool == null) "Pasang paket" else "Perbarui paket",
            "Unduhan besar; butuh internet dan ruang kosong beberapa GB.",
            if (busy != null) "…" else if (tool == null) "Pasang" else "Perbarui",
        ) {
            if (busy != null) return@DeckActionRow
            error = null
            busy = "mulai…"
            scope.launch {
                val r = withContext(Dispatchers.IO) {
                    runCatching { BionicWine.install(ctx) { s -> busy = s } }
                }
                r.onSuccess { tool = it }.onFailure { error = it.message ?: it.javaClass.simpleName }
                busy = null
            }
        }
        error?.let { DeckNote("Gagal: $it") }
        if (tool != null) {
            DeckSwitchRow("Pakai untuk shortcut .exe", "Mati = shortcut .exe memakai Wine di kontainer.", Cfg.bionicWine) { Cfg.bionicWine = it }
            DeckChoiceRow(
                "Jalur grafis", null,
                listOf(
                    BionicWine.GFX_WAYLAND to "Wayland langsung",
                    BionicWine.GFX_ZINK to "Zink (WineD3D, X11)",
                    BionicWine.GFX_VORTEK to if (vortekOk) "Vortek" else "Vortek (klien bionic belum ada)",
                ),
                gfx,
            ) { gfx = it; Cfg.bionicGfx = it }
            if (gfx == BionicWine.GFX_VORTEK && !vortekOk) {
                DeckNote("Klien Vortek bionic tidak ditemukan (files/bionic/vortek/libvulkan_vortek.so). Peluncuran jatuh ke jalur Wayland.")
            }
            DeckChoiceRow(
                "Proton", "Proton impor memakai prefix sendiri.",
                listOf("" to "Bawaan DroidDeck") + wines.map { it to it }, wineSel,
            ) { wineSel = it; Cfg.bionicWineImport = it }
            DeckActionRow("Import Proton (.wcp)", "Proton arm64ec, mis. hasil build proton-wayland-test.", "Import") {
                winePicker.launch(arrayOf("*/*"))
            }
            DeckChoiceRow(
                "FEX", "Menimpa libarm64ecfex.dll dan libwow64fex.dll.",
                listOf("" to "Bawaan") + fexes.map { it to it }, fexSel,
            ) { fexSel = it; Cfg.bionicFexImport = it }
            DeckActionRow("Import FEXCore (.wcp)", "CPU tanpa LSE butuh FEX build ARMv8.0.", "Import") {
                fexPicker.launch(arrayOf("*/*"))
            }
            if (wineSel.isNotEmpty()) {
                DeckActionRow("Hapus Proton terpilih", "Termasuk prefix-nya.", "Hapus") {
                    if (busy != null) return@DeckActionRow
                    BionicImport.delete(ctx, false, wineSel)
                    wineSel = ""; Cfg.bionicWineImport = ""; rev++
                }
            }
            if (fexSel.isNotEmpty()) {
                DeckActionRow("Hapus FEX terpilih", "Kembali ke FEX bawaan pada peluncuran berikutnya.", "Hapus") {
                    if (busy != null) return@DeckActionRow
                    BionicImport.delete(ctx, true, fexSel)
                    fexSel = ""; Cfg.bionicFexImport = ""; rev++
                }
            }
            DeckChoiceRow(
                "DXVK (DX8–11)", null,
                listOf("" to "Bawaan") + dxvks.map { it to it }, dxvkSel,
            ) { selectLayer(BionicImport.DXVK, it) }
            DeckActionRow("Import DXVK (.wcp)", "Mis. DXVK 1.10.3 bila versi 2.x gagal membuat device.", "Import") {
                dxvkPicker.launch(arrayOf("*/*"))
            }
            DeckChoiceRow(
                "VKD3D (DX12)", null,
                listOf("" to "Bawaan") + vkd3ds.map { it to it }, vkd3dSel,
            ) { selectLayer(BionicImport.VKD3D, it) }
            DeckActionRow("Import VKD3D (.wcp)", "VKD3D-Proton.", "Import") {
                vkd3dPicker.launch(arrayOf("*/*"))
            }
            if (dxvkSel.isNotEmpty()) {
                DeckActionRow("Hapus DXVK terpilih", "Kembali ke bawaan pada peluncuran berikutnya.", "Hapus") {
                    if (busy != null) return@DeckActionRow
                    BionicImport.deleteLayer(ctx, BionicImport.DXVK, dxvkSel)
                    selectLayer(BionicImport.DXVK, ""); rev++
                }
            }
            if (vkd3dSel.isNotEmpty()) {
                DeckActionRow("Hapus VKD3D terpilih", "Kembali ke bawaan pada peluncuran berikutnya.", "Hapus") {
                    if (busy != null) return@DeckActionRow
                    BionicImport.deleteLayer(ctx, BionicImport.VKD3D, vkd3dSel)
                    selectLayer(BionicImport.VKD3D, ""); rev++
                }
            }
            note?.let { DeckNote(it) }
            DeckActionRow("Hapus paket dan prefix", "Data game di prefix bionic ikut terhapus.", "Hapus") {
                if (busy != null) return@DeckActionRow
                scope.launch {
                    withContext(Dispatchers.IO) { BionicWine.remove(ctx) }
                    tool = null
                }
            }
        }
    }
}
