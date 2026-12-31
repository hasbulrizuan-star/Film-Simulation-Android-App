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
import kotlin.math.sqrt

/**
 * Closed-Loop Face- & Skin-Aware Auto Edit Engine (Bright, "Pop", Natural Skin).
 *
 * Key architecture:
 * - Exposure-invariant skin classification with emissive streetlamp/specular rejection.
 * - 20x20 spatial face-cluster finder with halo expansion, uniform beige-wall rejection
 *   (frame-coverage + border-touching low-variance check), and neutral enclosure check.
 * - Exposure-normalized true CIE D65 L*a*b* ITA° skin-tone classification (keeps Fair skin
 *   classified as Fair even at -2 EV while preserving rich Deep skin tones).
 * - Closed-loop tone solver: simulates LinearMath.applyZoneTone + applyContrast directly on
 *   scene/face quantiles via binary search so projected skin sRGB, highlight headroom, and
 *   dark-object black anchor hit exact targets without crushing shadows or blowing highlights.
 * - Scene-aware metering with Reinhard log-average luminance key for Night, High-Key/Snow,
 *   Backlit, Foliage, Blue Sky, Warm, and Vivid scenes.
 */
object AutoEditEngine {
    const val ANALYSIS_MAX_EDGE = 256

    /**
     * Fast O(dstW * dstH) linear-space subsampler for exposure and color analysis.
     * Returns the original buffer untouched when already <= maxEdge.
     * Uses a 2x2 neighborhood box average per output cell when stride >= 2 to prevent aliasing
     * without scanning millions of unused pixels.
     */
    internal fun downsampleForAnalysis(
        linearRgb: FloatArray,
        width: Int,
        height: Int,
        maxEdge: Int,
    ): Triple<Int, Int, FloatArray> {
        val maxDim = max(width, height)
        if (width <= 0 || height <= 0 || maxEdge <= 0 || maxDim <= maxEdge) {
            return Triple(width, height, linearRgb)
        }
        val scale = maxEdge.toFloat() / maxDim.toFloat()
        val dstW = (width * scale).toInt().coerceAtLeast(1)
        val dstH = (height * scale).toInt().coerceAtLeast(1)
        val out = FloatArray(dstW * dstH * 3)
        val stepX = width.toFloat() / dstW.toFloat()
        val stepY = height.toFloat() / dstH.toFloat()
        val useBox = stepX >= 2f && stepY >= 2f
        val halfDx = (stepX * 0.25f).toInt().coerceAtLeast(1)
        val halfDy = (stepY * 0.25f).toInt().coerceAtLeast(1)

        for (dy in 0 until dstH) {
            val cy = (((dy + 0.5f) * stepY).toInt()).coerceIn(0, height - 1)
            for (dx in 0 until dstW) {
                val cx = (((dx + 0.5f) * stepX).toInt()).coerceIn(0, width - 1)
                val outIdx = (dy * dstW + dx) * 3
                if (useBox) {
                    val y0 = (cy - halfDy).coerceIn(0, height - 1)
                    val y1 = (cy + halfDy).coerceIn(0, height - 1)
                    val x0 = (cx - halfDx).coerceIn(0, width - 1)
                    val x1 = (cx + halfDx).coerceIn(0, width - 1)
                    val i00 = (y0 * width + x0) * 3
                    val i01 = (y0 * width + x1) * 3
                    val i10 = (y1 * width + x0) * 3
                    val i11 = (y1 * width + x1) * 3
                    out[outIdx] = (linearRgb[i00] + linearRgb[i01] + linearRgb[i10] + linearRgb[i11]) * 0.25f
                    out[outIdx + 1] = (linearRgb[i00 + 1] + linearRgb[i01 + 1] + linearRgb[i10 + 1] + linearRgb[i11 + 1]) * 0.25f
                    out[outIdx + 2] = (linearRgb[i00 + 2] + linearRgb[i01 + 2] + linearRgb[i10 + 2] + linearRgb[i11 + 2]) * 0.25f
                } else {
                    val srcIdx = (cy * width + cx) * 3
                    out[outIdx] = linearRgb[srcIdx]
                    out[outIdx + 1] = linearRgb[srcIdx + 1]
                    out[outIdx + 2] = linearRgb[srcIdx + 2]
                }
            }
        }
        return Triple(dstW, dstH, out)
    }

    enum class FaceExposureState(val label: String) {
        NONE("No face"),
        NORMAL("Balanced face"),
        UNDEREXPOSED("Underexposed face"),
        OVERBLOWN("Overblown face"),
        SPLIT_LIT("Split-lit face"),
    }

    enum class SceneType(val label: String) {
        PORTRAIT("Portrait"),
        SUNSET("Sunset / Golden Hour"),
        LOW_KEY("Low-Key / Spotlight"),
        FOLIAGE("Foliage"),
        BLUE_SKY("Blue Sky"),
        WARM_SCENE("Warm Scene"),
        VIVID("Vivid Color"),
        HIGH_KEY("High-Key / Snow"),
        NIGHT("Night / Low-Light"),
        BACKLIT("Backlit"),
        GENERAL("Balanced Scene"),
    }

    enum class FaceRecoveryMode(val label: String) {
        NONE("None"),
        FACE_PRIMARY("Face priority"),
        HIGHLIGHT_FALLBACK_UNDEREXPOSED("Highlight priority (skin too dark)"),
        HIGHLIGHT_FALLBACK_OVEREXPOSED("Highlight priority (skin clipped)"),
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
        val faceRecoveryMode: FaceRecoveryMode = FaceRecoveryMode.NONE,
    ) {
        fun applyTo(base: EditParams, strength01: Float = 1f): EditParams {
            val s = strength01.coerceIn(0f, 1f)
            return base.copy(
                exposure = base.exposure + (exposure - base.exposure) * s,
                contrast = base.contrast + (contrast - base.contrast) * s,
                highlights = base.highlights + (highlights - base.highlights) * s,
                shadows = base.shadows + (shadows - base.shadows) * s,
                whites = base.whites + (whites - base.whites) * s,
                blacks = base.blacks + (blacks - base.blacks) * s,
                clarity = base.clarity + (clarity - base.clarity) * s,
                vibrance = base.vibrance + (vibrance - base.vibrance) * s,
                saturation = base.saturation + (saturation - base.saturation) * s,
                dehaze = base.dehaze + (dehaze - base.dehaze) * s,
            )
        }
    }

    fun analyzeBitmap(bitmap: Bitmap): AutoEditResult {
        require(!bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
            "Bitmap is recycled or empty"
        }
        val sampleMax = 160
        val scale = min(1f, sampleMax.toFloat() / max(bitmap.width, bitmap.height))
        val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
        val soft = if (bitmap.config != Bitmap.Config.ARGB_8888) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
        } else bitmap
        val scaled = if (soft.width != w || soft.height != h) {
            Bitmap.createScaledBitmap(soft, w, h, true)
        } else soft
        val px = IntArray(w * h)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        if (scaled !== soft && scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        if (soft !== bitmap && !soft.isRecycled) soft.recycle()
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
        val (w, h, src) = downsampleForAnalysis(linearRgb, width, height, ANALYSIS_MAX_EDGE)
        val n = w * h
        val lumas = FloatArray(n)
        val skinWeights = FloatArray(n)

        var greenFoliageCount = 0
        var blueSkyCount = 0
        var warmCount = 0
        var sunsetSkyCount = 0
        var upperHalfCount = 0
        var upperLumaSum = 0.0
        var lowerHalfCount = 0
        var lowerLumaSum = 0.0
        var vividCount = 0
        var borderLumaSum = 0f
        var borderCount = 0

        for (y in 0 until h) {
            val isBorder = y < h * 0.16f || y > h * 0.84f
            val isUpper = y < h * 0.55f
            for (x in 0 until w) {
                val i = y * w + x
                val r = src[i * 3].let { if (it.isFinite()) it else 0f }.coerceAtLeast(0f)
                val g = src[i * 3 + 1].let { if (it.isFinite()) it else 0f }.coerceAtLeast(0f)
                val b = src[i * 3 + 2].let { if (it.isFinite()) it else 0f }.coerceAtLeast(0f)
                val l = LinearMath.luminance(r, g, b)
                lumas[i] = l
                // Keep highlight skin detectable; emissive streetlamps in dark scenes are rejected
                // contextually in the 20x20 grid check below (p50 < 0.06 && cellLuma >> p50).
                skinWeights[i] = MaskEngine.classifySkinExposureInvariant(r, g, b)

                if (isBorder || x < w * 0.12f || x > w * 0.88f) {
                    borderLumaSum += l
                    borderCount++
                }
                if (isUpper) {
                    upperHalfCount++
                    upperLumaSum += l
                } else {
                    lowerHalfCount++
                    lowerLumaSum += l
                }

                val sr = LinearMath.linearToSrgb(r)
                val sg = LinearMath.linearToSrgb(g)
                val sb = LinearMath.linearToSrgb(b)
                val hsl = LinearMath.rgbToHsl(sr, sg, sb)
                if (hsl[1] > 0.20f) {
                    if (hsl[0] in 75f..165f) greenFoliageCount++
                    if (hsl[0] in 185f..250f && isUpper) blueSkyCount++
                    if (hsl[0] in 15f..55f) warmCount++
                    if (hsl[1] > 0.58f) vividCount++
                }
                // Sunset / Golden Hour sky: strong red/orange/gold/magenta hues in upper half
                if (isUpper && l > 0.08f && hsl[1] > 0.34f && (hsl[0] in 0f..56f || hsl[0] >= 318f)) {
                    sunsetSkyCount++
                }
            }
        }

        val sortedLumas = lumas.copyOf().also { it.sort() }
        val p02 = sortedLumas[(n * 0.02f).toInt().coerceIn(0, n - 1)]
        val p15 = sortedLumas[(n * 0.15f).toInt().coerceIn(0, n - 1)]
        val p50 = sortedLumas[(n * 0.50f).toInt().coerceIn(0, n - 1)]
        val p85 = sortedLumas[(n * 0.85f).toInt().coerceIn(0, n - 1)]
        val p95 = sortedLumas[(n * 0.95f).toInt().coerceIn(0, n - 1)]
        val p98 = sortedLumas[(n * 0.98f).toInt().coerceIn(0, n - 1)]
        val logAvgL = LinearMath.logAverageLuminance(lumas)
        val borderMean = if (borderCount > 0) borderLumaSum / borderCount else p50
        val upperMean = if (upperHalfCount > 0) (upperLumaSum / upperHalfCount).toFloat() else p50
        val lowerMean = if (lowerHalfCount > 0) (lowerLumaSum / lowerHalfCount).toFloat() else p50

        // 20x20 spatial grid for face-cluster finding AND dark-object anchoring
        val grid = 20
        val skinDensity = Array(grid) { FloatArray(grid) }
        val cellLuma = Array(grid) { FloatArray(grid) }
        val cellChroma = Array(grid) { FloatArray(grid) }
        val cellCount = Array(grid) { IntArray(grid) }

        for (y in 0 until h) {
            val gy = (y * grid / h).coerceIn(0, grid - 1)
            for (x in 0 until w) {
                val gx = (x * grid / w).coerceIn(0, grid - 1)
                val i = y * w + x
                val r = src[i * 3].coerceAtLeast(0f)
                val g = src[i * 3 + 1].coerceAtLeast(0f)
                val b = src[i * 3 + 2].coerceAtLeast(0f)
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

        // Find strongest skin cell clusters & reject white-wall and emissive-lamp false positives
        val faceMask = Array(grid) { BooleanArray(grid) }
        var faceCellCount = 0
        for (gy in 1 until grid - 1) {
            for (gx in 1 until grid - 1) {
                if (skinDensity[gy][gx] < 0.32f) continue
                val l = cellLuma[gy][gx]
                // Reject isolated bright warm lamps in a dark night scene (extreme cell-vs-surround spike)
                if (p50 < 0.06f && l > p50 * 12f && l > 0.35f) continue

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

        // Halo expansion
        val expandedFace = Array(grid) { BooleanArray(grid) }
        var expandedCellCount = 0
        var touchesTop = false; var touchesBottom = false; var touchesLeft = false; var touchesRight = false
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
        for (gy in 0 until grid) {
            for (gx in 0 until grid) {
                if (expandedFace[gy][gx]) {
                    expandedCellCount++
                    if (gy == 0) touchesTop = true
                    if (gy == grid - 1) touchesBottom = true
                    if (gx == 0) touchesLeft = true
                    if (gx == grid - 1) touchesRight = true
                }
            }
        }
        val borderTouchCount = listOf(touchesTop, touchesBottom, touchesLeft, touchesRight).count { it }

        // Gather face skin + background non-skin luminance statistics in primitive FloatArrays (zero boxing)
        val faceLumas = FloatArray(n)
        val nonFaceLumas = FloatArray(n)
        var fnRaw = 0
        var nonFaceCount = 0
        var faceRSum = 0f; var faceGSum = 0f; var faceBSum = 0f
        var faceLumaSum = 0.0; var faceLumaSqSum = 0.0
        var faceClampedClipCount = 0
        var faceCrushedCount = 0

        for (y in 0 until h) {
            val gy = (y * grid / h).coerceIn(0, grid - 1)
            for (x in 0 until w) {
                val gx = (x * grid / w).coerceIn(0, grid - 1)
                val i = y * w + x
                val l = lumas[i]
                if (faceCellCount >= 2 && expandedFace[gy][gx] && skinWeights[i] > 0.25f) {
                    val rf = src[i * 3].coerceAtLeast(0f)
                    val gf = src[i * 3 + 1].coerceAtLeast(0f)
                    val bf = src[i * 3 + 2].coerceAtLeast(0f)
                    faceLumas[fnRaw++] = l
                    faceRSum += rf
                    faceGSum += gf
                    faceBSum += bf
                    faceLumaSum += l
                    faceLumaSqSum += l * l

                    // Detect sensor/8-bit hard clipping (channel pinned at ~1.0 wall) vs unclipped HDR float
                    val cMax = max(rf, max(gf, bf))
                    val cMin = min(rf, min(gf, bf))
                    if (cMax in 0.985f..1.005f && (cMin >= 0.85f || (rf >= 0.985f && gf < 0.94f))) {
                        faceClampedClipCount++
                    }
                    // Detect deeply crushed shadow floor where heavy lifting amplifies chroma noise
                    if (l < 0.012f) {
                        faceCrushedCount++
                    }
                } else {
                    nonFaceLumas[nonFaceCount++] = l
                }
            }
        }

        // Uniform beige-wall false-positive guard:
        // huge frame coverage (>52% grid) or touching >=3 frame edges with near-zero internal contrast
        val faceMeanL = if (fnRaw > 0) (faceLumaSum / fnRaw).toFloat() else 0f
        val faceStdDev = if (fnRaw > 1) {
            sqrt(((faceLumaSqSum / fnRaw) - (faceMeanL * faceMeanL)).coerceAtLeast(0.0)).toFloat()
        } else 0f
        val relFaceStdDev = faceStdDev / max(faceMeanL, 0.05f)
        val isUniformWall = (expandedCellCount > grid * grid * 0.52f) ||
            (borderTouchCount >= 3 && relFaceStdDev < 0.06f)

        val faceDetected = !isUniformWall && fnRaw >= max(18, (n * 0.008f).toInt())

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
        var faceRecoveryMode = FaceRecoveryMode.NONE
        var skinToneBand: SkinToneBand? = null
        var projectedSkinSrgb: Float? = null

        val isSunset = upperHalfCount > 0 &&
            sunsetSkyCount > upperHalfCount * 0.34f &&
            upperMean > max(lowerMean * 1.35f, 0.10f)
        val isLowKey = p50 < 0.08f && p95 >= 0.42f && !isSunset

        val sceneType = when {
            faceDetected -> SceneType.PORTRAIT
            isSunset -> SceneType.SUNSET
            isLowKey -> SceneType.LOW_KEY
            p50 < 0.06f && p85 < 0.25f -> SceneType.NIGHT
            p50 > 0.45f && p85 > 0.68f && p15 > 0.15f -> SceneType.HIGH_KEY
            borderMean > p50 * 1.9f && p50 < 0.22f -> SceneType.BACKLIT
            greenFoliageCount > n * 0.22f -> SceneType.FOLIAGE
            blueSkyCount > n * 0.18f -> SceneType.BLUE_SKY
            vividCount > n * 0.20f -> SceneType.VIVID
            warmCount > n * 0.28f -> SceneType.WARM_SCENE
            else -> SceneType.GENERAL
        }

        if (faceDetected) {
            java.util.Arrays.sort(faceLumas, 0, fnRaw)
            val fn = fnRaw
            val fP15 = faceLumas[(fn * 0.15f).toInt().coerceIn(0, fn - 1)]
            val fP50 = faceLumas[(fn * 0.50f).toInt().coerceIn(0, fn - 1)]
            val fP90 = faceLumas[(fn * 0.90f).toInt().coerceIn(0, fn - 1)]

            // Exposure-normalized true CIE D65 L*a*b* ITA° skin-tone classification.
            // Anchor normalization gently against the scene's non-face background when the entire
            // frame is severely under/overexposed so Fair skin at -2 EV stays classified as Fair.
            val bgMedian = if (nonFaceCount > 0) {
                java.util.Arrays.sort(nonFaceLumas, 0, nonFaceCount)
                nonFaceLumas[(nonFaceCount * 0.55f).toInt().coerceIn(0, nonFaceCount - 1)]
            } else {
                p50
            }
            val sceneRefScale = when {
                bgMedian in 0.01f..0.09f -> (0.18f / max(bgMedian, 0.015f)).coerceIn(1.0f, 4.5f)
                bgMedian > 0.52f && fP50 > 0.55f -> (0.18f / bgMedian).coerceIn(0.32f, 1.0f)
                else -> 1.0f
            }

            val normR = (faceRSum / fn) * sceneRefScale
            val normG = (faceGSum / fn) * sceneRefScale
            val normB = (faceBSum / fn) * sceneRefScale
            val lab = LinearMath.linearRgbToLab(normR, normG, normB)
            val bStar = max(lab[2], 6f)
            val itaDeg = Math.toDegrees(atan(((lab[0] - 50f) / bStar).toDouble())).toFloat()

            skinToneBand = when {
                itaDeg >= 24f || (fP50 * sceneRefScale) >= 0.31f -> SkinToneBand.FAIR
                itaDeg >= -4f || (fP50 * sceneRefScale) >= 0.17f -> SkinToneBand.MEDIUM
                else -> SkinToneBand.DEEP
            }

            val targetLinear = LinearMath.srgbToLinear(skinToneBand.targetSrgb)
            val faceClippedFrac = faceClampedClipCount.toFloat() / fn
            val faceCrushedFrac = faceCrushedCount.toFloat() / fn
            val requiredEvToTarget = log2((targetLinear / max(fP50, 0.002f)).coerceIn(0.05f, 32f))

            faceState = when {
                fP90 > fP15 * 4.0f && fP15 < 0.12f -> FaceExposureState.SPLIT_LIT
                fP50 < targetLinear * 0.48f -> FaceExposureState.UNDEREXPOSED
                fP90 > skinToneBand.highlightCeilingLinearP90 * 1.25f || faceClippedFrac >= 0.35f -> FaceExposureState.OVERBLOWN
                else -> FaceExposureState.NORMAL
            }

            // Determine whether recovering the face directly is color-safe.
            // Unclipped HDR float skin (e.g. +1.8 EV RAW) preserves channel ratios and recovers cleanly.
            // Crushed shadow skin (>3.6 EV under / noise floor) or hard-clipped 8-bit/sensor skin (>=35% pinned)
            // shifts hue into muddy gray/green/orange when pushed aggressively — fall back to highlight priority.
            val tooUnderexposedForFaceLift =
                fP50 < 0.014f || (faceCrushedFrac >= 0.55f && fP50 < 0.025f) || requiredEvToTarget > 3.6f
            val tooOverexposedForFacePull =
                faceClippedFrac >= 0.35f || fP50 >= 2.8f

            if (tooUnderexposedForFaceLift) {
                faceRecoveryMode = FaceRecoveryMode.HIGHLIGHT_FALLBACK_UNDEREXPOSED
                // Highlight-priority fallback: preserve bright frame highlights cleanly without
                // slamming crushed shadow skin +2.2 EV into noisy muddy green/magenta.
                exposureEv = log2((0.88f / max(p98, 0.05f)).coerceIn(0.35f, 2.5f)).coerceIn(-0.50f, 0.90f)
                highlights = -36f
                shadows = 24f
                whites = 0f
                contrast = 10f
                clarity = 4f
                vibrance = 6f
                saturation = 0f
                dehaze = 2f
            } else if (tooOverexposedForFacePull) {
                faceRecoveryMode = FaceRecoveryMode.HIGHLIGHT_FALLBACK_OVEREXPOSED
                // Highlight-priority fallback: restore global highlight detail smoothly instead of
                // dragging channel-clipped skin down into flat gray/orange.
                exposureEv = log2((0.82f / max(p98, 0.25f)).coerceIn(0.25f, 1.0f)).coerceIn(-1.55f, -0.35f)
                highlights = -68f
                whites = -22f
                shadows = 12f
                contrast = 8f
                clarity = 4f
                vibrance = 4f
                saturation = -4f
                dehaze = 2f
            } else {
                faceRecoveryMode = FaceRecoveryMode.FACE_PRIMARY
                // Natural luminous skin styling — always expose face FIRST when recoverable
                contrast = if (faceState == FaceExposureState.SPLIT_LIT) 10f else 14f
                clarity = 8f
                vibrance = 12f
                saturation = 0f
                dehaze = 5f
                shadows = when (faceState) {
                    FaceExposureState.SPLIT_LIT -> 48f
                    FaceExposureState.UNDEREXPOSED -> 34f
                    else -> 22f
                }

                // Estimate highlights first from projected skin p90 before closed-loop EV solve
                val rawEv = log2((targetLinear / max(fP50, 0.015f)).coerceIn(0.18f, 6.0f)).coerceIn(-1.85f, 2.25f)
                val estP90 = fP90 * 2.0f.pow(rawEv)
                highlights = when {
                    faceState == FaceExposureState.SPLIT_LIT -> -62f
                    estP90 > skinToneBand.highlightCeilingLinearP90 * 1.05f -> {
                        val excess = (estP90 - skinToneBand.highlightCeilingLinearP90) / skinToneBand.highlightCeilingLinearP90
                        -(excess * 105f).coerceIn(22f, 88f)
                    }
                    else -> -16f
                }
                whites = if (p98 * 2f.pow(rawEv) < 0.85f) 16f else 4f

                // Closed-loop 12-iteration binary search solving exact exposure EV through the real pipeline
                var loEv = -1.95f
                var hiEv = 2.25f
                for (iter in 0 until 12) {
                    val midEv = (loEv + hiEv) * 0.5f
                    val simSkin = simulateToneLuma(
                        lIn = fP50,
                        ev = midEv,
                        blacks = 0f,
                        shadows = shadows,
                        highlights = highlights,
                        whites = whites,
                        contrast = contrast,
                    )
                    if (simSkin < targetLinear) loEv = midEv else hiEv = midEv
                }
                exposureEv = ((loEv + hiEv) * 0.5f).coerceIn(-1.90f, 2.20f)

                // Refine highlights after EV solve using true simulated p90
                val simP90After = simulateToneLuma(fP90, exposureEv, 0f, shadows, highlights, whites, contrast)
                if (simP90After > skinToneBand.highlightCeilingLinearP90) {
                    val over = (simP90After - skinToneBand.highlightCeilingLinearP90) / skinToneBand.highlightCeilingLinearP90
                    highlights = (highlights - over * 80f).coerceIn(-92f, -16f)
                }
            }
        } else {
            // Scene-aware metering using blended Reinhard log-average key + median
            val keyL = (logAvgL * 0.55f + p50 * 0.45f).coerceAtLeast(0.012f)
            val targetMidLinear = when (sceneType) {
                SceneType.NIGHT -> 0.050f // Keep night moody, don't lift sky into muddy gray
                SceneType.LOW_KEY -> 0.075f // Protect dramatic stage/spotlight contrast
                SceneType.SUNSET -> 0.135f // Protect rich orange/gold skies from bleaching
                SceneType.HIGH_KEY -> 0.62f // Keep snow crisp white
                SceneType.BACKLIT -> 0.24f
                SceneType.BLUE_SKY -> 0.22f
                else -> 0.20f
            }
            val rawEv = log2((targetMidLinear / keyL).coerceIn(0.25f, 4.0f))
            exposureEv = when (sceneType) {
                SceneType.HIGH_KEY -> rawEv.coerceIn(-0.45f, 0.55f)
                SceneType.NIGHT -> rawEv.coerceIn(-0.35f, 0.90f)
                SceneType.LOW_KEY -> rawEv.coerceIn(-0.30f, 0.45f)
                SceneType.SUNSET -> rawEv.coerceIn(-0.55f, 0.35f)
                else -> rawEv.coerceIn(-1.45f, 1.75f)
            }

            // Detect already-balanced general frames so Auto doesn't aggressively alter well-shot images
            val isAlreadyBalanced = sceneType == SceneType.GENERAL &&
                abs(exposureEv) < 0.12f && p98 < 0.96f && p15 > 0.04f

            val projP98 = p98 * 2f.pow(exposureEv)
            highlights = when {
                sceneType == SceneType.NIGHT -> -55f
                sceneType == SceneType.LOW_KEY -> -48f
                sceneType == SceneType.SUNSET -> if (projP98 > 0.85f) -46f else -28f
                sceneType == SceneType.HIGH_KEY -> -18f
                isAlreadyBalanced -> -6f
                projP98 > 1.15f -> -64f
                projP98 > 0.90f -> -38f
                else -> -10f
            }
            shadows = when {
                sceneType == SceneType.BACKLIT -> 46f
                sceneType == SceneType.NIGHT -> 24f
                sceneType == SceneType.LOW_KEY -> 10f
                sceneType == SceneType.SUNSET -> 16f // Keep foreground silhouettes moody, not washed gray
                sceneType == SceneType.HIGH_KEY -> 8f
                isAlreadyBalanced -> 4f
                else -> if (p15 < 0.04f) 28f else 12f
            }
            whites = when {
                sceneType == SceneType.HIGH_KEY -> 12f
                sceneType == SceneType.SUNSET || sceneType == SceneType.LOW_KEY -> 0f
                isAlreadyBalanced -> 0f
                projP98 < 0.80f -> 18f
                else -> 6f
            }
            contrast = when {
                sceneType == SceneType.HIGH_KEY -> 8f
                sceneType == SceneType.LOW_KEY -> 16f
                sceneType == SceneType.SUNSET -> 18f
                sceneType == SceneType.NIGHT -> 14f
                isAlreadyBalanced -> 4f
                else -> 14f
            }
            clarity = when {
                sceneType == SceneType.FOLIAGE || sceneType == SceneType.BLUE_SKY -> 16f
                sceneType == SceneType.SUNSET -> 8f
                sceneType == SceneType.HIGH_KEY || sceneType == SceneType.LOW_KEY -> 8f
                isAlreadyBalanced -> 4f
                else -> 10f
            }
            vibrance = when {
                sceneType == SceneType.VIVID -> 6f
                sceneType == SceneType.SUNSET -> 10f
                sceneType == SceneType.FOLIAGE || sceneType == SceneType.BLUE_SKY -> 20f
                isAlreadyBalanced -> 6f
                else -> 14f
            }
            dehaze = when {
                sceneType == SceneType.BLUE_SKY || sceneType == SceneType.FOLIAGE -> 14f
                sceneType == SceneType.SUNSET -> 6f
                sceneType == SceneType.HIGH_KEY || sceneType == SceneType.LOW_KEY -> 4f
                sceneType == SceneType.NIGHT -> 6f
                isAlreadyBalanced -> 2f
                else -> 6f
            }
        }

        // Dynamic highlight-clip guard: ensure Auto never blows out top 2% highlights above 0.98 linear
        if (!faceDetected && sceneType != SceneType.HIGH_KEY) {
            var guardIter = 0
            while (guardIter < 8) {
                val simP98 = simulateToneLuma(p98, exposureEv, 0f, shadows, highlights, whites, contrast)
                if (simP98 <= 0.98f) break
                if (highlights > -80f) {
                    highlights = (highlights - 12f).coerceAtLeast(-80f)
                } else {
                    exposureEv = (exposureEv - 0.12f).coerceAtLeast(-1.45f)
                }
                guardIter++
            }
        }

        // Closed-loop dark-object anchoring (hair, black jackets, crevices)
        // Simulates full EV + shadows + contrast + blacks curve so shadows never crush.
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

        blacks = when {
            sceneType == SceneType.HIGH_KEY -> if (p02 * 2f.pow(exposureEv) > 0.06f) -10f else 0f
            sceneType == SceneType.NIGHT || sceneType == SceneType.LOW_KEY -> 0f
            darkAnchorFound -> {
                val protectDeepSkin = skinToneBand == SkinToneBand.DEEP
                val simDark0 = simulateToneLuma(lowestDarkCluster, exposureEv, 0f, shadows, highlights, whites, contrast)
                val targetDark = if (protectDeepSkin) 0.028f else 0.020f
                if (simDark0 <= targetDark) {
                    0f
                } else {
                    var loB = if (protectDeepSkin) -18f else -42f
                    var hiB = 0f
                    for (iter in 0 until 8) {
                        val midB = (loB + hiB) * 0.5f
                        val sd = simulateToneLuma(lowestDarkCluster, exposureEv, midB, shadows, highlights, whites, contrast)
                        if (sd > targetDark) hiB = midB else loB = midB
                    }
                    ((loB + hiB) * 0.5f).coerceIn(if (protectDeepSkin) -18f else -42f, 0f)
                }
            }
            else -> if (p02 * 2f.pow(exposureEv) > 0.035f) -14f else -4f
        }

        if (faceDetected && fnRaw > 0) {
            val fP50 = faceLumas[(fnRaw * 0.50f).toInt().coerceIn(0, fnRaw - 1)]
            val finalSim = simulateToneLuma(fP50, exposureEv, blacks, shadows, highlights, whites, contrast)
            projectedSkinSrgb = LinearMath.linearToSrgb(finalSim)
        }

        val roundedEv = (exposureEv * 20f).toInt() / 20f
        val diagnosis = buildString {
            if (faceDetected && skinToneBand != null) {
                when (faceRecoveryMode) {
                    FaceRecoveryMode.HIGHLIGHT_FALLBACK_UNDEREXPOSED ->
                        append("Face too dark (${skinToneBand.label} skin) • Highlight priority")
                    FaceRecoveryMode.HIGHLIGHT_FALLBACK_OVEREXPOSED ->
                        append("Face clipped (${skinToneBand.label} skin) • Highlight priority")
                    else -> {
                        append("${faceState.label} (${skinToneBand.label} skin)")
                        if (darkAnchorFound) append(" • Dark anchored")
                    }
                }
                append(" • ${if (roundedEv >= 0) "+" else ""}${"%.2f".format(roundedEv)} EV")
            } else {
                append(sceneType.label)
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
            faceRecoveryMode = faceRecoveryMode,
        )
    }

    private fun simulateToneLuma(
        lIn: Float,
        ev: Float,
        blacks: Float,
        shadows: Float,
        highlights: Float,
        whites: Float,
        contrast: Float,
    ): Float {
        val exposed = max(0f, lIn * 2.0f.pow(ev))
        val zoned = LinearMath.applyZoneTone(
            lIn = exposed,
            blacksNorm = blacks / 100f,
            shadowsNorm = shadows / 100f,
            highlightsNorm = highlights / 100f,
            whitesNorm = whites / 100f,
        )
        return LinearMath.applyContrast(zoned, contrast / 100f)
    }
}
