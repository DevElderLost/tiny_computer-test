package com.example.tiny_computer.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.tiny_computer.R
import com.example.tiny_computer.core.BionicFex

private data class FexEditorRequest(val id: String?)

/**
 * Pemilih preset FEX seperti di Winlator: baris berisi nama preset terpilih yang bila diketuk membuka daftar preset
 * (bukan dropdown), dan tombol ⋮ berisi Create new, Clone, Edit, Delete, Import, Export. Preset bawaan hanya baca;
 * Clone membuat salinan yang bisa diedit. Berkas impor/ekspor memakai format .wbp Winlator.
 */
@Composable
fun FexPresetRows(selected: String, onSelected: (String) -> Unit) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    var rev by remember { mutableIntStateOf(0) }
    val presets = remember(rev) { BionicFex.presets() }
    val current = presets.firstOrNull { it.id == selected }
    var expanded by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var editor by remember { mutableStateOf<FexEditorRequest?>(null) }
    var confirmRemove by remember { mutableStateOf<String?>(null) }
    var exportId by remember { mutableStateOf("") }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? ->
        if (u != null) runCatching {
            val bytes = ctx.contentResolver.openInputStream(u)?.use { it.readBytes() } ?: error("Cannot open the file")
            BionicFex.importText(bytes)
        }.onSuccess { rev++; onSelected(it.id); toast("Imported ${it.name}") }
            .onFailure { toast("Cannot import: ${it.message}") }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u: Uri? ->
        if (u != null) runCatching {
            ctx.contentResolver.openOutputStream(u)?.use { it.write(BionicFex.exportText(exportId).toByteArray()) } ?: error("Cannot write the file")
        }.onSuccess { toast("Preset exported") }.onFailure { toast("Failed to export preset: ${it.message}") }
    }

    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable { expanded = !expanded }.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("FEX preset", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground)
                    Text(current?.name ?: "Default", fontSize = 12.5.sp, color = colors.onSurfaceVariant)
                }
                Text(if (expanded) "▴" else "▾", fontSize = 12.sp, color = colors.onSurfaceVariant)
            }
            Box(Modifier.padding(end = 8.dp)) {
                DeckHeaderIconAction(Icons.Filled.MoreVert, "Preset actions") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    ImmersiveWindow()
                    @Composable
                    fun item(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) =
                        DropdownMenuItem(
                            text = { Text(text, fontSize = 13.5.sp, color = colors.onBackground) },
                            leadingIcon = { Icon(icon, null, tint = colors.onSurfaceVariant) },
                            onClick = { menu = false; onClick() },
                        )
                    item("Create new", Icons.Filled.Add) { editor = FexEditorRequest(null) }
                    item("Clone", Icons.Filled.ContentCopy) {
                        BionicFex.duplicate(selected)?.let { rev++; onSelected(it); toast("Preset cloned") }
                    }
                    item("Edit", Icons.Filled.Edit) { editor = FexEditorRequest(selected) }
                    item("Delete", Icons.Filled.Delete) {
                        if (selected.startsWith(BionicFex.CUSTOM)) confirmRemove = selected else toast("You cannot remove this preset")
                    }
                    item("Import", Icons.Filled.FileDownload) { importer.launch(arrayOf("*/*")) }
                    item("Export", Icons.Filled.FileUpload) {
                        if (current == null || current.isDefault) toast("Cannot export this preset")
                        else { exportId = current.id; exporter.launch(BionicFex.exportFileName(current.id)) }
                    }
                }
            }
        }
        if (expanded) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(pal.line))
            presets.forEach { p ->
                val on = p.id == (current?.id ?: BionicFex.DEFAULT)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable { onSelected(p.id); expanded = false }
                        .padding(start = 28.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        p.name, fontSize = 13.5.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (on) pal.signal else colors.onBackground, modifier = Modifier.weight(1f),
                    )
                    if (on) Text("✓", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = pal.signal)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(pal.line))
    }

    editor?.let { req ->
        FexPresetEditor(req.id, onDismiss = { editor = null }) { id ->
            editor = null; rev++
            if (req.id == null) onSelected(id)
        }
    }
    confirmRemove?.let { id ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            containerColor = colors.surface,
            title = { ImmersiveWindow(); Text("Delete preset", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground) },
            text = { Text("Do you want to remove this preset?", fontSize = 14.sp, color = colors.onSurfaceVariant) },
            confirmButton = {
                TextButton(onClick = {
                    BionicFex.remove(id)
                    // seperti Winlator: preset yang sedang dipilih dan dihapus kembali ke Compatibility
                    if (id == selected) onSelected(BionicFex.COMPATIBILITY)
                    confirmRemove = null; rev++
                }) { Text("Delete", color = pal.signal) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text(stringResource(R.string.tc_btn_cancel), color = pal.signal) } },
        )
    }
}

/**
 * Dialog edit preset (padanan PresetEditorComposeDialog Winlator): nama + daftar variabel FEX_* (saklar, pilihan, atau angka).
 * Preset bawaan tampil baca-saja. [id] null = preset baru.
 */
@Composable
private fun FexPresetEditor(id: String?, onDismiss: () -> Unit, onSaved: (String) -> Unit) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    val preset = remember(id) { id?.let { BionicFex.preset(it) } }
    val readOnly = preset != null && !preset.isCustom
    val base = remember(id) { id?.let { BionicFex.envOf(it) } }
    var name by remember(id) { mutableStateOf(preset?.name ?: BionicFex.newName()) }
    val values = remember(id) {
        mutableStateMapOf<String, String>().apply { BionicFex.VARS.forEach { put(it.name, base?.get(it.name) ?: it.default) } }
    }
    val shape = RoundedCornerShape(20.dp)
    val listShape = RoundedCornerShape(14.dp)
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.9f).dp

    fun save() {
        // variabel di luar daftar editor (mis. dari berkas impor) tetap dipertahankan
        val out = LinkedHashMap<String, String>(base.orEmpty())
        BionicFex.VARS.forEach { v ->
            var x = values[v.name] ?: v.default
            if (v.editText) x = x.toIntOrNull()?.coerceIn(50, 20000)?.toString() ?: v.default
            out[v.name] = x
        }
        runCatching { BionicFex.save(if (readOnly) null else id, name, out) }
            .onSuccess(onSaved)
            .onFailure { Toast.makeText(ctx, it.message ?: "Cannot save preset", Toast.LENGTH_SHORT).show() }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        ImmersiveWindow()
        Box(Modifier.fillMaxSize().imePadding().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth(0.94f).heightIn(max = maxH)
                    .clip(shape).background(pal.background, shape).border(1.dp, pal.line2, shape).padding(16.dp),
            ) {
                Text("FEX preset", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground, modifier = Modifier.padding(start = 2.dp))
                Text(
                    if (readOnly) "Bundled preset · read only (use Clone to get an editable copy)" else "Edit the preset name and environment variables",
                    fontSize = 12.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 2.dp, top = 2.dp, bottom = 10.dp),
                )
                Column(
                    Modifier.weight(1f, fill = false).fillMaxWidth().clip(listShape).background(colors.surface)
                        .border(1.dp, pal.line, listShape).verticalScroll(rememberScrollState()),
                ) {
                    if (readOnly) DeckInfoRow("Name", name) else DeckTextRow("Name", name) { name = it }
                    BionicFex.VARS.forEach { v ->
                        val value = values[v.name] ?: v.default
                        when {
                            v.toggle -> DeckToggleRow(v.name, v.help, value == "1", enabled = !readOnly) { values[v.name] = if (it) "1" else "0" }
                            readOnly -> DeckRow(v.name, v.help) { Text(value, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground) }
                            v.editText -> DeckTextRow(v.name, value, v.help, number = true) { values[v.name] = it.filter(Char::isDigit).take(5) }
                            else -> DeckChoiceRow(v.name, v.help, (v.values + value).distinct().map { it to it }, value) { values[v.name] = it }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DeckButton(stringResource(R.string.tc_btn_cancel), Modifier.weight(1f), primary = false, onClick = onDismiss)
                    DeckButton(stringResource(R.string.tc_btn_save), Modifier.weight(1f), enabled = !readOnly && name.isNotBlank()) { save() }
                }
            }
        }
    }
}
