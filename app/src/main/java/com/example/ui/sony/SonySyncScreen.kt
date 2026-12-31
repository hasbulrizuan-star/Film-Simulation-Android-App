package com.example.ui.sony

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.sony.SonySyncProgress
import com.example.ui.EditorUiState
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.DarkroomCanvas
import com.example.ui.theme.FilmTeal
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.ZincBorder
import com.example.ui.theme.ZincSurface
import com.example.ui.theme.ZincSurfaceElevated

@Composable
fun SonySyncScreen(
    state: EditorUiState,
    sonyProgress: SonySyncProgress,
    onDiscoverWifi: () -> Unit,
    onRefreshUsb: () -> Unit,
    onPickSafFolder: () -> Unit,
    onStartWifiImport: () -> Unit,
    onStartSafImport: () -> Unit,
    onImportUsbCamera: (String) -> Unit,
    onCancelImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(DarkroomCanvas)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Sony a6400 Sync", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Wi-Fi SSDP/UPnP SOAP, USB/MTP & SD card folder import — pulls FULL-RESOLUTION originals only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Prominent Camera Sensor OFF badge
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ZincSurface)
                    .border(1.dp, SignalGreen.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.BatterySaver, contentDescription = null, tint = SignalGreen, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("Phone Camera Sensor OFF", style = MaterialTheme.typography.titleSmall, color = SignalGreen)
                    Text(
                        "Hardware camera pipeline stays powered down on this page to maximize battery life during transfers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Active foreground service transfer progress
        if (sonyProgress.active || sonyProgress.completed > 0) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = ZincSurfaceElevated),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(sonyProgress.statusMessage, style = MaterialTheme.typography.titleSmall, color = AmberPrimary)
                        val frac = if (sonyProgress.total > 0) sonyProgress.completed.toFloat() / sonyProgress.total else 0f
                        LinearProgressIndicator(
                            progress = { frac.coerceIn(0f, 1f) },
                            color = AmberPrimary,
                            trackColor = ZincBorder,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (sonyProgress.active) {
                            OutlinedButton(onClick = onCancelImport, modifier = Modifier.height(48.dp)) {
                                Text("Cancel Transfer")
                            }
                        }
                    }
                }
            }
        }

        // Wi-Fi Hotspot SSDP / ContentDirectory:1 SOAP Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ZincSurface),
                modifier = Modifier.fillMaxWidth().border(1.dp, ZincBorder, RoundedCornerShape(12.dp)),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Wifi, contentDescription = null, tint = AmberPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("Wi-Fi Direct (SSDP / UPnP SOAP)", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        state.sonyStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onDiscoverWifi,
                        enabled = !state.sonySearching,
                        colors = ButtonDefaults.buttonColors(containerColor = AmberPrimary, contentColor = ObsidianBlack),
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("sony_wifi_discover_button"),
                    ) {
                        if (state.sonySearching) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = ObsidianBlack, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(if (state.sonySearching) "Scanning Wi-Fi Network…" else "Discover Sony Camera (No-Internet Wi-Fi)")
                    }
                    if (state.sonyRemoteItems.isNotEmpty()) {
                        OutlinedButton(
                            onClick = onStartWifiImport,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                        ) {
                            Text("Pull All ${state.sonyRemoteItems.size} Full-Res Originals")
                        }
                    }
                }
            }
        }

        // Discovered remote media items
        items(state.sonyRemoteItems, key = { it.id }) { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(ZincSurfaceElevated)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(item.title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "${if (item.isRaw) "ARW RAW" else "JPEG FULL"} • ${item.sizeBytes / 1024} KB",
                        style = MaterialTheme.typography.labelSmall,
                        color = FilmTeal,
                    )
                }
                Text("FULL-RES", style = MaterialTheme.typography.labelSmall, color = AmberPrimary)
            }
        }

        // USB / MTP Import Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ZincSurface),
                modifier = Modifier.fillMaxWidth().border(1.dp, ZincBorder, RoundedCornerShape(12.dp)),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Usb, contentDescription = null, tint = FilmTeal)
                            Spacer(Modifier.width(8.dp))
                            Text("USB / MTP Direct Cable", style = MaterialTheme.typography.titleMedium)
                        }
                        OutlinedButton(onClick = onRefreshUsb, modifier = Modifier.height(48.dp)) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    }
                    if (state.usbCameras.isEmpty()) {
                        Text(
                            "No USB camera attached. Connect your Sony a6400 via USB-C OTG in MTP mode.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        state.usbCameras.forEach { cam ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${cam.productName} ${if (cam.isSony) "(Sony ID 0x054C)" else ""}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = SignalGreen,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedButton(
                                    onClick = { onImportUsbCamera(cam.deviceName) },
                                    modifier = Modifier.height(48.dp),
                                ) {
                                    Text(if (cam.hasPermission) "Import MTP" else "Grant & Import")
                                }
                            }
                        }
                    }
                }
            }
        }

        // SAF SD Card / Folder Sync Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ZincSurface),
                modifier = Modifier.fillMaxWidth().border(1.dp, ZincBorder, RoundedCornerShape(12.dp)),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SdStorage, contentDescription = null, tint = AmberPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("SD Card / DCIM Folder (SAF)", style = MaterialTheme.typography.titleMedium)
                    }
                    OutlinedButton(
                        onClick = onPickSafFolder,
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("sony_saf_folder_button"),
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Choose Folder Tree (DCIM / 100MSDCF)")
                    }
                    if (state.safFiles.isNotEmpty()) {
                        Text(
                            "${state.safFiles.size} files ready (${state.safFiles.count { it.isRaw }} RAW)",
                            style = MaterialTheme.typography.labelMedium,
                            color = FilmTeal,
                        )
                        Button(
                            onClick = onStartSafImport,
                            colors = ButtonDefaults.buttonColors(containerColor = AmberPrimary, contentColor = ObsidianBlack),
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                        ) {
                            Text("Sync ${state.safFiles.size} Photos via SonyImportService")
                        }
                    }
                }
            }
        }
    }
}
