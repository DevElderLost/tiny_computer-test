package com.example.tiny_computer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Lebar rel kiri lanskap: layar sempit memakai rel lebih ramping supaya panel isi punya ruang (220 dp hanya di layar lebar). */
@Composable
fun landscapeRailWidth(): Dp = if (LocalConfiguration.current.screenWidthDp < 900) 176.dp else 220.dp

/**
 * Dua panel lanskap tanpa tab, bingkai yang sama dengan [LandscapeTabPane]: kartu kiri berisi [rail] (digulir sendiri)
 * dan kartu kanan berisi [content] (mengisi seluruh kartu, tanpa header dan tanpa gulir bawaan). Dipakai halaman Terminal.
 */
@Composable
fun LandscapeSplitPanels(
    rail: @Composable ColumnScope.() -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val pal = LocalPalette.current
    val panel = RoundedCornerShape(15.dp)
    Row(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Surface(
            Modifier.width(landscapeRailWidth()).fillMaxHeight(), shape = panel, color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, pal.line),
        ) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp), content = rail)
        }
        Surface(
            Modifier.weight(1f).fillMaxHeight(), shape = panel, color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, pal.line),
        ) {
            Box(Modifier.fillMaxSize(), content = content)
        }
    }
}

/**
 * Satu tab pada rel lanskap: [id] dikembalikan ke onSelect, [title] sudah berupa teks yang siap tampil.
 * [bare] = true: isinya halaman penuh yang punya header dan gulir sendiri (mis. Shortcut), jadi panel kanan
 * tidak menambah header ikon + judul dan tidak membungkusnya dengan gulir vertikal.
 */
class RailTab(val id: Int, val title: String, val icon: ImageVector, val bare: Boolean = false)

/**
 * Tata letak tab lanskap bergaya Winlator Ludashi (ContainerEditorV2 / LandscapeContainerOverview): rel kategori di
 * kiri (kartu membulat berbingkai berisi ikon, nama, panah) dan isi tab terpilih di kanan dengan header ikon + judul
 * serta gulir sendiri. Isi memakai teks [contentFontScale] kali ukuran biasa. Dipakai Pengaturan dan Pengaturan Controller; hanya dipanggil saat [isLandscape].
 * Navigasi utama aplikasi tidak disentuh: ini hanya mengisi area isi halaman.
 */
@Composable
fun LandscapeTabPane(
    railTitle: String,
    tabs: List<RailTab>,
    selected: Int,
    onSelect: (Int) -> Unit,
    railSubtitle: String? = null,
    contentFontScale: Float = 0.85f,
    content: @Composable () -> Unit,
) {
    val pal = LocalPalette.current
    val panel = RoundedCornerShape(15.dp)
    val active = tabs.firstOrNull { it.id == selected } ?: tabs.first()
    val railWidth = landscapeRailWidth()
    Row(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Surface(
            Modifier.width(railWidth).fillMaxHeight(), shape = panel, color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, pal.line),
        ) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp)) {
                Text(
                    railTitle, style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = if (railSubtitle != null) 2.dp else 8.dp),
                )
                if (railSubtitle != null) {
                    Text(
                        railSubtitle, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 10.dp),
                    )
                }
                tabs.forEach { t -> RailTabItem(t, t.id == active.id) { onSelect(t.id) } }
            }
        }
        Surface(
            Modifier.weight(1f).fillMaxHeight(), shape = panel, color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, pal.line),
        ) {
            if (active.bare) {
                // halaman penuh dengan header + gulir sendiri: tanpa header panel dan tanpa gulir bawaan
                key(active.id) {
                    val d = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * contentFontScale)) {
                        Box(Modifier.fillMaxSize()) { content() }
                    }
                }
                return@Surface
            }
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(Modifier.size(40.dp), shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.58f)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(active.icon, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(21.dp))
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        active.title, style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(pal.line))
                // key(id): tiap tab mulai dari atas dengan state baru, tidak mewarisi gulir tab sebelumnya
                key(active.id) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                        // teks isi sedikit diperkecil: baris dan kartu di panel kanan lebih sempit dari satu layar penuh
                        val d = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * contentFontScale)) {
                            content()
                        }
                    }
                }
            }
        }
    }
}

/** Satu baris rel kategori (ikon, nama, panah) bergaya LandscapeSectionRow Winlator. */
@Composable
internal fun RailTabItem(tab: RailTab, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(11.dp)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(shape)
            .background(if (selected) colors.surfaceVariant else Color.Transparent, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (selected) colors.onSurface else colors.onSurfaceVariant
        Icon(tab.icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(11.dp))
        Text(
            tab.title, style = MaterialTheme.typography.titleSmall, fontSize = 12.5.sp, color = tint,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Icon(Icons.Outlined.ChevronRight, null, tint = tint, modifier = Modifier.size(18.dp))
    }
}
