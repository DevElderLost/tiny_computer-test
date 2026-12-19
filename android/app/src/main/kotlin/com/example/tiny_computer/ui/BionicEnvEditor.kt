package com.example.tiny_computer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.tiny_computer.core.BionicEnv

private enum class EnvVarKind { CHECK, SELECT, MULTI, NUMBER, TEXT }
private class EnvVarSpec(val kind: EnvVarKind, val options: List<String> = emptyList())

private val ENV_VAR_SPECS: Map<String, EnvVarSpec> = linkedMapOf(
    "ZINK_DESCRIPTORS" to EnvVarSpec(EnvVarKind.SELECT, listOf("auto", "lazy", "cached", "notemplates")),
    "ZINK_DEBUG" to EnvVarSpec(EnvVarKind.MULTI, listOf("nir", "spirv", "tgsi", "validation", "sync", "compact", "noreorder")),
    "MESA_SHADER_CACHE_MAX_SIZE" to EnvVarSpec(EnvVarKind.TEXT),
    "DXVK_DISABLE_TIMELINE_SEMAPHORES" to EnvVarSpec(EnvVarKind.CHECK, listOf("0", "1")),
    "MESA_SHADER_CACHE_DISABLE" to EnvVarSpec(EnvVarKind.CHECK, listOf("false", "true")),
    "mesa_glthread" to EnvVarSpec(EnvVarKind.CHECK, listOf("false", "true")),
    "WINEESYNC" to EnvVarSpec(EnvVarKind.CHECK, listOf("0", "1")),
    "WINE_FAST_YIELD" to EnvVarSpec(EnvVarKind.CHECK, listOf("0", "1")),
    "WINE_OFFSCREEN_CHECK_MS" to EnvVarSpec(EnvVarKind.NUMBER),
    "TU_DEBUG" to EnvVarSpec(EnvVarKind.MULTI, listOf("forcecb", "nocb", "deck_emu", "startup", "nir", "nobin", "sysmem", "gmem", "forcebin", "layout", "noubwc", "nomultipos", "nolrz", "nolrzfc", "perf", "perfc", "flushall", "syncdraw", "push_consts_per_stage", "rast_order", "unaligned_store", "log_skip_gmem_ops", "dynamic", "bos", "3d_load", "fdm", "noconform", "rd")),
    "DXVK_HUD" to EnvVarSpec(EnvVarKind.MULTI, listOf("scale=0.5", "scale=0.7", "opacity=0.5", "opacity=0.7", "devinfo", "fps", "frametimes", "submissions", "drawcalls", "pipelines", "descriptors", "memory", "gpuload", "version", "api", "cs", "compiler", "samplers")),
    "MESA_EXTENSION_MAX_YEAR" to EnvVarSpec(EnvVarKind.TEXT),
    "VKD3D_SHADER_MODEL" to EnvVarSpec(EnvVarKind.TEXT),
    "WRAPPER_BLIT" to EnvVarSpec(EnvVarKind.TEXT),
    "FD_DEV_FEATURES" to EnvVarSpec(EnvVarKind.TEXT),
    "IR3_SHADER_DEBUG" to EnvVarSpec(EnvVarKind.MULTI, listOf("nouboopt", "nopreamble", "noearlypreamble", "nofp16", "nocache", "spillall", "fullsync", "fullnop", "nodescprefetch", "expandrpt", "noaliastex", "noaliasrt")),
    "WRAPPER_MAX_IMAGE_COUNT" to EnvVarSpec(EnvVarKind.TEXT),
    "MESA_GL_VERSION_OVERRIDE" to EnvVarSpec(EnvVarKind.TEXT),
    "PULSE_LATENCY_MSEC" to EnvVarSpec(EnvVarKind.NUMBER),
    "WINE_DO_NOT_CREATE_DXGI_DEVICE_MANAGER" to EnvVarSpec(EnvVarKind.CHECK, listOf("0", "1")),
    "WINE_NEW_MEDIASOURCE" to EnvVarSpec(EnvVarKind.CHECK, listOf("0", "1")),
    "GALLIUM_HUD" to EnvVarSpec(EnvVarKind.MULTI, listOf("simple", "fps", "frametime")),
    "WINE_LARGE_ADDRESS_AWARE" to EnvVarSpec(EnvVarKind.CHECK, listOf("0", "1")),
    "WINEDLLOVERRIDES" to EnvVarSpec(EnvVarKind.TEXT),
)

private const val CUSTOM = "Custom…"

/** Editor variabel lingkungan container, diport dari EnvironmentVariablesEditor Winlator. */
@Composable
internal fun BionicEnvEditor(env: String, onChange: (String) -> Unit) {
    val vars = BionicEnv.parse(env)
    var addOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    val border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .72f))
    fun put(name: String, value: String) {
        val next = BionicEnv.parse(env)
        next[name] = value.filterNot { it.isWhitespace() }
        onChange(BionicEnv.join(next))
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(Modifier.fillMaxWidth(), shape = shape, color = colors.surface, border = border) {
            Column {
                if (vars.isEmpty()) Text("No environment variables added", Modifier.padding(14.dp), color = colors.onSurfaceVariant)
                vars.entries.forEachIndexed { index, (name, value) ->
                    key(name) { EnvVarRow(name, value, { put(name, it) }) { onChange(BionicEnv.join(vars - name)) } }
                    if (index != vars.size - 1) {
                        HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.outlineVariant.copy(alpha = .52f))
                    }
                }
            }
        }
        OutlinedButton(onClick = { addOpen = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.size(7.dp))
            Text("Add variable")
        }
    }
    if (addOpen) AddEnvVarDialog(vars.keys, onDismiss = { addOpen = false }) { name, initial -> put(name, initial); addOpen = false }
}

@Composable
private fun EnvVarRow(name: String, value: String, onValue: (String) -> Unit, onRemove: () -> Unit) {
    val spec = ENV_VAR_SPECS[name] ?: EnvVarSpec(EnvVarKind.TEXT)
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            IconButton(onClick = onRemove) { Icon(Icons.Outlined.DeleteOutline, "Remove $name") }
        }
        when (spec.kind) {
            EnvVarKind.CHECK -> Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                Switch(value == spec.options[1], { onValue(spec.options[if (it) 1 else 0]) })
            }
            EnvVarKind.SELECT -> EnvDropdown("Value", value.ifBlank { spec.options.first() }, spec.options, onValue)
            EnvVarKind.MULTI -> EnvMultiChoice(spec.options, value, onValue)
            EnvVarKind.NUMBER, EnvVarKind.TEXT -> OutlinedTextField(
                value = value,
                onValueChange = { onValue(if (spec.kind == EnvVarKind.NUMBER) it.filter(Char::isDigit) else it) },
                label = { Text("Value") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = if (spec.kind == EnvVarKind.NUMBER) KeyboardType.Number else KeyboardType.Text),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

/** Baris "label di atas, nilai di bawah, panah" yang membuka menu, seperti SettingChoice Winlator. */
@Composable
private fun EnvDropdown(label: String, selected: String, options: List<String>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(selected, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            }
            Icon(Icons.Outlined.KeyboardArrowDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 360.dp)) {
            ImmersiveWindow()
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { open = false; onPick(option) })
            }
        }
    }
}

@Composable
private fun EnvMultiChoice(options: List<String>, value: String, onValue: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 14.dp, vertical = 9.dp)) {
        Text("Value", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.ifBlank { "None" }, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
    if (!open) return
    val selected = remember { mutableStateListOf<String>().apply { addAll(value.split(',').filter { it.isNotEmpty() }) } }
    AlertDialog(
        onDismissRequest = { open = false },
        confirmButton = { TextButton(onClick = { onValue(selected.joinToString(",")); open = false }) { Text("Done") } },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        title = { ImmersiveWindow(); Text("Select values") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                // nilai tersimpan di luar daftar tetap tampil supaya tidak hilang
                items((options + selected).distinct()) { option ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(option in selected, { on -> if (on) selected.add(option) else selected.remove(option) })
                        Text(option, Modifier.weight(1f))
                    }
                }
            }
        },
    )
}

@Composable
private fun AddEnvVarDialog(existing: Set<String>, onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    val available = ENV_VAR_SPECS.keys.filter { it !in existing }
    var selected by remember { mutableStateOf(available.firstOrNull() ?: CUSTOM) }
    var custom by remember { mutableStateOf("") }
    val name = if (selected == CUSTOM) custom.trim().replace(" ", "").replace("=", "") else selected
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = name.isNotEmpty() && name !in existing, onClick = {
                val spec = ENV_VAR_SPECS[name]
                val initial = if (spec?.kind == EnvVarKind.CHECK || spec?.kind == EnvVarKind.SELECT) spec.options.first() else ""
                onAdd(name, initial)
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { ImmersiveWindow(); Text("Add environment variable") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                EnvDropdown("Variable", selected, available + CUSTOM) { selected = it }
                if (selected == CUSTOM) OutlinedTextField(custom, { custom = it }, label = { Text("Name") }, singleLine = true)
            }
        },
    )
}
