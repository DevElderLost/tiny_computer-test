package com.example.tiny_computer.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Pilihan inti CPU sebagai deretan tombol mendatar yang bisa digeser (pengganti satu saklar per inti).
 * Tombol terpilih berisi warna sinyal tema, sama dengan trek saklar yang aktif; yang tidak terpilih memakai warna permukaan.
 * [onToggle] menerima nomor inti dan keadaan barunya; pembatasan (minimal satu inti) diurus pemanggil.
 */
@Composable
fun DeckCoreChips(count: Int, selected: Set<Int>, onToggle: (Int, Boolean) -> Unit) {
    val pal = LocalPalette.current
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (i in 0 until count) {
                val on = i in selected
                CoreChip("CPU $i", on) { onToggle(i, !on) }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(pal.line))
    }
}

@Composable
private fun CoreChip(text: String, on: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    val shape = RoundedCornerShape(10.dp)
    val bg by animateColorAsState(if (on) pal.signal else colors.surfaceVariant, tween(180), label = "chipBg")
    val line by animateColorAsState(if (on) pal.signal else pal.line2, tween(180), label = "chipLine")
    val fg by animateColorAsState(if (on) pal.onSignal else colors.onBackground, tween(180), label = "chipFg")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.heightIn(min = 44.dp).clip(shape).background(bg).border(1.dp, line, shape)
            .semantics { this.selected = on }.clickable(role = Role.Checkbox, onClick = onClick).padding(horizontal = 16.dp),
    ) { Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1) }
}
