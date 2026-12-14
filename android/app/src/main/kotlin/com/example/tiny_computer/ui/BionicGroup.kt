package com.example.tiny_computer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.tiny_computer.core.BionicWine
import com.example.tiny_computer.core.Cfg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Wine bionic (DroidDeck-Bionic) untuk shortcut .exe: pasang/hapus paket, saklar, dan pilihan jalur grafis.
 * Berlaku pada peluncuran berikutnya. Per shortcut, jalur grafis bisa ditimpa dengan baris env TINY_BIONIC_GFX=...
 */
@Composable
fun BionicGroup() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tool by remember { mutableStateOf(BionicWine.toolDir(ctx)?.name) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var gfx by remember { mutableStateOf(Cfg.bionicGfx) }
    val vortekOk = remember(tool) { BionicWine.vortekIcd(ctx) != null }

    DeckGroup(
        "Wine bionic (tanpa proot)",
        help = "Menjalankan program Windows (.exe) dengan Wine/Proton bionic dari paket DroidDeck-Bionic langsung di Android, " +
            "tanpa proot. Xwayland dan compositor tetap dari kontainer. Paket diunduh dari rilis Droid-Deck/DroidDeck-Proton " +
            "dan diperiksa sha512-nya. Jalur grafis: Wayland langsung (bawaan), Zink (WineD3D/OpenGL di Xwayland), " +
            "atau Vortek (butuh klien Vortek bionic).",
    ) {
        DeckInfoRow("Paket", busy ?: tool ?: "belum terpasang")
        DeckActionRow(
            if (tool == null) "Pasang paket" else "Perbarui paket",
            "Unduhan besar; butuh internet dan ruang kosong beberapa GB.",
            if (busy != null) "…" else if (tool == null) "Pasang" else "Perbarui",
        ) {
            if (busy != null) return@DeckActionRow
            error = null
            busy = "mulai…"
            scope.launch {
                val r = withContext(Dispatchers.IO) {
                    runCatching { BionicWine.install(ctx) { s -> busy = s } }
                }
                r.onSuccess { tool = it }.onFailure { error = it.message ?: it.javaClass.simpleName }
                busy = null
            }
        }
        error?.let { DeckNote("Gagal: $it") }
        if (tool != null) {
            DeckSwitchRow("Pakai untuk shortcut .exe", "Mati = shortcut .exe memakai Wine di kontainer.", Cfg.bionicWine) { Cfg.bionicWine = it }
            DeckChoiceRow(
                "Jalur grafis", null,
                listOf(
                    BionicWine.GFX_WAYLAND to "Wayland langsung",
                    BionicWine.GFX_ZINK to "Zink (WineD3D, X11)",
                    BionicWine.GFX_VORTEK to if (vortekOk) "Vortek" else "Vortek (klien bionic belum ada)",
                ),
                gfx,
            ) { gfx = it; Cfg.bionicGfx = it }
            if (gfx == BionicWine.GFX_VORTEK && !vortekOk) {
                DeckNote("Klien Vortek bionic tidak ditemukan (files/bionic/vortek/libvulkan_vortek.so). Peluncuran jatuh ke jalur Wayland.")
            }
            DeckActionRow("Hapus paket dan prefix", "Data game di prefix bionic ikut terhapus.", "Hapus") {
                if (busy != null) return@DeckActionRow
                scope.launch {
                    withContext(Dispatchers.IO) { BionicWine.remove(ctx) }
                    tool = null
                }
            }
        }
    }
}
