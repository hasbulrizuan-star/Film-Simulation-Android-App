package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.ColorWheelValue
import com.example.data.CurvePoint
import com.example.editor.pipeline.LinearEditProcessor
import com.example.editor.pipeline.LinearMath
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.SignalBlue
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.SignalRed
import com.example.ui.theme.ZincBorder
import com.example.ui.theme.ZincSurfaceElevated
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

@Composable
fun DarkroomSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueFormat: (Float) -> String = { if (it > 0.05f) "+${it.toInt()}" else "${it.toInt()}" },
    onReset: (() -> Unit)? = null,
    accentColor: Color = AmberPrimary,
    testTag: String = "slider_${label.lowercase().replace(" ", "_")}",
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = if (onReset != null) {
                    Modifier.pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { onReset() })
                    }
                } else Modifier,
            )
            Text(
                text = valueFormat(value),
                style = MaterialTheme.typography.labelMedium,
                color = if (kotlin.math.abs(value - (range.start + range.endInclusive) * 0.5f) > 0.02f && range.start < 0f) {
                    accentColor
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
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

@Composable
fun LiveRgbHistogram(
    data: LinearEditProcessor.HistogramData,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xB309090B))
            .border(1.dp, ZincBorder, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            fun drawChannel(bins: FloatArray, color: Color, strokeOnly: Boolean = false) {
                val path = Path()
                path.moveTo(0f, h)
                bins.forEachIndexed { idx, v ->
                    val x = (idx / (bins.size - 1f)) * w
                    val y = h - (v.coerceIn(0f, 1f) * h * 0.92f)
                    path.lineTo(x, y)
                }
                path.lineTo(w, h)
                path.close()
                if (strokeOnly) {
                    drawPath(path, color = color, style = Stroke(width = 1.4f))
                } else {
                    drawPath(path, color = color.copy(alpha = 0.24f))
                }
            }
            drawChannel(data.r, SignalRed)
            drawChannel(data.g, SignalGreen)
            drawChannel(data.b, SignalBlue)
            drawChannel(data.luma, Color.White.copy(alpha = 0.7f), strokeOnly = true)
        }
        // Clip indicators
        if (data.shadowClipPct > 0.5f) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .size(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(SignalBlue),
            )
        }
        if (data.highlightClipPct > 0.5f) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(SignalRed),
            )
        }
    }
}

@Composable
fun ToneCurveEditor(
    points: List<CurvePoint>,
    strokeColor: Color,
    onPointsChanged: (List<CurvePoint>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draggingIndex by remember { mutableIntStateOf(-1) }
    val currentPoints by androidx.compose.runtime.rememberUpdatedState(points)
    val currentOnChange by androidx.compose.runtime.rememberUpdatedState(onPointsChanged)
    val lut = remember(points) { LinearMath.buildCurveLut(points, 64) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(148.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(ZincSurfaceElevated)
            .border(1.dp, ZincBorder, RoundedCornerShape(10.dp))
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
    val currentValue by androidx.compose.runtime.rememberUpdatedState(value)
    val currentOnChange by androidx.compose.runtime.rememberUpdatedState(onChange)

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
                    detectTapGestures(onDoubleTap = { currentOnChange(ColorWheelValue()) })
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
            text = "${(value.saturation * 100).toInt()}%",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = if (value.saturation > 0.02f) AmberPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
