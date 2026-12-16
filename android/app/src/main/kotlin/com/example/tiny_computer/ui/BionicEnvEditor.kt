package com.example.tiny_computer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.tiny_computer.core.BionicEnv

private enum class EnvVarKind { CHECK, SELECT, MULTI, NUMBER, TEXT }
private class EnvVarSpec(val kind: EnvVarKind, val options: List<String> = emptyList())

private val ENV_VAR_SPECS: Map<String, EnvVarSpec> = linkedMapOf(
    "ZINK_DESCRIPTORS" to EnvVarSpec(EnvVarKind.SELECT, listOf("auto", "lazy", "cached", "notemplates")),
    "ZINK_DEBUG" to EnvVarSpec(EnvVarKind.MULTI, listOf("nir", "spirv", "tgsi", "validation", "sync", "compact", "noreorder")),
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

/** Editor variabel lingkungan container, padanan EnvVarsView Winlator. */
@Composable
internal fun BionicEnvEditor(env: String, onChange: (String) -> Unit) {
    val vars = BionicEnv.parse(env)
    var expanded by remember { mutableStateOf("") }
    fun put(name: String, value: String) {
        val next = BionicEnv.parse(env)
        next[name] = value.filterNot { it.isWhitespace() }
        onChange(BionicEnv.join(next))
    }

    DeckNote("Environment variables (shortcut env overrides these)")
    for ((name, value) in vars) {
        val known = ENV_VAR_SPECS[name]
        when (known?.kind) {
            EnvVarKind.CHECK -> DeckToggleRow(name, null, value == known.options[1]) { put(name, known.options[if (it) 1 else 0]) }
            EnvVarKind.SELECT -> DeckChoiceRow(name, null, known.options.map { it to it }, value) { put(name, it) }
            EnvVarKind.MULTI -> {
                val on = value.split(',').filter { it.isNotEmpty() }
                DeckActionRow(name, value.ifEmpty { "-" }, if (expanded == name) "Close" else "Choose") {
                    expanded = if (expanded == name) "" else name
                }
                if (expanded == name) for (option in (known.options + on).distinct()) {
                    DeckToggleRow("  $option", null, option in on) { checked ->
                        put(name, (if (checked) on + option else on - option).joinToString(","))
                    }
                }
            }
            else -> DeckTextRow(name, value, number = known?.kind == EnvVarKind.NUMBER) { put(name, it) }
        }
    }
    DeckChoiceRow(
        "Add variable", null,
        listOf("" to "Select") + ENV_VAR_SPECS.keys.filter { it !in vars }.map { it to it }, "",
    ) { name ->
        val known = ENV_VAR_SPECS[name] ?: return@DeckChoiceRow
        put(name, if (known.kind == EnvVarKind.CHECK || known.kind == EnvVarKind.SELECT) known.options[0] else "")
    }
    DeckChoiceRow(
        "Remove variable", null, listOf("" to "Select") + vars.keys.map { it to it }, "",
    ) { name -> if (name.isNotEmpty()) onChange(BionicEnv.join(vars - name)) }
    DeckTextRow("All variables", env, "KEY=value separated by spaces; custom names are allowed.", multiline = true) { onChange(it.trim()) }
    DeckActionRow("Winlator defaults", "Replace the list with Winlator's default variables.", "Restore") { onChange(BionicEnv.DEFAULT) }
}
