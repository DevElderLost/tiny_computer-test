package com.example.tiny_computer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import com.example.tiny_computer.core.BionicDrives
import com.example.tiny_computer.core.BionicSettings

/**
 * Storage container bionic seperti tab Drives Winlator: tiap drive = huruf + folder Android. Drive X: (folder drive_x di dalam
 * prefix) selalu ada dan Z: = seluruh Android. Perubahan langsung disimpan ke [BionicSettings.drives] dan berlaku pada peluncuran
 * berikutnya (skrip bionic membuat ulang symlink dosdevices sebelum Wine dijalankan).
 */
@Composable
fun BionicDrivesEditor(bc: BionicSettings) {
    val entries = remember(bc.id) { mutableStateListOf<BionicDrives.Drive>().apply { addAll(BionicDrives.parse(bc.drives)) } }
    var browse by remember { mutableIntStateOf(-1) }
    fun commit() { bc.drives = BionicDrives.serialize(entries.toList()) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val i = browse
        browse = -1
        if (uri == null || i !in entries.indices) return@rememberLauncherForActivityResult
        BionicDrives.pathFromTreeUri(uri)?.let { entries[i] = entries[i].copy(path = it); commit() }
    }

    DeckNote(
        "Storage drives for Wine, like Winlator's Drives tab. C: is the prefix, X: is a folder inside the prefix (drive_x, always present) " +
            "and Z: is all of Android. Changes apply on the next launch. Shortcut env TINY_BIONIC_DRIVES=D:/path|F:/path overrides."
    )
    DeckInfoRow("X:", "drive_x (prefix)")
    DeckInfoRow("Z:", "/ (Android)")
    entries.forEachIndexed { i, d ->
        key(i) {
            val free = BionicDrives.LETTERS.filter { l -> l == d.letter || entries.none { it.letter == l } }
            DeckChoiceRow("Drive", null, free.map { it to "$it:" }, d.letter) { l -> entries[i] = entries[i].copy(letter = l); commit() }
            DeckTextRow("Folder", d.path, "Absolute Android path, e.g. /storage/emulated/0/Download") { v ->
                entries[i] = entries[i].copy(path = v.trim()); commit()
            }
            DeckActionRow("Browse folder", null, "Browse") { browse = i; picker.launch(null) }
            DeckActionRow("Remove drive ${d.letter}:", null, "Remove") { entries.removeAt(i); commit() }
        }
    }
    val next = BionicDrives.LETTERS.firstOrNull { l -> entries.none { it.letter == l } }
    DeckActionRow("Add drive", if (next == null) "All letters are in use." else null, "Add") {
        if (next != null) { entries.add(BionicDrives.Drive(next, "")); commit() }
    }
    DeckActionRow("Default drives", "Winlator defaults: F: = internal storage, D: = Download.", "Reset") {
        entries.clear(); entries.addAll(BionicDrives.parse(BionicDrives.default())); commit()
    }
}
