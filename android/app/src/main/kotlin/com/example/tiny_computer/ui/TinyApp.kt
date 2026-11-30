package com.example.tiny_computer.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.IconButton
import androidx.compose.ui.draw.rotate
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Store
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tiny_computer.R
import com.example.tiny_computer.core.AppImageInstaller
import com.example.tiny_computer.core.Cfg
import com.example.tiny_computer.core.Containers
import com.example.tiny_computer.core.CustomScripts
import com.example.tiny_computer.core.FlatpakManager
import com.example.tiny_computer.core.Launcher
import com.example.tiny_computer.core.NavRequest
import com.example.tiny_computer.core.Startup
import com.example.tiny_computer.core.SystemImport
import com.example.tiny_computer.core.TermSessions
import com.example.tiny_computer.core.TinyEnv
import com.example.tiny_computer.display.DisplayActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val INSTALL_POLL_MS = 500L
private const val INSTALL_DONE_PAUSE_MS = 1200L
private const val INSTALL_WAIT_MS = 30 * 60 * 1000L

private enum class Page(val icon: ImageVector, val label: Int) {
    HOME(Icons.Filled.Computer, R.string.tc_nav_home),
    TERMINAL(Icons.Filled.Terminal, R.string.tc_nav_terminal),
    CONTROLLER(Icons.Filled.SportsEsports, R.string.tc_nav_controller),
}

/** Menu navigasi utama: hanya Desktop, Terminal, Controller. Shortcut dan Flathub pindah jadi tab di halaman Desktop ([HomeTab]). */
private fun visiblePages(): List<Page> = Page.values().toList()

/**
 * Tab di dalam halaman Desktop (rel kiri di lanskap, deretan chip kecil di potret). Urutan rel: Open desktop,
 * Custom scripts, lalu Shortcut dan Flathub di bawahnya. Flathub hanya tampil bila saklarnya di Pengaturan menyala.
 * Di potret Custom scripts tetap satu kolom dengan kartu Open desktop, jadi [SCRIPTS] dipetakan ke [START].
 */
private object HomeTab {
    const val START = 0
    const val SCRIPTS = 1
    const val SHORTCUT = 2
    const val FLATHUB = 3
}

/**
 * Kerangka UI Compose: navigasi (Desktop, Shortcut, Terminal, Controller, Pengaturan). Pemasangan sistem dan start
 * kontainer tidak jalan otomatis; keduanya dimulai dari tombol Open desktop (lihat [Startup]) dengan
 * layar progres [StartupOverlay] di atas seluruh UI.
 */
@Composable
fun TinyApp() {
    val ctx = LocalContext.current
    var page by remember { mutableIntStateOf(Page.HOME.ordinal) }
    var showSettings by remember { mutableStateOf(false) }
    var homeTab by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(HomeTab.START) }
    // buka halaman Desktop pada tab tertentu (mis. kembali ke tab Shortcut setelah pemasangan AppImage selesai)
    val showHome: (Int) -> Unit = { tab -> homeTab = tab; showSettings = false; page = Page.HOME.ordinal }
    val phase = Startup.phase

    val openDesktop = { ctx.startActivity(Intent(ctx, DisplayActivity::class.java)) }
    val requestDesktop: () -> Unit = {
        // sistem hasil import ekspor Tiny Container master yang dulu salah ditandai generic: perbaiki dulu
        if (Startup.installed && Containers.isGeneric(Cfg.defaultContainer)) SystemImport.reclassify(Cfg.defaultContainer)
        when {
            // terminal tanpa sistem tidak punya desktop; sistem hasil import (bukan rootfs Tiny) hanya untuk terminal
            Startup.hostMode -> Startup.warn(ctx.getString(R.string.tc_host_no_desktop))
            Startup.needsImport(ctx) -> Startup.warn(ctx.getString(R.string.tc_no_system_notice))
            Startup.installed && Containers.isGeneric(Cfg.defaultContainer) -> Startup.warn(ctx.getString(R.string.tc_generic_no_desktop))
            // kontainer sudah menyala DAN paket pendukung lengkap: langsung buka; bila masih ada yang kurang (mis. X++ yang
            // dulu melewati tahap ini), Startup.begin menjalankan tahap pemasangan dulu dengan layar progres
            Startup.phase == Startup.Phase.DONE && !Startup.needsExtras() -> openDesktop()
            else -> Startup.begin(ctx, openDesktop = true)
        }
    }
    // Shortcut: jalankan aplikasi langsung (tanpa Open desktop) di proot terpisah; kontainer/terminal tidak perlu hidup
    val openApp = { id: String ->
        ctx.startActivity(Intent(ctx, DisplayActivity::class.java).putExtra(DisplayActivity.EXTRA_APP, id))
    }
    val requestApp: (String) -> Unit = { id ->
        when {
            // kontainer sedang dinyalakan oleh alur lain: ikut menunggu, lalu buka aplikasinya
            Startup.phase == Startup.Phase.RUNNING -> Startup.beginForApp(ctx, id)
            // sistem sudah terpasang: tidak perlu kontainer, cukup siapkan data lalu buka layar aplikasi
            Startup.installed -> Startup.prepareForApp(ctx) { openApp(id) }
            else -> Startup.beginForApp(ctx, id)
        }
    }

    // Desktop TIDAK lagi dibuka otomatis saat aplikasi dimulai: kontainer + desktop hanya dinyalakan
    // dari tombol Open desktop (atau Start container di tab Terminal). Shortcut berjalan tanpa keduanya.
    LaunchedEffect(phase) {
        if (phase == Startup.Phase.DONE) {
            // proses shell keluar normal (kode 0) -> tutup aplikasi, seperti SystemNavigator.pop di versi Dart
            // terminal tanpa sistem: `exit` hanya menutup terminalnya (kembali ke tombol Start), aplikasi tetap terbuka
            val hostTerminal = Startup.hostMode
            TermSessions.forCurrent(ctx).onExit = { code -> if (code == 0 && !hostTerminal) ctx.findActivity()?.finish() }
            val app = Startup.consumeApp()
            val terminalCommand = Startup.consumeTerminal()
            if (terminalCommand != null) {
                // mis. pasang AppImage dari menu Shortcut: tulis ke terminal dan tampilkan tab Terminal
                Startup.consumeOpen()
                Launcher.runInTerminal(ctx, terminalCommand)
                showSettings = false
                page = Page.TERMINAL.ordinal
            } else if (app != null) { Startup.consumeOpen(); openApp(app) } else if (Startup.consumeOpen()) openDesktop()
        }
    }
    // "Back to terminal" di menu samping layar desktop: langsung buka tab Terminal
    LaunchedEffect(NavRequest.terminal) {
        if (NavRequest.terminal) {
            NavRequest.terminal = false
            showSettings = false
            page = Page.TERMINAL.ordinal
        }
    }
    // pemasangan AppImage selesai: tutup tampilan terminal, kembali ke tab Shortcut, dan matikan terminalnya juga
    // (setelah jeda singkat supaya pesan "Selesai" sempat terbaca). Bila gagal, penanda tidak pernah ada dan
    // terminal tetap terbuka agar galatnya terbaca.
    val installing = AppImageInstaller.watching
    LaunchedEffect(installing) {
        val id = installing ?: return@LaunchedEffect
        val deadline = System.currentTimeMillis() + INSTALL_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            if (withContext(Dispatchers.IO) { AppImageInstaller.isDone(id) }) {
                delay(INSTALL_DONE_PAUSE_MS)
                if (page == Page.TERMINAL.ordinal) showHome(HomeTab.SHORTCUT)
                // shell kontainer ikut dimatikan; bila desktop sedang berjalan di kontainer yang sama, biarkan hidup
                if (!Launcher.guiStarted) Launcher.shutdownTerminal()
                AppImageInstaller.stopWatching(id)
                return@LaunchedEffect
            }
            delay(INSTALL_POLL_MS)
        }
        AppImageInstaller.stopWatching(id)
    }
    // Custom scripts selesai di terminal: tutup tampilan terminal, matikan shell-nya, dan kembali ke Beranda (kartu Open
    // desktop). Bila skrip gagal, penanda selesai tidak ditulis dan terminal dibiarkan terbuka agar galatnya terbaca.
    val customScript = CustomScripts.watching
    LaunchedEffect(customScript) {
        val id = customScript ?: return@LaunchedEffect
        val deadline = System.currentTimeMillis() + INSTALL_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            if (withContext(Dispatchers.IO) { CustomScripts.isDone(id) }) {
                delay(INSTALL_DONE_PAUSE_MS)
                if (page == Page.TERMINAL.ordinal) showHome(HomeTab.START)
                // bila desktop sedang berjalan di kontainer yang sama, biarkan hidup
                if (!Launcher.guiStarted) Launcher.shutdownTerminal()
                CustomScripts.stopWatching(id)
                return@LaunchedEffect
            }
            delay(INSTALL_POLL_MS)
        }
        CustomScripts.stopWatching(id)
    }
    // uninstall AppImage selesai: sama seperti pemasangan, terminal ditutup dan tampilan kembali ke tab Shortcut.
    // Sisa pembersihan sisi Android (pengaturan, log, cache ikon) dikerjakan setelah skrip menulis penanda selesai.
    val uninstalling = AppImageInstaller.removing
    LaunchedEffect(uninstalling) {
        val id = uninstalling ?: return@LaunchedEffect
        val deadline = System.currentTimeMillis() + INSTALL_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            if (withContext(Dispatchers.IO) { AppImageInstaller.isRemoved(id) }) {
                withContext(Dispatchers.IO) { AppImageInstaller.finishRemove(id) }
                delay(INSTALL_DONE_PAUSE_MS)
                if (page == Page.TERMINAL.ordinal) showHome(HomeTab.SHORTCUT)
                if (!Launcher.guiStarted) Launcher.shutdownTerminal()
                AppImageInstaller.stopWatchingRemove(id)
                return@LaunchedEffect
            }
            delay(INSTALL_POLL_MS)
        }
        AppImageInstaller.stopWatchingRemove(id)
    }
    // skrip pasang Flatpak + Flathub di terminal selesai: tutup terminal dan buka tab Flathub. Bila gagal, penanda
    // gagal muncul dan terminal dibiarkan terbuka agar galatnya terbaca.
    val flatpakSetup = FlatpakManager.setupWatching
    LaunchedEffect(flatpakSetup) {
        if (!flatpakSetup) return@LaunchedEffect
        val deadline = System.currentTimeMillis() + INSTALL_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            if (withContext(Dispatchers.IO) { FlatpakManager.isSetupDone() }) {
                delay(INSTALL_DONE_PAUSE_MS)
                if (page == Page.TERMINAL.ordinal) showHome(HomeTab.FLATHUB)
                if (!Launcher.guiStarted) Launcher.shutdownTerminal()
                FlatpakManager.stopWatchingSetup()
                return@LaunchedEffect
            }
            if (withContext(Dispatchers.IO) { FlatpakManager.setupFailure() } != null) {
                FlatpakManager.stopWatchingSetup()
                return@LaunchedEffect
            }
            delay(INSTALL_POLL_MS)
        }
        FlatpakManager.stopWatchingSetup()
    }
    // jangan keluar dari aplikasi di tengah pemasangan
    BackHandler(enabled = phase == Startup.Phase.RUNNING) {}
    // Pengaturan: dibuka dari ikon roda gigi di samping Open desktop, tampil di area isi dengan rel navigasi tetap terlihat
    BackHandler(enabled = showSettings && phase != Startup.Phase.RUNNING) { showSettings = false }

    Box(Modifier.fillMaxSize()) {
        TinyShell(
            page, { page = it; showSettings = false }, requestDesktop, requestApp, { showSettings = true },
            phase == Startup.Phase.DONE, showSettings, { showSettings = false },
            homeTab, { homeTab = it; showSettings = false },
        )
        if (phase == Startup.Phase.RUNNING || phase == Startup.Phase.FAILED) StartupOverlay(onClose = { Startup.dismiss() })
    }
}

@Composable
private fun TinyShell(
    page: Int, onPage: (Int) -> Unit, onOpenDesktop: () -> Unit, onLaunchApp: (String) -> Unit,
    onOpenSettings: () -> Unit, started: Boolean, showSettings: Boolean, onCloseSettings: () -> Unit,
    homeTab: Int, onHomeTab: (Int) -> Unit,
) {
    val pal = LocalPalette.current
    val landscape = isLandscape()
    // papan ketik terbuka: isi naik, dan di mode potret bilah bawah disembunyikan agar terminal tidak tertutup
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val content: @Composable () -> Unit = {
        if (showSettings) SettingsPage()
        else when (Page.values().getOrNull(page) ?: Page.HOME) {
            Page.HOME -> HomeScreen(
                onOpenDesktop, onOpenSettings, onLaunchApp, homeTab, onHomeTab,
                onShowTerminal = { onPage(Page.TERMINAL.ordinal) },
            )
            Page.TERMINAL -> if (started) TerminalScreen() else TerminalGate()
            Page.CONTROLLER -> ControllerScreen()
        }
    }

    if (landscape) {
        // Lanskap seperti DroidDeck: rel navigasi di kiri (bukan bilah bawah yang memakan tinggi
        // layar), isi halaman di sisi kanan dengan inset sistem (tombol navigasi, poni) dihormati.
        Row(Modifier.fillMaxSize().background(pal.background)) {
            NavigationRail(
                containerColor = pal.surface, modifier = Modifier.fillMaxHeight(),
                // layar penuh: bilah sistem disembunyikan, jadi yang dihormati hanya poni/lubang kamera
                windowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
            ) {
                // rata ke atas (gaya rel Material 3); ruang kosong tersisa di bawah, jadi tab baru muncul di bawah item yang ada
                Spacer(Modifier.height(4.dp))
                visiblePages().forEach { p ->
                    NavigationRailItem(
                        selected = !showSettings && page == p.ordinal, onClick = { onPage(p.ordinal) },
                        icon = { Icon(p.icon, null) },
                        label = { Text(stringResource(p.label), fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                        alwaysShowLabel = true,
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = pal.signal, selectedTextColor = pal.signal,
                            indicatorColor = pal.signal.copy(alpha = 0.16f),
                            unselectedIconColor = pal.onSurfaceVariant, unselectedTextColor = pal.onSurfaceVariant,
                        ),
                    )
                }
                Spacer(Modifier.weight(1f))
            }
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.End)),
            ) { content() }
        }
    } else {
        Scaffold(
            modifier = Modifier.imePadding(),
            containerColor = pal.background,
            bottomBar = {
                if (!(imeOpen && !showSettings && page == Page.TERMINAL.ordinal)) NavigationBar(containerColor = pal.surface, tonalElevation = 0.dp) {
                    visiblePages().forEach { p ->
                        NavigationBarItem(
                            selected = !showSettings && page == p.ordinal, onClick = { onPage(p.ordinal) },
                            icon = { Icon(p.icon, null) },
                            label = { Text(stringResource(p.label), fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = pal.signal, selectedTextColor = pal.signal,
                                indicatorColor = pal.signal.copy(alpha = 0.16f),
                                unselectedIconColor = pal.onSurfaceVariant, unselectedTextColor = pal.onSurfaceVariant,
                            ),
                        )
                    }
                }
            },
        ) { inner ->
            Column(Modifier.fillMaxSize().padding(inner)) { content() }
        }
    }
}

@Composable
private fun HomeScreen(
    onOpen: () -> Unit, onSettings: () -> Unit, onLaunchApp: (String) -> Unit,
    homeTab: Int, onHomeTab: (Int) -> Unit, onShowTerminal: () -> Unit,
) {
    val pal = LocalPalette.current
    val ctx = LocalContext.current
    val land = isLandscape()
    val (w, h) = Launcher.displaySize(ctx)
    // berkas yang dipilih menunggu konfirmasi: (uri, nama, ukuran)
    var pendingImport by remember { mutableStateOf<Triple<Uri, String, Long>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val name = SystemImport.queryName(ctx, uri)
            if (SystemImport.isSupportedName(name)) pendingImport = Triple(uri, name, SystemImport.querySize(ctx, uri))
            else Toast.makeText(ctx, ctx.getString(R.string.tc_import_unsupported, name), Toast.LENGTH_LONG).show()
        }
    }
    pendingImport?.let { (uri, name, size) ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { ImmersiveWindow(); Text(stringResource(R.string.tc_import_confirm_title)) },
            text = { Text(stringResource(R.string.tc_import_confirm_body, name, formatSize(size))) },
            confirmButton = {
                TextButton(onClick = { pendingImport = null; Startup.beginImport(ctx, uri, name) }) {
                    Text(stringResource(R.string.tc_import_button))
                }
            },
            dismissButton = { TextButton(onClick = { pendingImport = null }) { Text(stringResource(R.string.tc_ui_cancel)) } },
        )
    }
    val mainCard: @Composable () -> Unit = {
        // kartu utama: gradasi lembut dari warna sinyal
        val shape = RoundedCornerShape(20.dp)
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(shape)
                .background(Brush.linearGradient(listOf(pal.signal.copy(alpha = 0.28f), pal.surface, pal.surface)), shape)
                .border(1.dp, pal.line2, shape).padding(if (land) 16.dp else 20.dp),
            verticalArrangement = Arrangement.spacedBy(if (land) 10.dp else 14.dp),
        ) {
            val phase = Startup.phase
            StatusChip(
                stringResource(
                    when (phase) {
                        Startup.Phase.DONE -> if (Startup.hostMode) R.string.tc_status_host else R.string.tc_status_running
                        Startup.Phase.RUNNING -> R.string.tc_status_starting
                        else -> R.string.tc_status_idle
                    },
                ),
                when (phase) {
                    Startup.Phase.DONE -> pal.good
                    Startup.Phase.RUNNING -> pal.signal
                    else -> pal.onSurfaceVariant
                },
            )
            val needImport = Startup.needsImport(ctx)
            Text(
                stringResource(if (needImport) R.string.tc_home_no_system_hint else R.string.tc_home_hint),
                style = MaterialTheme.typography.bodyMedium, color = pal.onBackground,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                DeckButton(stringResource(R.string.tc_home_start), Modifier.weight(1f), onClick = onOpen)
                SettingsCog(onSettings)
                // APK tanpa data sistem dan belum ada sistem terpasang: import arsip rootfs Linux arm64 (tar.xz / tar.zst)
                if (needImport) ImportButton { picker.launch(arrayOf("*/*")) }
            }
        }
    }
    val session: @Composable () -> Unit = {
        DeckGroup(stringResource(R.string.tc_group_session)) {
            DeckInfoRow(stringResource(R.string.tc_home_resolution), "$w × $h")
            DeckInfoRow(stringResource(R.string.tc_home_pad), stringResource(if (Cfg.padIdentity == "deck") R.string.tc_ctrl_deck else R.string.tc_ctrl_xbox))
            DeckInfoRow(stringResource(R.string.tc_home_driver), Cfg.androidDriver.ifEmpty { stringResource(R.string.tc_home_driver_auto) })
            DeckInfoRow(stringResource(R.string.tc_home_linux_driver), Cfg.linuxDriver.ifEmpty { stringResource(R.string.tc_home_driver_auto) })
        }
    }
    val note: @Composable () -> Unit = {
        Text(
            stringResource(R.string.tc_ui_update_request),
            style = MaterialTheme.typography.bodySmall, color = pal.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
        )
    }
    val subtitle = if (Startup.needsImport(ctx)) stringResource(R.string.tc_home_no_system_title) else Containers.name(TinyEnv.currentContainer)
    val flathubOn = FlatpakManager.enabled
    // Flathub dimatikan di Pengaturan saat tabnya sedang terbuka: kembali ke tab pertama
    val tab = if (homeTab == HomeTab.FLATHUB && !flathubOn) HomeTab.START else homeTab
    if (land) {
        // lanskap: rel tab di kiri + isi di kanan (sama dengan Pengaturan); Open desktop, Custom scripts, Shortcut, Flathub
        // jadi tab rel. Shortcut dan Flathub adalah halaman penuh (header + gulir sendiri): bare.
        val rail = listOfNotNull(
            RailTab(HomeTab.START, stringResource(R.string.tc_home_start), Icons.Filled.Computer),
            RailTab(HomeTab.SCRIPTS, stringResource(R.string.tc_cs_group), Icons.Filled.Terminal),
            RailTab(HomeTab.SHORTCUT, stringResource(R.string.tc_nav_shortcut), Icons.Filled.Apps, bare = true),
            if (flathubOn) RailTab(HomeTab.FLATHUB, stringResource(R.string.tc_nav_flathub), Icons.Filled.Store, bare = true) else null,
        )
        LandscapeTabPane(
            stringResource(R.string.tc_ui_app_title), rail, tab, onHomeTab,
            railSubtitle = subtitle,
        ) {
            if (tab == HomeTab.SHORTCUT) {
                ShortcutScreen(onLaunchApp, onShowTerminal)
            } else if (tab == HomeTab.FLATHUB) {
                FlathubScreen(onLaunchApp)
            } else if (tab == HomeTab.START) {
                // panel kanan hanya selebar layar dikurangi dua rel: dua kolom baru dipakai bila benar-benar lebar
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth >= 720.dp) {
                        Row(Modifier.fillMaxWidth()) {
                            Column(Modifier.weight(1f)) { StartupNotice(); mainCard() }
                            Column(Modifier.weight(1f)) { session(); note() }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth()) { StartupNotice(); mainCard(); session(); note() }
                    }
                }
            } else {
                CustomScriptsGroup(onShowTerminal)
            }
        }
        return
    }
    // potret: deretan chip kecil (ikon + nama) di atas; Custom scripts tetap satu kolom dengan kartu Open desktop
    val chips = listOfNotNull(
        RailTab(HomeTab.START, stringResource(R.string.tc_nav_home), Icons.Filled.Computer),
        RailTab(HomeTab.SHORTCUT, stringResource(R.string.tc_nav_shortcut), Icons.Filled.Apps),
        if (flathubOn) RailTab(HomeTab.FLATHUB, stringResource(R.string.tc_nav_flathub), Icons.Filled.Store) else null,
    )
    val chipSelected = if (tab == HomeTab.SCRIPTS) HomeTab.START else tab
    Column(Modifier.fillMaxSize()) {
        HomeTabChips(chips, chipSelected, onHomeTab)
        when (chipSelected) {
            HomeTab.SHORTCUT -> ShortcutScreen(onLaunchApp, onShowTerminal)
            HomeTab.FLATHUB -> FlathubScreen(onLaunchApp)
            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                ScreenTitle(stringResource(R.string.tc_ui_app_title), subtitle)
                StartupNotice(); mainCard(); CustomScriptsGroup(onShowTerminal); session(); note()
            }
        }
    }
}

/** Tab halaman Desktop di potret: deretan chip berisi ikon + nama, bisa digeser ke samping bila tidak muat. */
@Composable
private fun HomeTabChips(tabs: List<RailTab>, selected: Int, onSelect: (Int) -> Unit) {
    val pal = LocalPalette.current
    val shape = RoundedCornerShape(50)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        tabs.forEach { t ->
            val sel = t.id == selected
            val tint = if (sel) pal.signal else pal.onSurfaceVariant
            Row(
                Modifier.clip(shape).background(if (sel) pal.signal.copy(alpha = 0.16f) else Color.Transparent, shape)
                    .border(1.dp, if (sel) pal.signal else pal.line2, shape)
                    .clickable { onSelect(t.id) }.padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(t.icon, null, tint = tint, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(t.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = tint, maxLines = 1)
            }
        }
    }
}

/** Peringatan (bahasa Inggris) dari alur Open desktop, mis. internet tidak aktif; ketuk untuk menutup. */
@Composable
private fun StartupNotice() {
    val message = Startup.notice ?: return
    val pal = LocalPalette.current
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(shape)
            .background(pal.error.copy(alpha = 0.12f), shape).border(1.dp, pal.error.copy(alpha = 0.5f), shape)
            .clickableNoRipple { Startup.clearNotice() }.padding(14.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.Warning, contentDescription = null, tint = pal.error, modifier = Modifier.size(20.dp))
        Text(message, fontSize = 13.sp, lineHeight = 18.sp, color = pal.onBackground)
    }
}

/** Roda gigi pengaturan di samping tombol utama (Cog milik DroidDeck): kotak 48 dp, berputar setengah putaran saat ditekan. */
@Composable
private fun SettingsCog(onClick: () -> Unit) {
    val pal = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    var spins by remember { mutableIntStateOf(0) }
    val rot by animateFloatAsState(spins * 180f, tween(350), label = "cog")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(48.dp).clip(shape).background(Color.White.copy(alpha = 0.03f)).border(1.dp, pal.line2, shape)
            .clickable { spins++; onClick() },
    ) {
        Icon(Icons.Filled.Settings, stringResource(R.string.tc_nav_settings), tint = pal.onBackground, modifier = Modifier.size(20.dp).rotate(rot))
    }
}

/** Tombol Import di kanan roda gigi: kotak 48 dp berisi ikon saja (tanpa teks), gaya sama dengan [SettingsCog]. */
@Composable
private fun ImportButton(onClick: () -> Unit) {
    val pal = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(48.dp).clip(shape).background(Color.White.copy(alpha = 0.03f)).border(1.dp, pal.line2, shape)
            .clickable(onClick = onClick),
    ) {
        Icon(Icons.Filled.FileDownload, stringResource(R.string.tc_import_button), tint = pal.onBackground, modifier = Modifier.size(20.dp))
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes < 0 -> "?"
    bytes >= 1_000_000_000L -> "%.2f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
    else -> "%d KB".format(bytes / 1000)
}

/**
 * Halaman Pengaturan; tampil di area isi, navigasi (rel/bilah bawah) tetap terlihat. Tanpa panah kembali:
 * keluar dengan tombol Back sistem (BackHandler di [TinyApp]) atau dengan memilih salah satu tab navigasi.
 */
@Composable
private fun SettingsPage() {
    val pal = LocalPalette.current
    Column(Modifier.fillMaxSize().background(pal.background)) {
        if (isLandscape()) {
            // lanskap: rel kategori + isi (tab ala Winlator) memakai seluruh lebar area isi
            Box(Modifier.fillMaxWidth().weight(1f)) { SettingsScreen() }
        } else {
            // formulir panjang: dibatasi lebarnya supaya baris tidak melebar
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) { SettingsScreen() }
            }
        }
    }
}

/**
 * Tab Terminal sebelum kontainer berjalan: tombol untuk menyalakan kontainer tanpa membuka desktop, dan tombol
 * Start terminal yang membuka shell Android (proot/tar/busybox) seperti Termux, dengan atau tanpa data sistem.
 */
@Composable
private fun TerminalGate() {
    val ctx = LocalContext.current
    val noSystem = Startup.needsImport(ctx)
    val hint = stringResource(if (noSystem) R.string.tc_start_terminal_hint_nosystem else R.string.tc_start_terminal_hint)
    val actions: @Composable () -> Unit = {
        StartupNotice()
        // tombol kecil di kiri atas (seperti Open desktop di Beranda), bukan lagi selebar layar
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!noSystem) {
                DeckButton(stringResource(R.string.tc_start_container_button)) { Startup.begin(ctx, openDesktop = false) }
            }
            DeckButton(
                stringResource(if (noSystem) R.string.tc_start_terminal_button else R.string.tc_start_terminal_host_button),
                Modifier.weight(1f, fill = false), primary = noSystem,
            ) { Startup.beginHostTerminal(ctx) }
        }
    }
    if (isLandscape()) {
        // lanskap: judul + keterangan di kartu kiri, tombol di kartu kanan (bingkai sama dengan Pengaturan dan Controller)
        LandscapeSplitPanels(
            rail = {
                Text(
                    stringResource(R.string.tc_nav_terminal), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(8.dp),
                )
                Text(
                    hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            },
            content = { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 24.dp)) { actions() } },
        )
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        ScreenTitle(stringResource(R.string.tc_nav_terminal), hint)
        actions()
    }
}
