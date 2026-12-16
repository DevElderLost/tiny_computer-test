package com.example.tiny_computer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.tiny_computer.core.TaskProgress

/** Popup progress untuk [TaskProgress]; tidak bisa ditutup (tugas jalan di latar). Pasang sekali di akar UI. */
@Composable
fun TaskProgressDialog() {
    if (!TaskProgress.active || !TaskProgress.shown) return
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {},
        title = { Text(TaskProgress.title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(TaskProgress.step.ifEmpty { "Mohon tunggu…" }, style = MaterialTheme.typography.bodyMedium)
                val p = TaskProgress.percent
                if (p in 0..100) {
                    LinearProgressIndicator(progress = { p / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
                    Text("$p%", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
                }
            }
        },
    )
}
