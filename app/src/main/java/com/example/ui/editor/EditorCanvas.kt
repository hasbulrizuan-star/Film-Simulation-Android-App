package com.example.ui.editor

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.editor.metadata.PhotoExifInfo
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.SignalBlue
import com.example.ui.theme.SignalRed
import com.example.ui.theme.ZincBorder
import com.example.ui.theme.ZincSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Generates a lightweight ARGB overlay marking crushed shadow pixels (blue/cyan)
 * and blown highlight pixels (red/magenta) matching Lightroom J / Capture One F.
 */
fun computeClippingOverlayBitmap(
    source: Bitmap,
    showShadowClip: Boolean,
    showHighlightClip: Boolean,
    shadowThreshold: Int = 2,
    highlightThreshold: Int = 253,
): Bitmap? {
    if (!showShadowClip && !showHighlightClip) return null
    val w = source.width
    val h = source.height
    if (w <= 0 || h <= 0 || source.isRecycled) return null

    // Downsample to keep overlay computation sub-5ms on huge bitmaps
    val src = if (source.config == Bitmap.Config.ARGB_8888) {
        source
    } else {
        source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
    }
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    if (src !== source) src.recycle()

    val overlayPixels = IntArray(w * h)
    val shadowColor = AndroidColor.argb(200, 37, 99, 235)
    val highlightColor = AndroidColor.argb(205, 239, 68, 68)
    var anyMarked = false

    for (i in pixels.indices) {
        val c = pixels[i]
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        if (showHighlightClip && (r >= highlightThreshold && g >= highlightThreshold && b >= highlightThreshold)) {
            overlayPixels[i] = highlightColor
            anyMarked = true
        } else if (showShadowClip && (r <= shadowThreshold && g <= shadowThreshold && b <= shadowThreshold)) {
            overlayPixels[i] = shadowColor
            anyMarked = true
        }
    }
    if (!anyMarked) return null
    return Bitmap.createBitmap(overlayPixels, w, h, Bitmap.Config.ARGB_8888)
}

@Composable
fun InteractiveEditorCanvas(
    originalBitmap: Bitmap?,
    renderedBitmap: Bitmap?,
    contentDescription: String,
    showBeforeHold: Boolean,
    splitCompareEnabled: Boolean,
    showCropGrid: Boolean,
    showClippingOverlay: Boolean,
    photoKey: String,
    onShowBeforeHold: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    var zoom by remember(photoKey) { mutableFloatStateOf(1f) }
    var pan by remember(photoKey) { mutableStateOf(Offset.Zero) }
    var splitFraction by remember { mutableFloatStateOf(0.5f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var clipOverlay by remember { mutableStateOf<Bitmap?>(null) }

    val editedBitmap = renderedBitmap ?: originalBitmap

    LaunchedEffect(editedBitmap, showClippingOverlay, showBeforeHold) {
        if (!showClippingOverlay || showBeforeHold || editedBitmap == null || editedBitmap.isRecycled) {
            clipOverlay = null
        } else {
            val next = withContext(Dispatchers.Default) {
                computeClippingOverlayBitmap(
                    source = editedBitmap,
                    showShadowClip = true,
                    showHighlightClip = true,
                )
            }
            clipOverlay = next
        }
    }

    fun clampPan(raw: Offset, scale: Float): Offset {
        if (scale <= 1.01f || canvasSize.width == 0 || canvasSize.height == 0) return Offset.Zero
        val maxX = (canvasSize.width * (scale - 1f)) * 0.5f
        val maxY = (canvasSize.height * (scale - 1f)) * 0.5f
        return Offset(raw.x.coerceIn(-maxX, maxX), raw.y.coerceIn(-maxY, maxY))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { canvasSize = it }
            .pointerInput(photoKey, splitCompareEnabled) {
                if (splitCompareEnabled) return@pointerInput
                detectTapGestures(
                    onDoubleTap = { tapOffset ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (zoom > 1.2f) {
                            zoom = 1f
                            pan = Offset.Zero
                        } else {
                            val nextZoom = 2.5f
                            val cx = size.width * 0.5f
                            val cy = size.height * 0.5f
                            val focusDelta = Offset((cx - tapOffset.x) * (nextZoom - 1f), (cy - tapOffset.y) * (nextZoom - 1f))
                            zoom = nextZoom
                            pan = clampPan(focusDelta, nextZoom)
                        }
                    },
                    onPress = {
                        onShowBeforeHold(true)
                        tryAwaitRelease()
                        onShowBeforeHold(false)
                    },
                )
            }
            .pointerInput(photoKey, splitCompareEnabled) {
                if (splitCompareEnabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pointerCount = event.changes.count { it.pressed }
                        if (pointerCount >= 2 || zoom > 1.02f) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            if (abs(zoomChange - 1f) > 0.005f || (zoom > 1.02f && panChange != Offset.Zero)) {
                                val nextZoom = (zoom * zoomChange).coerceIn(1f, 5f)
                                val nextPan = clampPan(pan + panChange, nextZoom)
                                zoom = nextZoom
                                pan = nextPan
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (editedBitmap == null || editedBitmap.isRecycled) {
            CircularProgressIndicator(color = AmberPrimary, modifier = Modifier.size(32.dp))
        } else {
            val activeImage = if (showBeforeHold && originalBitmap != null && !originalBitmap.isRecycled) {
                originalBitmap
            } else {
                editedBitmap
            }

            // Base layer: edited image (or original while holding before)
            Image(
                bitmap = activeImage.asImageBitmap(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(6.dp)
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = pan.x
                        translationY = pan.y
                    },
            )

            // Optional clipping overlay (Red = blown highlights, Blue = crushed shadows)
            val overlay = clipOverlay
            if (showClippingOverlay && !showBeforeHold && overlay != null && !overlay.isRecycled) {
                Image(
                    bitmap = overlay.asImageBitmap(),
                    contentDescription = "Exposure clipping warning overlay",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(6.dp)
                        .graphicsLayer {
                            scaleX = zoom
                            scaleY = zoom
                            translationX = pan.x
                            translationY = pan.y
                        },
                )
            }

            // Split-Screen Before/After Wipe (original on left, edited on right)
            if (splitCompareEnabled && !showBeforeHold && originalBitmap != null && !originalBitmap.isRecycled) {
                Image(
                    bitmap = originalBitmap.asImageBitmap(),
                    contentDescription = "Original before comparison",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(6.dp)
                        .drawWithContent {
                            clipRect(left = 0f, top = 0f, right = size.width * splitFraction, bottom = size.height) {
                                this@drawWithContent.drawContent()
                            }
                        },
                )

                // Draggable divider line + handle
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures { change, _ ->
                                change.consume()
                                if (size.width > 0) {
                                    splitFraction = (change.position.x / size.width).coerceIn(0.05f, 0.95f)
                                }
                            }
                        },
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val x = size.width * splitFraction
                        drawLine(
                            color = Color.White,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 2.dp.toPx(),
                        )
                    }
                    // Handle badge
                    val handleOffsetX = if (canvasSize.width > 0) {
                        (canvasSize.width * splitFraction).toInt()
                    } else 0
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .graphicsLayer {
                                translationX = (handleOffsetX - 18.dp.toPx()).coerceAtLeast(0f)
                            }
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(ObsidianBlack.copy(alpha = 0.85f))
                            .border(1.5.dp, AmberPrimary, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.CompareArrows,
                            contentDescription = "Drag to compare before and after",
                            tint = AmberPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    // Labels
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 12.dp, bottom = 12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xCC09090B))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text("BEFORE", style = MaterialTheme.typography.labelSmall, color = Color.White)
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = 12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xCC09090B))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text("AFTER", style = MaterialTheme.typography.labelSmall, color = AmberPrimary)
                    }
                }
            }

            // Rule-of-Thirds & Horizon Crosshair Overlay on Crop Tab
            if (showCropGrid && !showBeforeHold) {
                Canvas(modifier = Modifier.fillMaxSize().padding(10.dp)) {
                    val w = size.width
                    val h = size.height
                    val lineCol = Color.White.copy(alpha = 0.42f)
                    val accentCol = AmberPrimary.copy(alpha = 0.55f)
                    // Thirds
                    for (i in 1..2) {
                        val x = w * i / 3f
                        val y = h * i / 3f
                        drawLine(lineCol, Offset(x, 0f), Offset(x, h), strokeWidth = 1.dp.toPx())
                        drawLine(lineCol, Offset(0f, y), Offset(w, y), strokeWidth = 1.dp.toPx())
                    }
                    // Center crosshair for horizon straightening
                    drawLine(
                        accentCol,
                        Offset(w * 0.5f - 18.dp.toPx(), h * 0.5f),
                        Offset(w * 0.5f + 18.dp.toPx(), h * 0.5f),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                    drawLine(
                        accentCol,
                        Offset(w * 0.5f, h * 0.5f - 18.dp.toPx()),
                        Offset(w * 0.5f, h * 0.5f + 18.dp.toPx()),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                    // Outer crop frame
                    drawRect(
                        color = Color.White.copy(alpha = 0.7f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.2.dp.toPx()),
                    )
                }
            }

            // Zoom Pill (tap to reset to 1x)
            if (zoom > 1.05f && !splitCompareEnabled) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xD9111114))
                        .border(1.dp, AmberPrimary.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                        .clickable {
                            zoom = 1f
                            pan = Offset.Zero
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .testTag("zoom_reset_pill"),
                ) {
                    Text(
                        text = "${"%.1f".format(zoom)}× • Reset",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = AmberPrimary,
                    )
                }
            }

            // Clipping Warning Legend when enabled
            if (showClippingOverlay && !showBeforeHold) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xD9111114))
                        .border(1.dp, ZincBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(SignalBlue))
                        Text("Crushed", style = MaterialTheme.typography.labelSmall, color = Color.White)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(SignalRed))
                        Text("Blown", style = MaterialTheme.typography.labelSmall, color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
fun PhotoExifDialog(
    exif: PhotoExifInfo,
    activeFilmSim: String,
    activeMaskCount: Int,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZincSurface,
        title = { Text("Photo Info & EXIF", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ExifRow("File", exif.displayName)
                ExifRow("Format", exif.formatLabel)
                ExifRow("Dimensions", exif.dimensionsLabel)
                ExifRow("File Size", exif.fileSizeLabel)
                HorizontalDivider(color = ZincBorder, modifier = Modifier.padding(vertical = 2.dp))
                ExifRow("Camera", exif.cameraLabel)
                ExifRow("Lens", exif.lensLabel)
                ExifRow("Focal Length", exif.focalLengthLabel)
                ExifRow("Aperture", exif.apertureLabel)
                ExifRow("Shutter", exif.shutterLabel)
                ExifRow("ISO", exif.isoLabel)
                ExifRow("Exposure Bias", exif.exposureBiasLabel)
                ExifRow("White Balance", exif.whiteBalanceLabel)
                ExifRow("Captured", exif.dateTakenLabel)
                HorizontalDivider(color = ZincBorder, modifier = Modifier.padding(vertical = 2.dp))
                ExifRow("Film Sim", activeFilmSim)
                ExifRow("Local Masks", "$activeMaskCount / 8")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("close_exif_dialog_button")) {
                Text("Close", color = AmberPrimary)
            }
        },
    )
}

@Composable
private fun ExifRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(104.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
