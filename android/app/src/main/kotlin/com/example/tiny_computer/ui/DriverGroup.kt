package com.example.tiny_computer.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tiny_computer.vortek.VortekRenderer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.example.tiny_computer.R
import com.example.tiny_computer.core.Cfg
import com.example.tiny_computer.core.FreedrenoGl
import com.example.tiny_computer.core.VkFeatures
import com.example.tiny_computer.core.VulkanDrivers
import com.example.tiny_computer.core.ZinkDri3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val GL_GLADIO = "gladio"

/**
 * Impor + pilih driver seperti halaman Driver DroidDeck, dibagi per grup supaya tidak campur aduk:
 *  - Driver tampilan compositor (Android/Turnip) + tombol Impor: selalu tampil.
 *  - Vulkan guest (hanya saat GPU Turnip): Turnip di kontainer ATAU Vortek (Vortek hanya di X++; bila Vortek dipilih,
 *    driver Vulkan Linux disembunyikan karena ICD-nya diganti Vortek).
 *  - OpenGL guest (hanya saat GPU Turnip): Zink, Freedreno OpenGL, atau Gladio (Gladio hanya di X++ dan menggantikan
 *    Zink/Freedreno karena membawa libGL sendiri).
 * Berlaku pada peluncuran berikutnya.
 */
@Composable
fun DriverGroup(xpp: Boolean, turnipOn: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var linux by remember { mutableStateOf(VulkanDrivers.installedLinux(ctx)) }
    var android by remember { mutableStateOf(VulkanDrivers.installedAndroid(ctx)) }
    var linuxSel by remember { mutableStateOf(Cfg.linuxDriver) }
    var androidSel by remember { mutableStateOf(Cfg.androidDriver) }
    var vortekList by remember { mutableStateOf(VulkanDrivers.installedVortek(ctx)) }
    var vortekSel by remember { mutableStateOf(Cfg.vortekDriver) }
    var fdList by remember { mutableStateOf(FreedrenoGl.installed(ctx)) }
    var fdSel by remember { mutableStateOf(Cfg.freedrenoGl) }
    var fdBusy by remember { mutableStateOf(false) }
    var zkList by remember { mutableStateOf(ZinkDri3.installed(ctx)) }
    var zkSel by remember { mutableStateOf(Cfg.zinkDri3Id) }
    var zkBusy by remember { mutableStateOf(false) }
    var glSel by remember { mutableStateOf(Cfg.glDriver) }
    var vortek by remember { mutableStateOf(Cfg.vortek) }
    var wsiExt by remember { mutableStateOf(Cfg.vkWsiExt) }
    var gladio by remember { mutableStateOf(Cfg.gladio) }
    // Turnip Mesa bawaan APK mungkin baru selesai dipasang (MainApplication) saat halaman ini dibuka: muat ulang daftarnya.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { VulkanDrivers.installBundledLinux(ctx); FreedrenoGl.installBundled(ctx); ZinkDri3.installBundled(ctx) }
        linux = VulkanDrivers.installedLinux(ctx)
        fdList = FreedrenoGl.installed(ctx)
        zkList = ZinkDri3.installed(ctx)
    }
    var busy by remember { mutableStateOf(false) }
    var vortekBusy by remember { mutableStateOf(false) }

    // impor Vortek terpisah dari impor Turnip: disimpan di vortek_drivers, tidak muncul di pilihan driver compositor
    val vortekPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        vortekBusy = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { VulkanDrivers.importVortekDriver(ctx, uri) } }
            vortekBusy = false
            r.onSuccess { id ->
                Cfg.vortekDriver = id; vortekSel = id
                Cfg.vortekExtensions = "all" // daftar ekstensi milik driver sebelumnya tidak berlaku untuk driver baru
                vortekList = VulkanDrivers.installedVortek(ctx)
                Toast.makeText(ctx, ctx.getString(R.string.tc_drv_imported, VulkanDrivers.vortekLabel(ctx, id)), Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(ctx, ctx.getString(R.string.tc_drv_failed, it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show()
            }
        }
    }

    val fdPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        fdBusy = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { FreedrenoGl.importPackage(ctx, uri) } }
            fdBusy = false
            r.onSuccess { id ->
                Cfg.freedrenoGl = id; fdSel = id
                fdList = FreedrenoGl.installed(ctx)
                Toast.makeText(ctx, ctx.getString(R.string.tc_drv_imported, FreedrenoGl.label(ctx, id)), Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(ctx, ctx.getString(R.string.tc_drv_failed, it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show()
            }
        }
    }

    val zkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        zkBusy = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { ZinkDri3.importPackage(ctx, uri) } }
            zkBusy = false
            r.onSuccess { id ->
                Cfg.zinkDri3Id = id; zkSel = id
                zkList = ZinkDri3.installed(ctx)
                Toast.makeText(ctx, ctx.getString(R.string.tc_drv_imported, ZinkDri3.label(ctx, id)), Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(ctx, ctx.getString(R.string.tc_drv_failed, it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show()
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { VulkanDrivers.importDriver(ctx, uri) } }
            busy = false
            r.onSuccess { res ->
                res.linuxId?.let { Cfg.linuxDriver = it; linuxSel = it }
                res.androidId?.let { Cfg.androidDriver = it; androidSel = it }
                linux = VulkanDrivers.installedLinux(ctx)
                android = VulkanDrivers.installedAndroid(ctx)
                Toast.makeText(ctx, ctx.getString(R.string.tc_drv_imported, listOfNotNull(res.linuxId, res.androidId).joinToString(" + ")), Toast.LENGTH_LONG).show()
            }.onFailure {
                Toast.makeText(ctx, ctx.getString(R.string.tc_drv_failed, it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---- Driver tampilan compositor (Android / Turnip): berlaku di semua server dan mode GPU
    DeckGroup(stringResource(R.string.tc_gfx_compositor_group), help = stringResource(R.string.tc_drv_hint)) {
        DeckActionRow(
            stringResource(R.string.tc_drv_import), null,
            stringResource(if (busy) R.string.tc_drv_importing else R.string.tc_btn_import),
        ) { if (!busy) picker.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zstd", "*/*")) }
        DeckChoiceRow(
            stringResource(R.string.tc_drv_android), null,
            listOf("" to stringResource(R.string.tc_drv_auto)) + android.map { it to VulkanDrivers.label(ctx, it, false) },
            if (androidSel in android) androidSel else "",
        ) { androidSel = it; Cfg.androidDriver = it }
        // driver bawaan APK (turnip25.1.0 / turnip-sdk36) tidak dihapus; hanya hasil impor
        if (androidSel.isNotEmpty() && androidSel in android && androidSel !in BUNDLED) {
            DeckActionRow(stringResource(R.string.tc_drv_remove), VulkanDrivers.label(ctx, androidSel, false), stringResource(R.string.tc_btn_remove)) {
                VulkanDrivers.removeAndroid(ctx, androidSel); androidSel = ""; android = VulkanDrivers.installedAndroid(ctx)
            }
        }
    }

    // Vulkan dan OpenGL guest hanya dipakai bila GPU Turnip menyala (VirGL / Off tidak memakainya)
    if (!turnipOn) return

    // ---- Vulkan guest: Turnip di kontainer ATAU Vortek (saling menggantikan)
    val vortekOn = vortek
    DeckGroup(stringResource(R.string.tc_gfx_vulkan_group), help = stringResource(R.string.tc_gfx_vulkan_hint)) {
        DeckChoiceRow(
            stringResource(R.string.tc_gfx_vulkan_renderer), stringResource(R.string.tc_vortek_hint),
            listOf(false to stringResource(R.string.tc_gfx_vk_turnip), true to stringResource(R.string.tc_gfx_vk_vortek)),
            vortek,
        ) { vortek = it; Cfg.vortek = it }
        if (vortekOn) {
            DeckActionRow(
                stringResource(R.string.tc_vortek_import), stringResource(R.string.tc_vortek_import_hint),
                stringResource(if (vortekBusy) R.string.tc_drv_importing else R.string.tc_btn_import),
            ) { if (!vortekBusy) vortekPicker.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zstd", "*/*")) }
            // hanya driver hasil impor Vortek; driver Turnip compositor tidak ikut (tidak berbagi driver)
            val vortekCur = if (vortekSel in vortekList) vortekSel else ""
            DeckChoiceRow(
                stringResource(R.string.tc_vortek_driver), null,
                listOf("" to stringResource(R.string.tc_vortek_driver_system)) + vortekList.map { it to VulkanDrivers.vortekLabel(ctx, it) },
                vortekCur,
            ) {
                if (it != vortekCur) Cfg.vortekExtensions = "all"
                vortekSel = it; Cfg.vortekDriver = it
            }
            if (vortekCur.isNotEmpty()) {
                DeckActionRow(stringResource(R.string.tc_vortek_remove), VulkanDrivers.vortekLabel(ctx, vortekCur), stringResource(R.string.tc_btn_remove)) {
                    VulkanDrivers.removeVortek(ctx, vortekCur); vortekSel = ""; Cfg.vortekExtensions = "all"; vortekList = VulkanDrivers.installedVortek(ctx)
                }
            }
            DeckSwitchRow(
                stringResource(R.string.tc_vortek_mvp_title), stringResource(R.string.tc_vortek_mvp_hint),
                Cfg.vortekSpoofMultiViewport,
            ) { Cfg.vortekSpoofMultiViewport = it }
            VortekSettings(vortekCur)
        } else {
            // driver Vulkan Linux hanya berlaku bila Vortek tidak dipakai (Vortek mengganti ICD guest)
            DeckChoiceRow(
                stringResource(R.string.tc_drv_linux), null,
                listOf("" to stringResource(R.string.tc_drv_auto)) + linux.map { it to VulkanDrivers.label(ctx, it, true) },
                if (linuxSel in linux) linuxSel else "",
            ) { linuxSel = it; Cfg.linuxDriver = it }
            if (linuxSel.isNotEmpty() && linuxSel in linux) {
                DeckActionRow(stringResource(R.string.tc_drv_remove), VulkanDrivers.label(ctx, linuxSel, true), stringResource(R.string.tc_btn_remove)) {
                    VulkanDrivers.removeLinux(ctx, linuxSel); linuxSel = ""; linux = VulkanDrivers.installedLinux(ctx)
                }
            }
            // ekstensi WSI Mesa (present_id/present_wait/swapchain_maintenance1/hdr_metadata): hanya untuk Turnip kontainer dan butuh
            // lapisan VK_LAYER_TINY_features (hasil build CI); tanpa lapisan di APK, sakelar dinonaktifkan
            DeckSwitchRow(
                stringResource(R.string.tc_wsi_ext_title), stringResource(R.string.tc_wsi_ext_hint),
                wsiExt, enabled = VkFeatures.available(),
            ) { wsiExt = it; Cfg.vkWsiExt = it }
        }
    }

    // ---- OpenGL guest: Zink, Freedreno OpenGL, atau Gladio (satu pilihan; Gladio hanya di X++)
    val gladioOn = xpp && gladio
    DeckGroup(stringResource(R.string.tc_gfx_gl_group), help = stringResource(R.string.tc_gfx_gl_hint)) {
        DeckChoiceRow(
            stringResource(R.string.tc_gl_driver), if (gladioOn) stringResource(R.string.tc_gladio_hint) else null,
            listOf(
                FreedrenoGl.DRIVER_ZINK to stringResource(R.string.tc_gl_zink),
                FreedrenoGl.DRIVER_FREEDRENO to stringResource(R.string.tc_gl_freedreno),
            ) + (if (xpp) listOf(GL_GLADIO to stringResource(R.string.tc_gfx_gl_gladio)) else emptyList()),
            if (gladioOn) GL_GLADIO else glSel,
        ) {
            if (it == GL_GLADIO) { gladio = true; Cfg.gladio = true }
            else { gladio = false; Cfg.gladio = false; glSel = it; Cfg.glDriver = it }
        }
        // Zink custom (DRI3): menggantikan Zink rootfs bila terpasang dan menyala; mati/tidak ada paket = Zink rootfs (fallback).
        if (!gladioOn && glSel == FreedrenoGl.DRIVER_ZINK) {
            DeckSwitchRow(
                stringResource(R.string.tc_zdri3_title), stringResource(R.string.tc_zdri3_hint),
                Cfg.zinkDri3,
            ) { Cfg.zinkDri3 = it }
            DeckActionRow(
                stringResource(R.string.tc_zdri3_import), stringResource(R.string.tc_zdri3_import_hint),
                stringResource(if (zkBusy) R.string.tc_drv_importing else R.string.tc_btn_import),
            ) { if (!zkBusy) zkPicker.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zstd", "*/*")) }
            if (zkList.isNotEmpty()) {
                val zkCur = if (zkSel in zkList) zkSel else zkList.first()
                DeckChoiceRow(
                    stringResource(R.string.tc_zdri3_version), null,
                    zkList.map { it to ZinkDri3.label(ctx, it) },
                    zkCur,
                ) { zkSel = it; Cfg.zinkDri3Id = it }
                DeckActionRow(stringResource(R.string.tc_zdri3_remove), ZinkDri3.label(ctx, zkCur), stringResource(R.string.tc_btn_remove)) {
                    ZinkDri3.remove(ctx, zkCur); zkSel = ""; zkList = ZinkDri3.installed(ctx)
                }
            }
        }
        if (!gladioOn && glSel == FreedrenoGl.DRIVER_FREEDRENO) {
            DeckActionRow(
                stringResource(R.string.tc_fdgl_import), stringResource(R.string.tc_fdgl_hint),
                stringResource(if (fdBusy) R.string.tc_drv_importing else R.string.tc_btn_import),
            ) { if (!fdBusy) fdPicker.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zstd", "*/*")) }
            if (fdList.isNotEmpty()) {
                val fdCur = if (fdSel in fdList) fdSel else fdList.first()
                DeckChoiceRow(
                    stringResource(R.string.tc_fdgl_version), null,
                    fdList.map { it to FreedrenoGl.label(ctx, it) },
                    fdCur,
                ) { fdSel = it; Cfg.freedrenoGl = it }
                DeckActionRow(stringResource(R.string.tc_fdgl_remove), FreedrenoGl.label(ctx, fdCur), stringResource(R.string.tc_btn_remove)) {
                    FreedrenoGl.remove(ctx, fdCur); fdSel = ""; fdList = FreedrenoGl.installed(ctx)
                }
            }
        }
    }
}

/** Pengaturan renderer Vortek seperti dialog konfigurasi Vortek Winlator (kecuali Exposed Extensions); berlaku pada peluncuran berikutnya. */
@Composable
private fun VortekSettings(driverId: String) {
    var ver by remember { mutableStateOf(Cfg.vortekVkVersion) }
    DeckChoiceRow(
        stringResource(R.string.tc_vortek_vk_version), null,
        listOf("1.0", "1.1", "1.2", "1.3").map { it to it }, ver,
    ) { ver = it; Cfg.vortekVkVersion = it }
    var present by remember { mutableStateOf(Cfg.vortekPresentMode.toString()) }
    DeckChoiceRow(
        stringResource(R.string.tc_vortek_present), null,
        listOf("0" to "immediate", "1" to "mailbox", "2" to "fifo"), present,
    ) { present = it; Cfg.vortekPresentMode = it.toInt() }
    var fps by remember { mutableStateOf(Cfg.vortekFramerate.toString()) }
    DeckChoiceRow(
        stringResource(R.string.tc_vortek_fps), null,
        listOf("0" to stringResource(R.string.tc_vortek_no_limit)) + listOf(24, 30, 60, 120).map { it.toString() to it.toString() }, fps,
    ) { fps = it; Cfg.vortekFramerate = it.toInt() }
    var mem by remember { mutableStateOf(Cfg.vortekMaxMemory.toString()) }
    DeckChoiceRow(
        stringResource(R.string.tc_vortek_max_mem), null,
        listOf("0" to stringResource(R.string.tc_vortek_no_limit), "512" to "512 MB", "1024" to "1 GB", "2048" to "2 GB", "4096" to "4 GB",
            "6144" to "6 GB", "8192" to "8 GB", "12288" to "12 GB"), mem,
    ) { mem = it; Cfg.vortekMaxMemory = it.toInt() }
    var memType by remember { mutableStateOf(Cfg.vortekMemType.toString()) }
    DeckChoiceRow(
        stringResource(R.string.tc_vortek_mem_type), null,
        listOf("0" to stringResource(R.string.tc_vortek_auto), "1" to "Opaque FD", "2" to "DMA Buffer", "3" to "Native Hardware Buffer"), memType,
    ) { memType = it; Cfg.vortekMemType = it.toInt() }
    var cache by remember { mutableStateOf(Cfg.vortekImageCache.toString()) }
    DeckChoiceRow(
        stringResource(R.string.tc_vortek_image_cache), null,
        listOf(64, 128, 256, 512, 1024).map { it.toString() to "$it MB" }, cache,
    ) { cache = it; Cfg.vortekImageCache = it.toInt() }
    VortekExtensionsRow(driverId)
}

/** Exposed Extensions: dialog centang ekstensi device Vulkan yang diekspos Vortek ke guest ("all" = semua). */
@Composable
private fun VortekExtensionsRow(driverId: String) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    var stored by remember { mutableStateOf(Cfg.vortekExtensions) }
    var exts by remember { mutableStateOf<List<String>?>(null) }
    var open by remember { mutableStateOf(false) }
    // daftar dibaca dari driver host terpilih dan dibaca ulang setiap driver berganti (dulu selalu libvulkan sistem, dibaca sekali)
    LaunchedEffect(driverId) {
        exts = null
        exts = withContext(Dispatchers.IO) { VortekRenderer.deviceExtensions(ctx, driverId) }
        stored = Cfg.vortekExtensions
    }
    val list = exts
    val chosen = if (list == null || stored == "all") list?.size ?: 0 else stored.split(',').count { it in list }
    val summary = when {
        list == null -> stringResource(R.string.tc_vortek_ext_loading)
        list.isEmpty() -> stringResource(R.string.tc_vortek_ext_none)
        stored == "all" -> stringResource(R.string.tc_vortek_ext_all, list.size)
        else -> stringResource(R.string.tc_vortek_ext_some, chosen, list.size)
    }
    DeckRow(stringResource(R.string.tc_vortek_extensions), summary) {
        DeckButton(stringResource(R.string.tc_vortek_ext_choose), Modifier.widthIn(min = 96.dp), primary = false, enabled = !list.isNullOrEmpty()) { open = true }
    }
    if (open && !list.isNullOrEmpty()) {
        var picked by remember { mutableStateOf(if (stored == "all") list.toSet() else stored.split(',').filter { it in list }.toSet()) }
        AlertDialog(
            onDismissRequest = { open = false },
            containerColor = colors.surface,
            title = { Text(stringResource(R.string.tc_vortek_extensions), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground) },
            text = {
                ImmersiveWindow()
                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { picked = list.toSet() }) { Text(stringResource(R.string.tc_vortek_ext_select_all), color = pal.signal) }
                        TextButton(onClick = { picked = emptySet() }) { Text(stringResource(R.string.tc_vortek_ext_select_none), color = pal.signal) }
                    }
                    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                        for (name in list) {
                            Row(
                                Modifier.fillMaxWidth().clickable { picked = if (name in picked) picked - name else picked + name },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = name in picked, onCheckedChange = { picked = if (it) picked + name else picked - name },
                                    colors = CheckboxDefaults.colors(checkedColor = pal.signal, checkmarkColor = pal.onSignal),
                                )
                                Text(name, fontSize = 13.sp, color = colors.onBackground)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    // semua atau tidak ada yang dipilih = "all" (sama dengan Winlator: daftar kosong tidak disimpan)
                    val v = if (picked.isEmpty() || picked.size == list.size) "all" else list.filter { it in picked }.joinToString(",")
                    stored = v; Cfg.vortekExtensions = v; open = false
                }) { Text(stringResource(R.string.tc_btn_save), color = pal.signal) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.tc_btn_cancel), color = pal.signal) } },
        )
    }
}

private val BUNDLED = setOf("turnip25.1.0", "turnip-sdk36")
