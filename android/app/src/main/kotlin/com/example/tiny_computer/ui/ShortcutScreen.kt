package com.example.tiny_computer.ui

import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Monitor
import androidx.compose.material.icons.outlined.Tune
import com.example.tiny_computer.core.BionicWine
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.example.tiny_computer.core.BionicContainers
import com.example.tiny_computer.core.TinyPrefs
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.unit.Density
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.tiny_computer.R
import com.example.tiny_computer.core.AppImageInstaller
import com.example.tiny_computer.core.DesktopApps
import com.example.tiny_computer.core.ExeShortcuts
import com.example.tiny_computer.core.Launcher
import com.example.tiny_computer.core.ShortcutPrefs
import com.example.tiny_computer.core.VkMemLimit
import com.example.tiny_computer.core.FreedrenoGl
import com.example.tiny_computer.core.VulkanDrivers
import com.example.tiny_computer.core.ZinkDri3
import com.example.tiny_computer.core.Cfg
import com.example.tiny_computer.controls.ProfileStore
import com.example.tiny_computer.core.ShortcutRunner
import com.example.tiny_computer.core.Startup
import com.example.tiny_computer.core.TinyEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Menu Shortcut: daftar aplikasi Linux yang terpasang (berkas .desktop), dengan ikon yang sama
 * seperti di desktop tetapi kecil dan bersudut membulat. Ketuk = jalankan langsung tanpa Open
 * desktop (logika DroidDeck); tekan lama = pengaturan khusus aplikasi itu ([ShortcutPrefs]), tidak
 * berhubungan dengan pengaturan desktop utama.
 *
 * Tombol Add (+) menambah shortcut program Windows (.exe): berkas dipilih lewat pemilih berkas sistem lalu
 * dijalankan dengan `wine` di sesi proot baru, sama seperti aplikasi lain ([ExeShortcuts]).
 *
 * Daftar baru muncul setelah sistem selesai dipasang DAN desktop pernah dibuka sekali
 * ([DesktopApps.ready]); sebelum itu halaman hanya menampilkan petunjuk.
 */
@Composable
fun ShortcutScreen(onLaunch: (String) -> Unit, onShowTerminal: () -> Unit = {}) {
    val pal = LocalPalette.current
    val ready = remember { DesktopApps.ready() }
    var refresh by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var showHidden by remember { mutableStateOf(false) }
    // kolom cari hanya terbuka setelah tombol cari ditekan (seperti SearchView di toolbar Winlator)
    var searching by remember { mutableStateOf(false) }
    // mode tampilan seperti tombol grid/list Winlator: true = hanya ikon rapat (gaya pemilih game PS5), false = daftar dengan nama
    var iconMode by remember { mutableStateOf(TinyPrefs.getBool(PREF_ICON_MODE, true)) }
    var editing by remember { mutableStateOf<DesktopApps.App?>(null) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    // pilih .exe atau .AppImage: pemilih sistem tidak bisa menyaring ekstensi, jadi pilihan divalidasi
    // di ExeShortcuts / AppImageInstaller (AppImage: cek arsitektur dulu, hanya ARM64 yang dipasang)
    val exePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val picked = withContext(Dispatchers.IO) { AppImageInstaller.displayName(ctx, uri) }
            if (AppImageInstaller.isAppImageName(picked)) {
                Toast.makeText(ctx, R.string.tc_sc_ai_checking, Toast.LENGTH_SHORT).show()
                val r = withContext(Dispatchers.IO) { AppImageInstaller.prepare(ctx, uri) }
                val msg = when (r) {
                    is AppImageInstaller.Outcome.Ready -> {
                        val command = AppImageInstaller.terminalCommand(r.id)
                        AppImageInstaller.watch(r.id)
                        if (Startup.phase == Startup.Phase.DONE && Launcher.isStarted) {
                            // kontainer sudah berjalan: skrip pasang langsung dijalankan di terminal
                            Launcher.runInTerminal(ctx, command)
                            onShowTerminal()
                        } else {
                            // kontainer dinyalakan dulu; perintahnya ditulis ke terminal begitu siap
                            Startup.beginForTerminal(ctx, command)
                        }
                        ctx.getString(R.string.tc_sc_ai_installing, r.name)
                    }
                    AppImageInstaller.Outcome.NotAppImage -> ctx.getString(R.string.tc_sc_ai_not_appimage)
                    is AppImageInstaller.Outcome.WrongArch -> ctx.getString(R.string.tc_sc_ai_wrong_arch, r.arch)
                    is AppImageInstaller.Outcome.BadType -> ctx.getString(R.string.tc_sc_ai_bad_type, r.type)
                    AppImageInstaller.Outcome.NoSystem -> ctx.getString(R.string.tc_sc_ai_no_system)
                    is AppImageInstaller.Outcome.NoSpace -> ctx.getString(R.string.tc_sc_ai_no_space, r.needMb)
                    is AppImageInstaller.Outcome.Failed -> ctx.getString(R.string.tc_sc_add_failed, r.message)
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                return@launch
            }
            val r = withContext(Dispatchers.IO) { ExeShortcuts.addFromUri(ctx, uri) }
            val msg = when (r) {
                is ExeShortcuts.Outcome.Ok -> { refresh++; ctx.getString(R.string.tc_sc_added, r.name) }
                ExeShortcuts.Outcome.NotExe -> ctx.getString(R.string.tc_sc_add_not_exe)
                ExeShortcuts.Outcome.BadLocation -> ctx.getString(R.string.tc_sc_add_bad_location)
                ExeShortcuts.Outcome.NeedWine -> ctx.getString(R.string.tc_sc_add_need_wine)
                is ExeShortcuts.Outcome.Failed -> ctx.getString(R.string.tc_sc_add_failed, r.message)
            }
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }

    val apps by produceState<List<DesktopApps.App>?>(initialValue = null, ready, refresh) {
        value = if (ready) withContext(Dispatchers.IO) { DesktopApps.scan() } else emptyList()
    }
    val version = ShortcutPrefs.version
    val list = apps
    val settings = remember(list, version) { list.orEmpty().associate { it.id to ShortcutPrefs.get(it.id) } }
    // disembunyikan = disembunyikan pengguna ATAU aplikasi sistem; keduanya bisa ditampilkan lewat "Show hidden"
    fun isHidden(a: DesktopApps.App) = a.system || settings[a.id]?.hidden == true
    val hiddenCount = list.orEmpty().count { isHidden(it) }
    val q = query.trim().lowercase()
    val visible = remember(list, settings, q, showHidden) {
        fun label(a: DesktopApps.App) = settings[a.id]?.name?.ifBlank { null } ?: a.name
        list.orEmpty().filter { a ->
            (showHidden || !isHidden(a)) &&
                (q.isEmpty() || label(a).lowercase().contains(q) || a.comment.lowercase().contains(q) ||
                    a.id.lowercase().contains(q) || a.exec.lowercase().contains(q))
        }.sortedBy { label(it).lowercase() }
    }

    Column(Modifier.fillMaxSize()) {
        if (ready && list != null) {
            // Seperti header Library Winlator: judul di kiri, tombol ikon tanpa teks di kanan (cari, mode tampilan,
            // tampilkan yang disembunyikan/aplikasi sistem, refresh, tambah/pasang .exe atau AppImage)
            ShortcutHeader(
                searching = searching, query = query, onQuery = { query = it },
                onSearch = { searching = true }, onCloseSearch = { query = ""; searching = false },
                iconMode = iconMode, onToggleMode = { iconMode = !iconMode; TinyPrefs.setBool(PREF_ICON_MODE, iconMode) },
                showHidden = showHidden, hiddenCount = hiddenCount, onToggleHidden = { showHidden = !showHidden },
                onRefresh = { refresh++ }, onAdd = { exePicker.launch(arrayOf("*/*")) },
            )
        } else {
            ScreenTitle(stringResource(R.string.tc_nav_shortcut), stringResource(R.string.tc_sc_hint))
        }
        when {
            !ready -> DeckGroup(stringResource(R.string.tc_nav_shortcut)) { DeckNote(stringResource(R.string.tc_sc_not_ready)) }
            list == null -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = pal.signal)
            }
            else -> {
                // Mode ikon: ikon besar tanpa teks yang saling berdekatan (gaya pemilih game PS5); mode daftar: satu
                // baris per aplikasi dengan nama. Petunjuk kosong/tidak cocok tetap item satu baris penuh di grid yang sama.
                LazyVerticalGrid(
                    columns = if (iconMode) GridCells.Adaptive(minSize = ICON_TILE_MIN) else GridCells.Adaptive(minSize = 280.dp),
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (iconMode) 4.dp else 8.dp),
                    verticalArrangement = Arrangement.spacedBy(if (iconMode) 4.dp else 2.dp),
                ) {
                    if (visible.isEmpty()) {
                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                            HintText(stringResource(if (list.none { !it.system }) R.string.tc_sc_empty else R.string.tc_sc_no_match))
                        }
                    }
                    items(visible, key = { it.id }) { app ->
                        val s = settings[app.id]
                        val label = s?.name?.ifBlank { null } ?: app.name
                        if (iconMode) {
                            AppTile(
                                app = app, label = label, dimmed = isHidden(app),
                                onClick = { onLaunch(app.id) }, onLongClick = { editing = app },
                            )
                        } else {
                            AppRow(
                                app = app, label = label, dimmed = isHidden(app),
                                onClick = { onLaunch(app.id) }, onLongClick = { editing = app },
                            )
                        }
                    }
                }
            }
        }
    }

    editing?.let { app ->
        AppSettingsDialog(app, onRemoved = { editing = null; refresh++ }, onShowTerminal = onShowTerminal) { editing = null }
    }
}

/** Tombol ikon tanpa teks bergaya LibraryTopIcon Winlator: kotak 44 dp bersudut membulat; [selected] memberi latar tipis berwarna sinyal. */
@Composable
private fun IconAction(icon: ImageVector, description: String, selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val pal = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.padding(horizontal = 1.dp).size(42.dp).clip(shape)
            .background(if (selected) pal.signal.copy(alpha = 0.16f) else Color.Transparent, shape)
            .alpha(if (enabled) 1f else 0.4f)
            .semantics { contentDescription = description; role = Role.Button }
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Icon(icon, null, tint = if (selected) pal.signal else pal.onSurfaceVariant, modifier = Modifier.size(23.dp))
    }
}

/**
 * Header halaman Shortcut: judul di kiri dan deretan tombol ikon di kanan (semuanya tanpa teks, penjelasan hanya untuk
 * aksesibilitas). Tombol cari mengganti seluruh baris dengan kolom cari (seperti SearchView Winlator) dan ikon tutup.
 */
@Composable
private fun ShortcutHeader(
    searching: Boolean, query: String, onQuery: (String) -> Unit, onSearch: () -> Unit, onCloseSearch: () -> Unit,
    iconMode: Boolean, onToggleMode: () -> Unit,
    showHidden: Boolean, hiddenCount: Int, onToggleHidden: () -> Unit,
    onRefresh: () -> Unit, onAdd: () -> Unit,
) {
    val pal = LocalPalette.current
    val land = isLandscape()
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = if (land) 6.dp else 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (searching) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            val shape = RoundedCornerShape(12.dp)
            OutlinedTextField(
                value = query, onValueChange = onQuery, singleLine = true, shape = shape,
                leadingIcon = { Icon(Icons.Filled.Search, stringResource(R.string.tc_sc_search), tint = pal.onSurfaceVariant) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = pal.signal, unfocusedBorderColor = pal.line2,
                    focusedTextColor = pal.onBackground, unfocusedTextColor = pal.onBackground,
                    cursorColor = pal.signal, focusedContainerColor = pal.surfaceVariant.copy(alpha = 0.5f),
                    unfocusedContainerColor = Color.Transparent,
                ),
                modifier = Modifier.weight(1f).focusRequester(focus),
            )
            IconAction(Icons.Filled.Close, stringResource(R.string.tc_sc_search_close), onClick = onCloseSearch)
        } else {
            Text(
                stringResource(R.string.tc_nav_shortcut), style = MaterialTheme.typography.titleLarge, color = pal.onBackground,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 6.dp),
            )
            IconAction(Icons.Filled.Search, stringResource(R.string.tc_sc_search), onClick = onSearch)
            // mode tampilan: ikon menunjukkan mode yang akan dituju (seperti tombol grid/list Winlator)
            IconAction(
                if (iconMode) Icons.Filled.ViewList else Icons.Filled.GridView,
                stringResource(if (iconMode) R.string.tc_sc_view_list else R.string.tc_sc_view_icons), onClick = onToggleMode,
            )
            // sembunyikan/tampilkan aplikasi sistem dan yang disembunyikan pengguna; jumlahnya ada di keterangan aksesibilitas
            IconAction(
                if (showHidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                if (showHidden) stringResource(R.string.tc_sc_hide_hidden) else stringResource(R.string.tc_sc_show_hidden, hiddenCount),
                selected = showHidden, enabled = hiddenCount > 0 || showHidden, onClick = onToggleHidden,
            )
            IconAction(Icons.Filled.Refresh, stringResource(R.string.tc_sc_refresh), onClick = onRefresh)
            IconAction(Icons.Filled.Add, stringResource(R.string.tc_sc_add), onClick = onAdd)
        }
    }
}

/**
 * Mode ikon: kotak persegi berisi ikon saja, tanpa judul, saling berdekatan seperti pemilih game PS5. Nama aplikasi
 * hanya ada di keterangan aksesibilitas dan di dialog pengaturan. Ketuk = jalankan, tekan lama = pengaturan.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppTile(app: DesktopApps.App, label: String, dimmed: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    BoxWithConstraints(
        Modifier.fillMaxWidth().aspectRatio(1f).alpha(if (dimmed) 0.5f else 1f)
            .semantics { contentDescription = label }
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onLongClick() },
            ),
    ) { AppIcon(app, maxWidth, label, inset = ICON_TILE_INSET) }
}

/** Lebar minimum kotak ikon di mode ikon: makin kecil, makin banyak kolom dan makin kecil tiap ikon (dulu 76 dp). */
private val ICON_TILE_MIN = 46.dp

/** Jarak gambar ikon ke tepi kotaknya, sebagai pecahan ukuran kotak (dulu 0,12): lebih besar = gambar lebih kecil. */
private const val ICON_TILE_INSET = 0.16f

/** Mode daftar: ikon kecil + nama (satu baris) + keterangan; ketuk = jalankan, tekan lama = pengaturan. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppRow(app: DesktopApps.App, label: String, dimmed: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val pal = LocalPalette.current
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth().alpha(if (dimmed) 0.5f else 1f).clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onLongClick() },
            )
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppIcon(app, 34.dp, label)
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = pal.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (app.comment.isNotBlank()) {
                Text(app.comment, fontSize = 11.sp, color = pal.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Ikon dari tema ikon Linux (dimuat di thread latar); tanpa ikon: huruf pertama nama di atas permukaan yang sama. */
@Composable
private fun AppIcon(app: DesktopApps.App, size: Dp, label: String, inset: Float = 0.12f) {
    val pal = LocalPalette.current
    val px = with(LocalDensity.current) { size.roundToPx() }
    val bitmap by produceState<ImageBitmap?>(initialValue = null, app.id, app.icon, px) {
        value = withContext(Dispatchers.IO) { DesktopApps.icon(TinyEnv.containerDir(), app, px)?.asImageBitmap() }
    }
    val shape = RoundedCornerShape(size * 0.24f)
    Box(
        Modifier.size(size).clip(shape).background(pal.surfaceVariant, shape).border(1.dp, pal.line, shape),
        contentAlignment = Alignment.Center,
    ) {
        val b = bitmap
        if (b != null) {
            Image(bitmap = b, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(size * inset))
        } else {
            Text(label.firstOrNull()?.uppercase() ?: "?", color = pal.signal, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.42f).sp)
        }
    }
}

/**
 * Saklar untuk pilihan tiga keadaan (Default / On / Off): menampilkan nilai yang BERLAKU (nilai Settings bila Default).
 * Menyamai nilai Settings disimpan sebagai Default (tetap mengikuti Settings); selain itu disimpan sebagai On/Off.
 */
@Composable
private fun TriSwitchRow(label: String, hint: String?, value: String, global: Boolean, onPick: (String) -> Unit) {
    val checked = ShortcutPrefs.triState(value) ?: global
    DeckToggleRow(label, hint, checked) { on ->
        onPick(if (on == global) ShortcutPrefs.DEFAULT else if (on) ShortcutPrefs.ON else ShortcutPrefs.OFF)
    }
}

/** Ukuran layar siap pilih untuk sesi aplikasi (sama dengan daftar ukuran layar Winlator). */
private val SCREEN_PRESETS = listOf(
    "640x360", "780x360", "640x480", "800x600", "854x480", "960x544", "1024x768", "1280x576",
    "1280x720", "1280x1024", "1366x768", "1440x900", "1600x720", "1600x900", "1920x1080",
)

private const val SCREEN_CUSTOM = "custom"

/** Kunci TinyPrefs: true = mode ikon rapat tanpa teks (bawaan), false = mode daftar dengan nama. */
private const val PREF_ICON_MODE = "shortcutIconMode"

/**
 * Kategori dialog pengaturan aplikasi: rel tab di kiri seperti Pengaturan desktop ([LandscapeTabPane]), isi kategori
 * terpilih di kanan, semuanya tetap di dalam dialog.
 */
private enum class ShortcutTab(val title: Int, val icon: ImageVector, val wineOnly: Boolean = false) {
    LAUNCH(R.string.tc_sc_group_launch, Icons.Outlined.PlayArrow),
    DISPLAY(R.string.tc_disp_title, Icons.Outlined.DesktopWindows),
    GENERAL(R.string.tc_sc_tab_general, Icons.Outlined.Tune, true),
    EMULATION(R.string.tc_sc_tab_emulation, Icons.Outlined.Memory, true),
    GRAPHICS(R.string.tc_set_tab_graphics, Icons.Outlined.Monitor),
    COMPONENTS(R.string.tc_sc_tab_components, Icons.Outlined.Extension, true),
    CONTROLLER(R.string.tc_nav_controller, Icons.Outlined.SportsEsports),
    AUDIO(R.string.tc_group_audio, Icons.Outlined.MusicNote),
    STORAGE(R.string.tc_sc_tab_storage, Icons.Outlined.Folder, true),
    ENVIRONMENT(R.string.tc_sc_tab_environment, Icons.Outlined.Code, true),
    ADVANCED(R.string.tc_sc_tab_advanced, Icons.Outlined.Build, true),
}

/** Nama algoritma upscaler (indeks = Cfg.upscaler), sama dengan Pengaturan > Display. */
private val UPSCALERS = listOf("None", "Linear", "Nearest", "SGSR", "FSR", "FSR Fit", "Sharpen", "NIS", "SGSR HQ")

/**
 * Pengaturan satu aplikasi (tekan lama). Semua pilihan hanya berlaku untuk aplikasi ini dan
 * disimpan terpisah ([ShortcutPrefs]); pengaturan desktop utama tidak disentuh.
 */
@Composable
private fun AppSettingsDialog(app: DesktopApps.App, onRemoved: () -> Unit, onShowTerminal: () -> Unit, onDismiss: () -> Unit) {
    val pal = LocalPalette.current
    val ctx = LocalContext.current
    var s by remember(app.id) { mutableStateOf(ShortcutPrefs.get(app.id)) }
    var confirmRemove by remember(app.id) { mutableStateOf(false) }
    fun update(n: ShortcutPrefs.Settings) { s = n; ShortcutPrefs.save(app.id, n) }

    val def = stringResource(R.string.tc_sc_opt_default)
    val shape = RoundedCornerShape(20.dp)
    val cardH = (LocalConfiguration.current.screenHeightDp * 0.92f).dp
    // Isian yang kosong diisi dari berkas .desktop (Name, Exec, awalan env di Exec, Path); bila .desktop tidak memuatnya
    // tetap kosong. Teks isian disimpan di state lokal supaya mengosongkannya tidak langsung terisi lagi; nilai yang
    // sama dengan bawaan .desktop disimpan sebagai kosong (= ikuti .desktop).
    val d = remember(app.id) { ShortcutRunner.desktopDefaults(app) }
    var nameText by remember(app.id) { mutableStateOf(s.name.ifBlank { d.name }) }
    var commandText by remember(app.id) { mutableStateOf(s.command.ifBlank { d.command }) }
    var workText by remember(app.id) { mutableStateOf(s.workDir.ifBlank { d.workDir }) }
    var envText by remember(app.id) { mutableStateOf(s.env.ifBlank { d.env }) }
    // variabel HiDPI: kosong di penyimpanan = ikut Settings, jadi isian menampilkan nilai Settings sebagai awal
    var hidpiText by remember(app.id) { mutableStateOf(s.hidpiOpt.ifBlank { Cfg.defaultHidpiOpt }) }
    // buffer awal Direct audio: kosong di penyimpanan (-1) = ikut Settings, jadi isian menampilkan nilai Settings sebagai awal
    var audioBufText by remember(app.id) { mutableStateOf((if (s.audioBuffer > 0) s.audioBuffer else Cfg.directAudioBufferMs).toString()) }
    fun stored(text: String, def: String) = if (text.trim() == def.trim()) "" else text
    // ukuran layar: pratetap atau isian sendiri; dinaikkan ke sini agar Reset ikut mengosongkannya
    var customScreen by remember(app.id) { mutableStateOf(s.screen.isNotEmpty() && s.screen !in SCREEN_PRESETS) }
    var cw by remember(app.id) { mutableStateOf(ShortcutPrefs.parseSize(s.screen)?.first?.toString().orEmpty()) }
    var ch by remember(app.id) { mutableStateOf(ShortcutPrefs.parseSize(s.screen)?.second?.toString().orEmpty()) }
    var tabIndex by remember(app.id) { mutableIntStateOf(0) }
    // .exe lewat Wine bionic: setelan Linux diganti setelan container bionic (ditimpa khusus Shortcut ini)
    val wineApp = remember(app.id, s.command) { Cfg.bionicWine && BionicWine.toolDir(ctx) != null && ShortcutRunner.isWineApp(app.id) }
    var bionicRev by remember(app.id) { mutableIntStateOf(0) }
    // tanpa container buatan pengguna tidak ada setelan bionic: shortcut memakai Wine di kontainer Linux
    val containerId = s.bionicContainer.takeIf { BionicContainers.exists(ctx, it) } ?: BionicContainers.list(ctx).firstOrNull()?.id
    @Composable
    fun Bionic(section: BionicSection) = key(containerId, bionicRev) {
        // tanpa `return@key`: return non-lokal dari lambda inline Composable membuat R8 gagal
        // ("Method name '<anonymous>' ... cannot be represented in dex format")
        if (containerId == null) {
            DeckNote("No container yet. Create one in the Containers tab to use bionic Wine.")
        } else {
            BionicContainerSettings(containerId, {}, app.id, section)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                DeckButton("Use container settings (all tabs)", Modifier.weight(1f), primary = false) {
                    TinyPrefs.removeKeys("bsc.${app.id}.")
                    bionicRev++
                }
            }
        }
    }
    // tab container bionic hanya untuk .exe; tabIndex = posisi di daftar yang tampil
    val tabs = ShortcutTab.entries.filter { wineApp || !it.wineOnly }
    val tab = tabs[tabIndex.coerceIn(0, tabs.size - 1)]

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ImmersiveWindow()
        Box(Modifier.fillMaxSize().clickableNoRipple(onDismiss), contentAlignment = Alignment.Center) {
            Row(
                Modifier.widthIn(max = 900.dp).fillMaxWidth(0.94f).height(cardH)
                    .clip(shape).background(pal.background, shape).border(1.dp, pal.line2, shape)
                    .clickableNoRipple {},
            ) {
                // ---- rel kiri: aplikasi dan kategori
                Column(Modifier.width(landscapeRailWidth()).fillMaxHeight().padding(10.dp)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(app, 40.dp, s.name.ifBlank { app.name })
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(s.name.ifBlank { app.name }, style = MaterialTheme.typography.titleSmall, color = pal.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(app.exec, style = MaterialTheme.typography.labelSmall, color = pal.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 4.dp)) {
                        tabs.forEachIndexed { i, t ->
                            RailTabItem(RailTab(i, stringResource(t.title), t.icon), t == tab) { tabIndex = i }
                        }
                    }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(pal.line))
                // ---- isi kategori terpilih; key(tab): tiap kategori mulai dari atas dengan state gulir baru
                key(tab) {
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                        // teks isi sedikit diperkecil seperti panel kanan Pengaturan: panel dialog lebih sempit dari satu layar
                        val dens = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(dens.density, dens.fontScale * 0.85f)) {
                            when (tab) {
                                ShortcutTab.LAUNCH -> {
                                    HintText(stringResource(R.string.tc_sc_settings_hint))
                                    DeckGroup(stringResource(R.string.tc_sc_group_launch)) {
                                        DeckTextRow(stringResource(R.string.tc_sc_name), nameText) { nameText = it; update(s.copy(name = stored(it, d.name))) }
                                        DeckTextRow(
                                            stringResource(R.string.tc_sc_command), commandText, hint = stringResource(R.string.tc_sc_command_hint), multiline = true,
                                        ) { commandText = it; update(s.copy(command = stored(it, d.command))) }
                                        DeckTextRow(stringResource(R.string.tc_sc_args), s.args) { update(s.copy(args = it)) }
                                        DeckTextRow(stringResource(R.string.tc_sc_workdir), workText) { workText = it; update(s.copy(workDir = stored(it, d.workDir))) }
                                        DeckTextRow(stringResource(R.string.tc_sc_env), envText, multiline = true) { envText = it; update(s.copy(env = stored(it, d.env))) }
                                        DeckToggleRow(stringResource(R.string.tc_sc_hide), null, s.hidden) { update(s.copy(hidden = it)) }
                                    }
                                    // .exe / AppImage buatan pengguna dihapus beserta berkasnya; aplikasi Linux lain: hanya entri .desktop-nya
                                    // yang dihapus (setelah konfirmasi), programnya tetap terpasang
                                    val userMade = ExeShortcuts.isExeShortcut(app.id) || AppImageInstaller.isAppImageShortcut(app.id)
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                        DeckButton(stringResource(R.string.tc_sc_remove), Modifier.weight(1f), primary = false) {
                                            if (!userMade) {
                                                confirmRemove = true
                                            } else {
                                                if (AppImageInstaller.isAppImageShortcut(app.id)) {
                                                    // uninstall AppImage = kebalikan pasang: skrip dijalankan di terminal kontainer
                                                    // (langkahnya terlihat di tab Terminal); tanpa sistem terpasang, hapus langsung
                                                    val id = app.id
                                                    if (AppImageInstaller.prepareRemove(id)) {
                                                        val command = AppImageInstaller.terminalRemoveCommand(id)
                                                        AppImageInstaller.watchRemove(id)
                                                        if (Startup.phase == Startup.Phase.DONE && Launcher.isStarted) {
                                                            Launcher.runInTerminal(ctx, command)
                                                            onShowTerminal()
                                                        } else {
                                                            Startup.beginForTerminal(ctx, command)
                                                        }
                                                        Toast.makeText(ctx, ctx.getString(R.string.tc_sc_ai_removing, app.name), Toast.LENGTH_LONG).show()
                                                    } else {
                                                        AppImageInstaller.remove(id)
                                                    }
                                                } else {
                                                    ExeShortcuts.remove(app.id)
                                                }
                                                onRemoved()
                                            }
                                        }
                                    }
                                }
                                ShortcutTab.DISPLAY -> {
                                    DeckGroup(stringResource(R.string.tc_disp_title)) {
                                        if (!wineApp) TriSwitchRow(stringResource(R.string.tc_sc_hidpi), null, s.hidpi, Cfg.isHidpiEnabled) { update(s.copy(hidpi = it)) }
                                        // variabel HiDPI khusus aplikasi ini: hanya bermakna saat HiDPI dinyalakan
                                        if (!wineApp && (ShortcutPrefs.triState(s.hidpi) ?: Cfg.isHidpiEnabled)) {
                                            DeckTextRow(stringResource(R.string.tc_ui_hidpi_env_var), hidpiText) {
                                                hidpiText = it; update(s.copy(hidpiOpt = stored(it, Cfg.defaultHidpiOpt)))
                                            }
                                        }
                                        // ukuran layar: bawaan (ikut Settings), pratetap, atau isian sendiri (lebar x tinggi)
                                        DeckChoiceRow(
                                            stringResource(R.string.tc_sc_screen), stringResource(R.string.tc_sc_screen_note),
                                            listOf(ShortcutPrefs.DEFAULT to def) +
                                                SCREEN_PRESETS.map { it to it.replace('x', '×') } +
                                                (SCREEN_CUSTOM to stringResource(R.string.tc_opt_custom)),
                                            when {
                                                customScreen -> SCREEN_CUSTOM
                                                s.screen.isEmpty() -> ShortcutPrefs.DEFAULT
                                                else -> s.screen
                                            },
                                        ) { pick ->
                                            when (pick) {
                                                ShortcutPrefs.DEFAULT -> { customScreen = false; update(s.copy(screen = "")) }
                                                SCREEN_CUSTOM -> {
                                                    customScreen = true
                                                    // mulai dari ukuran yang sedang berlaku supaya isiannya tidak kosong
                                                    if (ShortcutPrefs.parseSize(s.screen) == null) {
                                                        val (dw, dh) = Launcher.displaySize(ctx)
                                                        cw = dw.toString(); ch = dh.toString()
                                                        update(s.copy(screen = "${dw}x$dh"))
                                                    }
                                                }
                                                else -> { customScreen = false; update(s.copy(screen = pick)) }
                                            }
                                        }
                                        if (customScreen) {
                                            fun commit() {
                                                val w = cw.toIntOrNull()
                                                val h = ch.toIntOrNull()
                                                if (w != null && h != null) {
                                                    ShortcutPrefs.parseSize("${w}x$h")?.let { (nw, nh) -> update(s.copy(screen = "${nw}x$nh")) }
                                                }
                                            }
                                            DeckTextRow(stringResource(R.string.tc_ui_width), cw, number = true) { cw = it; commit() }
                                            DeckTextRow(stringResource(R.string.tc_ui_height), ch, number = true) { ch = it; commit() }
                                        }
                                        // FPS, present mode, buffering, dan upscaler khusus aplikasi ini (compositor Wayland dan server X++).
                                        // "Default" mengikuti Settings > Display.
                                        val fpsOpts = (listOf(0, 30, 45, 60, 90, 120, 144) + listOfNotNull(s.fps.takeIf { it >= 0 })).distinct().sorted()
                                        DeckChoiceRow(
                                            stringResource(R.string.tc_disp_fps), null,
                                            listOf(-1 to def) + fpsOpts.map { it to (if (it == 0) stringResource(R.string.tc_opt_panel_rate) else "$it FPS") },
                                            s.fps,
                                        ) { update(s.copy(fps = it)) }
                                        DeckChoiceRow(
                                            stringResource(R.string.tc_disp_vsync), stringResource(R.string.tc_disp_vsync_hint),
                                            listOf(
                                                -1 to def,
                                                0 to stringResource(R.string.tc_vsync_auto),
                                                1 to stringResource(R.string.tc_vsync_fifo),
                                                2 to stringResource(R.string.tc_vsync_fifo_relaxed),
                                                3 to stringResource(R.string.tc_vsync_mailbox),
                                                4 to stringResource(R.string.tc_vsync_immediate),
                                            ),
                                            s.presentMode,
                                        ) { update(s.copy(presentMode = it)) }
                                        // buffering swapchain dan upscaler: selalu tampil seperti Settings desktop (nilainya dipakai bila server/backend aktif memakainya)
                                        DeckChoiceRow(
                                            stringResource(R.string.tc_disp_buffering), stringResource(R.string.tc_disp_buffering_hint),
                                            listOf(
                                                -1 to def,
                                                0 to stringResource(R.string.tc_vsync_auto),
                                                2 to stringResource(R.string.tc_buffering_double),
                                                3 to stringResource(R.string.tc_buffering_triple),
                                                4 to stringResource(R.string.tc_buffering_quad),
                                            ),
                                            s.buffering,
                                        ) { update(s.copy(buffering = it)) }
                                        DeckChoiceRow(
                                            stringResource(R.string.tc_disp_upscaler), stringResource(R.string.tc_sc_upscaler_hint),
                                            listOf(-1 to def) + UPSCALERS.mapIndexed { i, n -> i to n },
                                            s.upscaler,
                                        ) { update(s.copy(upscaler = it)) }
                                    }
                                    // batas memori Vulkan khusus aplikasi ini; "Default" mengikuti Settings > Batas memori
                                    DeckGroup(stringResource(R.string.tc_mem_title), help = stringResource(R.string.tc_mem_help)) {
                                        @Composable
                                        fun memLabel(mb: Int): String = when {
                                            mb <= 0 -> stringResource(R.string.tc_mem_unlimited)
                                            mb < 1024 -> stringResource(R.string.tc_mem_mb, mb)
                                            else -> stringResource(R.string.tc_mem_gb, mb / 1024)
                                        }
                                        DeckChoiceRow(
                                            stringResource(R.string.tc_mem_compositor), stringResource(R.string.tc_mem_compositor_hint),
                                            listOf(-1 to def) + VkMemLimit.STEPS.map { it to memLabel(it) },
                                            s.compositorMem,
                                        ) { update(s.copy(compositorMem = it)) }
                                        if (!wineApp) DeckChoiceRow(
                                            stringResource(R.string.tc_mem_vulkan), stringResource(R.string.tc_mem_vulkan_hint),
                                            listOf(-1 to def) + VkMemLimit.STEPS.map { it to memLabel(it) },
                                            s.vulkanMem,
                                        ) { update(s.copy(vulkanMem = it)) }
                                    }
                                }
                                ShortcutTab.GENERAL -> {
                                    // ---- Container Wine bionic (Proton + prefix) untuk program .exe
                                    DeckGroup("Container Wine bionic", help = "Applies to .exe shortcuts running through bionic Wine. Manage containers in the Containers tab.") {
                                        val containers = remember { BionicContainers.list(ctx) }
                                        if (containers.isEmpty() || containerId == null) DeckNote("No container yet. Create one in the Containers tab.")
                                        else DeckChoiceRow(
                                            "Container", null,
                                            containers.map { it.id to it.name },
                                            containerId,
                                        ) { update(s.copy(bionicContainer = it)) }
                                    }
                                    Bionic(BionicSection.GENERAL)
                                }
                                ShortcutTab.EMULATION -> Bionic(BionicSection.EMULATION)
                                ShortcutTab.COMPONENTS -> Bionic(BionicSection.COMPONENTS)
                                ShortcutTab.STORAGE -> Bionic(BionicSection.STORAGE)
                                ShortcutTab.ENVIRONMENT -> Bionic(BionicSection.ENVIRONMENT)
                                ShortcutTab.ADVANCED -> Bionic(BionicSection.ADVANCED)
                                // Tab Graphics: tiap teknologi punya grup sendiri; pilihan yang saling bentrok dijadikan satu pilihan dan
                                // setelan milik pilihan yang tidak berlaku disembunyikan (sama dengan Pengaturan desktop). "Default" = ikut Settings.
                                ShortcutTab.GRAPHICS -> {
                                    val server = ShortcutPrefs.displayServer(app.id)
                                    val xpp = server == Cfg.DISPLAY_XPP
                                    val turnipOn = when (s.gpu) {
                                        ShortcutPrefs.GPU_TURNIP -> true
                                        ShortcutPrefs.GPU_SOFTWARE -> false
                                        else -> Cfg.turnip
                                    }
                                    val auto = stringResource(R.string.tc_drv_auto)

                                    // ---- Display server (+ setelan X++ atau Xwayland/Wayland)
                                    // Wine bionic: hanya tampil bila pernah diubah, supaya bisa dikembalikan ke Default
                                    if (!wineApp || s.display != ShortcutPrefs.DEFAULT) DeckGroup(stringResource(R.string.tc_ui_display_server), help = stringResource(R.string.tc_sc_desktop_note)) {
                                        DeckChoiceRow(
                                            stringResource(R.string.tc_gfx_server_row), null,
                                            listOf(
                                                ShortcutPrefs.DEFAULT to def,
                                                ShortcutPrefs.DISPLAY_XWAYLAND to stringResource(R.string.tc_ui_display_xwayland),
                                                ShortcutPrefs.DISPLAY_WAYLAND to stringResource(R.string.tc_ui_display_wayland),
                                                ShortcutPrefs.DISPLAY_XPP to stringResource(R.string.tc_ui_display_xpp),
                                            ),
                                            s.display,
                                        ) { update(s.copy(display = it)) }
                                    }
                                    if (!wineApp) {
                                    if (xpp) {
                                        DeckGroup(stringResource(R.string.tc_gfx_xpp_group)) {
                                            DeckChoiceRow(
                                                stringResource(R.string.tc_ui_xpp_backend), null,
                                                listOf(
                                                    ShortcutPrefs.DEFAULT to def, "vulkan" to "Vulkan", "egl" to "EGL (OpenGL ES)",
                                                    "displayx" to "DisplayX (SurfaceControl)", "old" to "Old Display (EGL)",
                                                ),
                                                s.xppBackend,
                                            ) { update(s.copy(xppBackend = it)) }
                                            if (ShortcutPrefs.xppBackend(app.id) == Cfg.XPP_DISPLAYX) {
                                                // DisplayX+ per Shortcut: menyalakan soket bypass X11 di server X++ (sesi dimulai ulang bila berubah)
                                                TriSwitchRow(stringResource(R.string.tc_ui_xpp_displayx_plus), null, s.displayXPlus, Cfg.xppDisplayXPlus) {
                                                    update(s.copy(displayXPlus = it))
                                                }
                                            }
                                            // urutan warna swapchain Vulkan: berlaku di semua mode X++ (default = ikut pengaturan Desktop)
                                            DeckChoiceRow(
                                                stringResource(R.string.tc_ui_xpp_surface_format), null,
                                                listOf(ShortcutPrefs.DEFAULT to def, "rgba" to "RGBA", "bgra" to "BGRA"),
                                                s.surfaceFormat,
                                            ) { update(s.copy(surfaceFormat = it)) }
                                            if (turnipOn) {
                                                TriSwitchRow(
                                                    stringResource(R.string.tc_ui_xpp_qt_gpu), stringResource(R.string.tc_ui_xpp_qt_gpu_hint),
                                                    s.qtGpu, Cfg.xppQtGpu,
                                                ) { update(s.copy(qtGpu = it)) }
                                            }
                                        }
                                    } else {
                                        // X++ tidak punya DRI3 yang bisa dipakai Mesa, jadi DRI3 hanya untuk Xwayland/Wayland
                                        DeckGroup(stringResource(R.string.tc_gfx_xwayland_group)) {
                                            TriSwitchRow(
                                                stringResource(R.string.tc_ui_enable_d_r_i3), stringResource(R.string.tc_sc_dri3_hint),
                                                s.dri3, Cfg.dri3,
                                            ) { update(s.copy(dri3 = it)) }
                                            TriSwitchRow(
                                                stringResource(R.string.tc_ui_wayland_wsi_sw), stringResource(R.string.tc_sc_wayland_wsi_sw_hint),
                                                s.waylandWsiSw, Cfg.waylandWsiSw,
                                            ) { update(s.copy(waylandWsiSw = it)) }
                                        }
                                    }

                                    // ---- GPU: Default / Software / Turnip
                                    DeckGroup(stringResource(R.string.tc_ui_graphics_acceleration)) {
                                        DeckChoiceRow(
                                            stringResource(R.string.tc_sc_gpu), null,
                                            listOf(
                                                ShortcutPrefs.DEFAULT to def,
                                                ShortcutPrefs.GPU_SOFTWARE to stringResource(R.string.tc_sc_gpu_software),
                                                ShortcutPrefs.GPU_TURNIP to stringResource(R.string.tc_sc_gpu_turnip),
                                            ),
                                            s.gpu,
                                        ) { update(s.copy(gpu = it)) }
                                        // variabel Turnip hanya bermakna bila Turnip dipakai aplikasi ini
                                        if (turnipOn) {
                                            DeckTextRow(
                                                stringResource(R.string.tc_ui_turnip_env_var), s.turnipOpt,
                                                hint = stringResource(R.string.tc_sc_turnip_env_hint), multiline = true,
                                            ) { update(s.copy(turnipOpt = it)) }
                                        }
                                    }

                                    if (turnipOn) {
                                        // ---- Vulkan guest: Turnip di kontainer ATAU Vortek (Vortek hanya di X++; saling menggantikan)
                                        val vortekOn = ShortcutPrefs.vortekOn(app.id, xpp)
                                        DeckGroup(stringResource(R.string.tc_gfx_vulkan_group), help = stringResource(R.string.tc_gfx_vulkan_hint)) {
                                            DeckChoiceRow(
                                                stringResource(R.string.tc_gfx_vulkan_renderer), null,
                                                listOf(
                                                    ShortcutPrefs.DEFAULT to def,
                                                    ShortcutPrefs.VK_TURNIP to stringResource(R.string.tc_gfx_vk_turnip),
                                                ) + listOf(ShortcutPrefs.VK_VORTEK to stringResource(R.string.tc_gfx_vk_vortek)),
                                                s.vulkanRenderer,
                                            ) { update(s.copy(vulkanRenderer = it)) }
                                            // driver Vulkan Linux hanya berlaku bila Vortek tidak dipakai (Vortek mengganti ICD guest)
                                            if (!vortekOn) {
                                                val linux = remember { VulkanDrivers.installedLinux(ctx) }
                                                DeckChoiceRow(
                                                    stringResource(R.string.tc_drv_linux), null,
                                                    listOf("" to def, ShortcutPrefs.AUTO to auto) + linux.map { it to VulkanDrivers.label(ctx, it, true) },
                                                    if (s.linuxDriver.isEmpty() || s.linuxDriver == ShortcutPrefs.AUTO || s.linuxDriver in linux) s.linuxDriver else "",
                                                ) { update(s.copy(linuxDriver = it)) }
                                            }
                                        }

                                        // ---- OpenGL guest: Zink / Freedreno OpenGL / Gladio (satu pilihan; Gladio hanya di X++)
                                        val gladioOn = ShortcutPrefs.gladioOn(app.id, xpp)
                                        DeckGroup(stringResource(R.string.tc_gfx_gl_group), help = stringResource(R.string.tc_gfx_gl_hint)) {
                                            DeckChoiceRow(
                                                stringResource(R.string.tc_gl_driver), null,
                                                listOf(
                                                    ShortcutPrefs.DEFAULT to def,
                                                    ShortcutPrefs.GL_ZINK to stringResource(R.string.tc_gl_zink),
                                                    ShortcutPrefs.GL_FREEDRENO to stringResource(R.string.tc_gl_freedreno),
                                                ) + (if (xpp) listOf(ShortcutPrefs.GL_GLADIO to stringResource(R.string.tc_gfx_gl_gladio)) else emptyList()),
                                                if (!xpp && s.glRenderer == ShortcutPrefs.GL_GLADIO) ShortcutPrefs.DEFAULT else s.glRenderer,
                                            ) { update(s.copy(glRenderer = it)) }
                                            if (!gladioOn) {
                                                if (ShortcutPrefs.glDriver(app.id) == ShortcutPrefs.GL_ZINK) {
                                                    val zinks = remember { ZinkDri3.installed(ctx) }
                                                    TriSwitchRow(
                                                        stringResource(R.string.tc_zdri3_title), stringResource(R.string.tc_zdri3_hint),
                                                        s.zinkCustom, Cfg.zinkDri3,
                                                    ) { update(s.copy(zinkCustom = it)) }
                                                    if (zinks.isNotEmpty()) {
                                                        DeckChoiceRow(
                                                            stringResource(R.string.tc_zdri3_version), null,
                                                            listOf("" to def) + zinks.map { it to ZinkDri3.label(ctx, it) },
                                                            if (s.zinkVersion in zinks) s.zinkVersion else "",
                                                        ) { update(s.copy(zinkVersion = it)) }
                                                    }
                                                } else {
                                                    val freedrenos = remember { FreedrenoGl.installed(ctx) }
                                                    if (freedrenos.isNotEmpty()) {
                                                        DeckChoiceRow(
                                                            stringResource(R.string.tc_fdgl_version), null,
                                                            listOf("" to def) + freedrenos.map { it to FreedrenoGl.label(ctx, it) },
                                                            if (s.freedrenoVersion in freedrenos) s.freedrenoVersion else "",
                                                        ) { update(s.copy(freedrenoVersion = it)) }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    }

                                    if (wineApp) Bionic(BionicSection.VIDEO)

                                    // ---- Driver tampilan compositor + HDR (dipilih saat compositor dinyalakan)
                                    DeckGroup(stringResource(R.string.tc_gfx_compositor_group), help = stringResource(R.string.tc_sc_compositor_note)) {
                                        val androids = remember { VulkanDrivers.installedAndroid(ctx) }
                                        DeckChoiceRow(
                                            stringResource(R.string.tc_drv_android), null,
                                            listOf("" to def, ShortcutPrefs.AUTO to auto) + androids.map { it to VulkanDrivers.label(ctx, it, false) },
                                            if (s.androidDriver.isEmpty() || s.androidDriver == ShortcutPrefs.AUTO || s.androidDriver in androids) s.androidDriver else "",
                                        ) { update(s.copy(androidDriver = it)) }
                                        TriSwitchRow(
                                            stringResource(R.string.tc_fx_hdr_output), stringResource(R.string.tc_fx_hdr_output_hint),
                                            s.hdr, Cfg.hdrOutput,
                                        ) { update(s.copy(hdr = it)) }
                                    }

                                    // ---- Sesi desktop Shortcut
                                    if (!wineApp || s.desktopMode != ShortcutPrefs.DEFAULT) DeckGroup(stringResource(R.string.tc_gfx_session_group), help = stringResource(R.string.tc_sc_desktop_note)) {
                                        TriSwitchRow(
                                            stringResource(R.string.tc_ui_shortcut_desktop), stringResource(R.string.tc_ui_shortcut_desktop_hint),
                                            s.desktopMode, Cfg.shortcutDesktop,
                                        ) { update(s.copy(desktopMode = it)) }
                                        TriSwitchRow(
                                            stringResource(R.string.tc_ui_xfce_compositor), stringResource(R.string.tc_ui_xfce_compositor_hint),
                                            s.compositor, Cfg.xfceCompositor,
                                        ) { update(s.copy(compositor = it)) }
                                    }
                                }
                                // Sound mode khusus aplikasi ini: tidak mengubah mode audio global dan aplikasi lain.
                                ShortcutTab.AUDIO -> if (wineApp) Bionic(BionicSection.AUDIO) else DeckGroup(stringResource(R.string.tc_group_audio), help = stringResource(R.string.tc_sc_sound_hint)) {
                                    DeckChoiceRow(
                                        stringResource(R.string.tc_sc_sound_mode), null,
                                        listOf(
                                            ShortcutPrefs.DEFAULT to def,
                                            ShortcutPrefs.SOUND_PULSE to stringResource(R.string.tc_sc_sound_pulse),
                                            ShortcutPrefs.SOUND_ALSA to stringResource(R.string.tc_sc_sound_alsa),
                                        ),
                                        s.sound,
                                    ) { update(s.copy(sound = it)) }
                                    // sama dengan Settings > Audio: ALSA dipaksa (SDL_AUDIODRIVER=alsa) dan buffer awal Direct audio
                                    TriSwitchRow(
                                        stringResource(R.string.tc_ui_direct_audio_alsa), stringResource(R.string.tc_ui_direct_audio_alsa_hint),
                                        s.preferAlsa, Cfg.directAudioPreferAlsa || s.sound == ShortcutPrefs.SOUND_ALSA,
                                    ) { update(s.copy(preferAlsa = it)) }
                                    DeckTextRow(stringResource(R.string.tc_ui_direct_audio_buffer), audioBufText, number = true) { txt ->
                                        audioBufText = txt
                                        val v = txt.toIntOrNull()
                                        if (v != null && v in 10..200) update(s.copy(audioBuffer = if (v == Cfg.directAudioBufferMs) -1 else v))
                                    }
                                }
                                // Controller layar khusus aplikasi ini: DroidDeck ATAU Winlator style (tidak pernah keduanya) atau tidak ada
                                ShortcutTab.CONTROLLER -> {
                                DeckGroup(stringResource(R.string.tc_nav_controller)) {
                                    DeckChoiceRow(
                                        stringResource(R.string.tc_sc_controller_mode), null,
                                        listOf(
                                            ShortcutPrefs.DEFAULT to def,
                                            ShortcutPrefs.CONTROLLER_DECK to stringResource(R.string.tc_sc_controller_deck),
                                            ShortcutPrefs.CONTROLLER_WINLATOR to stringResource(R.string.tc_sc_controller_winlator),
                                            ShortcutPrefs.CONTROLLER_NONE to stringResource(R.string.tc_sc_controller_none),
                                        ),
                                        s.controller,
                                    ) { update(s.copy(controller = it, pad = ShortcutPrefs.DEFAULT)) }
                                    // Winlator style dipilih: pilihan profil kontrol muncul di bawahnya
                                    if (s.controller == ShortcutPrefs.CONTROLLER_WINLATOR) {
                                        val profiles = remember { ProfileStore.profiles(ctx) }
                                        DeckChoiceRow(
                                            stringResource(R.string.wl_profile), null,
                                            listOf(-1 to stringResource(R.string.tc_sc_profile_follow)) + profiles.map { it.id to it.name },
                                            s.profile,
                                        ) { update(s.copy(profile = it)) }
                                    }
                                }
                                if (wineApp) Bionic(BionicSection.CONTROLLER)
                                }
                            }
                        }
                    }
                }
            }
            if (confirmRemove) {
                AlertDialog(
                    onDismissRequest = { confirmRemove = false },
                    title = { ImmersiveWindow(); Text(stringResource(R.string.tc_sc_remove_confirm_title)) },
                    text = { Text(stringResource(R.string.tc_sc_remove_confirm_body, app.id)) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmRemove = false
                            val ok = DesktopApps.removeShortcut(app.id)
                            Toast.makeText(
                                ctx, ctx.getString(if (ok) R.string.tc_sc_removed else R.string.tc_sc_remove_failed, app.name), Toast.LENGTH_LONG,
                            ).show()
                            onRemoved()
                        }) { Text(stringResource(R.string.tc_sc_remove_confirm)) }
                    },
                    dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.tc_ui_cancel)) } },
                )
            }
        }
    }
}
