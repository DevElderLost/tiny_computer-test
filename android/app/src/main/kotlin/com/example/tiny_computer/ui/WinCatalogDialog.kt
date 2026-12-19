package com.example.tiny_computer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.tiny_computer.core.TaskProgress
import com.example.tiny_computer.core.WinCatalog
import com.example.tiny_computer.core.WinInstaller

/** Progres / galat pemasangan komponen katalog; tampil di halaman dan di dalam [WinCatalogDialog]. */
@Composable
internal fun WinInstallProgress() {
    if (TaskProgress.tag != WinInstaller.TAG) return
    if (TaskProgress.active) {
        val p = TaskProgress.percent
        DeckInfoRow(TaskProgress.step.ifEmpty { TaskProgress.title }, if (p in 0..100) "$p%" else "…")
    } else TaskProgress.error?.let { DeckNote("Failed: $it") }
}

/**
 * Dialog daftar komponen Windows yang bisa diunduh, bergaya sama dengan dialog pengaturan Shortcut (kartu membulat di
 * tengah layar, ketukan di luar menutup). Tiap baris: nama + deskripsi di kiri; di ujung kanan tombol ikon Install bila
 * belum terpasang, atau titik kecil berwarna tema (seperti saklar aktif) + tombol ikon Uninstall bila sudah terpasang.
 */
@Composable
internal fun WinCatalogDialog(
    list: List<WinCatalog.Item>, emptyNote: String, installed: Set<String>,
    query: String, onQuery: (String) -> Unit,
    onInstall: (WinCatalog.Item) -> Unit, onUninstall: (WinCatalog.Item) -> Unit, onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    val shape = RoundedCornerShape(20.dp)
    val listShape = RoundedCornerShape(14.dp)
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.9f).dp
    val shown = list.filter { query.isEmpty() || it.name.contains(query, true) || it.description.contains(query, true) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ImmersiveWindow()
        Box(Modifier.fillMaxSize().clickableNoRipple(onDismiss), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth(0.94f).heightIn(max = maxH)
                    .clip(shape).background(pal.background, shape).border(1.dp, pal.line2, shape)
                    .clickableNoRipple {}.padding(14.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 2.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Download components", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    DeckHeaderIconAction(Icons.Filled.Close, "Close", onDismiss)
                }
                WinInstallProgress()
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().clip(listShape).background(colors.surface).border(1.dp, pal.line, listShape)) {
                    if (list.isEmpty()) {
                        DeckNote(emptyNote)
                    } else {
                        DeckTextRow("Search", query) { onQuery(it.trim()) }
                        if (shown.isEmpty()) DeckNote("No component matches the search.")
                        LazyColumn(Modifier.weight(1f, fill = false)) {
                            items(shown, key = { it.name }) { c ->
                                WinCatalogItemRow(c, c.name in installed, { onInstall(c) }, { onUninstall(c) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WinCatalogItemRow(c: WinCatalog.Item, have: Boolean, onInstall: () -> Unit, onUninstall: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(c.name, fontSize = 13.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground)
                if (c.description.isNotBlank()) {
                    Text(c.description, fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (have) {
                // titik status berwarna sinyal tema, sama dengan trek saklar yang aktif
                Box(Modifier.size(10.dp).clip(CircleShape).background(pal.signal).semantics { contentDescription = "Installed" })
                DeckHeaderIconAction(Icons.Filled.Delete, "Uninstall ${c.name}", onUninstall)
            } else {
                DeckHeaderIconAction(Icons.Filled.Download, "Install ${c.name}", onInstall)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(pal.line))
    }
}
