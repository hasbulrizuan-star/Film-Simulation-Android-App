package com.example.ui.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.camera.BurstPlanner
import com.example.camera.Camera2Controller
import com.example.camera.CameraManualSettings
import com.example.camera.CaptureFormat
import com.example.camera.CompMode
import com.example.camera.WbPreset
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.SignalRed
import com.example.ui.theme.ZincBorder
import com.example.ui.theme.ZincSurface
import com.example.ui.theme.ZincSurfaceElevated
import kotlin.math.abs

@Composable
fun CameraScreen(
    settings: CameraManualSettings,
    onUpdateSettings: ((CameraManualSettings) -> CameraManualSettings) -> Unit,
    onPhotoCaptured: (Uri, Boolean, String) -> Unit,
    onStatusToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = remember { Camera2Controller(context) }
    val horizonAngle by controller.horizonAngleDeg.collectAsState()
    val statusText by controller.statusText.collectAsState()
    val supportsRaw by controller.supportsRaw.collectAsState()
    val latestSettings by rememberUpdatedState(settings)
    val latestOnCaptured by rememberUpdatedState(onPhotoCaptured)
    val latestOnToast by rememberUpdatedState(onStatusToast)

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var activeDial by remember { mutableStateOf("ISO") }
    var tapPoint by remember { mutableStateOf<Offset?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCameraPerm = granted
    }

    LaunchedEffect(controller) {
        controller.onPhotoCaptured = { uri, isRaw, name ->
            latestOnCaptured(uri, isRaw, name)
            latestOnToast("Saved ${if (isRaw) "RAW " else ""}$name to DCIM/FilmSim")
        }
    }

    // Immediately release Camera2 hardware whenever leaving this screen or backgrounding the app
    DisposableEffect(lifecycleOwner, hasCameraPerm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    controller.startHorizonSensor()
                    val tv = textureViewRef
                    if (hasCameraPerm && tv != null && tv.isAvailable) {
                        controller.openCamera(tv, latestSettings)
                    }
                }
                Lifecycle.Event.ON_PAUSE -> controller.closeCamera()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        controller.startHorizonSensor()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.closeCamera()
        }
    }

    LaunchedEffect(settings) {
        controller.updatePreview(settings)
    }

    val burstPlan = remember(settings.compMode, settings.burstCount) {
        BurstPlanner.plan(settings.compMode, settings.burstCount)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBlack),
    ) {
        // Top HUD bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ZincSurface)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                CaptureFormat.entries.forEach { fmt ->
                    val sel = settings.captureFormat == fmt
                    Text(
                        text = fmt.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (sel) AmberPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (sel) AmberContainer else Color.Transparent)
                            .border(1.dp, if (sel) AmberPrimary else ZincBorder, RoundedCornerShape(6.dp))
                            .clickable { onUpdateSettings { it.copy(captureFormat = fmt) } }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }
            Row {
                IconButton(onClick = { onUpdateSettings { it.copy(zebras = !it.zebras) } }) {
                    Icon(
                        Icons.Default.GridOn,
                        contentDescription = "Toggle Zebras",
                        tint = if (settings.zebras) AmberPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { onUpdateSettings { it.copy(screenFlash = !it.screenFlash) } }) {
                    Icon(
                        Icons.Default.FlashOn,
                        contentDescription = "Toggle Screen Flash",
                        tint = if (settings.screenFlash) AmberPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Viewfinder Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(ObsidianBlack)
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (zoom.isFinite() && zoom != 1f) {
                            onUpdateSettings { it.copy(zoomRatio = (it.zoomRatio * zoom).coerceIn(1f, 8f)) }
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (size.width > 0 && size.height > 0) {
                            tapPoint = offset
                            controller.tapToFocus(offset.x / size.width, offset.y / size.height)
                        }
                    }
                },
        ) {
            if (hasCameraPerm) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            textureViewRef = this
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                    controller.openCamera(this@apply, latestSettings)
                                }

                                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                    controller.closeCamera()
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, tint = AmberPrimary, modifier = Modifier.size(48.dp))
                    Text("Camera2 Manual Viewfinder", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Grant camera access to use manual ISO, shutter, focus peaking, RAW DNG, and computational burst modes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { permLauncher.launch(Manifest.permission.CAMERA) },
                        colors = ButtonDefaults.buttonColors(containerColor = AmberPrimary, contentColor = ObsidianBlack),
                        modifier = Modifier.testTag("grant_camera_permission_button"),
                    ) {
                        Text("Enable Camera2")
                    }
                }
            }

            // Screen Flash subtle frame glow when armed
            if (settings.screenFlash) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .border(6.dp, Color.White.copy(alpha = 0.5f)),
                )
            }

            // Gyro Horizon Level Overlay & Rule-of-thirds / Tap Focus reticle
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                // Subtle rule of thirds
                for (i in 1..2) {
                    drawLine(Color.White.copy(alpha = 0.14f), Offset(w * i / 3f, 0f), Offset(w * i / 3f, h), 1f)
                    drawLine(Color.White.copy(alpha = 0.14f), Offset(0f, h * i / 3f), Offset(w, h * i / 3f), 1f)
                }
                if (settings.horizonVisible) {
                    val cx = w * 0.5f
                    val cy = h * 0.5f
                    val levelColor = if (abs(horizonAngle) < 1.2f) SignalGreen else AmberPrimary
                    rotate(degrees = -horizonAngle, pivot = Offset(cx, cy)) {
                        drawLine(levelColor, Offset(cx - 72.dp.toPx(), cy), Offset(cx - 24.dp.toPx(), cy), 2.dp.toPx())
                        drawLine(levelColor, Offset(cx + 24.dp.toPx(), cy), Offset(cx + 72.dp.toPx(), cy), 2.dp.toPx())
                    }
                    drawCircle(Color.White.copy(alpha = 0.55f), radius = 3.dp.toPx(), center = Offset(cx, cy))
                }
                // Zebra warning band preview indicator
                if (settings.zebras) {
                    for (s in 0 until 8) {
                        val y = h * 0.08f + s * 14f
                        drawLine(SignalRed.copy(alpha = 0.25f), Offset(w - 92.dp.toPx(), y), Offset(w - 14.dp.toPx(), y - 10f), 2f)
                    }
                }
                tapPoint?.let { pt ->
                    drawCircle(AmberPrimary, radius = 26.dp.toPx(), center = pt, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                }
            }

            // Status / RAW capability badge
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xB309090B))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "$statusText • ${"%.1f".format(settings.zoomRatio)}×${if (supportsRaw) " • DNG" else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberPrimary,
                )
            }
            // Horizon angle pill
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xB309090B))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "${if (horizonAngle >= 0) "+" else ""}${"%.1f".format(horizonAngle)}°",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (abs(horizonAngle) < 1.2f) SignalGreen else Color.White,
                )
            }
        }

        // Computational Mode + Burst Count (2/3/5/7)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(ZincSurface)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(CompMode.entries) { mode ->
                    FilterChip(
                        selected = settings.compMode == mode,
                        onClick = { onUpdateSettings { it.copy(compMode = mode) } },
                        label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AmberContainer,
                            selectedLabelColor = AmberPrimary,
                        ),
                    )
                }
            }

            if (settings.compMode != CompMode.SINGLE) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Burst (${burstPlan.size}f): ${burstPlan.joinToString(" ") { if (it.isBaseFrame) "[0EV]" else "${it.evOffset.toInt()}EV" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(2, 3, 5, 7).forEach { count ->
                            val sel = settings.burstCount == count
                            Text(
                                text = "$count",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (sel) ObsidianBlack else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(if (sel) AmberPrimary else ZincSurfaceElevated)
                                    .clickable { onUpdateSettings { it.copy(burstCount = count) } }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            // Manual Parameter Readout Selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ManualPill("ISO", if (settings.autoIso) "AUTO" else "${settings.iso}", activeDial == "ISO") { activeDial = "ISO" }
                ManualPill("S", if (settings.autoShutter) "AUTO" else "1/${settings.shutterSpeedDenom}", activeDial == "S") { activeDial = "S" }
                ManualPill("MF", if (settings.autoFocus) "AF-C" else "${"%.1f".format(settings.focusDistance)}d", activeDial == "MF") { activeDial = "MF" }
                ManualPill("EV", "${if (settings.evComp >= 0) "+" else ""}${settings.evComp}", activeDial == "EV") { activeDial = "EV" }
                ManualPill("WB", settings.wbPreset.label, activeDial == "WB") { activeDial = "WB" }
            }

            // Active Dial Slider / Selector
            when (activeDial) {
                "ISO" -> Slider(
                    value = settings.iso.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(autoIso = false, iso = v.toInt()) } },
                    valueRange = 50f..6400f,
                    colors = SliderDefaults.colors(thumbColor = AmberPrimary, activeTrackColor = AmberPrimary),
                )
                "S" -> Slider(
                    value = settings.shutterSpeedDenom.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(autoShutter = false, shutterSpeedDenom = v.toInt()) } },
                    valueRange = 15f..4000f,
                    colors = SliderDefaults.colors(thumbColor = AmberPrimary, activeTrackColor = AmberPrimary),
                )
                "MF" -> Slider(
                    value = settings.focusDistance,
                    onValueChange = { v -> onUpdateSettings { it.copy(autoFocus = false, focusDistance = v) } },
                    valueRange = 0f..10f,
                    colors = SliderDefaults.colors(thumbColor = AmberPrimary, activeTrackColor = AmberPrimary),
                )
                "EV" -> Slider(
                    value = settings.evComp.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(evComp = v.toInt()) } },
                    valueRange = -9f..9f,
                    colors = SliderDefaults.colors(thumbColor = AmberPrimary, activeTrackColor = AmberPrimary),
                )
                "WB" -> LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(WbPreset.entries) { wp ->
                        FilterChip(
                            selected = settings.wbPreset == wp,
                            onClick = { onUpdateSettings { it.copy(wbPreset = wp) } },
                            label = { Text(wp.label, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }
            }

            // Shutter Button Row
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (settings.autoIso && settings.autoShutter) "AUTO" else "MANUAL",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberPrimary,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(ZincSurfaceElevated)
                        .clickable {
                            onUpdateSettings {
                                val goAuto = !(it.autoIso && it.autoShutter)
                                it.copy(autoIso = goAuto, autoShutter = goAuto, autoFocus = goAuto)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
                Box(
                    modifier = Modifier
                        .size(66.dp)
                        .clip(CircleShape)
                        .border(3.dp, Color.White, CircleShape)
                        .padding(5.dp)
                        .clip(CircleShape)
                        .background(AmberPrimary)
                        .clickable {
                            if (!hasCameraPerm) {
                                permLauncher.launch(Manifest.permission.CAMERA)
                            } else {
                                controller.captureShutter()
                            }
                        }
                        .testTag("camera_shutter_button"),
                )
                Text(
                    text = "PEAK",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (settings.focusPeaking) AmberPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (settings.focusPeaking) AmberContainer else ZincSurfaceElevated)
                        .clickable { onUpdateSettings { it.copy(focusPeaking = !it.focusPeaking) } }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun ManualPill(
    label: String,
    value: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) AmberContainer else ZincSurfaceElevated)
            .border(1.dp, if (selected) AmberPrimary else ZincBorder, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelMedium, color = if (selected) AmberPrimary else Color.White)
    }
}
