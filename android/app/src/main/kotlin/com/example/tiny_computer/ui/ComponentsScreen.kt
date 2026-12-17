package com.example.tiny_computer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.example.tiny_computer.core.BionicImport
import com.example.tiny_computer.core.BionicWine
import com.example.tiny_computer.core.TaskProgress
import com.example.tiny_computer.core.VulkanDrivers

private class Kind(
    val title: String,
    val list: () -> List<String>,
    val install: (android.net.Uri) -> Unit,
    val remove: (String) -> Unit,
    val label: (String) -> String = { it },
    val builtIn: Set<String> = emptySet(),
)

/** The only place where bionic packages are installed and deleted; containers just pick from them. */
@Composable
fun ComponentsScreen() {
    val ctx = LocalContext.current.applicationContext
    var rev by remember { mutableIntStateOf(0) }
    val busy = TaskProgress.active

    fun layer(title: String, kind: String) = Kind(title, { BionicImport.layerList(ctx, kind) },
        { BionicImport.importLayer(ctx, it, kind) }, { BionicImport.deleteLayer(ctx, kind, it) })

    val kinds = listOf(
        Kind("Proton", { BionicImport.wineList(ctx) }, { BionicImport.importWine(ctx, it) }, { BionicImport.delete(ctx, false, it) }),
        layer("DXVK", BionicImport.DXVK),
        layer("VKD3D", BionicImport.VKD3D),
        layer("Box (WOWBox64, 32-bit)", BionicImport.BOX),
        layer("Cross86", BionicImport.CROSS86),
        Kind("FEXCore", { BionicImport.fexList(ctx) }, { BionicImport.importFex(ctx, it) }, { BionicImport.delete(ctx, true, it) }),
        Kind("Turnip driver", { VulkanDrivers.installedAndroid(ctx) },
            { if (VulkanDrivers.importDriver(ctx, it).androidId == null) error("Not an Android Turnip driver") },
            { VulkanDrivers.removeAndroid(ctx, it) }, { VulkanDrivers.label(ctx, it, false) },
            setOf("turnip25.1.0", "turnip-sdk36")),
    )
    var target by rememberSaveable { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        val kind = kinds.firstOrNull { it.title == target }
        if (u != null && kind != null) {
            TaskProgress.launch(kind.title, "Installing ${kind.title}") { BionicWine.killAll(ctx); kind.install(u) }
        }
    }
    kinds.forEach { kind ->
        DeckGroup(kind.title, headerAction = {
            DeckHeaderIconAction(Icons.Filled.Add, "Install ${kind.title}") {
                target = kind.title
                picker.launch(arrayOf("*/*"))
            }
        }) {
            val items = remember(rev, TaskProgress.finished) { kind.list() }
            // progres dan galat impor tampil di dalam grup paketnya
            if (TaskProgress.tag == kind.title) {
                if (busy) {
                    val p = TaskProgress.percent
                    DeckInfoRow(TaskProgress.step.ifEmpty { "Installing…" }, if (p in 0..100) "$p%" else "…")
                } else TaskProgress.error?.let { DeckNote("Failed: $it") }
            }
            if (items.isEmpty()) DeckNote("Nothing installed")
            items.forEach { item ->
                DeckRow(kind.label(item), null) {
                    if (item !in kind.builtIn) DeckHeaderIconAction(Icons.Filled.Delete, "Delete $item") {
                        if (!TaskProgress.active) { BionicWine.killAll(ctx); kind.remove(item); rev++ }
                    }
                }
            }
        }
    }
}
