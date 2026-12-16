package com.example.tiny_computer.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.example.tiny_computer.core.BionicImport
import com.example.tiny_computer.core.BionicWine
import com.example.tiny_computer.core.TaskProgress
import com.example.tiny_computer.core.VulkanDrivers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var rev by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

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
    var target by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        val kind = kinds.firstOrNull { it.title == target }
        if (u != null && kind != null && busy == null) {
            error = null
            busy = "Installing ${kind.title}…"
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { TaskProgress.run("Installing ${kind.title}") { BionicWine.killAll(ctx); kind.install(u) } }
                }.onFailure { error = it.message ?: it.javaClass.simpleName }
                busy = null
                rev++
            }
        }
    }
    busy?.let { DeckNote(it) }
    error?.let { DeckNote("Failed: $it") }
    kinds.forEach { kind ->
        DeckGroup(kind.title, headerAction = {
            DeckHeaderIconAction(Icons.Filled.Add, "Install ${kind.title}") {
                target = kind.title
                picker.launch(arrayOf("*/*"))
            }
        }) {
            val items = remember(rev) { kind.list() }
            if (items.isEmpty()) DeckNote("Nothing installed")
            items.forEach { item ->
                DeckRow(kind.label(item), null) {
                    if (item !in kind.builtIn) DeckHeaderIconAction(Icons.Filled.Delete, "Delete $item") {
                        if (busy == null) { BionicWine.killAll(ctx); kind.remove(item); rev++ }
                    }
                }
            }
        }
    }
}
