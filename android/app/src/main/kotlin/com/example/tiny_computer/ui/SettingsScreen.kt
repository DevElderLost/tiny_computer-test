package com.example.tiny_computer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.example.tiny_computer.R
import com.example.tiny_computer.core.Cfg
import com.example.tiny_computer.core.Containers
import com.example.tiny_computer.core.LaunchLog
import com.example.tiny_computer.core.Launcher
import com.example.tiny_computer.core.SoundControl
import com.example.tiny_computer.core.TinyEnv
import com.example.tiny_computer.core.VkMemLimit
import com.example.tiny_computer.display.ScreenFx

// (lebar, tinggi); 0 x 0 = otomatis
private val RESOLUTIONS = listOf(0 to 0, 1024 to 576, 1280 to 720, 1600 to 900, 1920 to 1080, 2560 to 1440)
private val FPS_PRESETS = listOf(0, 30, 45, 60, 90, 120, 144)
private val UPSCALERS = listOf("None", "Linear", "Nearest", "SGSR", "FSR", "FSR Fit", "Sharpen", "NIS", "SGSR HQ")

/** Kategori Pengaturan. Di lanskap tiap kategori jadi tab di rel kiri (seperti pengaturan kontainer Winlator). */
private enum class SettingsTab(val title: Int, val icon: ImageVector) {
    APPEARANCE(R.string.tc_group_appearance, Icons.Outlined.Palette),
    DISPLAY(R.string.tc_disp_title, Icons.Outlined.DesktopWindows),
    GRAPHICS(R.string.tc_set_tab_graphics, Icons.Outlined.Memory),
    AUDIO(R.string.tc_group_audio, Icons.Outlined.MusicNote),
    TERMINAL(R.string.tc_group_terminal, Icons.Outlined.Terminal),
    ADVANCED(R.string.tc_set_tab_advanced, Icons.Outlined.Tune),
}

/**
 * Pengaturan global + kontainer (padanan SettingPage di main.dart; opsi VNC/AVNC/X11 diganti pengaturan Layar).
 * Potret: satu daftar panjang seperti sebelumnya. Lanskap: rel kategori di kiri + isi kategori terpilih di kanan,
 * seperti pengaturan kontainer Winlator Ludashi (ContainerEditorV2 / LandscapeContainerOverview).
 */
@Composable
fun SettingsScreen() {
    if (!isLandscape()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            ScreenTitle(stringResource(R.string.tc_nav_settings))
            SettingsTab.entries.forEach { SettingsTabContent(it) }
        }
        return
    }
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val tab = SettingsTab.entries[tabIndex.coerceIn(0, SettingsTab.entries.size - 1)]
    val rail = SettingsTab.entries.map { RailTab(it.ordinal, stringResource(it.title), it.icon) }
    LandscapeTabPane(stringResource(R.string.tc_nav_settings), rail, tab.ordinal, { tabIndex = it }) {
        SettingsTabContent(tab)
    }
}

/** Isi tiap kategori. Potret menampilkan semua kategori berurutan; lanskap hanya kategori yang dipilih di rel. */
@Composable
private fun SettingsTabContent(tab: SettingsTab) {
    when (tab) {
        SettingsTab.APPEARANCE -> AppearanceSettings()
        SettingsTab.DISPLAY -> { DisplaySettings(); MemorySettings(); ReshadeGroup() }
        SettingsTab.GRAPHICS -> GraphicsTab()
        SettingsTab.AUDIO -> AudioSettings()
        SettingsTab.TERMINAL -> { TerminalSettings(); StartupSettings() }
        SettingsTab.ADVANCED -> LogSettings()
    }
}

@Composable
private fun AppearanceSettings() {
    var theme by remember { mutableStateOf(ThemeState.id) }
    DeckGroup(stringResource(R.string.tc_group_appearance)) {
        DeckChoiceRow(stringResource(R.string.tc_theme_label), null, Themes.all.map { it.id to stringResource(it.label) }, theme) {
            theme = it; Cfg.theme = it; ThemeState.id = it
        }
    }
}

@Composable
private fun DisplaySettings() {
    DeckGroup(stringResource(R.string.tc_disp_title), help = stringResource(R.string.tc_disp_restart)) {
        // resolusi: pratetap lewat dropdown; "Custom" membuka isian lebar x tinggi
        var w by remember { mutableStateOf(Cfg.displayWidth) }
        var h by remember { mutableStateOf(Cfg.displayHeight) }
        var custom by remember { mutableStateOf(RESOLUTIONS.none { it.first == w && it.second == h }) }
        val sel = if (custom) "custom" else "$w x $h"
        DeckChoiceRow(
            stringResource(R.string.tc_disp_resolution), stringResource(R.string.tc_disp_size),
            RESOLUTIONS.map { (rw, rh) -> "$rw x $rh" to (if (rw == 0) stringResource(R.string.tc_opt_automatic) else "$rw × $rh") } +
                ("custom" to stringResource(R.string.tc_opt_custom)),
            sel,
        ) { pick ->
            if (pick == "custom") custom = true
            else {
                custom = false
                RESOLUTIONS.first { "${it.first} x ${it.second}" == pick }.let { (rw, rh) -> w = rw; h = rh; Cfg.displayWidth = rw; Cfg.displayHeight = rh }
            }
        }
        if (custom) {
            DeckTextRow(stringResource(R.string.tc_ui_width), w.toString(), number = true) { it.toIntOrNull()?.let { v -> w = v.coerceIn(0, 7680); Cfg.displayWidth = w } }
            DeckTextRow(stringResource(R.string.tc_ui_height), h.toString(), number = true) { it.toIntOrNull()?.let { v -> h = v.coerceIn(0, 4320); Cfg.displayHeight = h } }
        }
        var fps by remember { mutableStateOf(Cfg.fpsLimit) }
        DeckChoiceRow(
            stringResource(R.string.tc_disp_fps), null,
            (FPS_PRESETS + fps).distinct().sorted().map { it to (if (it == 0) stringResource(R.string.tc_opt_panel_rate) else "$it FPS") },
            fps,
        ) { fps = it; Cfg.fpsLimit = it }
        var pm by remember { mutableStateOf(Cfg.presentMode) }
        DeckChoiceRow(
            stringResource(R.string.tc_disp_vsync), stringResource(R.string.tc_disp_vsync_hint),
            listOf(
                0 to stringResource(R.string.tc_vsync_auto),
                1 to stringResource(R.string.tc_vsync_fifo),
                2 to stringResource(R.string.tc_vsync_fifo_relaxed),
                3 to stringResource(R.string.tc_vsync_mailbox),
                4 to stringResource(R.string.tc_vsync_immediate),
            ),
            pm,
        ) { pm = it; Cfg.presentMode = it; ScreenFx.applyPresentationIfRunning() }
        var buf by remember { mutableStateOf(Cfg.swapBuffers) }
        DeckChoiceRow(
            stringResource(R.string.tc_disp_buffering), stringResource(R.string.tc_disp_buffering_hint),
            listOf(
                0 to stringResource(R.string.tc_vsync_auto),
                2 to stringResource(R.string.tc_buffering_double),
                3 to stringResource(R.string.tc_buffering_triple),
                4 to stringResource(R.string.tc_buffering_quad),
            ),
            buf,
        ) { buf = it; Cfg.swapBuffers = it; ScreenFx.applyPresentationIfRunning() }
        var up by remember { mutableStateOf(Cfg.upscaler) }
        DeckChoiceRow(stringResource(R.string.tc_disp_upscaler), null, UPSCALERS.mapIndexed { i, n -> i to n }, up) { up = it; Cfg.upscaler = it }
        // HDR10 diputuskan saat compositor dinyalakan, jadi hanya bisa diubah di sini (efek lain ada di menu sesi > Effect)
        DeckSwitchRow(stringResource(R.string.tc_fx_hdr_output), stringResource(R.string.tc_fx_hdr_output_hint), Cfg.hdrOutput) { Cfg.hdrOutput = it }
        DeckSwitchRow(stringResource(R.string.tc_ui_hidpi_support), stringResource(R.string.tc_ui_apply_on_next_launch), Cfg.isHidpiEnabled) { Cfg.isHidpiEnabled = it }
        DeckTextRow(stringResource(R.string.tc_ui_hidpi_env_var), Cfg.defaultHidpiOpt) { Cfg.defaultHidpiOpt = it }
    }
}

@Composable
private fun MemorySettings() {
    DeckGroup(stringResource(R.string.tc_mem_title), help = stringResource(R.string.tc_mem_help)) {
        val steps = VkMemLimit.STEPS
        @Composable
        fun label(mb: Int): String = when {
            mb <= 0 -> stringResource(R.string.tc_mem_unlimited)
            mb < 1024 -> stringResource(R.string.tc_mem_mb, mb)
            else -> stringResource(R.string.tc_mem_gb, mb / 1024)
        }
        var cm by remember { mutableStateOf(Cfg.compositorMemMb) }
        DeckChoiceRow(
            stringResource(R.string.tc_mem_compositor), stringResource(R.string.tc_mem_compositor_hint),
            steps.map { it to label(it) }, cm,
        ) { cm = it; Cfg.compositorMemMb = it; ScreenFx.applyMemoryLimitIfRunning() }
        var vm by remember { mutableStateOf(Cfg.vulkanMemMb) }
        DeckChoiceRow(
            stringResource(R.string.tc_mem_vulkan),
            stringResource(R.string.tc_mem_vulkan_hint) +
                if (VkMemLimit.available()) "" else "\n" + stringResource(R.string.tc_mem_vulkan_missing),
            steps.map { it to label(it) }, vm,
        ) { vm = it; Cfg.vulkanMemMb = it }
    }
}

private const val GPU_OFF = "off"
private const val GPU_VIRGL = "virgl"
private const val GPU_TURNIP = "turnip"

/** Mode akselerasi dari dua sakelar lama (virgl, turnip); bila keduanya menyala (pengaturan lama) Turnip yang dipakai. */
private fun currentGpuMode() = when {
    Cfg.turnip -> GPU_TURNIP
    Cfg.virgl -> GPU_VIRGL
    else -> GPU_OFF
}

/**
 * Tab Graphics: tiap teknologi punya grup sendiri dan pilihan yang saling bentrok dijadikan SATU pilihan, sehingga
 * tidak bisa aktif bersamaan; setelan milik pilihan yang tidak aktif disembunyikan.
 *  - Display server (Xwayland / Wayland / X++): setelan X++ hanya muncul di X++, DRI3 dan Fake DRM hanya di Xwayland/Wayland.
 *  - Mode akselerasi (Off / VirGL / Turnip+Zink): VirGL dan Turnip sama-sama menyediakan OpenGL. Grup Vulkan dan OpenGL
 *    guest hanya muncul pada Turnip.
 *  - Vulkan guest (Turnip di kontainer / Vortek) dan OpenGL guest (Zink / Freedreno OpenGL / Gladio); Vortek dan Gladio
 *    hanya ada di X++ dan menggantikan driver Linux Vulkan / driver OpenGL Zink-Freedreno.
 */
@Composable
private fun GraphicsTab() {
    var server by remember { mutableStateOf(Cfg.displayServer) }
    var gpu by remember { mutableStateOf(currentGpuMode()) }
    DisplayServerGroup(server, gpu == GPU_TURNIP) { server = it }
    GpuModeGroup(gpu) { gpu = it }
    DriverGroup(xpp = server == Cfg.DISPLAY_XPP, turnipOn = gpu == GPU_TURNIP)
    BionicGroup()
    DesktopSessionGroup()
}

@Composable
private fun DisplayServerGroup(server: String, turnipOn: Boolean, onPick: (String) -> Unit) {
    DeckGroup(stringResource(R.string.tc_ui_display_server), help = stringResource(R.string.tc_ui_display_server_hint)) {
        DeckChoiceRow(
            stringResource(R.string.tc_gfx_server_row), null,
            listOf(
                Cfg.DISPLAY_XWAYLAND to stringResource(R.string.tc_ui_display_xwayland),
                Cfg.DISPLAY_WAYLAND to stringResource(R.string.tc_ui_display_wayland),
                Cfg.DISPLAY_XPP to stringResource(R.string.tc_ui_display_xpp),
            ) + (if (com.example.tiny_computer.x11.TermuxX11.available(androidx.compose.ui.platform.LocalContext.current))
                listOf(Cfg.DISPLAY_TERMUX to stringResource(R.string.tc_ui_display_termux)) else emptyList()),
            server,
        ) { Cfg.displayServer = it; onPick(it) }
    }
    if (server == Cfg.DISPLAY_XPP) {
        DeckGroup(stringResource(R.string.tc_gfx_xpp_group)) {
            var xppBackend by remember { mutableStateOf(Cfg.xppBackend) }
            DeckChoiceRow(
                stringResource(R.string.tc_ui_xpp_backend), stringResource(R.string.tc_ui_xpp_backend_hint),
                listOf(
                    Cfg.XPP_VULKAN to "Vulkan",
                    Cfg.XPP_EGL to "EGL (OpenGL ES)",
                    Cfg.XPP_DISPLAYX to "DisplayX (SurfaceControl)",
                    Cfg.XPP_OLD_DISPLAY to "Old Display (EGL)",
                ),
                xppBackend,
            ) { xppBackend = it; Cfg.xppBackend = it }
            if (xppBackend == Cfg.XPP_DISPLAYX) {
                var displayXPlus by remember { mutableStateOf(Cfg.xppDisplayXPlus) }
                DeckSwitchRow(
                    stringResource(R.string.tc_ui_xpp_displayx_plus), stringResource(R.string.tc_ui_xpp_displayx_plus_hint),
                    displayXPlus,
                ) { displayXPlus = it; Cfg.xppDisplayXPlus = it }
            }
            // urutan warna swapchain Vulkan berlaku di semua mode X++ (seperti "Surface format" Winlator)
            var surfaceFormat by remember { mutableStateOf(Cfg.xppSurfaceFormat) }
            DeckChoiceRow(
                stringResource(R.string.tc_ui_xpp_surface_format), stringResource(R.string.tc_ui_xpp_surface_format_hint),
                listOf(
                    Cfg.SURFACE_AUTO to stringResource(R.string.tc_vsync_auto),
                    Cfg.SURFACE_RGBA to "RGBA", Cfg.SURFACE_BGRA to "BGRA",
                ),
                surfaceFormat,
            ) { surfaceFormat = it; Cfg.xppSurfaceFormat = it }
            DeckSwitchRow(stringResource(R.string.tc_ui_xpp_qt_gpu), stringResource(R.string.tc_ui_xpp_qt_gpu_hint), Cfg.xppQtGpu) { Cfg.xppQtGpu = it }
        }
    } else {
        // X++ tidak punya DRI3 yang bisa dipakai Mesa (selalu WSI software), jadi DRI3 dan Fake DRM hanya untuk Xwayland/Wayland
        DeckGroup(stringResource(R.string.tc_gfx_xwayland_group)) {
            var dri3 by remember { mutableStateOf(Cfg.dri3) }
            DeckToggleRow(stringResource(R.string.tc_ui_enable_d_r_i3), null, dri3) { dri3 = it; Cfg.dri3 = it }
            // WSI SW untuk Wine/DXVK (seperti waylandWsiSw Winlator): present Vulkan via DRI3 macet pada game Wine
            DeckSwitchRow(stringResource(R.string.tc_ui_wayland_wsi_sw), stringResource(R.string.tc_ui_wayland_wsi_sw_hint), Cfg.waylandWsiSw) { Cfg.waylandWsiSw = it }
            // Fake DRM butuh DRI3 + Turnip (lihat Launcher.fakeDrmActive)
            if (dri3 && turnipOn) {
                DeckSwitchRow(stringResource(R.string.tc_ui_fake_drm), stringResource(R.string.tc_ui_fake_drm_hint), Cfg.fakeDrm) { Cfg.fakeDrm = it }
            }
        }
    }
}

@Composable
private fun GpuModeGroup(mode: String, onPick: (String) -> Unit) {
    DeckGroup(stringResource(R.string.tc_ui_graphics_acceleration), help = stringResource(R.string.tc_ui_graphics_acceleration_hint)) {
        DeckChoiceRow(
            stringResource(R.string.tc_gfx_mode), stringResource(R.string.tc_gfx_mode_hint),
            listOf(
                GPU_OFF to stringResource(R.string.tc_gfx_mode_off),
                GPU_VIRGL to stringResource(R.string.tc_gfx_mode_virgl),
                GPU_TURNIP to stringResource(R.string.tc_gfx_mode_turnip),
            ),
            mode,
        ) { Cfg.virgl = it == GPU_VIRGL; Cfg.turnip = it == GPU_TURNIP; onPick(it) }
        if (mode == GPU_VIRGL) {
            DeckTextRow(stringResource(R.string.tc_ui_virgl_server_params), Cfg.defaultVirglCommand, multiline = true) { Cfg.defaultVirglCommand = it }
            DeckTextRow(stringResource(R.string.tc_ui_virgl_env_var), Cfg.defaultVirglOpt, multiline = true) { Cfg.defaultVirglOpt = it }
        }
        if (mode == GPU_TURNIP) {
            DeckTextRow(stringResource(R.string.tc_ui_turnip_env_var), Cfg.defaultTurnipOpt, multiline = true) { Cfg.defaultTurnipOpt = it }
        }
    }
}

@Composable
private fun DesktopSessionGroup() {
    DeckGroup(stringResource(R.string.tc_gfx_session_group)) {
        DeckSwitchRow(stringResource(R.string.tc_ui_xfce_compositor), stringResource(R.string.tc_ui_xfce_compositor_hint), Cfg.xfceCompositor) { Cfg.xfceCompositor = it }
        DeckSwitchRow(stringResource(R.string.tc_ui_shortcut_desktop), stringResource(R.string.tc_ui_shortcut_desktop_hint), Cfg.shortcutDesktop) { Cfg.shortcutDesktop = it }
    }
}

@Composable
private fun AudioSettings() {
    val ctx = LocalContext.current
    DeckGroup(stringResource(R.string.tc_group_audio)) {
        DeckSwitchRow(stringResource(R.string.tc_ui_direct_audio), stringResource(R.string.tc_ui_direct_audio_hint), Cfg.directAudio) { SoundControl.setDirect(ctx, it) }
        DeckSwitchRow(stringResource(R.string.tc_ui_direct_audio_alsa), stringResource(R.string.tc_ui_direct_audio_alsa_hint), Cfg.directAudioPreferAlsa) { Cfg.directAudioPreferAlsa = it }
        DeckTextRow(stringResource(R.string.tc_ui_direct_audio_buffer), Cfg.directAudioBufferMs.toString(), number = true) { it.toIntOrNull()?.let { v -> if (v in 10..200) Cfg.directAudioBufferMs = v } }
        DeckTextRow(stringResource(R.string.tc_ui_pulseaudio_port), Cfg.defaultAudioPort.toString(), number = true) { it.toIntOrNull()?.let { v -> if (v in 1024..65535) Cfg.defaultAudioPort = v } }
        // Mikrofon hanya bisa hidup pada mode PulseAudio (aturan dan keadaannya ada di SoundControl,
        // dipakai bersama tab Sound di menu sesi).
        LaunchedEffect(SoundControl.micOn) { if (SoundControl.micOn) SoundControl.watchMic(ctx) }
        DeckToggleRow(
            stringResource(R.string.tc_ui_start_streaming),
            if (SoundControl.micAllowed) null else stringResource(R.string.tc_sound_mic_need_pulse),
            SoundControl.micOn,
            enabled = SoundControl.micAllowed,
        ) { on -> if (on) SoundControl.startMic(ctx) else SoundControl.stopMic(ctx) }
        DeckToggleRow(
            stringResource(R.string.tc_ui_mic_monitoring),
            if (SoundControl.micOn) null else stringResource(R.string.tc_ui_mic_monitoring_hint),
            SoundControl.monitorOn && SoundControl.micOn,
            enabled = SoundControl.micOn,
        ) { on -> SoundControl.setMonitor(ctx, on) }
    }
}

@Composable
private fun TerminalSettings() {
    DeckGroup(stringResource(R.string.tc_group_terminal)) {
        DeckTextRow(stringResource(R.string.tc_ui_terminal_max_lines), Cfg.termMaxLines.toString(), number = true) { it.toIntOrNull()?.let { v -> Cfg.termMaxLines = v.coerceIn(100, 50000) } }
        DeckSwitchRow(stringResource(R.string.tc_ui_enable_terminal_editing), null, Cfg.isTerminalWriteEnabled) { Cfg.isTerminalWriteEnabled = it }
        DeckSwitchRow(stringResource(R.string.tc_ui_enable_terminal_keypad), null, Cfg.isTerminalCommandsEnabled) { Cfg.isTerminalCommandsEnabled = it }
        DeckSwitchRow(stringResource(R.string.tc_ui_terminal_sticky_keys), null, Cfg.isStickyKey) { Cfg.isStickyKey = it }
        DeckSwitchRow(stringResource(R.string.tc_ui_keep_screen_on), null, Cfg.wakelock) { Cfg.wakelock = it }
    }
}

@Composable
private fun StartupSettings() {
    DeckGroup(stringResource(R.string.tc_group_startup), help = stringResource(R.string.tc_ui_restart_required_hint)) {
        DeckSwitchRow(stringResource(R.string.tc_ui_reinstall_boot_package), null, Cfg.reinstallBootstrap) { Cfg.reinstallBootstrap = it }
        DeckSwitchRow(stringResource(R.string.tc_ui_getifaddrs_bridge), stringResource(R.string.tc_ui_fix_getifaddrs_permission), Cfg.getifaddrsBridge) { Cfg.getifaddrsBridge = it }
        var bootKey by remember { mutableStateOf(0) }
        key(bootKey) {
            DeckTextRow(stringResource(R.string.tc_ui_startup_command), Containers.boot(TinyEnv.currentContainer, TinyEnv.defaultBoot), multiline = true) {
                Containers.put(TinyEnv.currentContainer, "boot", it)
            }
        }
        DeckActionRow(stringResource(R.string.tc_ui_reset_startup_command), null, stringResource(R.string.tc_btn_reset)) {
            Containers.put(TinyEnv.currentContainer, "boot", TinyEnv.defaultBoot); bootKey++
        }
    }
}

@Composable
private fun LogSettings() {
    DeckGroup(stringResource(R.string.tc_group_logs)) {
        DeckSwitchRow(stringResource(R.string.tc_ui_launch_log), stringResource(R.string.tc_ui_launch_log_hint), Cfg.launchLog) {
            Cfg.launchLog = it
        }
    }
}
