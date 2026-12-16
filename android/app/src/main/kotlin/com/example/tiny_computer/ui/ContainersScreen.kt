package com.example.tiny_computer.ui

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

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        if (components) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                DeckHeaderIconAction(Icons.Filled.ArrowBack, "Back to container list") { components = false; rev++ }
                ScreenTitle("Components", "Install and delete Proton, DXVK, VKD3D, emulators and drivers")
            }
            ComponentsScreen()
        } else if (id != null) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                DeckHeaderIconAction(Icons.Filled.ArrowBack, "Back to container list") { selected = null; rev++ }
                ScreenTitle("Container settings", BionicContainers.name(ctx, id))
                if (id != BionicContainers.DEFAULT) {
                    DeckHeaderIconAction(Icons.Filled.Delete, "Delete container") {
                        confirmDelete = BionicContainers.list(ctx).firstOrNull { it.id == id }
                    }
                }
            }
            BionicContainerSettings(id) { selected = null; rev++ }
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
                list.forEach { c ->
                    val bc = BionicContainers.settings(ctx, c.id)
                    val proton = bc.wineImport.ifEmpty {
                        if (BionicWine.toolDir(ctx)?.let { BionicWine.hasBundledWine(it) } == true) "DroidDeck default" else "no Proton yet"
                    }
                    DeckRow("${c.name}\n$proton · ${bc.gfx}", null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DeckHeaderIconAction(Icons.Filled.Settings, "Container settings: ${c.name}") { selected = c.id }
                            if (c.id != BionicContainers.DEFAULT) {
                                DeckHeaderIconAction(Icons.Filled.Delete, "Delete container ${c.name}") { confirmDelete = c }
                            }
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
            title = { Text("Delete container?") },
            text = { Text("Container \"${c.name}\" and its Wine prefix (game data in the prefix) will be deleted. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { BionicContainers.delete(ctx, c.id); confirmDelete = null; selected = null; rev++ }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}
