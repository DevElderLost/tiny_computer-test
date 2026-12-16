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
import com.example.tiny_computer.core.BionicContainers
import com.example.tiny_computer.core.BionicFex
import com.example.tiny_computer.core.BionicImport
import com.example.tiny_computer.core.BionicSettings
import com.example.tiny_computer.core.BionicWine
import com.example.tiny_computer.core.Cfg
import com.example.tiny_computer.core.TaskProgress
import com.example.tiny_computer.core.VulkanDrivers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Core Wine bionic: pasang (dari APK)/hapus core DroidDeck-Bionic (runtime, adapter Vulkan, preload, skrip) dan saklar global.
 * Core TIDAK membawa Proton, driver, prefix, DXVK/VKD3D: semuanya dipilih per container di [BionicContainerSettings].
 */
@Composable
fun BionicCoreGroup() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tool by remember { mutableStateOf(BionicWine.toolDir(ctx)?.name) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var enabled by remember { mutableStateOf(Cfg.bionicWine) }
    DeckGroup(
        "Core Wine bionic",
        help = "Menjalankan program Windows (.exe) dengan Wine/Proton bionic langsung di Android, tanpa proot. Core sudah ada di dalam " +
            "APK (runtime, adapter Vulkan, preload dan skrip peluncur dari DroidDeck-Bionic), jadi dipasang tanpa internet. " +
            "Proton, DXVK/VKD3D, FEX/Cross86, Turnip dan prefix dipilih atau diimpor per container.",
    ) {
        val bundled = remember { BionicWine.bundledCoreAvailable(ctx) }
        DeckInfoRow("Core", busy ?: tool ?: "belum terpasang")
        DeckActionRow(
            "Install bionic core",
            if (bundled) "Memasang core dari APK (tanpa unduhan); memasang ulang menggantikan core lama, prefix dan impor tetap."
            else "APK ini dibangun tanpa core bionic; bangun ulang lewat CI.",
            if (busy != null) "…" else if (tool == null) "Install" else "Install ulang",
        ) {
            if (busy != null) return@DeckActionRow
            error = null
            busy = "mulai…"
            scope.launch {
                val r = withContext(Dispatchers.IO) {
                    runCatching { BionicWine.install(ctx, { s -> busy = s }) }
                }
                r.onSuccess { tool = it }.onFailure { error = it.message ?: it.javaClass.simpleName }
                busy = null
            }
        }
        error?.let { DeckNote("Gagal: $it") }
        if (tool != null) {
            DeckSwitchRow("Pakai untuk shortcut .exe", "Mati = shortcut .exe memakai Wine di kontainer.", enabled) { enabled = it; Cfg.bionicWine = it }
            DeckActionRow("Hapus core dan semua prefix", "Data game di prefix SEMUA container ikut terhapus. Proton/DXVK impor dan daftar container tetap.", "Hapus") {
                if (busy != null) return@DeckActionRow
                scope.launch {
                    withContext(Dispatchers.IO) { BionicWine.remove(ctx) }
                    tool = null
                }
            }
        }
    }
}

/**
 * Setelan satu container Wine bionic (Proton, prefix, DXVK/VKD3D, emulator x86, Turnip, FEX, grafis). Dipakai di tab Containers
 * saat ikon setelan sebuah container ditekan. [onDeleted] dipanggil setelah container dihapus.
 */
@Composable
fun BionicContainerSettings(id: String, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val bc = remember(id) { BionicSettings(id) }
    var tool by remember { mutableStateOf(BionicWine.toolDir(ctx)?.name) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var gfx by remember(id) { mutableStateOf(bc.gfx) }
    val vortekOk = remember(tool) { BionicWine.vortekIcd(ctx) != null }
    val bundledWine = remember(tool) { BionicWine.toolDir(ctx)?.let { BionicWine.hasBundledWine(it) } == true }
    var name by remember(id) { mutableStateOf(BionicContainers.name(ctx, id)) }

    var wineSel by remember { mutableStateOf(bc.wineImport) }
    var fexSel by remember { mutableStateOf(bc.fexImport) }
    var fexPreset by remember { mutableStateOf(bc.fexPreset) }
    var fexOpts by remember(id) { mutableStateOf(BionicFex.custom(bc)) }
    var rev by remember { mutableStateOf(0) }
    var note by remember { mutableStateOf<String?>(null) }
    val wines = remember(rev) { BionicImport.wineList(ctx) }
    val fexes = remember(rev) { BionicImport.fexList(ctx) }

    var dxvkSel by remember { mutableStateOf(bc.dxvkImport) }
    var vkd3dSel by remember { mutableStateOf(bc.vkd3dImport) }
    val dxvks = remember(rev) { BionicImport.layerList(ctx, BionicImport.DXVK) }
    val vkd3ds = remember(rev) { BionicImport.layerList(ctx, BionicImport.VKD3D) }

    fun selectLayer(kind: String, name: String) {
        if (kind == BionicImport.DXVK) { dxvkSel = name; bc.dxvkImport = name }
        else { vkd3dSel = name; bc.vkd3dImport = name }
    }

    fun importLayer(kind: String, uri: android.net.Uri) {
        if (busy != null) return
        error = null
        busy = "mengimpor .wcp…"
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { TaskProgress.run("Mengimpor ${kind.uppercase()}") { BionicWine.killAll(ctx); BionicImport.importLayer(ctx, uri, kind) } }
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
                    TaskProgress.run(if (fex) "Mengimpor FEXCore" else "Memasang Proton") {
                        BionicWine.killAll(ctx)
                        if (fex) BionicImport.importFex(ctx, uri) else BionicImport.importWine(ctx, uri) to 0
                    }
                }
            }
            r.onSuccess { (name, lse) ->
                if (fex) { fexSel = name; bc.fexImport = name } else { wineSel = name; bc.wineImport = name }
                if (lse > 20 && !BionicImport.cpuHasLse()) {
                    note = "Peringatan: FEX ini berisi $lse instruksi LSE, sedangkan CPU perangkat tidak mendukung LSE. Kemungkinan crash (c000001d)."
                }
                rev++
            }.onFailure { error = it.message ?: it.javaClass.simpleName }
            busy = null
        }
    }
    var emuSel by remember { mutableStateOf(bc.cross86Import) }
    var wlForceSync by remember { mutableStateOf(bc.waylandForceSync) }
    var wlZeroCopy by remember { mutableStateOf(bc.waylandZeroCopy) }
    var wlSyncPresent by remember { mutableStateOf(bc.waylandSyncPresent) }
    var wlHideShell by remember { mutableStateOf(bc.hideShell) }
    var dxvkFps by remember { mutableStateOf(bc.dxvkFps) }
    var dxvkLat1 by remember { mutableStateOf(bc.dxvkLatency1) }
    var dxvkAsync by remember { mutableStateOf(bc.dxvkAsync) }
    var dxvkAsyncCache by remember { mutableStateOf(bc.dxvkAsyncCache) }
    var turnipSel by remember { mutableStateOf(bc.turnip) }
    val emus = remember(rev) { BionicImport.layerList(ctx, BionicImport.CROSS86) }
    val turnips = remember(rev) { VulkanDrivers.installedAndroid(ctx) }
    val emuPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            if (busy == null) {
                error = null
                busy = "mengimpor .wcp…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) {
                        runCatching { TaskProgress.run("Mengimpor Cross86") { BionicWine.killAll(ctx); BionicImport.importLayer(ctx, u, BionicImport.CROSS86) } }
                    }
                    r.onSuccess {
                        emuSel = it; bc.cross86Import = it; rev++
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
                    val r = withContext(Dispatchers.IO) { runCatching { TaskProgress.run("Mengimpor driver Turnip") { VulkanDrivers.importDriver(ctx, u) } } }
                    r.onSuccess { res ->
                        val id = res.androidId
                        if (id == null) error = "Bukan Turnip Android (adrenotools: meta.json + libraryName bionic aarch64)."
                        else { turnipSel = id; bc.turnip = id; rev++ }
                    }.onFailure { error = it.message ?: it.javaClass.simpleName }
                    busy = null
                }
            }
        }
    }
    val winePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) import(false, u) }
    val fexPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) import(true, u) }

    DeckGroup(
        if (id == BionicContainers.DEFAULT) "Container Default" else "Container: $name",
        help = "Setiap container punya prefix Wine sendiri dan memilih Proton, DXVK/VKD3D, emulator x86, Turnip serta opsi grafis sendiri. " +
            "Paket impor (Proton, DXVK, dll.) dipakai bersama; yang dipilih di sini hanya berlaku untuk container ini. " +
            "Shortcut memilih container di setelan Shortcut.",
    ) {
        if (tool == null) DeckNote("Core Wine bionic belum terpasang. Pasang dulu dari kartu Core di atas daftar container.")
        busy?.let { DeckInfoRow("Proses", it) }
        error?.let { DeckNote("Gagal: $it") }
        if (id != BionicContainers.DEFAULT) {
            DeckTextRow("Nama container", name) { v ->
                val n = v.trim()
                if (n.isNotEmpty()) { BionicContainers.rename(ctx, id, n); name = BionicContainers.name(ctx, id) }
            }
        }
        if (bc.wineImport.isEmpty() && !bundledWine) {
            DeckNote("Container ini belum punya Proton: pilih atau impor Proton (.wcp) di bawah. Tanpa itu shortcut tidak memakai Wine bionic.")
        }
            DeckChoiceRow(
                "Jalur grafis", null,
                listOf(
                    BionicWine.GFX_WAYLAND to "Wayland langsung",
                    BionicWine.GFX_ZINK to "Zink (WineD3D, X11)",
                    BionicWine.GFX_VORTEK to if (vortekOk) "Vortek" else "Vortek (klien bionic belum ada)",
                ),
                gfx,
            ) { gfx = it; bc.gfx = it }
            if (gfx == BionicWine.GFX_VORTEK && !vortekOk) {
                DeckNote("Klien Vortek bionic tidak ditemukan (files/bionic/vortek/libvulkan_vortek.so). Peluncuran jatuh ke jalur Wayland.")
            }
            DeckChoiceRow(
                "Proton", "Proton yang dipakai container ini (paket impor dipakai bersama semua container; prefix tetap milik container).",
                listOf("" to if (bundledWine) "Bawaan DroidDeck (paket lama)" else "— belum dipilih —") + wines.map { it to it }, wineSel,
            ) { wineSel = it; bc.wineImport = it }
            DeckActionRow("Import Proton (.wcp)", "Proton arm64ec, mis. hasil build proton-wayland-test.", "Import") {
                winePicker.launch(arrayOf("*/*"))
            }
            DeckChoiceRow(
                "FEX", "Menimpa libarm64ecfex.dll dan libwow64fex.dll.",
                listOf("" to if (bundledWine) "Bawaan" else "Tanpa (pakai emulator lain)") + fexes.map { it to it }, fexSel,
            ) { fexSel = it; bc.fexImport = it }
            DeckActionRow("Import FEXCore (.wcp)", "CPU tanpa LSE butuh FEX build ARMv8.0.", "Import") {
                fexPicker.launch(arrayOf("*/*"))
            }
            DeckChoiceRow(
                "Preset FEX",
                "Stabil/Kompatibel: TSO penuh, paling aman tetapi lambat. Cepat: TSO mati, game multithread bisa crash atau macet. " +
                    "FEX_* di env shortcut tetap menang.",
                BionicFex.CHOICES, fexPreset,
            ) { fexPreset = it; bc.fexPreset = it }
            if (fexPreset == "custom") {
                fun set(o: BionicFex.Opts) { fexOpts = o; BionicFex.saveCustom(bc, o) }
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
                DeckActionRow("Hapus Proton terpilih", "Paket Proton ini dihapus dari semua container yang memakainya.", "Hapus") {
                    if (busy != null) return@DeckActionRow
                    BionicImport.delete(ctx, false, wineSel)
                    wineSel = ""; bc.wineImport = ""; rev++
                }
            }
            if (fexSel.isNotEmpty()) {
                DeckActionRow("Hapus FEX terpilih", "Kembali ke FEX bawaan pada peluncuran berikutnya.", "Hapus") {
                    if (busy != null) return@DeckActionRow
                    BionicImport.delete(ctx, true, fexSel)
                    fexSel = ""; bc.fexImport = ""; rev++
                }
            }
            DeckChoiceRow(
                "DXVK (DX8–11)", null,
                listOf("" to if (bundledWine) "Bawaan" else "Tanpa (WineD3D)") + dxvks.map { it to it }, dxvkSel,
            ) { selectLayer(BionicImport.DXVK, it) }
            DeckActionRow("Import DXVK (.wcp)", "Mis. DXVK 1.10.3 bila versi 2.x gagal membuat device.", "Import") {
                dxvkPicker.launch(arrayOf("*/*"))
            }
            DeckChoiceRow(
                "VKD3D (DX12)", null,
                listOf("" to if (bundledWine) "Bawaan" else "Tanpa") + vkd3ds.map { it to it }, vkd3dSel,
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
            ) { turnipSel = it; bc.turnip = it }
            DeckActionRow("Import Turnip (.zip/.tzst)", "Turnip Android (adrenotools); tidak mengubah driver compositor.", "Import") {
                turnipPicker.launch(arrayOf("*/*"))
            }
            if (turnipSel.isNotEmpty() && turnipSel in turnips && turnipSel !in setOf("turnip25.1.0", "turnip-sdk36")) {
                DeckActionRow("Hapus Turnip terpilih", VulkanDrivers.label(ctx, turnipSel, false), "Hapus") {
                    if (busy != null) return@DeckActionRow
                    VulkanDrivers.removeAndroid(ctx, turnipSel)
                    turnipSel = ""; bc.turnip = ""; rev++
                }
            }
            DeckChoiceRow(
                "Emulator x86 (Cross86)",
                "Bergantian dengan FEX seperti Winlator: bila Cross86 dipilih, FEX tidak dipakai (setelan FEX diabaikan); pilih FEX untuk kembali. " +
                    "Berlaku 64-bit (ARM64EC) dan 32-bit (WoW64). Per shortcut: TINY_BIONIC_EMULATOR=fex atau cross86.",
                listOf("" to "FEX") + emus.map { it to it }, emuSel,
            ) { emuSel = it; bc.cross86Import = it }
            DeckActionRow("Import emulator x86 (.wcp)", "Paket Cross86 Winlator (cross86-arm64ec.dll + cross86-wow64.dll).", "Import") {
                emuPicker.launch(arrayOf("*/*"))
            }
            if (emuSel.isNotEmpty()) {
                DeckActionRow("Hapus emulator terpilih", "Kembali ke FEX pada peluncuran berikutnya.", "Hapus") {
                    if (busy != null) return@DeckActionRow
                    BionicImport.deleteLayer(ctx, BionicImport.CROSS86, emuSel)
                    emuSel = ""; bc.cross86Import = ""; rev++
                }
            }
            DeckToggleRow(
                "Sync Frame (Wayland langsung)",
                "WSI menunggu GPU selesai sebelum frame diserahkan (MESA_VK_WSI_DEBUG=forcesync). Mencegah frame setengah jadi/berkedip " +
                    "di kernel tanpa sinkron dma-buf. Env shortcut TINY_BIONIC_FORCESYNC=0/1 menimpa.",
                wlForceSync,
            ) { wlForceSync = it; bc.waylandForceSync = it }
            DeckToggleRow(
                "Zero-copy (Wayland langsung)",
                "Buffer game langsung di display layer tanpa salinan compositor. Berlaku di peluncuran berikutnya; efek layar (upscaler, CAS) " +
                    "menahan jalur ini. Env shortcut TINY_BIONIC_ZEROCOPY=0/1 menimpa.",
                wlZeroCopy,
            ) { wlZeroCopy = it; bc.waylandZeroCopy = it }
            DeckToggleRow(
                "Sembunyikan shell Wine (Wayland langsung)",
                "Tidak menggambar window explorer.exe (desktop virtual /desktop=..., wallpaper, taskbar): game menjadi satu-satunya window dan " +
                    "scene seukuran frame game, syarat zero-copy. Matikan bila ingin melihat taskbar/desktop Wine. " +
                    "Env shortcut TINY_BIONIC_HIDESHELL=0/1 menimpa.",
                wlHideShell,
            ) { wlHideShell = it; bc.hideShell = it }
            DeckToggleRow(
                "Sync Present (compositor)",
                "Mati (bawaan): scene polos dikirim lewat frame ring (sampai 3 frame di GPU, compositor tidak menunggu). Nyala: tiap scene " +
                    "menunggu GPU satu per satu seperti sebelum ring; pakai bila gambar robek/berkedip atau GPU tidak stabil. " +
                    "Berlaku di peluncuran berikutnya. Env shortcut TINY_BIONIC_SYNCPRESENT=0/1 menimpa.",
                wlSyncPresent,
            ) { wlSyncPresent = it; bc.waylandSyncPresent = it }
            DeckChoiceRow(
                "Batas FPS DXVK", "DXVK_FRAME_RATE + dxgi/d3d9.maxFrameRate. Env shortcut DXVK_FRAME_RATE=... menimpa.",
                listOf(0 to "Tanpa batas") + listOf(20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120).map { it to "$it FPS" },
                dxvkFps,
            ) { dxvkFps = it; bc.dxvkFps = it }
            DeckToggleRow("DXVK maxFrameLatency = 1", "Antrean frame terpendek: input lebih responsif, FPS bisa turun sedikit.", dxvkLat1) {
                dxvkLat1 = it; bc.dxvkLatency1 = it
            }
            DeckToggleRow("DXVK Async", "DXVK_ASYNC=1; hanya berpengaruh pada build DXVK async/gplasync.", dxvkAsync) {
                dxvkAsync = it; bc.dxvkAsync = it
            }
            DeckToggleRow("DXVK Async cache", "DXVK_GPLASYNCCACHE=1 (build gplasync).", dxvkAsyncCache) {
                dxvkAsyncCache = it; bc.dxvkAsyncCache = it
            }
        note?.let { DeckNote(it) }
        DeckActionRow("Reset prefix", "Menghapus prefix container ini (data game di dalamnya hilang); dibuat ulang saat peluncuran berikutnya.", "Reset") {
            if (busy != null) return@DeckActionRow
            scope.launch { withContext(Dispatchers.IO) { BionicContainers.resetPrefix(ctx, id) } }
        }
        if (id != BionicContainers.DEFAULT) {
            DeckActionRow("Hapus container", "Menghapus container beserta prefix-nya.", "Hapus") {
                if (busy != null) return@DeckActionRow
                scope.launch {
                    withContext(Dispatchers.IO) { BionicContainers.delete(ctx, id) }
                    onDeleted()
                }
            }
        }
    }
}
