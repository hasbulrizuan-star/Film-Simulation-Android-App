package com.example.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.EditParams
import com.example.data.LocalMask
import com.example.data.MaskType
import com.example.ui.components.DarkroomSlider
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.SignalRed
import com.example.ui.theme.ZincBorder

@Composable
fun MaskPanel(
    masks: List<LocalMask>,
    selectedMaskId: String?,
    showOverlay: Boolean,
    onAddMask: (MaskType) -> Unit,
    onSelectMask: (String?) -> Unit,
    onToggleOverlay: () -> Unit,
    onUpdateMask: (String, (LocalMask) -> LocalMask) -> Unit,
    onDeleteMask: (String) -> Unit,
) {
    val activeMask = masks.find { it.id == selectedMaskId } ?: masks.firstOrNull()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Local Masks (${masks.size}/${EditParams.MAX_MASKS})",
                style = MaterialTheme.typography.titleSmall,
            )
            OutlinedButton(
                onClick = onToggleOverlay,
                modifier = Modifier.height(48.dp).testTag("mask_overlay_toggle"),
            ) {
                Icon(
                    if (showOverlay) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = if (showOverlay) SignalRed else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(4.dp))
                Text("Overlay", style = MaterialTheme.typography.labelSmall)
            }
        }

        // Add mask type chips
        LazyRow(
            modifier = Modifier.testTag("mask_types_row"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(MaskType.entries) { type ->
                OutlinedButton(
                    onClick = { onAddMask(type) },
                    enabled = masks.size < EditParams.MAX_MASKS,
                    modifier = Modifier.height(48.dp).testTag("add_mask_${type.name.lowercase()}"),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(type.label, style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        if (masks.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(masks, key = { it.id }) { m ->
                    FilterChip(
                        selected = m.id == activeMask?.id,
                        onClick = { onSelectMask(m.id) },
                        label = { Text(m.name, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AmberContainer,
                            selectedLabelColor = AmberPrimary,
                        ),
                    )
                }
            }
        }

        if (activeMask != null) {
            HorizontalDivider(color = ZincBorder)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Invert", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(6.dp))
                    Switch(
                        checked = activeMask.inverted,
                        onCheckedChange = { inv -> onUpdateMask(activeMask.id) { it.copy(inverted = inv) } },
                        colors = SwitchDefaults.colors(checkedThumbColor = AmberPrimary, checkedTrackColor = AmberContainer),
                    )
                }
                IconButton(
                    onClick = { onDeleteMask(activeMask.id) },
                    modifier = Modifier.testTag("delete_mask_button"),
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete Mask", tint = SignalRed)
                }
            }
            DarkroomSlider(
                label = "Mask Amount",
                value = activeMask.amount,
                range = 0f..100f,
                valueFormat = { "${it.toInt()}%" },
                onValueChange = { v -> onUpdateMask(activeMask.id) { it.copy(amount = v) } },
            )
            DarkroomSlider(
                label = "Feather",
                value = activeMask.feather,
                range = 0f..100f,
                valueFormat = { "${it.toInt()}%" },
                onValueChange = { v -> onUpdateMask(activeMask.id) { it.copy(feather = v) } },
            )
            DarkroomSlider(
                label = "Local Exposure",
                value = activeMask.exposure,
                range = -3f..3f,
                valueFormat = { "${if (it >= 0f) "+" else ""}${"%.2f".format(it)}" },
                onValueChange = { v -> onUpdateMask(activeMask.id) { it.copy(exposure = v) } },
            )
            DarkroomSlider(
                label = "Local Contrast",
                value = activeMask.contrast,
                range = -100f..100f,
                onValueChange = { v -> onUpdateMask(activeMask.id) { it.copy(contrast = v) } },
            )
            DarkroomSlider(
                label = "Local Saturation",
                value = activeMask.saturation,
                range = -100f..100f,
                onValueChange = { v -> onUpdateMask(activeMask.id) { it.copy(saturation = v) } },
            )
            DarkroomSlider(
                label = "Local Highlights",
                value = activeMask.highlights,
                range = -100f..100f,
                onValueChange = { v -> onUpdateMask(activeMask.id) { it.copy(highlights = v) } },
            )
            DarkroomSlider(
                label = "Local Shadows",
                value = activeMask.shadows,
                range = -100f..100f,
                onValueChange = { v -> onUpdateMask(activeMask.id) { it.copy(shadows = v) } },
            )
            DarkroomSlider(
                label = "Local Warmth",
                value = activeMask.warmth,
                range = -100f..100f,
                onValueChange = { v -> onUpdateMask(activeMask.id) { it.copy(warmth = v) } },
            )
            DarkroomSlider(
                label = "Local Dehaze",
                value = activeMask.dehaze,
                range = -100f..100f,
                onValueChange = { v -> onUpdateMask(activeMask.id) { it.copy(dehaze = v) } },
            )
        } else {
            Text(
                text = "Tap any mask type above to add up to 8 offline semantic, parametric, gradient, or brush masks.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
