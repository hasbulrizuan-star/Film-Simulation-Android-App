package com.example.editor.auto

import android.graphics.Bitmap
import com.example.data.EditParams
import com.example.editor.masking.MaskEngine
import com.example.editor.pipeline.LinearMath
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 2-Stage Analytical Multi-Cue Auto White Balance Engine.
 *
 * Stage 1 — Illuminant Estimation (Closed-form analytical inversion of LinearMath.wbGains):
 *   1. Excludes clipped highlights and near-black sensor noise.
 *   2. Rejects balanced natural multi-hue scenes (e.g., blue sky + green foliage) so forests
 *      do not turn magenta and skies do not turn orange.
 *   3. Prioritizes true low-chroma neutral surfaces when available so warm portraits stay balanced.
 *   4. For heavy casts where neutral surfaces become chromatic, locates the tightest dominant
 *      flat-region mode peak in 2D log-chromaticity space (ln(R/G), ln(B/G)).
 *   5. Analytically inverts the illuminant with LinearMath.wbGainsInverse().
 *
 * Stage 2 — Pre-Balanced Face Skin Verification:
 *   Applies Stage 1 gains tentatively to the sampled buffer, re-runs exposure-invariant skin
 *   detection on the pre-balanced image (catching heavy blue/green/magenta casts that shift
 *   skin outside the raw locus), and gently refines residual face cast error.
 *
 * Softly caps adjustments to ±72 warmth and ±52 tint.
 */
object AutoWbEngine {
    const val ANALYSIS_MAX_EDGE = 200
    const val MAX_WARMTH = 72f
    const val MAX_TINT = 52f

    data class AutoWbResult(
        val warmth: Float,
        val tint: Float,
        val detectedCast: String,
        val diagnosis: String,
        val alreadyBalanced: Boolean,
        val usedFaceAnchor: Boolean,
    ) {
        fun applyTo(base: EditParams): EditParams = base.copy(
            warmth = warmth,
            tint = tint,
        )
    }

    fun analyzeBitmap(bitmap: Bitmap): AutoWbResult {
        require(!bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
            "Bitmap is recycled or empty"
        }
        val sampleMax = 140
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

    fun analyzeLinear(linearRgb: FloatArray, width: Int, height: Int): AutoWbResult {
        val (w, h, src) = AutoEditEngine.downsampleForAnalysis(linearRgb, width, height, ANALYSIS_MAX_EDGE)
        val n = w * h
        if (n <= 0) {
            return AutoWbResult(0f, 0f, "none", "Already balanced", true, false)
        }

        // ---- Stage 1: Gather clean non-clipped, non-noise chromaticity statistics ----
        var neutR = 0.0; var neutG = 0.0; var neutB = 0.0; var neutCount = 0
        var brightNeutR = 0.0; var brightNeutG = 0.0; var brightNeutB = 0.0; var brightNeutCount = 0
        var wpR = 0.0; var wpG = 0.0; var wpB = 0.0; var wpCount = 0
        var skyHueCount = 0
        var foliageHueCount = 0
        var validCount = 0

        // 2D log-chromaticity histogram: ln(R/G) and ln(B/G) in [-1.2, +1.2] across 33x33 bins
        val bins = 33
        val histMin = -1.2f
        val histSpan = 2.4f
        val histW = FloatArray(bins * bins)
        val histRSum = DoubleArray(bins * bins)
        val histGSum = DoubleArray(bins * bins)
        val histBSum = DoubleArray(bins * bins)
        val histChromaSum = DoubleArray(bins * bins)
        val histLumaSum = DoubleArray(bins * bins)

        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val r = src[i * 3].let { if (it.isFinite()) it else 0f }.coerceAtLeast(1e-4f)
                val g = src[i * 3 + 1].let { if (it.isFinite()) it else 0f }.coerceAtLeast(1e-4f)
                val b = src[i * 3 + 2].let { if (it.isFinite()) it else 0f }.coerceAtLeast(1e-4f)
                val cMax = max(r, max(g, b))
                val cMin = min(r, min(g, b))
                val l = LinearMath.luminance(r, g, b)

                // Reject clipped specular highlights and deep dark sensor noise
                if (cMax >= 0.98f || l < 0.012f) continue
                validCount++

                val chroma = (cMax - cMin) / cMax

                // Opposing natural landscape hue diversity check (sky + green foliage)
                if (y < h * 0.55f && b > r * 1.35f && b > g * 1.15f && chroma > 0.30f) {
                    skyHueCount++
                }
                if (g > r * 1.30f && g > b * 1.30f && chroma > 0.30f) {
                    foliageHueCount++
                }

                // True low-chroma neutral surface cue (ignores skin, sky, foliage!)
                if (chroma < 0.14f && l in 0.04f..0.90f) {
                    neutR += r; neutG += g; neutB += b; neutCount++
                }
                // Bright achromatic subject anchor (e.g. white cat, white shirt, gray paper)
                // Sitting in front of a saturated colored wall this anchors true white even at 2% area!
                if (chroma < 0.16f && l in 0.36f..0.94f && cMax < 0.96f) {
                    brightNeutR += r; brightNeutG += g; brightNeutB += b; brightNeutCount++
                }
                if (chroma < 0.18f && l in 0.62f..0.94f) {
                    wpR += r; wpG += g; wpB += b; wpCount++
                }

                // Prefer locally smooth regions, mildly downweighting hyper-saturated painted walls
                // so a large flat blue/red wall doesn't drown out smaller neutral surfaces.
                val xr = min(w - 1, x + 1)
                val dr = abs(src[(row + xr) * 3] - r)
                val dg = abs(src[(row + xr) * 3 + 1] - g)
                val db = abs(src[(row + xr) * 3 + 2] - b)
                val grad = dr + dg + db
                val flatnessW = exp(-grad * 10f).coerceIn(0.15f, 1.0f)
                val satPenalty = 1f - 0.55f * ((chroma - 0.45f) / 0.55f).coerceIn(0f, 1f)
                val voteW = flatnessW * satPenalty

                val lrg = ln(r / g).coerceIn(histMin, histMin + histSpan - 1e-4f)
                val lbg = ln(b / g).coerceIn(histMin, histMin + histSpan - 1e-4f)
                val bx = (((lrg - histMin) / histSpan) * bins).toInt().coerceIn(0, bins - 1)
                val by = (((lbg - histMin) / histSpan) * bins).toInt().coerceIn(0, bins - 1)
                val bi = by * bins + bx
                histW[bi] += voteW
                histRSum[bi] += r * voteW
                histGSum[bi] += g * voteW
                histBSum[bi] += b * voteW
                histChromaSum[bi] += chroma * voteW
                histLumaSum[bi] += l * voteW
            }
        }

        if (validCount < 8) {
            return AutoWbResult(0f, 0f, "none", "Already balanced", true, false)
        }

        // Natural opposing-hue outdoor landscape guard (blue sky + green foliage coexist)
        val isNaturalMultiHueScene =
            skyHueCount > validCount * 0.08f && foliageHueCount > validCount * 0.14f

        val hasStrongNeutral = neutCount >= max(16, (validCount * 0.12f).toInt())
        val hasBrightNeutralAnchor = brightNeutCount >= max(8, (validCount * 0.02f).toInt()) ||
            neutCount >= max(12, (validCount * 0.035f).toInt())
        val hasWp = wpCount >= max(10, (validCount * 0.06f).toInt())

        // Find dominant tight cluster in 2D log-chromaticity space (3x3 smoothed peak)
        var bestScore = -1f
        var bestBx = bins / 2
        var bestBy = bins / 2
        for (by in 1 until bins - 1) {
            for (bx in 1 until bins - 1) {
                var sum = 0f
                for (dy in -1..1) {
                    val row = (by + dy) * bins
                    for (dx in -1..1) {
                        sum += histW[row + bx + dx]
                    }
                }
                if (sum > bestScore) {
                    bestScore = sum
                    bestBx = bx
                    bestBy = by
                }
            }
        }

        var modeR = 0.0; var modeG = 0.0; var modeB = 0.0; var modeW = 0.0
        var modeChromaSum = 0.0; var modeLumaSum = 0.0
        for (dy in -1..1) {
            val row = (bestBy + dy) * bins
            for (dx in -1..1) {
                val bi = row + bestBx + dx
                modeR += histRSum[bi]
                modeG += histGSum[bi]
                modeB += histBSum[bi]
                modeChromaSum += histChromaSum[bi]
                modeLumaSum += histLumaSum[bi]
                modeW += histW[bi]
            }
        }
        val modeMeanR = if (modeW > 1e-4) (modeR / modeW).toFloat() else 1f
        val modeMeanG = if (modeW > 1e-4) (modeG / modeW).toFloat() else 1f
        val modeMeanB = if (modeW > 1e-4) (modeB / modeW).toFloat() else 1f
        val modeChroma = if (modeW > 1e-4) (modeChromaSum / modeW).toFloat() else 0f
        val modeLuma = if (modeW > 1e-4) (modeLumaSum / modeW).toFloat() else 0.18f
        val modeLrg = ln(max(modeMeanR, 1e-4f) / max(modeMeanG, 1e-4f))
        val modeLbg = ln(max(modeMeanB, 1e-4f) / max(modeMeanG, 1e-4f))
        val rawModeWarmth = if (modeW > 1e-4) {
            (ln(max(modeMeanB, 1e-4f) / max(modeMeanR, 1e-4f)) / (2f * LinearMath.WB_WARMTH_K)) * 100f
        } else 0f
        val rawModeTint = if (modeW > 1e-4) {
            (ln(max(modeMeanG, 1e-4f) / sqrt(max(modeMeanR * modeMeanB, 1e-8f))) / (1.5f * LinearMath.WB_TINT_K)) * 100f
        } else 0f
        val modeOutsideIlluminantGamut = abs(rawModeWarmth) > 80f || abs(rawModeTint) > 62f

        val modeFix = if (modeW > 1e-4) {
            LinearMath.wbGainsInverse(modeMeanR, modeMeanG, modeMeanB)
        } else {
            0f to 0f
        }

        // Minimal-Saturation Consistency Guard (Colored-Backdrop Detector):
        // A true global illuminant cast (tungsten, shade blue, fluorescent, magenta) lies within
        // plausible blackbody/illuminant bounds (|rawW| <= 80, |rawT| <= 62), reduces saturation on
        // neutral surfaces, and moves shaded skin ONTO the skin locus.
        // A painted colored wall (e.g. royal blue wall behind a slightly cool-bounced white cat)
        // exceeds natural illuminant bounds and makes the bright subject vivid orange when "corrected"
        // (even accidentally mimicking human skin hue!).
        var brightSubjR = 0.0; var brightSubjG = 0.0; var brightSubjB = 0.0
        var brightSubjPreChroma = 0.0; var brightSubjPostChroma = 0.0
        var brightSubjSkinCount = 0; var brightSubjCount = 0
        var coloredBackdropDetected = false

        if (!hasStrongNeutral && !hasBrightNeutralAnchor && !isNaturalMultiHueScene &&
            modeChroma > 0.42f && (abs(modeFix.first) > 18f || abs(modeFix.second) > 15f)
        ) {
            val testGains = LinearMath.wbGains(
                modeFix.first.coerceIn(-MAX_WARMTH, MAX_WARMTH),
                modeFix.second.coerceIn(-MAX_TINT, MAX_TINT),
            )
            val lumaFloor = max(0.32f, modeLuma * 1.10f)
            for (i in 0 until n) {
                val r = src[i * 3].let { if (it.isFinite()) it else 0f }.coerceAtLeast(1e-4f)
                val g = src[i * 3 + 1].let { if (it.isFinite()) it else 0f }.coerceAtLeast(1e-4f)
                val b = src[i * 3 + 2].let { if (it.isFinite()) it else 0f }.coerceAtLeast(1e-4f)
                val cMax = max(r, max(g, b))
                val cMin = min(r, min(g, b))
                val l = LinearMath.luminance(r, g, b)
                if (cMax >= 0.96f || l < lumaFloor) continue

                val preC = (cMax - cMin) / cMax
                if (preC >= 0.34f) continue // Only inspect near-neutral / lightly bounced bright subjects

                val lrg = ln(r / g)
                val lbg = ln(b / g)
                val distMode = sqrt((lrg - modeLrg) * (lrg - modeLrg) + (lbg - modeLbg) * (lbg - modeLbg))
                if (distMode < 0.40f) continue

                val tr = r * testGains[0]
                val tg = g * testGains[1]
                val tb = b * testGains[2]
                val tMax = max(tr, max(tg, tb))
                val tMin = min(tr, min(tg, tb))
                val postC = if (tMax > 1e-4f) (tMax - tMin) / tMax else 0f
                if (MaskEngine.classifySkinExposureInvariant(tr, tg, tb) > 0.38f) {
                    brightSubjSkinCount++
                }
                brightSubjR += r; brightSubjG += g; brightSubjB += b
                brightSubjPreChroma += preC
                brightSubjPostChroma += postC
                brightSubjCount++
            }
            if (brightSubjCount >= max(8, (validCount * 0.02f).toInt())) {
                val avgPre = (brightSubjPreChroma / brightSubjCount).toFloat()
                val avgPost = (brightSubjPostChroma / brightSubjCount).toFloat()
                val skinFrac = brightSubjSkinCount.toFloat() / brightSubjCount
                // Reject wall-driven shift when the mode is outside real illuminant bounds OR
                // when it turns a low-chroma non-skin subject vivid/orange.
                if (avgPre < 0.30f && avgPost > avgPre + 0.14f &&
                    (modeOutsideIlluminantGamut || skinFrac < 0.45f)
                ) {
                    coloredBackdropDetected = true
                }
            }
        }

        var (warmth, tint) = when {
            hasStrongNeutral -> {
                val nFix = LinearMath.wbGainsInverse(
                    (neutR / neutCount).toFloat(),
                    (neutG / neutCount).toFloat(),
                    (neutB / neutCount).toFloat(),
                )
                if (hasWp) {
                    val wFix = LinearMath.wbGainsInverse(
                        (wpR / wpCount).toFloat(),
                        (wpG / wpCount).toFloat(),
                        (wpB / wpCount).toFloat(),
                    )
                    (nFix.first * 0.78f + wFix.first * 0.22f) to (nFix.second * 0.78f + wFix.second * 0.22f)
                } else {
                    nFix
                }
            }
            hasBrightNeutralAnchor -> {
                // Anchor on bright white/neutral subject (e.g. white cat in front of a blue wall)
                val useBright = brightNeutCount >= max(8, (validCount * 0.02f).toInt())
                val aR = if (useBright) (brightNeutR / brightNeutCount).toFloat() else (neutR / neutCount).toFloat()
                val aG = if (useBright) (brightNeutG / brightNeutCount).toFloat() else (neutG / neutCount).toFloat()
                val aB = if (useBright) (brightNeutB / brightNeutCount).toFloat() else (neutB / neutCount).toFloat()
                LinearMath.wbGainsInverse(aR, aG, aB)
            }
            coloredBackdropDetected -> {
                // Gentle correction anchored strictly on the lightly bounced bright subject,
                // never the saturated colored wall behind it (clamped conservatively).
                val sFix = LinearMath.wbGainsInverse(
                    (brightSubjR / brightSubjCount).toFloat(),
                    (brightSubjG / brightSubjCount).toFloat(),
                    (brightSubjB / brightSubjCount).toFloat(),
                )
                (sFix.first * 0.80f).coerceIn(-22f, 22f) to (sFix.second * 0.80f).coerceIn(-16f, 16f)
            }
            isNaturalMultiHueScene -> {
                // Strong blue sky + lush green leaves means daylight is already near-neutral;
                // do not pull green foliage magenta or blue sky orange.
                (modeFix.first * 0.04f) to (modeFix.second * 0.03f)
            }
            else -> {
                // Heavy cast pushed neutral surfaces outside chroma < 0.14: use tight mode cluster
                modeFix
            }
        }

        warmth = warmth.coerceIn(-MAX_WARMTH, MAX_WARMTH)
        tint = tint.coerceIn(-MAX_TINT, MAX_TINT)

        // ---- Stage 2: Pre-Balanced Skin Anchor Verification ----
        val gains1 = LinearMath.wbGains(warmth, tint)
        var faceR = 0.0; var faceG = 0.0; var faceB = 0.0; var faceCount = 0
        for (i in 0 until n) {
            val r = src[i * 3] * gains1[0]
            val g = src[i * 3 + 1] * gains1[1]
            val b = src[i * 3 + 2] * gains1[2]
            val skinW = MaskEngine.classifySkinExposureInvariant(r, g, b)
            if (skinW > 0.35f) {
                faceR += r
                faceG += g
                faceB += b
                faceCount++
            }
        }

        val usedFaceAnchor = !isNaturalMultiHueScene && !hasBrightNeutralAnchor && !coloredBackdropDetected &&
            faceCount >= max(24, n / 55)
        var detectedCast = "neutral"

        if (usedFaceAnchor && !hasStrongNeutral) {
            val fr = (faceR / faceCount).toFloat()
            val fg = (faceG / faceCount).toFloat()
            val fb = (faceB / faceCount).toFloat()
            val sum = max(fr + fg + fb, 1e-4f)
            val cr = fr / sum
            val cg = fg / sum
            val cb = fb / sum

            // Daylight skin locus residual check only when global neutral surfaces were absent
            val rbError = (cr - cb) - (0.43f - 0.24f)
            val gError = cg - 0.33f
            when {
                cb > cr * 0.88f || rbError < -0.07f -> {
                    detectedCast = "blue cast on face"
                    val fix = (-rbError * 140f).coerceIn(8f, 38f)
                    warmth = (warmth + fix * 0.5f).coerceIn(-MAX_WARMTH, MAX_WARMTH)
                }
                rbError > 0.18f -> {
                    detectedCast = "orange cast on face"
                    val fix = (-rbError * 120f).coerceIn(-38f, -8f)
                    warmth = (warmth + fix * 0.5f).coerceIn(-MAX_WARMTH, MAX_WARMTH)
                }
                gError > 0.032f -> {
                    detectedCast = "green cast on face"
                    val fix = (gError * 360f).coerceIn(8f, 32f)
                    tint = (tint + fix * 0.5f).coerceIn(-MAX_TINT, MAX_TINT)
                }
                gError < -0.035f -> {
                    detectedCast = "magenta cast on face"
                    val fix = (gError * 320f).coerceIn(-32f, -8f)
                    tint = (tint + fix * 0.5f).coerceIn(-MAX_TINT, MAX_TINT)
                }
            }
        }

        warmth = warmth.coerceIn(-MAX_WARMTH, MAX_WARMTH)
        tint = tint.coerceIn(-MAX_TINT, MAX_TINT)

        // Dead-zone if image is already well balanced
        val alreadyBalanced = abs(warmth) < 4.5f && abs(tint) < 4.0f && detectedCast == "neutral"
        if (alreadyBalanced) {
            return AutoWbResult(
                warmth = 0f,
                tint = 0f,
                detectedCast = "none",
                diagnosis = "Already balanced",
                alreadyBalanced = true,
                usedFaceAnchor = usedFaceAnchor,
            )
        }

        if (detectedCast == "neutral") {
            detectedCast = when {
                abs(tint) > abs(warmth) * 0.85f && tint > 7f -> "green cast"
                abs(tint) > abs(warmth) * 0.85f && tint < -7f -> "magenta cast"
                warmth > 8f -> "cool / blue cast"
                warmth < -8f -> "warm / amber cast"
                tint > 7f -> "green cast"
                tint < -7f -> "magenta cast"
                else -> "subtle tint shift"
            }
        }

        val wRounded = (warmth * 2f).toInt() / 2f
        val tRounded = (tint * 2f).toInt() / 2f
        val diagnosis = "Fixed $detectedCast (W${if (wRounded >= 0) "+" else ""}${wRounded.toInt()}, T${if (tRounded >= 0) "+" else ""}${tRounded.toInt()})"

        return AutoWbResult(
            warmth = wRounded,
            tint = tRounded,
            detectedCast = detectedCast,
            diagnosis = diagnosis,
            alreadyBalanced = false,
            usedFaceAnchor = usedFaceAnchor,
        )
    }
}
