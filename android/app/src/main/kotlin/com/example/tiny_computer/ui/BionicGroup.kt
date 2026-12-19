package com.example.tiny_computer.ui

import android.widget.Toast
import androidx.compose.runtime.produceState
import com.example.tiny_computer.core.WinCatalog
import com.example.tiny_computer.core.WinInstaller
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.tiny_computer.core.BionicContainers
import com.example.tiny_computer.core.BionicFex
import com.example.tiny_computer.core.BionicImport
import com.example.tiny_computer.core.BionicLocale
import com.example.tiny_computer.core.BionicSettings
import com.example.tiny_computer.core.BionicWine
import com.example.tiny_computer.core.Cfg
import com.example.tiny_computer.core.TaskProgress
import com.example.tiny_computer.core.VulkanDrivers
import com.example.tiny_computer.core.WinComponents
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
        help = "Runs Windows programs (.exe) with bionic Wine/Proton directly on Android, without proot. The core is already inside the " +
            "APK (runtime, Vulkan adapter, preload and launcher scripts from DroidDeck-Bionic), so it installs without internet. " +
            "Proton, DXVK/VKD3D, FEX/Cross86, Turnip and the prefix are selected or imported per container.",
    ) {
        val bundled = remember { BionicWine.bundledCoreAvailable(ctx) }
        DeckInfoRow("Core", busy ?: tool ?: "not installed")
        DeckActionRow(
            "Install bionic core",
            if (bundled) "Install core from the APK (no download); reinstalling replaces the old core, prefixes and imports are kept."
            else "This APK was built without the bionic core; rebuild it through CI.",
            if (busy != null) "…" else if (tool == null) "Install" else "Reinstall",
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
        error?.let { DeckNote("Failed: $it") }
        if (tool != null) {
            DeckSwitchRow("Use for .exe shortcuts", "Off = .exe shortcuts use the Wine inside the container.", enabled) { enabled = it; Cfg.bionicWine = it }
            DeckActionRow("Delete core and all prefixes", "Game data in the prefixes of ALL containers will also be deleted. Imported Proton/DXVK and the container list are kept.", "Delete") {
                if (busy != null) return@DeckActionRow
                scope.launch {
                    withContext(Dispatchers.IO) { BionicWine.remove(ctx) }
                    tool = null
                }
            }
        }
    }
}

/** Bagian setelan yang ditampilkan (dialog Shortcut membaginya per tab). */
enum class BionicSection {
    /** Semua setelan. */ ALL,
    GENERAL, EMULATION, VIDEO, COMPONENTS, CONTROLLER, AUDIO, STORAGE, ENVIRONMENT, ADVANCED,
}

/**
 * Setelan satu container Wine bionic (Proton, prefix, DXVK/VKD3D, emulator x86, Turnip, FEX, grafis). Dipakai di tab Containers
 * saat ikon setelan sebuah container ditekan. [onDeleted] dipanggil setelah container dihapus.
 */
@Composable
fun BionicContainerSettings(id: String, onDeleted: () -> Unit, appId: String? = null, section: BionicSection = BionicSection.ALL) {
    fun show(part: BionicSection) = section == BionicSection.ALL || section == part
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val bc = remember(id, appId) { BionicSettings(id, appId) }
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
    val boxes = remember { BionicImport.layerList(ctx, BionicImport.BOX) }
    var boxSel by remember { mutableStateOf(bc.boxImport) }
    var cpu by remember { mutableStateOf(bc.cpuList) }
    var startup by remember { mutableStateOf(bc.startup) }
    var winComp by remember { mutableStateOf(bc.winComponents) }
    var videoDec by remember { mutableStateOf(bc.videoDecoder) }
    var localeSel by remember(id) { mutableStateOf(BionicLocale.normalize(bc.locale)) }
    var cjkFonts by remember(id) { mutableStateOf(bc.cjkFonts) }
    var softDec by remember { mutableStateOf(bc.softwareDecoding) }
    var catQuery by remember { mutableStateOf("") }
    var envVars by remember { mutableStateOf(bc.envVars) }
    var glDrv by remember { mutableStateOf(bc.glDriver) }
    var ntsync by remember { mutableStateOf(bc.ntsync) }
    var padBackend by remember { mutableStateOf(bc.padBackend) }
    var xinputOn by remember { mutableStateOf(bc.xinputEnabled) }
    var xinputExcl by remember { mutableStateOf(bc.exclusiveXInput) }
    var wineDebug by remember { mutableStateOf(bc.wineDebug) }
    var audioDrv by remember { mutableStateOf(bc.audioDriver) }
    var audioBuf by remember { mutableStateOf(bc.audioBufferMs) }
    var audioApi by remember { mutableStateOf(bc.audioApi) }
    var oboeBuf by remember { mutableStateOf(bc.oboeBuffer) }
    var pulseLat by remember { mutableStateOf(bc.pulseLatency) }

    if (section == BionicSection.ENVIRONMENT) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) { BionicEnvEditor(envVars) { envVars = it; bc.envVars = it } }
        return
    }

    DeckGroup(
        if (appId != null) "Wine bionic (this shortcut)" else if (id == BionicContainers.DEFAULT) "Container Default" else "Container: $name",
        help = "Each container has its own Wine prefix and picks its own Proton, DXVK/VKD3D, x86 emulator, Turnip and graphics options. " +
            "Imported packages (Proton, DXVK, etc.) are shared; the selection here applies only to this container. " +
            "Shortcuts pick a container in the Shortcut settings.",
    ) {
        if (tool == null) DeckNote("The bionic Wine core is not installed yet. Install it first from the Core card above the container list.")
        busy?.let { DeckInfoRow("Proses", it) }
        error?.let { DeckNote("Failed: $it") }
        if (appId == null && id != BionicContainers.DEFAULT) {
            DeckTextRow("Container name", name) { v ->
                val n = v.trim()
                if (n.isNotEmpty()) { BionicContainers.rename(ctx, id, n); name = BionicContainers.name(ctx, id) }
            }
        }
        if (bc.wineImport.isEmpty() && !bundledWine) {
            DeckNote("This container has no Proton yet: install a Proton in Components, then select it below. Without it the shortcut does not use bionic Wine.")
        }
        if (show(BionicSection.GENERAL)) {
            DeckChoiceRow(
                "Graphics path", null,
                listOf(
                    BionicWine.GFX_WAYLAND to "Direct Wayland",
                    BionicWine.GFX_ZINK to "Zink (WineD3D, X11)",
                    BionicWine.GFX_VORTEK to if (vortekOk) "Vortek" else "Vortek (no bionic client yet)",
                ),
                gfx,
            ) { gfx = it; bc.gfx = it }
            if (gfx == BionicWine.GFX_VORTEK && !vortekOk) {
                DeckNote("Bionic Vortek client not found (files/bionic/vortek/libvulkan_vortek.so). The launch falls back to the Wayland path.")
            }
            if (appId == null) DeckChoiceRow(
                "Proton", "Proton used by this container (imported packages are shared by all containers; the prefix belongs to the container).",
                listOf("" to if (bundledWine) "DroidDeck default (old package)" else "— not selected —") + wines.map { it to it }, wineSel,
            ) { wineSel = it; bc.wineImport = it }
            DeckChoiceRow(
                "Locale (LC_ALL)",
                "Wine locale, like Winlator. Japanese, Korean and Chinese locales select the matching ANSI code page for non-Unicode games.",
                listOf("" to "Default") + BionicLocale.LIST.map { "$it.UTF-8" to it },
                localeSel,
            ) { localeSel = it; bc.locale = it }
            DeckToggleRow(
                "CJK font fallback",
                "Links the Android system CJK font into the prefix so Chinese, Japanese and Korean text is not drawn as boxes. Applies on the next launch.",
                cjkFonts,
            ) { cjkFonts = it; bc.cjkFonts = it }
        }
        if (show(BionicSection.EMULATION)) {
            DeckChoiceRow(
                "FEX", "Overwrites libarm64ecfex.dll and libwow64fex.dll.",
                listOf("" to if (bundledWine) "Default" else "None (use another emulator)") + fexes.map { it to it }, fexSel,
            ) { fexSel = it; bc.fexImport = it }
            DeckChoiceRow(
                "Preset FEX",
                "Stable/Compatible: full TSO, safest but slow. Fast: TSO off, multithreaded games may crash or hang. " +
                    "FEX_* in the shortcut env still takes priority.",
                BionicFex.CHOICES, fexPreset,
            ) { fexPreset = it; bc.fexPreset = it }
            if (fexPreset == "custom") {
                fun set(o: BionicFex.Opts) { fexOpts = o; BionicFex.saveCustom(bc, o) }
                DeckToggleRow("TSO", "x86 memory ordering (FEX_TSOENABLED). The biggest cost on CPUs without LSE.", fexOpts.tso) { set(fexOpts.copy(tso = it)) }
                DeckToggleRow("TSO vektor", "FEX_VECTORTSOENABLED", fexOpts.vectorTso) { set(fexOpts.copy(vectorTso = it)) }
                DeckToggleRow("TSO memcpy/memset", "FEX_MEMCPYSETTSOENABLED", fexOpts.memcpyTso) { set(fexOpts.copy(memcpyTso = it)) }
                DeckToggleRow("Half-barrier TSO", "FEX_HALFBARRIERTSOENABLED", fexOpts.halfBarrier) { set(fexOpts.copy(halfBarrier = it)) }
                DeckToggleRow("Reduced x87 precision", "Faster; some older games need full precision (FEX_X87REDUCEDPRECISION).", fexOpts.x87Reduced) { set(fexOpts.copy(x87Reduced = it)) }
                DeckToggleRow("Multiblock", "Merges code blocks during JIT (FEX_MULTIBLOCK).", fexOpts.multiblock) { set(fexOpts.copy(multiblock = it)) }
                DeckChoiceRow(
                    "Max instructions per block", "Smaller = more stable, larger = faster (FEX_MAXINST).",
                    BionicFex.MAX_INST.map { it to it.toString() }, fexOpts.maxInst,
                ) { set(fexOpts.copy(maxInst = it)) }
            }
        }
        if (show(BionicSection.VIDEO)) {
            DeckChoiceRow(
                "DXVK (DX8–11)", null,
                listOf("" to if (bundledWine) "Default" else "None (WineD3D)") + dxvks.map { it to it }, dxvkSel,
            ) { selectLayer(BionicImport.DXVK, it) }
            DeckChoiceRow(
                "VKD3D (DX12)", null,
                listOf("" to if (bundledWine) "Default" else "None") + vkd3ds.map { it to it }, vkd3dSel,
            ) { selectLayer(BionicImport.VKD3D, it) }
            DeckChoiceRow(
                "Turnip (bionic)",
                "Vulkan driver for bionic Wine. Auto = follow the shortcut/global choice; APK built-ins: turnip25.1.0 (Adreno 7xx and " +
                    "unknown ones) or turnip-sdk36 (8xx). Import another Turnip for a different version.",
                listOf("" to "Auto") + turnips.map { it to VulkanDrivers.label(ctx, it, false) },
                if (turnipSel in turnips) turnipSel else "",
            ) { turnipSel = it; bc.turnip = it }
        }
        if (show(BionicSection.EMULATION)) {
            DeckChoiceRow(
                "x86 emulator",
                "FEX (64 and 32-bit), Box (32-bit only, FEX stays for 64-bit) or Cross86 (both). Install packages in Components.",
                listOf("" to "FEX") + boxes.map { "box:$it" to "Box: $it" } + emus.map { "x86:$it" to "Cross86: $it" },
                if (emuSel.isNotEmpty()) "x86:$emuSel" else if (boxSel.isNotEmpty()) "box:$boxSel" else "",
            ) {
                emuSel = if (it.startsWith("x86:")) it.drop(4) else ""; bc.cross86Import = emuSel
                boxSel = if (it.startsWith("box:")) it.drop(4) else ""; bc.boxImport = boxSel
            }
            val cores = cpu.split(',').mapNotNull { it.toIntOrNull() }.toSet()
                .ifEmpty { (0 until Runtime.getRuntime().availableProcessors()).toSet() }
            DeckNote("CPU cores")
            for (i in 0 until Runtime.getRuntime().availableProcessors()) {
                DeckToggleRow("CPU $i", null, i in cores) { on ->
                    val next = if (on) cores + i else cores - i
                    if (next.isNotEmpty()) {
                        cpu = if (next.size == Runtime.getRuntime().availableProcessors()) "" else next.sorted().joinToString(",")
                        bc.cpuList = cpu
                    }
                }
            }
            DeckChoiceRow(
                "Startup selection", "Which Wine services are loaded at startup.",
                listOf("normal" to "Normal (all services)", "essential" to "Essential (essential services only)",
                    "aggressive" to "Aggressive (stop services)"),
                startup,
            ) { startup = it; bc.startup = it }
        }
        if (show(BionicSection.COMPONENTS)) {
            // Codec video seperti Winlator: dipilih terpisah dari DLL komponen
            DeckNote("Video codec")
            DeckChoiceRow(
                "Built-in decoder",
                "GStreamer is the Wine default. FFmpeg (winedmo) sets WINE_USE_DMO=1; try it when videos stay black or crash with GStreamer.",
                listOf("gstreamer" to "GStreamer", "ffmpeg" to "FFmpeg (winedmo)"),
                videoDec,
            ) { videoDec = it; bc.videoDecoder = it }
            DeckToggleRow(
                "Software decoding",
                "Skips the DXGI device manager (WINE_DO_NOT_CREATE_DXGI_DEVICE_MANAGER=1) so games decode video on the CPU. Fixes green or black video on some GPUs.",
                softDec,
            ) { softDec = it; bc.softwareDecoding = it }
            DeckNote("Windows components (on = native Windows DLLs, off = Wine builtin)")
            val comps = remember { WinComponents.available(ctx) }
            if (comps.isEmpty()) DeckNote("This APK has no assets/wincomponents.")
            val enabled = winComp.split(',').filter { it.isNotEmpty() }.toSet()
            comps.forEach { c ->
                DeckToggleRow(c, null, c in enabled) { on ->
                    winComp = (if (on) enabled + c else enabled - c).joinToString(",")
                    bc.winComponents = winComp
                }
            }
            WinCatalogGroup(bc, catQuery) { catQuery = it }
        }
        if (show(BionicSection.VIDEO)) {
            DeckToggleRow(
                "Sync Frame (direct Wayland)",
                "WSI waits for the GPU to finish before handing over the frame (MESA_VK_WSI_DEBUG=forcesync). Prevents half-rendered/flickering frames " +
                    "on kernels without dma-buf sync. Shortcut env TINY_BIONIC_FORCESYNC=0/1 overrides.",
                wlForceSync,
            ) { wlForceSync = it; bc.waylandForceSync = it }
            DeckToggleRow(
                "Zero-copy (direct Wayland)",
                "Game buffers go straight to the display layer without a compositor copy. Applies on the next launch; screen effects (upscaler, CAS) " +
                    "block this path. Shortcut env TINY_BIONIC_ZEROCOPY=0/1 overrides.",
                wlZeroCopy,
            ) { wlZeroCopy = it; bc.waylandZeroCopy = it }
            DeckToggleRow(
                "Hide Wine shell (direct Wayland)",
                "Does not draw the explorer.exe window (virtual desktop /desktop=..., wallpaper, taskbar): the game becomes the only window and " +
                    "the scene matches the game frame size, as zero-copy requires. Turn off to see the Wine taskbar/desktop. " +
                    "Shortcut env TINY_BIONIC_HIDESHELL=0/1 overrides.",
                wlHideShell,
            ) { wlHideShell = it; bc.hideShell = it }
            DeckToggleRow(
                "Sync Present (compositor)",
                "Off (default): plain scenes are sent through the frame ring (up to 3 frames on the GPU, the compositor does not wait). On: each scene " +
                    "waits for the GPU one by one as before the ring; use it if the image tears/flickers or the GPU is unstable. " +
                    "Applies on the next launch. Shortcut env TINY_BIONIC_SYNCPRESENT=0/1 overrides.",
                wlSyncPresent,
            ) { wlSyncPresent = it; bc.waylandSyncPresent = it }
            DeckChoiceRow(
                "DXVK FPS limit", "DXVK_FRAME_RATE + dxgi/d3d9.maxFrameRate. Shortcut env DXVK_FRAME_RATE=... overrides.",
                listOf(0 to "Unlimited") + listOf(20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120).map { it to "$it FPS" },
                dxvkFps,
            ) { dxvkFps = it; bc.dxvkFps = it }
            DeckToggleRow("DXVK maxFrameLatency = 1", "Shortest frame queue: more responsive input, FPS may drop slightly.", dxvkLat1) {
                dxvkLat1 = it; bc.dxvkLatency1 = it
            }
            DeckToggleRow("DXVK Async", "DXVK_ASYNC=1; only affects DXVK async/gplasync builds.", dxvkAsync) {
                dxvkAsync = it; bc.dxvkAsync = it
            }
            DeckToggleRow("DXVK Async cache", "DXVK_GPLASYNCCACHE=1 (build gplasync).", dxvkAsyncCache) {
                dxvkAsyncCache = it; bc.dxvkAsyncCache = it
            }
        val glZink = remember { com.example.tiny_computer.core.BionicOpenGl.available(ctx, "zink") }
        val glFd = remember { com.example.tiny_computer.core.BionicOpenGl.available(ctx, "freedreno") }
        DeckChoiceRow(
            "OpenGL driver",
            "Auto: the OpenGL of the Proton/core (Zink). Zink / Freedreno: Mesa packages from Winlator-Ludashi, placed first in the library path so they " +
                "work with any Proton. Freedreno (kgsl) does not work with Wayland EGL (needs a DRM render node), so with the direct Wayland graphics path Zink is used " +
                "instead (same as Winlator); Freedreno is only effective with the Zink/Vortek (X11) graphics path. A driver missing from the APK falls back to Auto. Applies on the next launch.",
            listOf(
                "auto" to "Auto (package)",
                "zink" to if (glZink) "Zink (Mesa 24.3, Winlator)" else "Zink (not in APK)",
                "freedreno" to if (glFd) "Freedreno (Mesa 26.3, Winlator)" else "Freedreno (not in APK)",
            ),
            glDrv,
        ) { glDrv = it; bc.glDriver = it }
        DeckToggleRow("NTSYNC (user-space)", "WINENTSYNC=1: Wine NT sync in user space (Android has no /dev/ntsync). Default on.", ntsync) { ntsync = it; bc.ntsync = it }
        }
        if (show(BionicSection.CONTROLLER)) {
        DeckChoiceRow(
            "Controller backend (winebus)",
            "Which Wine bus reads the virtual pad. Auto = Wine default (SDL + evdev + hidraw). evdev = /dev/input only. hidraw = /dev/hidraw* only (Steam Deck pad mode). " +
                "SDL only = no evdev/hidraw. evdev needs a fake sysfs, so on direct Wayland SDL is the one that usually works. Applies on the next launch. " +
                "Shortcut env TINY_BIONIC_PAD_BACKEND=auto|evdev|hidraw|sdl overrides.",
            listOf("auto" to "Auto", "evdev" to "evdev", "hidraw" to "hidraw", "sdl" to "SDL only"), padBackend,
        ) { padBackend = it; bc.padBackend = it }
        DeckToggleRow(
            "XInput",
            "Off = Disable XInput (Winlator): the pad is a plain HID/DirectInput joystick and XInput reports no controller. For games that only look at DirectInput. " +
                "Shortcut env TINY_BIONIC_XINPUT=on/off overrides.",
            xinputOn,
        ) { xinputOn = it; bc.xinputEnabled = it }
        DeckToggleRow(
            "Exclusive XInput",
            "On = hide the pad from DirectInput so a game that supports both uses only XInput (Winlator Exclusive XInput). Turn off for games that need DInput " +
                "(e.g. Rayman Origins). Ignored while XInput is off. Shortcut env TINY_BIONIC_XINPUT_EXCLUSIVE=0/1 overrides.",
            xinputExcl,
            enabled = xinputOn,
        ) { xinputExcl = it; bc.exclusiveXInput = it }
        }
        if (show(BionicSection.ADVANCED)) {
        DeckChoiceRow(
            "Wine log level", "Less logging is lighter: Off = WINEDEBUG=-all. Crash map adds +seh +loaddll (heavy). Default: errors + waylanddrv warnings. Shortcut env WINEDEBUG=... overrides.",
            listOf("" to "Default", "off" to "Off (-all)", "errors" to "Errors only", "crash" to "Crash map (+seh,+loaddll)"), wineDebug,
        ) { wineDebug = it; bc.wineDebug = it }
        }
        if (show(BionicSection.AUDIO)) {
        DeckChoiceRow(
            "Audio driver",
            "Direct Sound: winealsa -> ALSA tinyaudio plugin -> AAudio in the app (low latency, microphone support). " +
                "ALSA (Oboe): winealsa -> Oboe plugin inside Wine (AAudio/OpenSL ES). " +
                "PulseAudio: winepulse -> PulseAudio of Tiny (port ${Cfg.defaultAudioPort}). " +
                "PulseAudio GN: winepulse -> GameNative PulseAudio daemon with an AAudio sink. " +
                "The ALSA drivers need winealsa + libasound.so.2 in the Proton/core, otherwise PulseAudio is used (see launch log, lines starting with \"audio:\"). Applies on the next launch.",
            listOf(
                "auto" to "Auto (Direct Sound)", "direct" to "Direct Sound (ALSA)", "oboe" to "ALSA (Oboe)",
                "pulse" to "PulseAudio (Tiny)", "pulsegn" to "PulseAudio GN",
            ),
            audioDrv,
        ) { audioDrv = it; bc.audioDriver = it }
        if (audioDrv == "oboe" || audioDrv == "pulsegn") {
            DeckChoiceRow(
                "Audio API", "AAudio or OpenSL ES for Oboe / PulseAudio GN (ALSA_USE_SLES / PULSEAUDIO_API).",
                listOf("auto" to "Auto", "aaudio" to "AAudio", "opensles" to "OpenSL ES"), audioApi,
            ) { audioApi = it; bc.audioApi = it }
        }
        if (audioDrv == "oboe") {
            DeckChoiceRow(
                "ALSA buffer (Oboe)", "ALSA_BUFFER_SIZE in bytes (multiples of 512).",
                listOf(0 to "Default") + listOf(512, 1024, 2048, 4096, 8192, 16384).map { it to "$it B" }, oboeBuf,
            ) { oboeBuf = it; bc.oboeBuffer = it }
        }
        if (audioDrv == "pulsegn") {
            DeckChoiceRow(
                "Pulse latency (GN)", "PULSE_LATENCY_MSEC.",
                listOf(0 to "Default") + listOf(10, 20, 40, 60, 90, 120).map { it to "$it ms" }, pulseLat,
            ) { pulseLat = it; bc.pulseLatency = it }
        }
        DeckChoiceRow(
            "Direct Sound buffer", "Lower = less delay, higher = fewer crackles. Default follows Settings > Audio.",
            listOf(0 to "Default") + listOf(20, 30, 40, 60, 80, 120).map { it to "$it ms" },
            audioBuf,
        ) { audioBuf = it; bc.audioBufferMs = it }
        }
        if (show(BionicSection.STORAGE)) {
        BionicDrivesEditor(bc)
        }
        if (show(BionicSection.ENVIRONMENT)) {
        BionicEnvEditor(envVars) { envVars = it; bc.envVars = it }
        }
        note?.let { DeckNote(it) }
        if (appId == null && show(BionicSection.ADVANCED)) DeckActionRow("Reset prefix", "Deletes this container's prefix (its game data is lost); it is recreated on the next launch.", "Reset") {
            if (busy != null) return@DeckActionRow
            scope.launch { withContext(Dispatchers.IO) { BionicContainers.resetPrefix(ctx, id) } }
        }
    }
}


/**
 * Komponen Windows yang diunduh dari katalog (Visual C++, LAV Filters, DirectX, .NET, ...) dan dipasang di dalam prefix.
 * Daftarnya tidak lagi tampil di halaman: satu tombol membuka dialog [WinCatalogDialog] berisi daftar komponen.
 */
@Composable
private fun WinCatalogGroup(bc: BionicSettings, query: String, onQuery: (String) -> Unit) {
    val ctx = LocalContext.current.applicationContext
    val catalog by produceState(WinCatalog.items) { value = withContext(Dispatchers.IO) { runCatching { WinCatalog.load(ctx) }.getOrDefault(WinCatalog.items) } }
    val list = remember(catalog) { WinCatalog.installable() }
    var rev by remember { mutableIntStateOf(0) }
    val installed = remember(TaskProgress.finished, bc.id, rev) { WinInstaller.installed(ctx, bc) }
    var open by remember { mutableStateOf(false) }
    // progres tetap terlihat di halaman saat dialog ditutup
    WinInstallProgress()
    DeckActionRow(
        "Download components",
        "Installed inside this container's prefix, shared by all its games. Uninstall only removes the installed mark " +
            "(files already copied stay in the prefix); use Reset prefix to clean it fully.",
        if (list.isEmpty()) "Open" else "${list.count { it.name in installed }}/${list.size}",
    ) { open = true }
    if (open) WinCatalogDialog(
        list = list, emptyNote = if (catalog.isEmpty()) "Loading the component catalog… (needs a connection the first time)" else "Nothing installable in the catalog.",
        installed = installed, query = query, onQuery = onQuery,
        onInstall = { c ->
            val started = TaskProgress.launch(WinInstaller.TAG, "Installing ${c.name}") { WinInstaller.install(ctx, bc, c) }
            if (!started) Toast.makeText(ctx, "Wait until ${TaskProgress.title} finishes", Toast.LENGTH_SHORT).show()
        },
        onUninstall = { c ->
            if (TaskProgress.active) Toast.makeText(ctx, "Wait until ${TaskProgress.title} finishes", Toast.LENGTH_SHORT).show()
            else if (WinInstaller.uninstall(ctx, bc, c.name)) rev++
            else Toast.makeText(ctx, "Cannot uninstall ${c.name}", Toast.LENGTH_SHORT).show()
        },
        onDismiss = { open = false },
    )
}
