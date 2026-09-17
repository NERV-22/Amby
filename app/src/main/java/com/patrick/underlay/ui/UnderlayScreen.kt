package com.patrick.underlay.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.patrick.underlay.data.PlaybackController
import com.patrick.underlay.data.Preset
import com.patrick.underlay.data.SoundItem
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UnderlayScreen(
    onRequestBatteryExemption: () -> Unit,
    isBatteryExempt: () -> Boolean,
) {
    val state by PlaybackController.state.collectAsStateWithLifecycle()
    var showSaveDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Amby") },
                actions = {
                    if (state.isActive) {
                        IconButton(onClick = { PlaybackController.stop() }) {
                            Icon(Icons.Filled.Stop, contentDescription = "Stop")
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { PlaybackController.playPauseToggle() },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                if (state.isPlaying) {
                    Icon(Icons.Filled.Pause, contentDescription = "Pause")
                } else {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play")
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card {
                    Column(Modifier.padding(16.dp)) {
                        Text("Master volume", style = MaterialTheme.typography.titleMedium)
                        Slider(
                            value = state.masterGain,
                            onValueChange = { PlaybackController.setMasterGain(it) },
                        )
                        Text("${(state.masterGain * 100).roundToInt()}%")
                    }
                }
            }

            item {
                Text("Sleep timer", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in listOf(0, 15, 30, 45, 60, 90)) {
                        FilterChip(
                            selected = state.sleepMinutes == m,
                            onClick = { PlaybackController.setSleepTimer(m) },
                            label = { Text(if (m == 0) "Off" else "$m min") },
                        )
                    }
                }
            }

            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Presets", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(12.dp))
                    OutlinedButton(onClick = { showSaveDialog = true }) { Text("Save current mix") }
                }
                if (state.presets.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.presets.forEach { preset ->
                            PresetChip(preset)
                        }
                    }
                }
            }

            item {
                Text("Sounds", style = MaterialTheme.typography.titleMedium)
            }

            items(state.items, key = { it.id }) { item ->
                SoundRow(
                    item = item,
                    enabled = state.layers[item.id]?.enabled == true,
                    gain = state.layers[item.id]?.gain ?: 0.6f,
                )
            }
        }
    }

    if (showSaveDialog) {
        SavePresetDialog(
            onDismiss = { showSaveDialog = false },
            onSave = { name ->
                PlaybackController.savePreset(name)
                showSaveDialog = false
            },
        )
    }
}

@Composable
private fun SoundRow(item: SoundItem, enabled: Boolean, gain: Float) {
    Card {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = { PlaybackController.toggleSound(item.id) },
                )
            }
            Slider(
                value = gain,
                onValueChange = { PlaybackController.setGain(item.id, it) },
                enabled = enabled,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresetChip(preset: Preset) {
    InputChip(
        selected = false,
        onClick = { PlaybackController.loadPreset(preset) },
        label = { Text(preset.name) },
        trailingIcon = {
            TextButton(
                onClick = { PlaybackController.deletePreset(preset) },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
            ) { Text("✕") }
        },
    )
}

@Composable
private fun SavePresetDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save preset") },
        text = {
            TextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text("Name") },
            )
        },
        confirmButton = { TextButton(onClick = { onSave(name) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
