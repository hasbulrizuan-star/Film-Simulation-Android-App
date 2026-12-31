package com.example.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.WbAuto
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.AspectPreset
import com.example.data.CropSettings
import com.example.data.EditParams
import com.example.data.FilmSimProfile
import com.example.data.HslAdjustment
import com.example.data.HslBand
import com.example.data.ToneCurves
import com.example.editor.pipeline.NativeBridge
import com.example.ui.components.ColorWheelControl
import com.example.ui.components.DarkroomSlider
import com.example.ui.components.ToneCurveEditor
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberOnContainer
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.FilmTeal
import com.example.ui.theme.SignalBlue
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.SignalRed
import com.example.ui.theme.ZincBorder
import com.example.ui.theme.ZincSurfaceElevated
import com.example.ui.theme.ZincSurfaceHigh

@Composable
fun FilmSimPanel(
    params: EditParams,
    onUpdate: (Boolean, (EditParams) -> EditParams) -> Unit,
    onPickLut: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(FilmSimProfile.entries) { profile ->
                val selected = profile == params.filmSim
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) AmberContainer else ZincSurfaceElevated)
                        .border(1.dp, if (selected) AmberPrimary else ZincBorder, RoundedCornerShape(10.dp))
                        .clickable {
                            onUpdate(true) {
                                it.copy(filmSim = profile)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("filmsim_${profile.name.lowercase()}"),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = profile.badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) AmberPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = profile.shortName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) AmberOnContainer else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        if (params.filmSim != FilmSimProfile.NATURAL) {
            DarkroomSlider(
                label = "${params.filmSim.displayName} Strength",
                value = params.filmSimStrength,
                range = 0f..100f,
                valueFormat = { "${it.toInt()}%" },
                onValueChange = { v -> onUpdate(false) { it.copy(filmSimStrength = v) } },
                onReset = { onUpdate(true) { it.copy(filmSimStrength = 100f) } },
            )
        }

        OutlinedButton(
            onClick = onPickLut,
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("import_cube_lut_button"),
        ) {
            Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = params.customLutName?.let { "LUT: $it (.cube)" } ?: "Import Custom .cube 3D LUT",
                style = MaterialTheme.typography.labelLarge,
            )
        }
        if (params.customLutName != null) {
            DarkroomSlider(
                label = "3D LUT Strength",
                value = params.customLutStrength,
                range = 0f..100f,
                valueFormat = { "${it.toInt()}%" },
                onValueChange = { v -> onUpdate(false) { it.copy(customLutStrength = v) } },
                onReset = { onUpdate(true) { it.copy(customLutStrength = 100f) } },
            )
            OutlinedButton(
                onClick = { onUpdate(true) { it.copy(customLutName = null, customLutPath = null, customLutStrength = 100f) } },
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("clear_lut_button"),
            ) {
                Text("Remove Custom LUT", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
fun LightTonePanel(
    params: EditParams,
    onUpdate: (Boolean, (EditParams) -> EditParams) -> Unit,
    histogramLuma: FloatArray? = null,
) {
    var curveChannel by remember { mutableStateOf("Master") }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DarkroomSlider(
            label = "Exposure (EV)",
            value = params.exposure,
            range = -4f..4f,
            valueFormat = { "${if (it >= 0f) "+" else ""}${"%.2f".format(it)}" },
            onValueChange = { v -> onUpdate(false) { it.copy(exposure = v) } },
            onReset = { onUpdate(true) { it.copy(exposure = 0f) } },
        )
        DarkroomSlider(
            label = "Contrast",
            value = params.contrast,
            range = -100f..100f,
            onValueChange = { v -> onUpdate(false) { it.copy(contrast = v) } },
            onReset = { onUpdate(true) { it.copy(contrast = 0f) } },
        )
        DarkroomSlider(
            label = "Highlights (>0.36 lin)",
            value = params.highlights,
            range = -100f..100f,
            onValueChange = { v -> onUpdate(false) { it.copy(highlights = v) } },
            onReset = { onUpdate(true) { it.copy(highlights = 0f) } },
        )
        DarkroomSlider(
            label = "Shadows (0–0.19 lin)",
            value = params.shadows,
            range = -100f..100f,
            onValueChange = { v -> onUpdate(false) { it.copy(shadows = v) } },
            onReset = { onUpdate(true) { it.copy(shadows = 0f) } },
        )
        DarkroomSlider(
            label = "Whites (>0.52 lin)",
            value = params.whites,
            range = -100f..100f,
            onValueChange = { v -> onUpdate(false) { it.copy(whites = v) } },
            onReset = { onUpdate(true) { it.copy(whites = 0f) } },
        )
        DarkroomSlider(
            label = "Blacks (0–0.08 lin)",
            value = params.blacks,
            range = -100f..100f,
            onValueChange = { v -> onUpdate(false) { it.copy(blacks = v) } },
            onReset = { onUpdate(true) { it.copy(blacks = 0f) } },
        )

        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Monotonic Tone Curve", style = MaterialTheme.typography.titleSmall)
            Text(
                "Reset",
                style = MaterialTheme.typography.labelSmall,
                color = AmberPrimary,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable { onUpdate(true) { it.copy(toneCurves = ToneCurves()) } }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Master", "Red", "Green", "Blue").forEach { ch ->
                FilterChip(
                    selected = curveChannel == ch,
                    onClick = { curveChannel = ch },
                    label = { Text(ch, style = MaterialTheme.typography.labelSmall) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AmberContainer,
                        selectedLabelColor = AmberPrimary,
                    ),
                )
            }
        }
        val (pts, col) = when (curveChannel) {
            "Red" -> params.toneCurves.red to SignalRed
            "Green" -> params.toneCurves.green to SignalGreen
            "Blue" -> params.toneCurves.blue to SignalBlue
            else -> params.toneCurves.master to Color.White
        }
        ToneCurveEditor(
            points = pts,
            strokeColor = col,
            histogramLuma = histogramLuma,
            onPointsChanged = { updated ->
                onUpdate(false) { p ->
                    val tc = when (curveChannel) {
                        "Red" -> p.toneCurves.copy(red = updated)
                        "Green" -> p.toneCurves.copy(green = updated)
                        "Blue" -> p.toneCurves.copy(blue = updated)
                        else -> p.toneCurves.copy(master = updated)
                    }
                    p.copy(toneCurves = tc)
                }
            },
        )
        Text(
            text = "Tap to add point (max 7) • Double-tap point to remove",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun ColorAndHslPanel(
    params: EditParams,
    onUpdate: (Boolean, (EditParams) -> EditParams) -> Unit,
    onAutoWb: () -> Unit,
    wbDiagnosis: String?,
) {
    var selectedBand by remember { mutableStateOf(HslBand.ORANGE) }
    val bandAdj = params.hsl[selectedBand] ?: HslAdjustment()

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("White Balance", style = MaterialTheme.typography.titleSmall)
                if (wbDiagnosis != null) {
                    Text(wbDiagnosis, style = MaterialTheme.typography.labelSmall, color = AmberPrimary)
                }
            }
            OutlinedButton(
                onClick = onAutoWb,
                modifier = Modifier.height(48.dp).testTag("panel_auto_wb_button"),
            ) {
                Icon(Icons.Default.WbAuto, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Multi-Cue WB", style = MaterialTheme.typography.labelSmall)
            }
        }
        DarkroomSlider(
            label = "Warmth (±72 Auto cap)",
            value = params.warmth,
            range = -100f..100f,
            onValueChange = { v -> onUpdate(false) { it.copy(warmth = v) } },
            onReset = { onUpdate(true) { it.copy(warmth = 0f) } },
        )
        DarkroomSlider(
            label = "Tint (±52 Auto cap)",
            value = params.tint,
            range = -100f..100f,
            onValueChange = { v -> onUpdate(false) { it.copy(tint = v) } },
            onReset = { onUpdate(true) { it.copy(tint = 0f) } },
        )
        DarkroomSlider(
            label = "Vibrance (Skin-safe)",
            value = params.vibrance,
            range = -100f..100f,
            onValueChange = { v -> onUpdate(false) { it.copy(vibrance = v) } },
            onReset = { onUpdate(true) { it.copy(vibrance = 0f) } },
        )
        DarkroomSlider(
            label = "Saturation",
            value = params.saturation,
            range = -100f..100f,
            onValueChange = { v -> onUpdate(false) { it.copy(saturation = v) } },
            onReset = { onUpdate(true) { it.copy(saturation = 0f) } },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Black & White", style = MaterialTheme.typography.bodySmall)
            Switch(
                checked = params.blackAndWhite,
                onCheckedChange = { bw -> onUpdate(true) { it.copy(blackAndWhite = bw) } },
                colors = SwitchDefaults.colors(checkedThumbColor = AmberPrimary, checkedTrackColor = AmberContainer),
            )
        }

        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("8-Band HSL", style = MaterialTheme.typography.titleSmall)
            val bandIsModified = kotlin.math.abs(bandAdj.hue) > 0.5f ||
                kotlin.math.abs(bandAdj.saturation) > 0.5f ||
                kotlin.math.abs(bandAdj.luminance) > 0.5f
            if (bandIsModified) {
                Text(
                    "Reset ${selectedBand.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberPrimary,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable {
                            onUpdate(true) { p ->
                                val map = p.hsl.toMutableMap()
                                map[selectedBand] = HslAdjustment()
                                p.copy(hsl = map)
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(HslBand.entries) { band ->
                val sel = band == selectedBand
                val adj = params.hsl[band] ?: HslAdjustment()
                val edited = kotlin.math.abs(adj.hue) > 0.5f ||
                    kotlin.math.abs(adj.saturation) > 0.5f ||
                    kotlin.math.abs(adj.luminance) > 0.5f
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(band.colorHex))
                        .border(if (sel) 2.5.dp else 1.dp, if (sel) Color.White else ZincBorder, CircleShape)
                        .clickable { selectedBand = band },
                    contentAlignment = Alignment.Center,
                ) {
                    if (edited) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .border(1.dp, Color.Black, CircleShape),
                        )
                    }
                }
            }
        }
        DarkroomSlider(
            label = "${selectedBand.label} Hue",
            value = bandAdj.hue,
            range = -100f..100f,
            accentColor = Color(selectedBand.colorHex),
            onValueChange = { v ->
                onUpdate(false) { p ->
                    val map = p.hsl.toMutableMap()
                    map[selectedBand] = bandAdj.copy(hue = v)
                    p.copy(hsl = map)
                }
            },
            onReset = {
                onUpdate(true) { p ->
                    val map = p.hsl.toMutableMap()
                    map[selectedBand] = bandAdj.copy(hue = 0f)
                    p.copy(hsl = map)
                }
            },
        )
        DarkroomSlider(
            label = "${selectedBand.label} Saturation",
            value = bandAdj.saturation,
            range = -100f..100f,
            accentColor = Color(selectedBand.colorHex),
            onValueChange = { v ->
                onUpdate(false) { p ->
                    val map = p.hsl.toMutableMap()
                    map[selectedBand] = bandAdj.copy(saturation = v)
                    p.copy(hsl = map)
                }
            },
            onReset = {
                onUpdate(true) { p ->
                    val map = p.hsl.toMutableMap()
                    map[selectedBand] = bandAdj.copy(saturation = 0f)
                    p.copy(hsl = map)
                }
            },
        )
        DarkroomSlider(
            label = "${selectedBand.label} Luminance",
            value = bandAdj.luminance,
            range = -100f..100f,
            accentColor = Color(selectedBand.colorHex),
            onValueChange = { v ->
                onUpdate(false) { p ->
                    val map = p.hsl.toMutableMap()
                    map[selectedBand] = bandAdj.copy(luminance = v)
                    p.copy(hsl = map)
                }
            },
            onReset = {
                onUpdate(true) { p ->
                    val map = p.hsl.toMutableMap()
                    map[selectedBand] = bandAdj.copy(luminance = 0f)
                    p.copy(hsl = map)
                }
            },
        )

        Spacer(Modifier.height(6.dp))
        Text("Color Grading Wheels", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            ColorWheelControl(
                title = "Shadows",
                value = params.colorGrading.shadows,
                onChange = { w -> onUpdate(false) { it.copy(colorGrading = it.colorGrading.copy(shadows = w)) } },
            )
            ColorWheelControl(
                title = "Midtones",
                value = params.colorGrading.midtones,
                onChange = { w -> onUpdate(false) { it.copy(colorGrading = it.colorGrading.copy(midtones = w)) } },
            )
            ColorWheelControl(
                title = "Highlights",
                value = params.colorGrading.highlights,
                onChange = { w -> onUpdate(false) { it.copy(colorGrading = it.colorGrading.copy(highlights = w)) } },
            )
        }
        DarkroomSlider(
            label = "Grading Balance",
            value = params.colorGrading.balance,
            range = -100f..100f,
            onValueChange = { v -> onUpdate(false) { it.copy(colorGrading = it.colorGrading.copy(balance = v)) } },
            onReset = { onUpdate(true) { it.copy(colorGrading = it.colorGrading.copy(balance = 0f)) } },
        )
    }
}

@Composable
fun PureRawDetailPanel(
    params: EditParams,
    usedNative: Boolean,
    onUpdate: (Boolean, (EditParams) -> EditParams) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(ZincSurfaceElevated)
                .border(1.dp, FilmTeal.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Memory, contentDescription = null, tint = FilmTeal, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text("PureRAW Engine • ${if (usedNative) "C++ NDK Active" else NativeBridge.engineLabel()}", style = MaterialTheme.typography.titleSmall, color = FilmTeal)
                Text("Perceptual √luma NLM • Chroma outlier rejection • 2-scale DoG halo clamp", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DarkroomSlider(
            label = "Pure Denoise (Edge-Preserving NLM)",
            value = params.pureDenoise,
            range = 0f..100f,
            accentColor = FilmTeal,
            valueFormat = { "${it.toInt()}%" },
            onValueChange = { v -> onUpdate(false) { it.copy(pureDenoise = v) } },
            onReset = { onUpdate(true) { it.copy(pureDenoise = 0f) } },
        )
        DarkroomSlider(
            label = "Pure Detail (DoG + Overshoot Clamp)",
            value = params.pureDetail,
            range = 0f..100f,
            accentColor = FilmTeal,
            valueFormat = { "${it.toInt()}%" },
            onValueChange = { v -> onUpdate(false) { it.copy(pureDetail = v) } },
            onReset = { onUpdate(true) { it.copy(pureDetail = 0f) } },
        )
        Text("Classic Detail", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
        DarkroomSlider(
            label = "Sharpen",
            value = params.sharpen,
            range = 0f..100f,
            valueFormat = { "${it.toInt()}" },
            onValueChange = { v -> onUpdate(false) { it.copy(sharpen = v) } },
            onReset = { onUpdate(true) { it.copy(sharpen = 0f) } },
        )
        DarkroomSlider(
            label = "Noise Reduction",
            value = params.noiseReduction,
            range = 0f..100f,
            valueFormat = { "${it.toInt()}" },
            onValueChange = { v -> onUpdate(false) { it.copy(noiseReduction = v) } },
            onReset = { onUpdate(true) { it.copy(noiseReduction = 0f) } },
        )
        DarkroomSlider(
            label = "Color Noise Reduction",
            value = params.colorNoiseReduction,
            range = 0f..100f,
            valueFormat = { "${it.toInt()}" },
            onValueChange = { v -> onUpdate(false) { it.copy(colorNoiseReduction = v) } },
            onReset = { onUpdate(true) { it.copy(colorNoiseReduction = 0f) } },
        )
    }
}

@Composable
fun EffectsPanel(
    params: EditParams,
    onUpdate: (Boolean, (EditParams) -> EditParams) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DarkroomSlider(label = "Texture", value = params.texture, range = -100f..100f, onValueChange = { v -> onUpdate(false) { it.copy(texture = v) } }, onReset = { onUpdate(true) { it.copy(texture = 0f) } })
        DarkroomSlider(label = "Clarity", value = params.clarity, range = -100f..100f, onValueChange = { v -> onUpdate(false) { it.copy(clarity = v) } }, onReset = { onUpdate(true) { it.copy(clarity = 0f) } })
        DarkroomSlider(label = "Dehaze", value = params.dehaze, range = -100f..100f, onValueChange = { v -> onUpdate(false) { it.copy(dehaze = v) } }, onReset = { onUpdate(true) { it.copy(dehaze = 0f) } })
        DarkroomSlider(label = "Film Grain", value = params.filmGrain, range = 0f..100f, valueFormat = { "${it.toInt()}%" }, onValueChange = { v -> onUpdate(false) { it.copy(filmGrain = v) } }, onReset = { onUpdate(true) { it.copy(filmGrain = 0f) } })
        DarkroomSlider(label = "Halation", value = params.halation, range = 0f..100f, valueFormat = { "${it.toInt()}%" }, onValueChange = { v -> onUpdate(false) { it.copy(halation = v) } }, onReset = { onUpdate(true) { it.copy(halation = 0f) } })
        DarkroomSlider(label = "Bloom", value = params.bloom, range = 0f..100f, valueFormat = { "${it.toInt()}%" }, onValueChange = { v -> onUpdate(false) { it.copy(bloom = v) } }, onReset = { onUpdate(true) { it.copy(bloom = 0f) } })
        DarkroomSlider(label = "Edge Bokeh", value = params.bokeh, range = 0f..100f, valueFormat = { "${it.toInt()}%" }, onValueChange = { v -> onUpdate(false) { it.copy(bokeh = v) } }, onReset = { onUpdate(true) { it.copy(bokeh = 0f) } })
        DarkroomSlider(label = "Vignette Amount", value = params.vignetteAmount, range = -100f..100f, onValueChange = { v -> onUpdate(false) { it.copy(vignetteAmount = v) } }, onReset = { onUpdate(true) { it.copy(vignetteAmount = 0f) } })
        DarkroomSlider(label = "Vignette Midpoint", value = params.vignetteMidpoint, range = 0f..100f, neutralValue = 50f, valueFormat = { "${it.toInt()}%" }, onValueChange = { v -> onUpdate(false) { it.copy(vignetteMidpoint = v) } }, onReset = { onUpdate(true) { it.copy(vignetteMidpoint = 50f) } })
        DarkroomSlider(label = "Vignette Feather", value = params.vignetteFeather, range = 0f..100f, neutralValue = 50f, valueFormat = { "${it.toInt()}%" }, onValueChange = { v -> onUpdate(false) { it.copy(vignetteFeather = v) } }, onReset = { onUpdate(true) { it.copy(vignetteFeather = 50f) } })
    }
}

@Composable
fun OpticsPanel(
    params: EditParams,
    onUpdate: (Boolean, (EditParams) -> EditParams) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DarkroomSlider(label = "Lens Distortion", value = params.lensDistortion, range = -100f..100f, onValueChange = { v -> onUpdate(false) { it.copy(lensDistortion = v) } }, onReset = { onUpdate(true) { it.copy(lensDistortion = 0f) } })
        DarkroomSlider(label = "Chromatic Aberration", value = params.chromaticAberration, range = 0f..100f, valueFormat = { "${it.toInt()}%" }, onValueChange = { v -> onUpdate(false) { it.copy(chromaticAberration = v) } }, onReset = { onUpdate(true) { it.copy(chromaticAberration = 0f) } })
        Text(
            text = "Applies Brown-Conrady radial barrel/pincushion & lateral R/B fringe correction live in preview and full-resolution export.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun CropPanel(
    params: EditParams,
    onUpdate: (Boolean, (EditParams) -> EditParams) -> Unit,
) {
    val crop = params.crop
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(AspectPreset.entries) { preset ->
                FilterChip(
                    selected = crop.aspectPreset == preset,
                    onClick = { onUpdate(true) { it.copy(crop = it.crop.copy(aspectPreset = preset)) } },
                    label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AmberContainer,
                        selectedLabelColor = AmberPrimary,
                    ),
                )
            }
        }
        DarkroomSlider(
            label = "Straighten",
            value = crop.straightenDeg,
            range = -15f..15f,
            valueFormat = { "${"%.1f".format(it)}°" },
            onValueChange = { v -> onUpdate(false) { it.copy(crop = it.crop.copy(straightenDeg = v)) } },
            onReset = { onUpdate(true) { it.copy(crop = it.crop.copy(straightenDeg = 0f)) } },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onUpdate(true) { it.copy(crop = it.crop.copy(rotationDeg = (it.crop.rotationDeg + 90) % 360)) } },
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("${crop.rotationDeg}°", style = MaterialTheme.typography.labelLarge)
            }
            OutlinedButton(
                onClick = { onUpdate(true) { it.copy(crop = it.crop.copy(flipHorizontal = !it.crop.flipHorizontal)) } },
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Icon(Icons.Default.Flip, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Flip H", style = MaterialTheme.typography.labelLarge)
            }
            OutlinedButton(
                onClick = { onUpdate(true) { it.copy(crop = it.crop.copy(flipVertical = !it.crop.flipVertical)) } },
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Text("Flip V", style = MaterialTheme.typography.labelLarge)
            }
        }
        OutlinedButton(
            onClick = { onUpdate(true) { it.copy(crop = CropSettings()) } },
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("reset_crop_button"),
        ) {
            Text("Reset Crop & Straighten", style = MaterialTheme.typography.labelLarge)
        }
    }
}
