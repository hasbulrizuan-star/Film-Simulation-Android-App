package com.example.editor.auto

import android.graphics.Bitmap
import com.example.data.EditParams
import com.example.editor.masking.MaskEngine
import com.example.editor.pipeline.LinearMath
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Intelligent On-Device Face- & Skin-Aware Auto Edit Engine (Bright, "Pop", Natural Skin).
 *
 * Key architecture:
 * - Exposure-invariant skin classification (core, shadow, and warm-tinted highlight skin).
 * - 20x20 spatial face-cluster finder with halo expansion and white-wall false-positive
 *   rejection (opposite-side enclosure check).
 * - Detects normal, underexposed, overblown, and split-lit faces.
 * - ITA° (Individual Typology Angle) skin-tone brightness targets tuned for luminous portraits:
 *     fair ~0.68 sRGB (ceiling 0.68 linear p90)
 *     medium ~0.62 sRGB (ceiling 0.62 linear p90)
 *     deep ~0.54 sRGB (ceiling 0.56 linear p90)
 * - Scene- & object-aware metering (foliage, warm scene, vivid color, blue sky, high-key/snow,
 *   night, backlit).
 * - Dark-object anchoring on a 20x20 grid (hair, black jackets, tires, crevices) pulling hazy
 *   shadows down to rich black without crushing deep skin tones.
 */
object AutoEditEngine {

    enum class FaceExposureState(val label: String) {
        NONE("No face"),
        NORMAL("Balanced face"),
        UNDEREXPOSED("Underexposed face"),
        OVERBLOWN("Overblown face"),
        SPLIT_LIT("Split-lit face"),
    }

    enum class SceneType(val label: String) {
        PORTRAIT("Portrait"),
        FOLIAGE("Foliage"),
        BLUE_SKY("Blue Sky"),
        WARM_SCENE("Warm Scene"),
        VIVID("Vivid Color"),
        HIGH_KEY("High-Key / Snow"),
        NIGHT("Night / Low-Light"),
        BACKLIT("Backlit"),
        GENERAL("Balanced Scene"),
    }

    enum class SkinToneBand(val label: String, val targetSrgb: Float, val highlightCeilingLinearP90: Float) {
        FAIR("Fair", 0.68f, 0.68f),
        MEDIUM("Medium", 0.62f, 0.62f),
        DEEP("Deep", 0.54f, 0.56f),
    }

    data class AutoEditResult(
        val exposure: Float,
        val contrast: Float,
        val highlights: Float,
        val shadows: Float,
        val whites: Float,
        val blacks: Float,
        val clarity: Float,
        val vibrance: Float,
        val saturation: Float,
        val dehaze: Float,
        val faceDetected: Boolean,
        val faceState: FaceExposureState,
        val skinToneBand: SkinToneBand?,
        val sceneType: SceneType,
        val darkAnchorFound: Boolean,
        val projectedSkinSrgb: Float?,
        val diagnosis: String,
    ) {
        fun applyTo(base: EditParams): EditParams = base.copy(
            exposure = exposure,
            contrast = contrast,
            highlights = highlights,
            shadows = shadows,
            whites = whites,
            blacks = blacks,
            clarity = clarity,
            vibrance = vibrance,
            saturation = saturation,
            dehaze = dehaze,
        )
    }

    fun analyzeBitmap(bitmap: Bitmap): AutoEditResult {
        val sampleMax = 160
        val scale = min(1f, sampleMax.toFloat() / max(bitmap.width, bitmap.height))
        val w = (bitmap.width * scale).toInt().coerceAtLeast(20)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(20)
        val scaled = if (scale < 0.99f) Bitmap.createScaledBitmap(bitmap, w, h, true) else bitmap
        val px = IntArray(w * h)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        val linear = FloatArray(w * h * 3)
        for (i in px.indices) {
            val c = px[i]
            linear[i * 3] = LinearMath.SRGB_TO_LINEAR_LUT[(c shr 16) and 0xFF]
            linear[i * 3 + 1] = LinearMath.SRGB_TO_LINEAR_LUT[(c shr 8) and 0xFF]
            linear[i * 3 + 2] = LinearMath.SRGB_TO_LINEAR_LUT[c and 0xFF]
        }
        return analyzeLinear(linear, w, h)
    }

    fun analyzeLinear(linearRgb: FloatArray, width: Int, height: Int): AutoEditResult {
        val n = width * height
        val lumas = FloatArray(n)
        val skinWeights = FloatArray(n)

        var greenFoliageCount = 0
        var blueSkyCount = 0
        var warmCount = 0
        var vividCount = 0
        var borderLumaSum = 0f
        var borderCount = 0

        for (y in 0 until height) {
            val isBorder = y < height * 0.16f || y > height * 0.84f
            for (x in 0 until width) {
                val i = y * width + x
                val r = linearRgb[i * 3].coerceAtLeast(0f)
                val g = linearRgb[i * 3 + 1].coerceAtLeast(0f)
                val b = linearRgb[i * 3 + 2].coerceAtLeast(0f)
                val l = LinearMath.luminance(r, g, b)
                lumas[i] = l
                skinWeights[i] = MaskEngine.classifySkinExposureInvariant(r, g, b)

                if (isBorder || x < width * 0.12f || x > width * 0.88f) {
                    borderLumaSum += l
                    borderCount++
                }

                val sr = LinearMath.linearToSrgb(r)
                val sg = LinearMath.linearToSrgb(g)
                val sb = LinearMath.linearToSrgb(b)
                val hsl = LinearMath.rgbToHsl(sr, sg, sb)
                if (hsl[1] > 0.20f) {
                    if (hsl[0] in 75f..165f) greenFoliageCount++
                    if (hsl[0] in 185f..250f && y < height * 0.55f) blueSkyCount++
                    if (hsl[0] in 15f..55f) warmCount++
                    if (hsl[1] > 0.58f) vividCount++
                }
            }
        }

        val sortedLumas = lumas.copyOf().also { it.sort() }
        val p02 = sortedLumas[(n * 0.02f).toInt().coerceIn(0, n - 1)]
        val p15 = sortedLumas[(n * 0.15f).toInt().coerceIn(0, n - 1)]
        val p50 = sortedLumas[(n * 0.50f).toInt().coerceIn(0, n - 1)]
        val p85 = sortedLumas[(n * 0.85f).toInt().coerceIn(0, n - 1)]
        val p98 = sortedLumas[(n * 0.98f).toInt().coerceIn(0, n - 1)]
        val borderMean = if (borderCount > 0) borderLumaSum / borderCount else p50

        // 20x20 spatial grid for face-cluster finding AND dark-object anchoring
        val grid = 20
        val skinDensity = Array(grid) { FloatArray(grid) }
        val cellLuma = Array(grid) { FloatArray(grid) }
        val cellChroma = Array(grid) { FloatArray(grid) }
        val cellCount = Array(grid) { IntArray(grid) }

        for (y in 0 until height) {
            val gy = (y * grid / height).coerceIn(0, grid - 1)
            for (x in 0 until width) {
                val gx = (x * grid / width).coerceIn(0, grid - 1)
                val i = y * width + x
                val r = linearRgb[i * 3]
                val g = linearRgb[i * 3 + 1]
                val b = linearRgb[i * 3 + 2]
                val cMax = max(r, max(g, b))
                val cMin = min(r, min(g, b))
                val chroma = if (cMax > 1e-4f) (cMax - cMin) / cMax else 0f

                skinDensity[gy][gx] += skinWeights[i]
                cellLuma[gy][gx] += lumas[i]
                cellChroma[gy][gx] += chroma
                cellCount[gy][gx]++
            }
        }

        for (gy in 0 until grid) {
            for (gx in 0 until grid) {
                val c = max(cellCount[gy][gx], 1)
                skinDensity[gy][gx] /= c
                cellLuma[gy][gx] /= c
                cellChroma[gy][gx] /= c
            }
        }

        // Find strongest skin cell clusters & reject white-wall false positives via opposite-side enclosure check
        val faceMask = Array(grid) { BooleanArray(grid) }
        var faceCellCount = 0
        for (gy in 1 until grid - 1) {
            for (gx in 1 until grid - 1) {
                if (skinDensity[gy][gx] < 0.32f) continue
                val l = cellLuma[gy][gx]
                // Opposite-side bright-neutral enclosure check rejects beige/warm white walls
                val isHighNeutral = l > 0.72f && cellChroma[gy][gx] < 0.16f
                val leftWall = cellLuma[gy][gx - 1] > 0.65f && skinDensity[gy][gx - 1] < 0.15f
                val rightWall = cellLuma[gy][gx + 1] > 0.65f && skinDensity[gy][gx + 1] < 0.15f
                val topWall = cellLuma[gy - 1][gx] > 0.65f && skinDensity[gy - 1][gx] < 0.15f
                val bottomWall = cellLuma[gy + 1][gx] > 0.65f && skinDensity[gy + 1][gx] < 0.15f
                val enclosedByWall = isHighNeutral && ((leftWall && rightWall) || (topWall && bottomWall))
                if (!enclosedByWall) {
                    faceMask[gy][gx] = true
                    faceCellCount++
                }
            }
        }

        // Halo expansion: include immediate neighbors with partial skin density
        val expandedFace = Array(grid) { BooleanArray(grid) }
        for (gy in 0 until grid) {
            for (gx in 0 until grid) {
                if (faceMask[gy][gx]) {
                    expandedFace[gy][gx] = true
                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            val ny = (gy + dy).coerceIn(0, grid - 1)
                            val nx = (gx + dx).coerceIn(0, grid - 1)
                            if (skinDensity[ny][nx] > 0.14f) expandedFace[ny][nx] = true
                        }
                    }
                }
            }
        }

        // Gather face skin statistics
        val faceLumas = ArrayList<Float>()
        var faceRSum = 0f; var faceGSum = 0f; var faceBSum = 0f
        if (faceCellCount >= 2) {
            for (y in 0 until height) {
                val gy = (y * grid / height).coerceIn(0, grid - 1)
                for (x in 0 until width) {
                    val gx = (x * grid / width).coerceIn(0, grid - 1)
                    val i = y * width + x
                    if (expandedFace[gy][gx] && skinWeights[i] > 0.25f) {
                        faceLumas.add(lumas[i])
                        faceRSum += linearRgb[i * 3]
                        faceGSum += linearRgb[i * 3 + 1]
                        faceBSum += linearRgb[i * 3 + 2]
                    }
                }
            }
        }

        val faceDetected = faceLumas.size >= max(18, (n * 0.008f).toInt())
        var exposureEv = 0f
        var highlights = 0f
        var shadows = 0f
        var whites = 0f
        var blacks = 0f
        var contrast = 12f
        var clarity = 10f
        var vibrance = 14f
        var saturation = 0f
        var dehaze = 4f

        var faceState = FaceExposureState.NONE
        var skinToneBand: SkinToneBand? = null
        var projectedSkinSrgb: Float? = null

        val sceneType = when {
            faceDetected -> SceneType.PORTRAIT
            p50 < 0.08f && p85 < 0.35f -> SceneType.NIGHT
            p50 > 0.56f && p85 > 0.80f -> SceneType.HIGH_KEY
            borderMean > p50 * 1.9f && p50 < 0.22f -> SceneType.BACKLIT
            greenFoliageCount > n * 0.22f -> SceneType.FOLIAGE
            blueSkyCount > n * 0.18f -> SceneType.BLUE_SKY
            vividCount > n * 0.20f -> SceneType.VIVID
            warmCount > n * 0.28f -> SceneType.WARM_SCENE
            else -> SceneType.GENERAL
        }

        if (faceDetected) {
            faceLumas.sort()
            val fn = faceLumas.size
            val fP15 = faceLumas[(fn * 0.15f).toInt().coerceIn(0, fn - 1)]
            val fP50 = faceLumas[(fn * 0.50f).toInt().coerceIn(0, fn - 1)]
            val fP90 = faceLumas[(fn * 0.90f).toInt().coerceIn(0, fn - 1)]

            // Approximate ITA° from relative skin luminance vs yellowness proxy
            val meanR = faceRSum / fn
            val meanG = faceGSum / fn
            val meanB = faceBSum / fn
            val skinSrgbL = LinearMath.linearToSrgb(fP50)
            val lStar = skinSrgbL * 100f
            val bStarProxy = ((meanR * 0.5f + meanG * 0.5f - meanB) * 65f).coerceAtLeast(4f)
            val itaDeg = Math.toDegrees(atan(((lStar - 50f) / bStarProxy).toDouble())).toFloat()

            skinToneBand = when {
                itaDeg >= 30f || fP50 >= 0.32f -> SkinToneBand.FAIR
                itaDeg >= 0f || fP50 >= 0.17f -> SkinToneBand.MEDIUM
                else -> SkinToneBand.DEEP
            }

            faceState = when {
                fP90 > fP15 * 4.0f && fP15 < 0.12f -> FaceExposureState.SPLIT_LIT
                fP50 < skinToneBand.targetSrgb.pow(2.2f) * 0.48f -> FaceExposureState.UNDEREXPOSED
                fP90 > skinToneBand.highlightCeilingLinearP90 * 1.25f -> FaceExposureState.OVERBLOWN
                else -> FaceExposureState.NORMAL
            }

            // Compute exposure EV targeting bright, luminous natural skin tone
            val targetLinear = LinearMath.srgbToLinear(skinToneBand.targetSrgb)
            val rawEv = log2((targetLinear / max(fP50, 0.015f)).coerceIn(0.20f, 5.5f))
            exposureEv = rawEv.coerceIn(-1.65f, 1.95f)

            // Enforce safe highlight ceiling backed by monotonic highlight recovery
            val projectedP90 = fP90 * 2.0f.pow(exposureEv)
            if (projectedP90 > skinToneBand.highlightCeilingLinearP90) {
                val excess = (projectedP90 - skinToneBand.highlightCeilingLinearP90) / skinToneBand.highlightCeilingLinearP90
                highlights = -(excess * 95f).coerceIn(18f, 82f)
                // If severely blown, trim EV slightly as well
                if (projectedP90 > skinToneBand.highlightCeilingLinearP90 * 1.35f) {
                    exposureEv = (exposureEv - 0.30f).coerceIn(-1.85f, 1.85f)
                }
            } else {
                highlights = -18f
            }

            // Open shadows gently on split-lit or backlit faces
            shadows = when (faceState) {
                FaceExposureState.SPLIT_LIT -> 44f
                FaceExposureState.UNDEREXPOSED -> 34f
                else -> 22f
            }

            // Natural luminous skin: crisp pop without over-saturating orange/red skin
            contrast = 14f
            clarity = 8f
            vibrance = 12f
            saturation = 0f
            whites = if (p98 * 2f.pow(exposureEv) < 0.85f) 18f else 6f
            dehaze = 5f

            val projMidLinear = LinearMath.applyZoneTone(
                lIn = fP50 * 2.0f.pow(exposureEv),
                blacksNorm = blacks / 100f,
                shadowsNorm = shadows / 100f,
                highlightsNorm = highlights / 100f,
                whitesNorm = whites / 100f,
            )
            projectedSkinSrgb = LinearMath.linearToSrgb(projMidLinear)
        } else {
            // Scene- & object-aware metering
            val targetMidLinear = when (sceneType) {
                SceneType.NIGHT -> 0.14f
                SceneType.HIGH_KEY -> 0.42f
                SceneType.BACKLIT -> 0.24f
                SceneType.BLUE_SKY -> 0.22f
                else -> 0.22f
            }
            val rawEv = log2((targetMidLinear / max(p50, 0.015f)).coerceIn(0.25f, 4.0f))
            exposureEv = rawEv.coerceIn(-1.45f, 1.75f)

            val projP98 = p98 * 2f.pow(exposureEv)
            highlights = when {
                projP98 > 1.15f -> -62f
                projP98 > 0.90f -> -38f
                else -> -12f
            }
            shadows = when (sceneType) {
                SceneType.BACKLIT -> 52f
                SceneType.NIGHT -> 36f
                else -> if (p15 < 0.04f) 32f else 18f
            }
            whites = if (projP98 < 0.82f) 24f else 10f
            contrast = when (sceneType) {
                SceneType.HIGH_KEY -> 10f
                SceneType.NIGHT -> 16f
                else -> 18f
            }
            clarity = when (sceneType) {
                SceneType.FOLIAGE, SceneType.BLUE_SKY -> 18f
                else -> 14f
            }
            vibrance = when (sceneType) {
                SceneType.VIVID -> 8f
                SceneType.FOLIAGE, SceneType.BLUE_SKY -> 24f
                else -> 18f
            }
            dehaze = when (sceneType) {
                SceneType.BLUE_SKY, SceneType.FOLIAGE -> 14f
                SceneType.NIGHT -> 8f
                else -> 8f
            }
        }

        // Dark-object anchoring (hair, black jackets, tires, crevices) on 20x20 grid
        // Pulls hazy shadows down to rich black without crushing deep skin tones
        var lowestDarkCluster = Float.MAX_VALUE
        var darkAnchorFound = false
        for (gy in 0 until grid) {
            for (gx in 0 until grid) {
                if (expandedFace[gy][gx] || skinDensity[gy][gx] > 0.16f) continue
                val l = cellLuma[gy][gx]
                val chroma = cellChroma[gy][gx]
                if (chroma < 0.24f && l < 0.16f && l < lowestDarkCluster) {
                    lowestDarkCluster = l
                    darkAnchorFound = true
                }
            }
        }

        if (darkAnchorFound) {
            val projDark = LinearMath.evalZoneShadow(
                l = lowestDarkCluster * 2f.pow(exposureEv),
                shadowsNorm = shadows / 100f,
            )
            val protectDeepSkin = skinToneBand == SkinToneBand.DEEP
            blacks = when {
                projDark > 0.055f -> if (protectDeepSkin) -14f else -34f
                projDark > 0.032f -> if (protectDeepSkin) -8f else -22f
                projDark > 0.018f -> if (protectDeepSkin) -4f else -12f
                else -> 0f
            }
        } else {
            blacks = if (p02 * 2f.pow(exposureEv) > 0.035f) -16f else -4f
        }

        val roundedEv = (exposureEv * 20f).toInt() / 20f
        val diagnosis = buildString {
            if (faceDetected && skinToneBand != null) {
                append("${faceState.label} (${skinToneBand.label} skin)")
                if (darkAnchorFound) append(" • Dark anchored")
                append(" • ${if (roundedEv >= 0) "+" else ""}${"%.2f".format(roundedEv)} EV")
            } else {
                append("${sceneType.label}")
                if (darkAnchorFound) append(" • Rich black anchor")
                append(" • ${if (roundedEv >= 0) "+" else ""}${"%.2f".format(roundedEv)} EV")
            }
        }

        return AutoEditResult(
            exposure = roundedEv,
            contrast = contrast,
            highlights = highlights,
            shadows = shadows,
            whites = whites,
            blacks = blacks,
            clarity = clarity,
            vibrance = vibrance,
            saturation = saturation,
            dehaze = dehaze,
            faceDetected = faceDetected,
            faceState = faceState,
            skinToneBand = skinToneBand,
            sceneType = sceneType,
            darkAnchorFound = darkAnchorFound,
            projectedSkinSrgb = projectedSkinSrgb,
            diagnosis = diagnosis,
        )
    }
}
