package com.example.editor.masking

import com.example.data.LocalMask
import com.example.data.MaskType
import com.example.editor.pipeline.LinearMath
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Offline on-device local masking engine (up to 8 masks).
 * Combines fast CV/heuristic semantic segmentation (person, face skin, body skin, hair,
 * clothes, sky/background) with parametric luminance/color ranges, linear/radial gradients,
 * and freehand brush strokes — with smooth feathering and inversion.
 */
object MaskEngine {

    fun buildMaskAlphaMap(
        linearRgb: FloatArray,
        width: Int,
        height: Int,
        mask: LocalMask,
    ): FloatArray {
        val n = width * height
        val alpha = FloatArray(n)
        val feather01 = (mask.feather / 100f).coerceIn(0.05f, 1f)
        val invW = 1f / max(width - 1, 1)
        val invH = 1f / max(height - 1, 1)

        when (mask.type) {
            MaskType.LINEAR_GRADIENT -> {
                val dx = mask.endX - mask.startX
                val dy = mask.endY - mask.startY
                val len2 = max(dx * dx + dy * dy, 1e-4f)
                val softness = 0.08f + feather01 * 0.85f
                for (y in 0 until height) {
                    val ny = y * invH
                    val row = y * width
                    for (x in 0 until width) {
                        val nx = x * invW
                        val proj = ((nx - mask.startX) * dx + (ny - mask.startY) * dy) / len2
                        val t = ((1f - proj) / softness + 0.5f).coerceIn(0f, 1f)
                        alpha[row + x] = smoothstep(t)
                    }
                }
            }

            MaskType.RADIAL_GRADIENT -> {
                val rx = max(mask.radiusX, 0.05f)
                val ry = max(mask.radiusY, 0.05f)
                val inner = (1f - feather01 * 0.88f).coerceIn(0.05f, 0.95f)
                for (y in 0 until height) {
                    val ny = y * invH
                    val row = y * width
                    for (x in 0 until width) {
                        val nx = x * invW
                        val d = hypot((nx - mask.startX) / rx, (ny - mask.startY) / ry)
                        val t = ((1f - d) / (1f - inner + 1e-4f)).coerceIn(0f, 1f)
                        alpha[row + x] = smoothstep(t)
                    }
                }
            }

            MaskType.LUMINANCE_RANGE -> {
                val lo = min(mask.rangeMin, mask.rangeMax)
                val hi = max(mask.rangeMin, mask.rangeMax)
                val soft = 0.04f + feather01 * 0.22f
                for (i in 0 until n) {
                    val l = LinearMath.linearToSrgb(
                        LinearMath.luminance(linearRgb[i * 3], linearRgb[i * 3 + 1], linearRgb[i * 3 + 2]),
                    )
                    val aLo = smoothstep(((l - (lo - soft)) / soft).coerceIn(0f, 1f))
                    val aHi = smoothstep((((hi + soft) - l) / soft).coerceIn(0f, 1f))
                    alpha[i] = aLo * aHi
                }
            }

            MaskType.COLOR_RANGE -> {
                val target = mask.targetHueDeg
                val halfWidth = max(mask.hueWidthDeg, 12f)
                val soft = 10f + feather01 * 38f
                for (i in 0 until n) {
                    val sr = LinearMath.linearToSrgb(linearRgb[i * 3])
                    val sg = LinearMath.linearToSrgb(linearRgb[i * 3 + 1])
                    val sb = LinearMath.linearToSrgb(linearRgb[i * 3 + 2])
                    val hsl = LinearMath.rgbToHsl(sr, sg, sb)
                    var dH = abs(hsl[0] - target)
                    if (dH > 180f) dH = 360f - dH
                    val hueMask = smoothstep(((halfWidth + soft - dH) / soft).coerceIn(0f, 1f))
                    val satGate = ((hsl[1] - 0.08f) / 0.16f).coerceIn(0f, 1f)
                    alpha[i] = hueMask * satGate
                }
            }

            MaskType.SKY -> {
                for (y in 0 until height) {
                    val ny = y * invH
                    val row = y * width
                    val verticalPrior = smoothstep(((0.68f - ny) / (0.35f + feather01 * 0.25f)).coerceIn(0f, 1f))
                    for (x in 0 until width) {
                        val i = row + x
                        val sr = LinearMath.linearToSrgb(linearRgb[i * 3])
                        val sg = LinearMath.linearToSrgb(linearRgb[i * 3 + 1])
                        val sb = LinearMath.linearToSrgb(linearRgb[i * 3 + 2])
                        val hsl = LinearMath.rgbToHsl(sr, sg, sb)
                        val isBlueCyan = hsl[0] in 175f..255f && hsl[1] > 0.12f
                        val isBrightSky = hsl[2] > 0.56f && hsl[1] < 0.38f
                        val score = when {
                            isBlueCyan -> 0.85f + 0.15f * hsl[2]
                            isBrightSky -> 0.65f + 0.30f * ((hsl[2] - 0.56f) / 0.44f)
                            else -> 0.0f
                        }
                        alpha[i] = (score * verticalPrior).coerceIn(0f, 1f)
                    }
                }
            }

            MaskType.FACE_SKIN, MaskType.BODY_SKIN -> {
                val isFaceOnly = mask.type == MaskType.FACE_SKIN
                for (y in 0 until height) {
                    val ny = y * invH
                    val row = y * width
                    val spatialPrior = if (isFaceOnly) {
                        smoothstep((0.68f - abs(ny - 0.34f) * 1.4f).coerceIn(0f, 1f))
                    } else {
                        1f
                    }
                    for (x in 0 until width) {
                        val nx = x * invW
                        val i = row + x
                        val r = linearRgb[i * 3]
                        val g = linearRgb[i * 3 + 1]
                        val b = linearRgb[i * 3 + 2]
                        val skinScore = classifySkinExposureInvariant(r, g, b)
                        val centerGate = if (isFaceOnly) {
                            smoothstep((1f - hypot((nx - 0.5f) * 1.8f, (ny - 0.34f) * 2.1f)).coerceIn(0f, 1f))
                        } else {
                            1f
                        }
                        alpha[i] = (skinScore * spatialPrior * centerGate).coerceIn(0f, 1f)
                    }
                }
            }

            MaskType.PERSON -> {
                // Soft foreground subject ellipsoid + skin cue boost
                for (y in 0 until height) {
                    val ny = y * invH
                    val row = y * width
                    for (x in 0 until width) {
                        val nx = x * invW
                        val i = row + x
                        val d = hypot((nx - 0.5f) / 0.36f, (ny - 0.58f) / 0.48f)
                        val bodyPrior = smoothstep(((1.12f - d) / (0.28f + feather01 * 0.32f)).coerceIn(0f, 1f))
                        val skin = classifySkinExposureInvariant(linearRgb[i * 3], linearRgb[i * 3 + 1], linearRgb[i * 3 + 2])
                        alpha[i] = max(bodyPrior * 0.85f, skin).coerceIn(0f, 1f)
                    }
                }
            }

            MaskType.HAIR -> {
                for (y in 0 until height) {
                    val ny = y * invH
                    val row = y * width
                    val headZone = smoothstep((1f - abs(ny - 0.28f) * 2.4f).coerceIn(0f, 1f))
                    for (x in 0 until width) {
                        val nx = x * invW
                        val i = row + x
                        val l = LinearMath.linearToSrgb(
                            LinearMath.luminance(linearRgb[i * 3], linearRgb[i * 3 + 1], linearRgb[i * 3 + 2]),
                        )
                        val xGate = smoothstep((1f - abs(nx - 0.5f) * 3.1f).coerceIn(0f, 1f))
                        val darkHair = smoothstep(((0.42f - l) / 0.24f).coerceIn(0f, 1f))
                        val skin = classifySkinExposureInvariant(linearRgb[i * 3], linearRgb[i * 3 + 1], linearRgb[i * 3 + 2])
                        alpha[i] = (darkHair * (1f - skin) * headZone * xGate).coerceIn(0f, 1f)
                    }
                }
            }

            MaskType.CLOTHES -> {
                for (y in 0 until height) {
                    val ny = y * invH
                    val row = y * width
                    val torsoZone = smoothstep(((ny - 0.40f) / 0.16f).coerceIn(0f, 1f))
                    for (x in 0 until width) {
                        val nx = x * invW
                        val i = row + x
                        val xGate = smoothstep((1f - abs(nx - 0.5f) * 2.4f).coerceIn(0f, 1f))
                        val skin = classifySkinExposureInvariant(linearRgb[i * 3], linearRgb[i * 3 + 1], linearRgb[i * 3 + 2])
                        alpha[i] = (torsoZone * xGate * (1f - skin)).coerceIn(0f, 1f)
                    }
                }
            }

            MaskType.BRUSH -> {
                for (stroke in mask.brushStrokes) {
                    val r = max(stroke.radius, 0.02f)
                    val soft = r * (0.25f + feather01 * 0.65f)
                    for ((px, py) in stroke.points) {
                        val x0 = ((px - r) * (width - 1)).toInt().coerceIn(0, width - 1)
                        val x1 = ((px + r) * (width - 1)).toInt().coerceIn(0, width - 1)
                        val y0 = ((py - r) * (height - 1)).toInt().coerceIn(0, height - 1)
                        val y1 = ((py + r) * (height - 1)).toInt().coerceIn(0, height - 1)
                        for (y in y0..y1) {
                            val ny = y * invH
                            val row = y * width
                            for (x in x0..x1) {
                                val nx = x * invW
                                val d = hypot(nx - px, ny - py)
                                if (d <= r) {
                                    val w = smoothstep(((r - d) / soft).coerceIn(0f, 1f))
                                    val cur = alpha[row + x]
                                    alpha[row + x] = if (stroke.erase) {
                                        (cur * (1f - w)).coerceIn(0f, 1f)
                                    } else {
                                        max(cur, w)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (mask.inverted) {
            for (i in 0 until n) alpha[i] = 1f - alpha[i]
        }
        return alpha
    }

    /**
     * Exposure-invariant skin classifier supporting core, shadow, and warm-tinted highlight skin.
     * Operates on chromaticity ratios so deep shadows and sunlit highlights stay accurately detected.
     */
    fun classifySkinExposureInvariant(r: Float, g: Float, b: Float): Float {
        if (!r.isFinite() || !g.isFinite() || !b.isFinite()) return 0f
        val sum = r + g + b
        if (sum < 0.008f) return 0f
        // Normalized chromaticity (invariant to exposure scaling!)
        val cr = r / sum
        val cg = g / sum
        val cb = b / sum

        // Core skin chromaticity locus (YCbCr + r-g warmth envelope)
        val rOverG = r / max(g, 1e-4f)
        val gOverB = g / max(b, 1e-4f)
        val core = cr in 0.36f..0.56f && cg in 0.27f..0.37f && cb in 0.14f..0.30f &&
            rOverG in 1.06f..1.85f && gOverB in 1.02f..1.90f

        // Shadow skin allows slightly cooler ambient bounce
        val shadow = sum < 0.28f && cr in 0.35f..0.55f && cg in 0.28f..0.38f &&
            rOverG in 1.03f..1.90f && cb < 0.33f

        // Warm-tinted highlight skin stays tolerant as highlights compress toward white
        // (Small emissive streetlamps in dark scenes are rejected contextually in AutoEditEngine.)
        val highlight = sum > 1.35f && r > g && g >= b * 0.96f &&
            cr in 0.34f..0.48f && cb in 0.22f..0.33f && (r / max(b, 1e-4f)) < 1.95f

        return when {
            core -> {
                val distCenter = hypot((cr - 0.43f) * 8f, (cg - 0.32f) * 10f)
                (1f - distCenter * 0.65f).coerceIn(0.45f, 1.0f)
            }
            shadow -> 0.62f
            highlight -> 0.55f
            else -> 0f
        }
    }

    private fun smoothstep(t: Float): Float = t * t * (3f - 2f * t)
}
