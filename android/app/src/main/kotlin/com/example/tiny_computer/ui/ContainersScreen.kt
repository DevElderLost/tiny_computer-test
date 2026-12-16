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
    val id = selected?.takeIf { BionicContainers.exists(ctx, it) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        if (id != null) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                DeckHeaderIconAction(Icons.Filled.ArrowBack, "Kembali ke daftar container") { selected = null; rev++ }
                ScreenTitle("Setelan container", BionicContainers.name(ctx, id))
            }
            BionicContainerSettings(id) { selected = null; rev++ }
        } else {
            ScreenTitle("Containers", "Container Wine bionic: prefix dan Proton sendiri-sendiri")
            BionicCoreGroup()
            DeckGroup(
                "Container",
                help = "Tiap container punya prefix Wine, Proton, DXVK/VKD3D, emulator x86, Turnip dan opsi grafis sendiri. " +
                    "Pilih container yang dipakai sebuah shortcut .exe di setelan Shortcut. Tekan ikon setelan untuk mengatur container.",
                headerAction = {
                    DeckHeaderIconAction(Icons.Filled.Add, "Tambah container") {
                        selected = BionicContainers.create(ctx, "").id
                    }
                },
            ) {
                val list = remember(rev, selected) { BionicContainers.list(ctx) }
                list.forEach { c ->
                    val bc = BionicContainers.settings(ctx, c.id)
                    val proton = bc.wineImport.ifEmpty {
                        if (BionicWine.toolDir(ctx)?.let { BionicWine.hasBundledWine(it) } == true) "bawaan DroidDeck" else "belum ada Proton"
                    }
                    DeckRow("${c.name}\n$proton · ${bc.gfx}", null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DeckHeaderIconAction(Icons.Filled.Settings, "Setelan container ${c.name}") { selected = c.id }
                            DeckHeaderIconAction(Icons.Filled.PlayArrow, "Run explorer (wfm.exe) di container ${c.name}") {
                                val sid = ExeShortcuts.prepareWfm(ctx, c.id)
                                if (sid != null) onRunApp(sid)
                                else Toast.makeText(ctx, "wfm.exe gagal disiapkan", Toast.LENGTH_LONG).show()
                            }
                            if (c.id != BionicContainers.DEFAULT) {
                                DeckHeaderIconAction(Icons.Filled.Delete, "Hapus container ${c.name}") { confirmDelete = c }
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
            title = { Text("Hapus container?") },
            text = { Text("Container \"${c.name}\" beserta prefix Wine-nya (data game di prefix) akan dihapus. Tidak bisa dibatalkan.") },
            confirmButton = {
                TextButton(onClick = { BionicContainers.delete(ctx, c.id); confirmDelete = null; rev++ }) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Batal") } },
        )
    }
}
