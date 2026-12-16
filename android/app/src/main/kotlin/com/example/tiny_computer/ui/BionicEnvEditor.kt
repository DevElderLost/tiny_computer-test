package com.example.tiny_computer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.tiny_computer.core.BionicEnv

private enum class Kind { CHECK, SELECT, MULTI, NUMBER, TEXT }
private class Known(val kind: Kind, val options: List<String> = emptyList())

private val KNOWN: Map<String, Known> = linkedMapOf(
    "ZINK_DESCRIPTORS" to Known(Kind.SELECT, listOf("auto", "lazy", "cached", "notemplates")),
    "ZINK_DEBUG" to Known(Kind.MULTI, listOf("nir", "spirv", "tgsi", "validation", "sync", "compact", "noreorder")),
    "MESA_SHADER_CACHE_DISABLE" to Known(Kind.CHECK, listOf("false", "true")),
    "mesa_glthread" to Known(Kind.CHECK, listOf("false", "true")),
    "WINEESYNC" to Known(Kind.CHECK, listOf("0", "1")),
    "WINE_FAST_YIELD" to Known(Kind.CHECK, listOf("0", "1")),
    "WINE_OFFSCREEN_CHECK_MS" to Known(Kind.NUMBER),
    "TU_DEBUG" to Known(Kind.MULTI, listOf("forcecb", "nocb", "deck_emu", "startup", "nir", "nobin", "sysmem", "gmem", "forcebin", "layout", "noubwc", "nomultipos", "nolrz", "nolrzfc", "perf", "perfc", "flushall", "syncdraw", "push_consts_per_stage", "rast_order", "unaligned_store", "log_skip_gmem_ops", "dynamic", "bos", "3d_load", "fdm", "noconform", "rd")),
    "DXVK_HUD" to Known(Kind.MULTI, listOf("scale=0.5", "scale=0.7", "opacity=0.5", "opacity=0.7", "devinfo", "fps", "frametimes", "submissions", "drawcalls", "pipelines", "descriptors", "memory", "gpuload", "version", "api", "cs", "compiler", "samplers")),
    "MESA_EXTENSION_MAX_YEAR" to Known(Kind.TEXT),
    "VKD3D_SHADER_MODEL" to Known(Kind.TEXT),
    "WRAPPER_BLIT" to Known(Kind.TEXT),
    "FD_DEV_FEATURES" to Known(Kind.TEXT),
    "IR3_SHADER_DEBUG" to Known(Kind.MULTI, listOf("nouboopt", "nopreamble", "noearlypreamble", "nofp16", "nocache", "spillall", "fullsync", "fullnop", "nodescprefetch", "expandrpt", "noaliastex", "noaliasrt")),
    "WRAPPER_MAX_IMAGE_COUNT" to Known(Kind.TEXT),
    "MESA_GL_VERSION_OVERRIDE" to Known(Kind.TEXT),
    "PULSE_LATENCY_MSEC" to Known(Kind.NUMBER),
    "WINE_DO_NOT_CREATE_DXGI_DEVICE_MANAGER" to Known(Kind.CHECK, listOf("0", "1")),
    "WINE_NEW_MEDIASOURCE" to Known(Kind.CHECK, listOf("0", "1")),
    "GALLIUM_HUD" to Known(Kind.MULTI, listOf("simple", "fps", "frametime")),
    "WINE_LARGE_ADDRESS_AWARE" to Known(Kind.CHECK, listOf("0", "1")),
    "WINEDLLOVERRIDES" to Known(Kind.TEXT),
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
        val known = KNOWN[name]
        when (known?.kind) {
            Kind.CHECK -> DeckToggleRow(name, null, value == known.options[1]) { put(name, known.options[if (it) 1 else 0]) }
            Kind.SELECT -> DeckChoiceRow(name, null, known.options.map { it to it }, value) { put(name, it) }
            Kind.MULTI -> {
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
            else -> DeckTextRow(name, value, number = known?.kind == Kind.NUMBER) { put(name, it) }
        }
    }
    DeckChoiceRow(
        "Add variable", null,
        listOf("" to "Select") + KNOWN.keys.filter { it !in vars }.map { it to it }, "",
    ) { name ->
        val known = KNOWN[name] ?: return@DeckChoiceRow
        put(name, if (known.kind == Kind.CHECK || known.kind == Kind.SELECT) known.options[0] else "")
    }
    DeckChoiceRow(
        "Remove variable", null, listOf("" to "Select") + vars.keys.map { it to it }, "",
    ) { name -> if (name.isNotEmpty()) onChange(BionicEnv.join(vars - name)) }
    DeckTextRow("All variables", env, "KEY=value separated by spaces; custom names are allowed.", multiline = true) { onChange(it.trim()) }
    DeckActionRow("Winlator defaults", "Replace the list with Winlator's default variables.", "Restore") { onChange(BionicEnv.DEFAULT) }
}
