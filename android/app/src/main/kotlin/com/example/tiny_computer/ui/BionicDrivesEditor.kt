package com.example.tiny_computer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.tiny_computer.core.BionicDrives
import com.example.tiny_computer.core.BionicSettings

/**
 * Storage container bionic: daftar drive seperti tab Drives Winlator (huruf, folder, tombol pilih folder, hapus), dikecilkan dan
 * memakai kartu/pemisah/tombol tambah yang sama dengan [BionicEnvEditor]. Drive X: (drive_x di dalam prefix) selalu ada dan
 * Z: = seluruh Android. Perubahan langsung disimpan ke [BionicSettings.drives] dan berlaku pada peluncuran berikutnya.
 */
@Composable
internal fun BionicDrivesEditor(bc: BionicSettings) {
    val entries = remember(bc.id) { mutableStateListOf<BionicDrives.Drive>().apply { addAll(BionicDrives.parse(bc.drives)) } }
    var browse by remember { mutableIntStateOf(-1) }
    fun commit() { bc.drives = BionicDrives.serialize(entries.toList()) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val i = browse
        browse = -1
        if (uri == null || i !in entries.indices) return@rememberLauncherForActivityResult
        BionicDrives.pathFromTreeUri(uri)?.let { entries[i] = entries[i].copy(path = it); commit() }
    }

    val colors = MaterialTheme.colorScheme
    val border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .72f))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = colors.surface, border = border) {
            Column {
                if (entries.isEmpty()) Text("No drives added", Modifier.padding(14.dp), color = colors.onSurfaceVariant)
                entries.forEachIndexed { i, d ->
                    key(i) {
                        DriveRow(
                            d,
                            BionicDrives.LETTERS.filter { l -> l == d.letter || entries.none { it.letter == l } },
                            { l -> entries[i] = entries[i].copy(letter = l); commit() },
                            { p -> entries[i] = entries[i].copy(path = p.trim()); commit() },
                            { browse = i; picker.launch(null) },
                            { entries.removeAt(i); commit() },
                        )
                    }
                    if (i != entries.size - 1) {
                        HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.outlineVariant.copy(alpha = .52f))
                    }
                }
            }
        }
        val next = BionicDrives.LETTERS.firstOrNull { l -> entries.none { it.letter == l } }
        OutlinedButton(
            onClick = { if (next != null) { entries.add(BionicDrives.Drive(next, "")); commit() } },
            enabled = next != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.size(7.dp))
            Text("Add drive")
        }
        Text(
            "X: is the prefix folder drive_x and Z: is all of Android. Changes apply on the next launch.",
            Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

/** Satu baris drive: [huruf v] [folder.........] [buka] [hapus], seperti drive_list_item Winlator. */
@Composable
private fun DriveRow(
    drive: BionicDrives.Drive,
    letters: List<String>,
    onLetter: (String) -> Unit,
    onPath: (String) -> Unit,
    onBrowse: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    var text by remember(drive.path) { mutableStateOf(drive.path) }
    val fieldShape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box {
            Row(
                Modifier.width(62.dp).border(BorderStroke(1.dp, colors.outlineVariant), fieldShape).clickable { menu = true }
                    .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${drive.letter}:", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
            }
            DropdownMenu(menu, { menu = false }) {
                ImmersiveWindow()
                letters.forEach { l -> DropdownMenuItem(text = { Text("$l:") }, onClick = { menu = false; onLetter(l) }) }
            }
        }
        BasicTextField(
            value = text,
            onValueChange = { text = it; onPath(it) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().border(BorderStroke(1.dp, colors.outlineVariant), fieldShape).padding(horizontal = 10.dp, vertical = 9.dp)) {
                    if (text.isEmpty()) Text("/storage/emulated/0", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            },
        )
        IconButton(onClick = onBrowse, Modifier.size(38.dp)) { Icon(Icons.Outlined.FolderOpen, "Choose folder", Modifier.size(20.dp)) }
        IconButton(onClick = onRemove, Modifier.size(38.dp)) { Icon(Icons.Outlined.DeleteOutline, "Remove drive ${drive.letter}:", Modifier.size(20.dp)) }
    }
}
