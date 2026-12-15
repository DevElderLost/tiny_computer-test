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
import com.example.tiny_computer.core.BionicFex
import com.example.tiny_computer.core.BionicImport
import com.example.tiny_computer.core.BionicWine
import com.example.tiny_computer.core.Cfg
import com.example.tiny_computer.core.VulkanDrivers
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
    var fexPreset by remember { mutableStateOf(Cfg.bionicFexPreset) }
    var fexOpts by remember { mutableStateOf(BionicFex.custom()) }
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
    var emuSel by remember { mutableStateOf(Cfg.bionicCross86Import) }
    var wlForceSync by remember { mutableStateOf(Cfg.bionicWaylandForceSync) }
    var wlZeroCopy by remember { mutableStateOf(Cfg.bionicWaylandZeroCopy) }
    var wlSyncPresent by remember { mutableStateOf(Cfg.bionicWaylandSyncPresent) }
    var wlHideShell by remember { mutableStateOf(Cfg.bionicHideShell) }
    var dxvkFps by remember { mutableStateOf(Cfg.bionicDxvkFps) }
    var dxvkLat1 by remember { mutableStateOf(Cfg.bionicDxvkLatency1) }
    var dxvkAsync by remember { mutableStateOf(Cfg.bionicDxvkAsync) }
    var dxvkAsyncCache by remember { mutableStateOf(Cfg.bionicDxvkAsyncCache) }
    var turnipSel by remember { mutableStateOf(Cfg.bionicTurnip) }
    val emus = remember(rev) { BionicImport.layerList(ctx, BionicImport.CROSS86) }
    val turnips = remember(rev) { VulkanDrivers.installedAndroid(ctx) }
    val emuPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            if (busy == null) {
                error = null
                busy = "mengimpor .wcp…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) {
                        runCatching { BionicWine.killAll(ctx); BionicImport.importLayer(ctx, u, BionicImport.CROSS86) }
                    }
                    r.onSuccess {
                        emuSel = it; Cfg.bionicCross86Import = it; rev++
                        val lse = BionicImport.layerLse(ctx, BionicImport.CROSS86, it)
                        if (lse > 20 && !BionicImport.cpuHasLse()) note = "Peringatan: Cross86 ini berisi $lse instruksi LSE, sedangkan CPU perangkat tidak mendukung LSE; saat dijalankan otomatis memakai FEX."
                    }.onFailure { error = it.message ?: it.javaClass.simpleName }
                    busy = null
                }
            }
        }
    }
    val turnipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            if (busy == null) {
                error = null
                busy = "mengimpor Turnip…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { VulkanDrivers.importDriver(ctx, u) } }
                    r.onSuccess { res ->
                        val id = res.androidId
                        if (id == null) error = "Bukan Turnip Android (adrenotools: meta.json + libraryName bionic aarch64)."
                        else { turnipSel = id; Cfg.bionicTurnip = id; rev++ }
                    }.onFailure { error = it.message ?: it.javaClass.simpleName }
                    busy = null
                }
            }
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
            DeckChoiceRow(
                "Preset FEX",
                "Stabil/Kompatibel: TSO penuh, paling aman tetapi lambat. Cepat: TSO mati, game multithread bisa crash atau macet. " +
                    "FEX_* di env shortcut tetap menang.",
                BionicFex.CHOICES, fexPreset,
            ) { fexPreset = it; Cfg.bionicFexPreset = it }
            if (fexPreset == "custom") {
                fun set(o: BionicFex.Opts) { fexOpts = o; BionicFex.saveCustom(o) }
                DeckToggleRow("TSO", "Urutan memori x86 (FEX_TSOENABLED). Biaya terbesar di CPU tanpa LSE.", fexOpts.tso) { set(fexOpts.copy(tso = it)) }
                DeckToggleRow("TSO vektor", "FEX_VECTORTSOENABLED", fexOpts.vectorTso) { set(fexOpts.copy(vectorTso = it)) }
                DeckToggleRow("TSO memcpy/memset", "FEX_MEMCPYSETTSOENABLED", fexOpts.memcpyTso) { set(fexOpts.copy(memcpyTso = it)) }
                DeckToggleRow("Half-barrier TSO", "FEX_HALFBARRIERTSOENABLED", fexOpts.halfBarrier) { set(fexOpts.copy(halfBarrier = it)) }
                DeckToggleRow("x87 presisi dikurangi", "Lebih cepat; beberapa game lama butuh presisi penuh (FEX_X87REDUCEDPRECISION).", fexOpts.x87Reduced) { set(fexOpts.copy(x87Reduced = it)) }
                DeckToggleRow("Multiblock", "Menggabungkan blok kode saat JIT (FEX_MULTIBLOCK).", fexOpts.multiblock) { set(fexOpts.copy(multiblock = it)) }
                DeckChoiceRow(
                    "Instruksi maksimum per blok", "Kecil = lebih stabil, besar = lebih cepat (FEX_MAXINST).",
                    BionicFex.MAX_INST.map { it to it.toString() }, fexOpts.maxInst,
                ) { set(fexOpts.copy(maxInst = it)) }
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
            DeckChoiceRow(
                "Turnip (bionic)",
                "Driver Vulkan khusus Wine bionic. Otomatis = ikut pilihan shortcut/global; bawaan APK: turnip25.1.0 (Adreno 7xx dan " +
                    "yang tak dikenal) atau turnip-sdk36 (8xx). Impor Turnip lain untuk versi berbeda.",
                listOf("" to "Otomatis") + turnips.map { it to VulkanDrivers.label(ctx, it, false) },
                if (turnipSel in turnips) turnipSel else "",
            ) { turnipSel = it; Cfg.bionicTurnip = it }
            DeckActionRow("Import Turnip (.zip/.tzst)", "Turnip Android (adrenotools); tidak mengubah driver compositor.", "Import") {
                turnipPicker.launch(arrayOf("*/*"))
            }
            if (turnipSel.isNotEmpty() && turnipSel in turnips && turnipSel !in setOf("turnip25.1.0", "turnip-sdk36")) {
                DeckActionRow("Hapus Turnip terpilih", VulkanDrivers.label(ctx, turnipSel, false), "Hapus") {
                    if (busy != null) return@DeckActionRow
                    VulkanDrivers.removeAndroid(ctx, turnipSel)
                    turnipSel = ""; Cfg.bionicTurnip = ""; rev++
                }
            }
            DeckChoiceRow(
                "Emulator x86 (Cross86)",
                "Bergantian dengan FEX seperti Winlator: bila Cross86 dipilih, FEX tidak dipakai (setelan FEX diabaikan); pilih FEX untuk kembali. " +
                    "Berlaku 64-bit (ARM64EC) dan 32-bit (WoW64). Per shortcut: TINY_BIONIC_EMULATOR=fex atau cross86.",
                listOf("" to "FEX") + emus.map { it to it }, emuSel,
            ) { emuSel = it; Cfg.bionicCross86Import = it }
            DeckActionRow("Import emulator x86 (.wcp)", "Paket Cross86 Winlator (cross86-arm64ec.dll + cross86-wow64.dll).", "Import") {
                emuPicker.launch(arrayOf("*/*"))
            }
            if (emuSel.isNotEmpty()) {
                DeckActionRow("Hapus emulator terpilih", "Kembali ke FEX pada peluncuran berikutnya.", "Hapus") {
                    if (busy != null) return@DeckActionRow
                    BionicImport.deleteLayer(ctx, BionicImport.CROSS86, emuSel)
                    emuSel = ""; Cfg.bionicCross86Import = ""; rev++
                }
            }
            DeckToggleRow(
                "Sync Frame (Wayland langsung)",
                "WSI menunggu GPU selesai sebelum frame diserahkan (MESA_VK_WSI_DEBUG=forcesync). Mencegah frame setengah jadi/berkedip " +
                    "di kernel tanpa sinkron dma-buf. Env shortcut TINY_BIONIC_FORCESYNC=0/1 menimpa.",
                wlForceSync,
            ) { wlForceSync = it; Cfg.bionicWaylandForceSync = it }
            DeckToggleRow(
                "Zero-copy (Wayland langsung)",
                "Buffer game langsung di display layer tanpa salinan compositor. Berlaku di peluncuran berikutnya; efek layar (upscaler, CAS) " +
                    "menahan jalur ini. Env shortcut TINY_BIONIC_ZEROCOPY=0/1 menimpa.",
                wlZeroCopy,
            ) { wlZeroCopy = it; Cfg.bionicWaylandZeroCopy = it }
            DeckToggleRow(
                "Sembunyikan shell Wine (Wayland langsung)",
                "Tidak menggambar window explorer.exe (desktop virtual /desktop=..., wallpaper, taskbar): game menjadi satu-satunya window dan " +
                    "scene seukuran frame game, syarat zero-copy. Matikan bila ingin melihat taskbar/desktop Wine. " +
                    "Env shortcut TINY_BIONIC_HIDESHELL=0/1 menimpa.",
                wlHideShell,
            ) { wlHideShell = it; Cfg.bionicHideShell = it }
            DeckToggleRow(
                "Sync Present (compositor)",
                "Mati (bawaan): scene polos dikirim lewat frame ring (sampai 3 frame di GPU, compositor tidak menunggu). Nyala: tiap scene " +
                    "menunggu GPU satu per satu seperti sebelum ring; pakai bila gambar robek/berkedip atau GPU tidak stabil. " +
                    "Berlaku di peluncuran berikutnya. Env shortcut TINY_BIONIC_SYNCPRESENT=0/1 menimpa.",
                wlSyncPresent,
            ) { wlSyncPresent = it; Cfg.bionicWaylandSyncPresent = it }
            DeckChoiceRow(
                "Batas FPS DXVK", "DXVK_FRAME_RATE + dxgi/d3d9.maxFrameRate. Env shortcut DXVK_FRAME_RATE=... menimpa.",
                listOf(0 to "Tanpa batas") + listOf(20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120).map { it to "$it FPS" },
                dxvkFps,
            ) { dxvkFps = it; Cfg.bionicDxvkFps = it }
            DeckToggleRow("DXVK maxFrameLatency = 1", "Antrean frame terpendek: input lebih responsif, FPS bisa turun sedikit.", dxvkLat1) {
                dxvkLat1 = it; Cfg.bionicDxvkLatency1 = it
            }
            DeckToggleRow("DXVK Async", "DXVK_ASYNC=1; hanya berpengaruh pada build DXVK async/gplasync.", dxvkAsync) {
                dxvkAsync = it; Cfg.bionicDxvkAsync = it
            }
            DeckToggleRow("DXVK Async cache", "DXVK_GPLASYNCCACHE=1 (build gplasync).", dxvkAsyncCache) {
                dxvkAsyncCache = it; Cfg.bionicDxvkAsyncCache = it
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
