package com.example.tiny_computer.ui

import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Tune
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.key
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.widget.Toast
import com.example.tiny_computer.core.ExeShortcuts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.tiny_computer.core.BionicContainers
import com.example.tiny_computer.core.BionicWine

/**
 * Tab Containers: daftar container Wine bionic (seperti Winlator). Tombol + membuat container baru dengan prefix sendiri;
 * ikon setelan di tiap baris membuka setelan container itu (Proton, DXVK/VKD3D, emulator x86, Turnip, FEX, grafis).
 * Setelan bionic dulu ada di Pengaturan > Open desktop; sekarang semuanya di sini.
 */
@Composable
fun ContainersScreen(onRunApp: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var rev by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf<BionicContainers.Info?>(null) }
    var components by rememberSaveable { mutableStateOf(false) }
    val id = selected?.takeIf { BionicContainers.exists(ctx, it) }

    if (!components && id != null) {
        ContainerDetail(
            id,
            onBack = { selected = null; rev++ },
            onDelete = { confirmDelete = BionicContainers.list(ctx).firstOrNull { it.id == id } },
        )
    } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        if (components) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                DeckHeaderIconAction(Icons.Filled.ArrowBack, "Back to container list") { components = false; rev++ }
                ScreenTitle("Components", "Install and delete Proton, DXVK, VKD3D, emulators and drivers")
            }
            ComponentsScreen()
        } else {
            ScreenTitle("Containers", "Bionic Wine containers: separate prefix and Proton for each")
            BionicCoreGroup()
            DeckGroup("Components") {
                DeckActionRow("Bionic components", "Proton, DXVK, VKD3D, Box, Cross86, FEX, drivers", "Open") { components = true }
            }
            DeckGroup(
                "Container",
                help = "Each container has its own Wine prefix, Proton, DXVK/VKD3D, x86 emulator, Turnip and graphics options. " +
                    "Choose which container an .exe shortcut uses in the Shortcut settings. Tap the settings icon to configure a container.",
                headerAction = {
                    DeckHeaderIconAction(Icons.Filled.Add, "Add container") {
                        selected = BionicContainers.create(ctx, "").id
                    }
                },
            ) {
                val list = remember(rev, selected) { BionicContainers.list(ctx) }
                if (list.isEmpty()) DeckNote("No container yet. Tap + to create one, then pick a Proton for it in Components.")
                list.forEach { c ->
                    val bc = BionicContainers.settings(ctx, c.id)
                    val proton = bc.wineImport.ifEmpty {
                        if (BionicWine.toolDir(ctx)?.let { BionicWine.hasBundledWine(it) } == true) "DroidDeck default" else "no Proton yet"
                    }
                    DeckRow("${c.name}\n$proton · ${bc.gfx}", null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DeckHeaderIconAction(Icons.Filled.Settings, "Container settings: ${c.name}") { selected = c.id }
                            DeckHeaderIconAction(Icons.Filled.Delete, "Delete container ${c.name}") { confirmDelete = c }
                            DeckHeaderIconAction(Icons.Filled.PlayArrow, "Run explorer (wfm.exe) in container ${c.name}") {
                                val sid = ExeShortcuts.prepareWfm(ctx, c.id)
                                if (sid != null) onRunApp(sid)
                                else Toast.makeText(ctx, "Failed to prepare wfm.exe", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
    }
    confirmDelete?.let { c ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { ImmersiveWindow(); Text("Delete container?") },
            text = { Text("Container \"${c.name}\" and its Wine prefix (game data in the prefix) will be deleted. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { BionicContainers.delete(ctx, c.id); confirmDelete = null; selected = null; rev++ }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

private class ContainerTab(val section: BionicSection, val title: String, val icon: ImageVector)

private val CONTAINER_TABS = listOf(
    ContainerTab(BionicSection.GENERAL, "General", Icons.Filled.Tune),
    ContainerTab(BionicSection.EMULATION, "Emulation", Icons.Filled.Memory),
    ContainerTab(BionicSection.VIDEO, "Graphics", Icons.Filled.Monitor),
    ContainerTab(BionicSection.COMPONENTS, "Components", Icons.Filled.Extension),
    ContainerTab(BionicSection.CONTROLLER, "Input", Icons.Filled.SportsEsports),
    ContainerTab(BionicSection.AUDIO, "Audio", Icons.Filled.VolumeUp),
    ContainerTab(BionicSection.STORAGE, "Storage", Icons.Filled.Folder),
    ContainerTab(BionicSection.ENVIRONMENT, "Environment", Icons.Filled.Code),
    ContainerTab(BionicSection.ADVANCED, "Advanced", Icons.Filled.Build),
)

/** Setelan satu container dengan rel tab: di samping (lanskap) atau deretan chip di atas (potret). */
@Composable
private fun ContainerDetail(id: String, onBack: () -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    var index by rememberSaveable(id) { mutableIntStateOf(0) }
    val tab = CONTAINER_TABS[index.coerceIn(CONTAINER_TABS.indices)]
    val content: @Composable (Modifier) -> Unit = { modifier ->
        // key: tiap tab mulai dari atas dan membaca ulang setelan tersimpan
        key(id, tab.section) {
            Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                BionicContainerSettings(id, onBack, section = tab.section)
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            DeckHeaderIconAction(Icons.Filled.ArrowBack, "Back to container list", onBack)
            Text(
                BionicContainers.name(ctx, id), Modifier.weight(1f).padding(start = 12.dp),
                style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface,
            )
            DeckHeaderIconAction(Icons.Filled.Delete, "Delete container", onDelete)
        }
        if (isLandscape()) {
            Row(Modifier.fillMaxWidth().weight(1f)) {
                Column(Modifier.width(148.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(8.dp)) {
                    CONTAINER_TABS.forEachIndexed { i, t ->
                        RailTabItem(RailTab(i, t.title, t.icon), i == index) { index = i }
                    }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(LocalPalette.current.line))
                content(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
                CONTAINER_TABS.forEachIndexed { i, t ->
                    FilterChip(i == index, { index = i }, { Text(t.title) }, Modifier.padding(horizontal = 4.dp))
                }
            }
            content(Modifier.fillMaxWidth().weight(1f))
        }
    }
}
