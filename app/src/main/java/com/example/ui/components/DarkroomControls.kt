package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.ColorWheelValue
import com.example.data.CurvePoint
import com.example.editor.pipeline.LinearEditProcessor
import com.example.editor.pipeline.LinearMath
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.SignalBlue
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.SignalRed
import com.example.ui.theme.ZincBorder
import com.example.ui.theme.ZincSurface
import com.example.ui.theme.ZincSurfaceElevated
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

const val MAX_TONE_CURVE_POINTS = 7

/**
 * Fine and coarse step sizes for PC-grade micro-stepping on mobile sliders.
 */
fun sliderStepSizes(range: ClosedFloatingPointRange<Float>): Pair<Float, Float> {
    val span = (range.endInclusive - range.start).coerceAtLeast(1e-4f)
    return when {
        span <= 10f -> 0.05f to 0.25f   // EV (-4..4)
        span <= 40f -> 0.5f to 2.0f     // Straighten (-15..15)
        else -> 1f to 10f               // Standard 0..100 or -100..+100
    }
}

/**
 * Parses exact numeric input typed into a slider precision dialog.
 * Supports leading "+", "-", and comma/dot decimal separators; clamps to [range].
 * Returns null if the input is blank or not a valid finite number.
 */
fun parseSliderNumericInput(
    text: String,
    range: ClosedFloatingPointRange<Float>,
): Float? {
    val cleaned = text.trim().replace(',', '.')
    if (cleaned.isEmpty() || cleaned == "-" || cleaned == "+" || cleaned == ".") return null
    val parsed = cleaned.toFloatOrNull() ?: return null
    if (!parsed.isFinite()) return null
    return parsed.coerceIn(range.start, range.endInclusive)
}

/**
 * Formats a slider value for pre-filling the precision numeric text field.
 */
fun formatSliderRawNumber(value: Float, range: ClosedFloatingPointRange<Float>): String {
    val span = (range.endInclusive - range.start).coerceAtLeast(1e-4f)
    return when {
        span <= 10f -> String.format(Locale.US, "%.2f", value)
        span <= 40f -> String.format(Locale.US, "%.1f", value)
        else -> value.toInt().toString()
    }
}

/**
 * Adds a new tone curve control point sorted by X if fewer than MAX_TONE_CURVE_POINTS exist
 * and no existing point is already within minSpacing.
 */
fun addToneCurvePoint(
    points: List<CurvePoint>,
    x: Float,
    y: Float,
    minSpacing: Float = 0.06f,
): List<CurvePoint> {
    if (points.size >= MAX_TONE_CURVE_POINTS) return points
    val cx = x.coerceIn(0.05f, 0.95f)
    val cy = y.coerceIn(0f, 1f)
    if (points.any { abs(it.x - cx) < minSpacing }) return points
    return (points + CurvePoint(cx, cy)).sortedBy { it.x }
}

/**
 * Removes an interior tone curve point (index 1..lastIndex-1), keeping black/white endpoints locked.
 */
fun removeToneCurvePoint(points: List<CurvePoint>, index: Int): List<CurvePoint> {
    if (points.size <= 2 || index <= 0 || index >= points.lastIndex) return points
    return points.filterIndexed { i, _ -> i != index }
}

@Composable
fun DarkroomSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueFormat: (Float) -> String = { if (it > 0.05f) "+${it.toInt()}" else "${it.toInt()}" },
    onReset: (() -> Unit)? = null,
    neutralValue: Float = if (range.start < 0f && range.endInclusive > 0f) 0f else range.start,
    accentColor: Color = AmberPrimary,
    testTag: String = "slider_${label.lowercase().replace(" ", "_")}",
) {
    val haptic = LocalHapticFeedback.current
    val isBipolar = range.start < 0f && range.endInclusive > 0f
    val span = (range.endInclusive - range.start).coerceAtLeast(1e-4f)
    val isModified = abs(value - neutralValue) > span * 0.005f
    var lastHapticValue by remember { mutableFloatStateOf(value) }
    var showPrecisionDialog by remember { mutableStateOf(false) }
    val currentOnReset by rememberUpdatedState(onReset)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (currentOnReset != null) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnReset?.invoke()
                            }
                        },
                    )
                },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isModified) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (isModified && onReset != null) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(RoundedCornerShape(2.5.dp))
                            .background(accentColor),
                    )
                }
            }
            // Tappable precision readout (48dp touch target) opening exact numeric + micro-step dialog
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (isModified) accentColor.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        showPrecisionDialog = true
                    }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .testTag("${testTag}_value"),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(
                    text = valueFormat(value),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isModified) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isModified) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Subtle center neutral notch on bipolar sliders (-100..+100, -4..+4 EV, etc.)
            if (isBipolar) {
                val neutralFrac = ((neutralValue - range.start) / span).coerceIn(0f, 1f)
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(20.dp)
                        .padding(horizontal = 10.dp),
                ) {
                    val nx = size.width * neutralFrac
                    drawLine(
                        color = Color.White.copy(alpha = 0.28f),
                        start = Offset(nx, size.height * 0.2f),
                        end = Offset(nx, size.height * 0.8f),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                }
            }
            Slider(
                value = value.coerceIn(range.start, range.endInclusive),
                onValueChange = { raw ->
                    val crossedNeutral = isBipolar &&
                        ((lastHapticValue < neutralValue && raw >= neutralValue) ||
                            (lastHapticValue > neutralValue && raw <= neutralValue))
                    val hitBound = (raw <= range.start + 1e-4f && lastHapticValue > range.start + 1e-4f) ||
                        (raw >= range.endInclusive - 1e-4f && lastHapticValue < range.endInclusive - 1e-4f)
                    if (crossedNeutral || hitBound) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    lastHapticValue = raw
                    onValueChange(raw)
                },
                valueRange = range,
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor,
                    inactiveTrackColor = ZincBorder,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .testTag(testTag),
            )
        }
    }

    if (showPrecisionDialog) {
        val (fineStep, coarseStep) = remember(range) { sliderStepSizes(range) }
        var textInput by remember(value) { mutableStateOf(formatSliderRawNumber(value, range)) }
        val parsed = parseSliderNumericInput(textInput, range)
        val rawFloat = textInput.trim().replace(',', '.').toFloatOrNull()
        val isClamped = rawFloat != null && rawFloat.isFinite() &&
            (rawFloat < range.start || rawFloat > range.endInclusive)
        val stepLabel: (Float) -> String = { s ->
            if (s < 1f) String.format(Locale.US, "%.2f", s).trimEnd('0').trimEnd('.') else s.toInt().toString()
        }

        fun applyStep(delta: Float) {
            val base = parseSliderNumericInput(textInput, range) ?: value
            val next = (base + delta).coerceIn(range.start, range.endInclusive)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            textInput = formatSliderRawNumber(next, range)
            lastHapticValue = next
            onValueChange(next)
        }

        AlertDialog(
            onDismissRequest = { showPrecisionDialog = false },
            containerColor = ZincSurface,
            title = { Text(label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Range: ${formatSliderRawNumber(range.start, range)} to ${formatSliderRawNumber(range.endInclusive, range)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = textInput,
                            onValueChange = { textInput = it },
                            label = { Text("Exact value") },
                            singleLine = true,
                            isError = textInput.isNotBlank() && parsed == null,
                            supportingText = {
                                when {
                                    textInput.isNotBlank() && parsed == null -> Text("Enter a valid number")
                                    isClamped -> Text("Will clamp to slider range")
                                }
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("precision_input"),
                        )
                        if (range.start < 0f) {
                            OutlinedButton(
                                onClick = {
                                    val t = textInput.trim()
                                    textInput = when {
                                        t.startsWith("-") -> t.removePrefix("-")
                                        t.startsWith("+") -> "-${t.removePrefix("+")}"
                                        t.isEmpty() -> "-"
                                        else -> "-$t"
                                    }
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .height(48.dp)
                                    .testTag("precision_negate_button"),
                            ) {
                                Text("±")
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        OutlinedButton(
                            onClick = { applyStep(-coarseStep) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("precision_step_neg_coarse"),
                        ) { Text("-${stepLabel(coarseStep)}", style = MaterialTheme.typography.labelSmall) }
                        OutlinedButton(
                            onClick = { applyStep(-fineStep) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("precision_step_neg_fine"),
                        ) { Text("-${stepLabel(fineStep)}", style = MaterialTheme.typography.labelSmall) }
                        TextButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                textInput = formatSliderRawNumber(neutralValue, range)
                                lastHapticValue = neutralValue
                                if (onReset != null) onReset() else onValueChange(neutralValue)
                            },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("precision_reset_button"),
                        ) { Text("Reset", style = MaterialTheme.typography.labelSmall) }
                        OutlinedButton(
                            onClick = { applyStep(fineStep) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("precision_step_pos_fine"),
                        ) { Text("+${stepLabel(fineStep)}", style = MaterialTheme.typography.labelSmall) }
                        OutlinedButton(
                            onClick = { applyStep(coarseStep) },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("precision_step_pos_coarse"),
                        ) { Text("+${stepLabel(coarseStep)}", style = MaterialTheme.typography.labelSmall) }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showPrecisionDialog = false }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    enabled = parsed != null,
                    colors = ButtonDefaults.buttonColors(containerColor = accentColor, contentColor = ObsidianBlack),
                    onClick = {
                        parsed?.let {
                            lastHapticValue = it
                            onValueChange(it)
                        }
                        showPrecisionDialog = false
                    },
                    modifier = Modifier.testTag("precision_apply_button"),
                ) { Text("Apply") }
            },
        )
    }
}

@Composable
fun LiveRgbHistogram(
    data: LinearEditProcessor.HistogramData,
    modifier: Modifier = Modifier,
    clippingOverlayActive: Boolean = false,
    onToggleClipping: (() -> Unit)? = null,
) {
    val interactiveModifier = if (onToggleClipping != null) {
        Modifier
            .minimumInteractiveComponentSize()
            .clickable { onToggleClipping() }
    } else Modifier

    Box(
        modifier = modifier
            .then(interactiveModifier)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xB809090B))
            .border(
                width = if (clippingOverlayActive) 1.5.dp else 1.dp,
                color = if (clippingOverlayActive) AmberPrimary else ZincBorder,
                shape = RoundedCornerShape(8.dp),
            )
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .testTag("live_rgb_histogram"),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            fun drawChannel(bins: FloatArray, color: Color, strokeOnly: Boolean = false) {
                if (bins.size < 2) return
                val path = Path()
                path.moveTo(0f, h)
                bins.forEachIndexed { idx, v ->
                    val x = (idx / (bins.size - 1f)) * w
                    val y = h - (v.coerceIn(0f, 1f) * h * 0.90f)
                    path.lineTo(x, y)
                }
                path.lineTo(w, h)
                path.close()
                if (strokeOnly) {
                    drawPath(path, color = color, style = Stroke(width = 1.4f))
                } else {
                    drawPath(path, color = color.copy(alpha = 0.25f))
                }
            }
            drawChannel(data.r, SignalRed)
            drawChannel(data.g, SignalGreen)
            drawChannel(data.b, SignalBlue)
            drawChannel(data.luma, Color.White.copy(alpha = 0.72f), strokeOnly = true)
        }
        // Shadow clip indicator triangle/badge
        if (data.shadowClipPct > 0.4f || clippingOverlayActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (clippingOverlayActive) SignalBlue.copy(alpha = 0.85f) else SignalBlue)
                    .padding(horizontal = 3.dp, vertical = 1.dp),
            ) {
                if (clippingOverlayActive) {
                    Text(
                        text = "${"%.0f".format(data.shadowClipPct)}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                } else {
                    Spacer(Modifier.size(4.dp))
                }
            }
        }
        // Highlight clip indicator triangle/badge
        if (data.highlightClipPct > 0.4f || clippingOverlayActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (clippingOverlayActive) SignalRed.copy(alpha = 0.85f) else SignalRed)
                    .padding(horizontal = 3.dp, vertical = 1.dp),
            ) {
                if (clippingOverlayActive) {
                    Text(
                        text = "${"%.0f".format(data.highlightClipPct)}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                } else {
                    Spacer(Modifier.size(4.dp))
                }
            }
        }
    }
}

@Composable
fun ToneCurveEditor(
    points: List<CurvePoint>,
    strokeColor: Color,
    onPointsChanged: (List<CurvePoint>) -> Unit,
    modifier: Modifier = Modifier,
    histogramLuma: FloatArray? = null,
) {
    val haptic = LocalHapticFeedback.current
    var draggingIndex by remember { mutableIntStateOf(-1) }
    val currentPoints by rememberUpdatedState(points)
    val currentOnChange by rememberUpdatedState(onPointsChanged)
    val lut = remember(points) { LinearMath.buildCurveLut(points, 64) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(152.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(ZincSurfaceElevated)
            .border(1.dp, ZincBorder, RoundedCornerShape(10.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { offset ->
                        val pts = currentPoints
                        if (pts.size <= 2 || size.width <= 0 || size.height <= 0) return@detectTapGestures
                        val nx = (offset.x / size.width).coerceIn(0f, 1f)
                        val ny = (1f - offset.y / size.height).coerceIn(0f, 1f)
                        val nearest = pts.indices.minByOrNull { i ->
                            hypot(pts[i].x - nx, pts[i].y - ny)
                        } ?: -1
                        if (nearest in 1 until pts.lastIndex &&
                            hypot(pts[nearest].x - nx, pts[nearest].y - ny) < 0.14f
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnChange(removeToneCurvePoint(pts, nearest))
                        }
                    },
                    onTap = { offset ->
                        val pts = currentPoints
                        if (size.width <= 0 || size.height <= 0) return@detectTapGestures
                        val nx = (offset.x / size.width).coerceIn(0f, 1f)
                        val ny = (1f - offset.y / size.height).coerceIn(0f, 1f)
                        // Add a new control point if tapped away from existing nodes
                        val tooClose = pts.any { hypot(it.x - nx, it.y - ny) < 0.10f }
                        if (!tooClose) {
                            val added = addToneCurvePoint(pts, nx, ny)
                            if (added.size > pts.size) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnChange(added)
                            }
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val pts = currentPoints
                        if (pts.isEmpty() || size.width <= 0 || size.height <= 0) {
                            draggingIndex = -1
                            return@detectDragGestures
                        }
                        val nx = (offset.x / size.width).coerceIn(0f, 1f)
                        val ny = (1f - offset.y / size.height).coerceIn(0f, 1f)
                        draggingIndex = pts.indices.minByOrNull { i ->
                            hypot(pts[i].x - nx, pts[i].y - ny)
                        } ?: -1
                    },
                    onDragEnd = { draggingIndex = -1 },
                    onDragCancel = { draggingIndex = -1 },
                    onDrag = { change, _ ->
                        change.consume()
                        val pts = currentPoints
                        val idx = draggingIndex
                        if (idx in pts.indices && size.width > 0 && size.height > 0) {
                            val nx = (change.position.x / size.width).coerceIn(0f, 1f)
                            val ny = (1f - change.position.y / size.height).coerceIn(0f, 1f)
                            val lockedX = when (idx) {
                                0 -> 0f
                                pts.lastIndex -> 1f
                                else -> nx.coerceIn(
                                    (pts[idx - 1].x + 0.04f).coerceAtMost(0.95f),
                                    (pts[idx + 1].x - 0.04f).coerceAtLeast(0.05f),
                                )
                            }
                            val updated = pts.toMutableList().apply {
                                this[idx] = CurvePoint(lockedX, ny)
                            }
                            currentOnChange(updated)
                        }
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(6.dp)) {
            val w = size.width
            val h = size.height

            // Optional subtle live luminance histogram backdrop
            if (histogramLuma != null && histogramLuma.size >= 2) {
                val hPath = Path()
                hPath.moveTo(0f, h)
                histogramLuma.forEachIndexed { idx, v ->
                    val px = (idx / (histogramLuma.size - 1f)) * w
                    val py = h - (v.coerceIn(0f, 1f) * h * 0.85f)
                    hPath.lineTo(px, py)
                }
                hPath.lineTo(w, h)
                hPath.close()
                drawPath(hPath, color = Color.White.copy(alpha = 0.07f))
            }

            for (g in 1..3) {
                val gx = w * g / 4f
                val gy = h * g / 4f
                drawLine(ZincBorder, Offset(gx, 0f), Offset(gx, h), strokeWidth = 1f)
                drawLine(ZincBorder, Offset(0f, gy), Offset(w, gy), strokeWidth = 1f)
            }
            drawLine(
                color = Color.White.copy(alpha = 0.14f),
                start = Offset(0f, h),
                end = Offset(w, 0f),
                strokeWidth = 1.2f,
            )
            val path = Path()
            lut.forEachIndexed { idx, yVal ->
                val px = (idx / (lut.size - 1f)) * w
                val py = h - yVal.coerceIn(0f, 1f) * h
                if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, color = strokeColor, style = Stroke(width = 3.2f))

            points.forEachIndexed { idx, pt ->
                val cx = pt.x * w
                val cy = h - pt.y * h
                drawCircle(
                    color = if (idx == draggingIndex) AmberPrimary else Color.Black,
                    radius = 7.dp.toPx(),
                    center = Offset(cx, cy),
                )
                drawCircle(
                    color = strokeColor,
                    radius = 5.dp.toPx(),
                    center = Offset(cx, cy),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }
    }
}

@Composable
fun ColorWheelControl(
    title: String,
    value: ColorWheelValue,
    onChange: (ColorWheelValue) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val currentValue by rememberUpdatedState(value)
    val currentOnChange by rememberUpdatedState(onChange)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .size(86.dp)
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        if (size.width <= 0 || size.height <= 0) return@detectDragGestures
                        val cx = size.width * 0.5f
                        val cy = size.height * 0.5f
                        val maxR = (min(cx, cy) - 6f).coerceAtLeast(1f)
                        val dx = change.position.x - cx
                        val dy = change.position.y - cy
                        val dist = hypot(dx, dy).coerceAtMost(maxR)
                        val angle = ((Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()) + 360f) % 360f
                        currentOnChange(
                            currentValue.copy(
                                hueDeg = angle,
                                saturation = (dist / maxR).coerceIn(0f, 1f),
                            ),
                        )
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnChange(ColorWheelValue())
                    })
                },
        ) {
            val radius = min(size.width, size.height) * 0.5f - 4f
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            drawCircle(
                brush = Brush.sweepGradient(
                    colors = listOf(
                        Color(0xFFEF4444),
                        Color(0xFFEAB308),
                        Color(0xFF22C55E),
                        Color(0xFF06B6D4),
                        Color(0xFF3B82F6),
                        Color(0xFFA855F7),
                        Color(0xFFEF4444),
                    ),
                    center = center,
                ),
                radius = radius,
                center = center,
                alpha = 0.65f,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF202026), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
            // Subtle center neutral crosshair
            drawLine(
                color = Color.White.copy(alpha = 0.16f),
                start = Offset(center.x - 8f, center.y),
                end = Offset(center.x + 8f, center.y),
                strokeWidth = 1f,
            )
            drawLine(
                color = Color.White.copy(alpha = 0.16f),
                start = Offset(center.x, center.y - 8f),
                end = Offset(center.x, center.y + 8f),
                strokeWidth = 1f,
            )
            drawCircle(
                color = ZincBorder,
                radius = radius,
                center = center,
                style = Stroke(width = 1.5.dp.toPx()),
            )
            val rad = value.hueDeg * (PI / 180.0)
            val px = center.x + (cos(rad) * radius * value.saturation).toFloat()
            val py = center.y + (sin(rad) * radius * value.saturation).toFloat()
            drawCircle(Color.White, radius = 5.5.dp.toPx(), center = Offset(px, py))
            drawCircle(Color.Black, radius = 3.5.dp.toPx(), center = Offset(px, py))
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (value.saturation > 0.02f) "${value.hueDeg.toInt()}° • ${(value.saturation * 100).toInt()}%" else "Neutral",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = if (value.saturation > 0.02f) AmberPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
