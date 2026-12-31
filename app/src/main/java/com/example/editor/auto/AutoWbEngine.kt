package com.example.editor.auto

import android.graphics.Bitmap
import com.example.data.EditParams
import com.example.editor.masking.MaskEngine
import com.example.editor.pipeline.LinearMath
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Multi-Cue Auto White Balance Engine.
 * Combines:
 * 1. Neutral surface + Shades-of-Grey (Minkowski p = 6) illuminant estimation.
 * 2. White-patch highlights cue.
 * 3. RGB histogram skew across p25 / p50 / p82.
 * 4. Cast-tolerant face skin anchor detecting blue, green, magenta, or orange casts.
 *
 * Softly caps adjustments to ±72 warmth and ±52 tint and reports a plain-language diagnosis.
 */
object AutoWbEngine {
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
        val sampleMax = 140
        val scale = min(1f, sampleMax.toFloat() / max(bitmap.width, bitmap.height))
        val w = (bitmap.width * scale).toInt().coerceAtLeast(16)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(16)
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

    fun analyzeLinear(linearRgb: FloatArray, width: Int, height: Int): AutoWbResult {
        val n = width * height

        // 1. Shades-of-Grey (Minkowski p = 6) & neutral surface cue
        var p6R = 0.0; var p6G = 0.0; var p6B = 0.0
        var neutR = 0.0; var neutG = 0.0; var neutB = 0.0; var neutCount = 0

        // 2. White-patch highlights cue
        var wpR = 0.0; var wpG = 0.0; var wpB = 0.0; var wpCount = 0

        // 3. Per-channel luminance samples for p25/p50/p82 skew
        val rVals = FloatArray(n)
        val gVals = FloatArray(n)
        val bVals = FloatArray(n)

        // 4. Cast-tolerant face skin anchor (wider than strict skin locus so heavy casts are caught!)
        var faceR = 0.0; var faceG = 0.0; var faceB = 0.0; var faceCount = 0

        for (i in 0 until n) {
            val r = linearRgb[i * 3].coerceAtLeast(1e-4f)
            val g = linearRgb[i * 3 + 1].coerceAtLeast(1e-4f)
            val b = linearRgb[i * 3 + 2].coerceAtLeast(1e-4f)
            rVals[i] = r; gVals[i] = g; bVals[i] = b

            val l = LinearMath.luminance(r, g, b)
            p6R += r.toDouble().pow(6.0)
            p6G += g.toDouble().pow(6.0)
            p6B += b.toDouble().pow(6.0)

            val cMax = max(r, max(g, b))
            val cMin = min(r, min(g, b))
            val chroma = (cMax - cMin) / cMax

            if (l in 0.06f..0.82f && chroma < 0.18f) {
                neutR += r; neutG += g; neutB += b; neutCount++
            }
            if (l in 0.65f..0.96f && chroma < 0.25f) {
                wpR += r; wpG += g; wpB += b; wpCount++
            }

            // Cast-tolerant face skin detection (catches blue, green, magenta, or orange tinted skin)
            val strictSkin = MaskEngine.classifySkinExposureInvariant(r, g, b)
            val y = i / width
            val x = i % width
            val inCenterBand = x > width * 0.18f && x < width * 0.82f && y > height * 0.10f && y < height * 0.78f
            if (strictSkin > 0.35f || (inCenterBand && l in 0.08f..0.68f && chroma in 0.10f..0.55f && r >= b * 0.78f && strictSkin > 0.1f)) {
                faceR += r; faceG += g; faceB += b; faceCount++
            }
        }

        // Compute Shades-of-Grey vector
        val sogR = p6R.pow(1.0 / 6.0).toFloat()
        val sogG = p6G.pow(1.0 / 6.0).toFloat()
        val sogB = p6B.pow(1.0 / 6.0).toFloat()
        val sogWarmth = rbToWarmth(sogR, sogB)
        val sogTint = gToTint(sogR, sogG, sogB)

        // Neutral surface cue
        val hasNeut = neutCount > max(12, n / 40)
        val neutWarmth = if (hasNeut) rbToWarmth((neutR / neutCount).toFloat(), (neutB / neutCount).toFloat()) else sogWarmth
        val neutTint = if (hasNeut) gToTint((neutR / neutCount).toFloat(), (neutG / neutCount).toFloat(), (neutB / neutCount).toFloat()) else sogTint

        // White-patch cue
        val hasWp = wpCount > max(8, n / 80)
        val wpWarmth = if (hasWp) rbToWarmth((wpR / wpCount).toFloat(), (wpB / wpCount).toFloat()) else sogWarmth
        val wpTint = if (hasWp) gToTint((wpR / wpCount).toFloat(), (wpG / wpCount).toFloat(), (wpB / wpCount).toFloat()) else sogTint

        // Histogram skew across p25 / p50 / p82
        rVals.sort(); gVals.sort(); bVals.sort()
        val idxs = intArrayOf((n * 0.25f).toInt().coerceIn(0, n - 1), (n * 0.50f).toInt().coerceIn(0, n - 1), (n * 0.82f).toInt().coerceIn(0, n - 1))
        var histWarmth = 0f
        var histTint = 0f
        for (idx in idxs) {
            histWarmth += rbToWarmth(rVals[idx], bVals[idx])
            histTint += gToTint(rVals[idx], gVals[idx], bVals[idx])
        }
        histWarmth /= 3f
        histTint /= 3f

        // Blend global cues
        var warmth = sogWarmth * 0.28f + neutWarmth * 0.32f + wpWarmth * 0.16f + histWarmth * 0.24f
        var tint = sogTint * 0.25f + neutTint * 0.32f + wpTint * 0.18f + histTint * 0.25f

        // Cast-tolerant face skin anchor override/refinement
        val usedFaceAnchor = faceCount >= max(20, n / 60)
        var detectedCast = "neutral"
        if (usedFaceAnchor) {
            val fr = (faceR / faceCount).toFloat()
            val fg = (faceG / faceCount).toFloat()
            val fb = (faceB / faceCount).toFloat()
            val sum = max(fr + fg + fb, 1e-4f)
            val cr = fr / sum
            val cg = fg / sum
            val cb = fb / sum

            // Ideal neutral-daylight skin chromaticity anchor (~r=0.43, g=0.33, b=0.24)
            val rbError = (cr - cb) - (0.43f - 0.24f)
            val gError = cg - 0.33f

            when {
                cb > cr * 0.88f || rbError < -0.07f -> {
                    detectedCast = "blue cast on face"
                    val faceWarmthFix = (-rbError * 195f).coerceIn(12f, MAX_WARMTH)
                    warmth = warmth * 0.35f + faceWarmthFix * 0.65f
                }
                rbError > 0.18f -> {
                    detectedCast = "orange cast on face"
                    val faceWarmthFix = (-rbError * 160f).coerceIn(-MAX_WARMTH, -10f)
                    warmth = warmth * 0.35f + faceWarmthFix * 0.65f
                }
                gError > 0.032f -> {
                    detectedCast = "green cast on face"
                    val faceTintFix = (gError * 460f).coerceIn(10f, MAX_TINT)
                    tint = tint * 0.35f + faceTintFix * 0.65f
                }
                gError < -0.035f -> {
                    detectedCast = "magenta cast on face"
                    val faceTintFix = (gError * 420f).coerceIn(-MAX_TINT, -10f)
                    tint = tint * 0.35f + faceTintFix * 0.65f
                }
            }
        }

        // Soft cap to ±72 warmth / ±52 tint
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

    /** Positive return means image is too blue (needs +warmth). */
    private fun rbToWarmth(r: Float, b: Float): Float {
        val ratio = (b - r) / max(r + b, 1e-4f)
        return (ratio * 155f).coerceIn(-MAX_WARMTH, MAX_WARMTH)
    }

    /** Positive return means image has excess green (needs +magenta tint). */
    private fun gToTint(r: Float, g: Float, b: Float): Float {
        val rbAvg = (r + b) * 0.5f
        val diff = (g - rbAvg) / max(g + rbAvg, 1e-4f)
        return (diff * 210f).coerceIn(-MAX_TINT, MAX_TINT)
    }
}
