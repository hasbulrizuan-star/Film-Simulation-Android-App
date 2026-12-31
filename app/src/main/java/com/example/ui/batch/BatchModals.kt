package com.example.ui.batch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.CopyField
import com.example.data.CopySettingsMask
import com.example.data.ExportConfig
import com.example.data.ExportFormat
import com.example.data.RawDecodeMode
import com.example.data.ResizePreset
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.ZincBorder
import com.example.ui.theme.ZincSurface
import com.example.ui.theme.ZincSurfaceElevated

@Composable
fun CopySettingsModal(
    initialMask: CopySettingsMask,
    sourceSummary: String? = null,
    onDismiss: () -> Unit,
    onConfirmCopy: (CopySettingsMask) -> Unit,
) {
    var selected by remember { mutableStateOf(initialMask.fields) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZincSurface,
        title = { Text("Selective Copy Settings", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!sourceSummary.isNullOrBlank()) {
                    Text(
                        text = "From: $sourceSummary",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = AmberPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(ZincSurfaceElevated)
                            .border(1.dp, ZincBorder, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    "Persisted automatically in DataStore. Masks deep-clone safely.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                // Quick presets with accessible 48dp touch targets
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val presets = listOf(
                        "All" to CopySettingsMask.PRESET_ALL,
                        "Look" to CopySettingsMask.PRESET_LOOK,
                        "Tone" to CopySettingsMask.PRESET_TONE,
                        "WB only" to CopySettingsMask.PRESET_WB_ONLY,
                        "None" to CopySettingsMask.PRESET_NONE,
                    )
                    items(presets) { (label, fields) ->
                        OutlinedButton(
                            onClick = { selected = fields },
                            modifier = Modifier.height(48.dp),
                        ) {
                            Text(label, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                CopyField.entries.forEach { field ->
                    val checked = field in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selected = if (checked) selected - field else selected + field
                            }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { c ->
                                selected = if (c) selected + field else selected - field
                            },
                            colors = CheckboxDefaults.colors(checkedColor = AmberPrimary, checkmarkColor = ObsidianBlack),
                        )
                        Text(field.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmCopy(CopySettingsMask(selected)) },
                colors = ButtonDefaults.buttonColors(containerColor = AmberPrimary, contentColor = ObsidianBlack),
                modifier = Modifier.testTag("confirm_copy_settings_button"),
            ) {
                Text("Copy (${selected.size})")
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BatchExportModal(
    initialConfig: ExportConfig,
    photoCount: Int,
    scopeLabel: String = if (photoCount == 1) "1 photo" else "$photoCount photos",
    sampleFileName: String? = null,
    hasRawPhotos: Boolean = false,
    allRawPhotos: Boolean = false,
    onDismiss: () -> Unit,
    onStartExport: (ExportConfig) -> Unit,
) {
    var config by remember { mutableStateOf(initialConfig.copy(rawDecodeMode = RawDecodeMode.FULL_SENSOR)) }
    val previewBase = sampleFileName?.substringBeforeLast('.')?.ifBlank { "IMG_0001" } ?: "IMG_0001"

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZincSurface,
        title = { Text("Batch Export ($scopeLabel)", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "Streams directly to DCIM/FilmSim via Background Foreground Service + WakeLock.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Output: DCIM/FilmSim/${previewBase}_filmsim.${config.format.extension}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(ZincSurfaceElevated)
                        .border(1.dp, ZincBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
                // Locked Full-Resolution RAW guarantee (no embedded preview export option)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(AmberContainer.copy(alpha = 0.45f))
                        .border(1.dp, AmberPrimary.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("export_full_res_raw_notice"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "RAW Export: Full-Resolution Original Only",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = AmberPrimary,
                    )
                    Text(
                        text = "Smart Previews are used strictly for fast linear catalog editing and are never exported.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text("Format", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExportFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = config.format == fmt,
                            onClick = { config = config.copy(format = fmt) },
                            label = { Text(fmt.label, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AmberContainer,
                                selectedLabelColor = AmberPrimary,
                            ),
                        )
                    }
                }
                Text("Quality: ${config.quality}%", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = config.quality.toFloat(),
                    onValueChange = { config = config.copy(quality = it.toInt()) },
                    valueRange = 60f..100f,
                    colors = SliderDefaults.colors(thumbColor = AmberPrimary, activeTrackColor = AmberPrimary),
                )
                if (allRawPhotos) {
                    Text(
                        text = "Resolution: Full Sensor Resolution (locked for RAW)",
                        style = MaterialTheme.typography.titleSmall,
                        color = AmberPrimary,
                    )
                } else {
                    Text(
                        text = if (hasRawPhotos) "Resize Max Edge (non-RAW only)" else "Resize Max Edge",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ResizePreset.entries) { preset ->
                            FilterChip(
                                selected = config.resizePreset == preset,
                                onClick = { config = config.copy(resizePreset = preset) },
                                label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
                Text("Native Threads: ${config.threadCount}", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = config.threadCount.toFloat(),
                    onValueChange = { config = config.copy(threadCount = it.toInt()) },
                    valueRange = 1f..8f,
                    steps = 6,
                    colors = SliderDefaults.colors(thumbColor = AmberPrimary, activeTrackColor = AmberPrimary),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            Button(
                onClick = { onStartExport(config.copy(rawDecodeMode = RawDecodeMode.FULL_SENSOR)) },
                colors = ButtonDefaults.buttonColors(containerColor = AmberPrimary, contentColor = ObsidianBlack),
                modifier = Modifier.testTag("start_batch_export_button"),
            ) {
                Text("Start Export")
            }
        },
    )
}
