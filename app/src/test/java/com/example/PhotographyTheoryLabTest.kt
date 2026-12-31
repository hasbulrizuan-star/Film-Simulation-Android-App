package com.example

import com.example.data.EditParams
import com.example.editor.auto.AutoEditEngine
import com.example.editor.auto.AutoWbEngine
import com.example.editor.pipeline.LinearEditProcessor
import com.example.editor.pipeline.LinearMath
import com.example.editor.pipeline.PureRawEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Calibrated Photography Theory Regression Suite.
 * Enforces quantitative color-science & optical physics guarantees across realistic scenes:
 * - Exposure-invariant CIE D65 L*a*b* ITA° skin classification (-2 EV to +1.8 EV).
 * - Closed-loop Auto Edit hitting exact ITA° target skin sRGB within ±0.03.
 * - False-positive rejection on uniform beige walls and night streetlamps.
 * - Natural landscape Auto WB protection (blue sky + lush foliage stays neutral).
 * - Analytical 2-stage Auto WB neutralizing tungsten, shade, green & magenta casts (< 6% error).
 * - Luma-preserving exponential white balance (0.00% drift across -100..+100).
 * - Symmetric snapshot circular Bokeh (no vertical in-place streaking).
 * - Real Brown-Conrady lens distortion & lateral chromatic aberration correction.
 * - Luminance-energy-safe PureRAW chroma reconstruction on pure saturated edges.
 */
class PhotographyTheoryLabTest {

    @Test
    fun `exposure-normalized ITA classifies Fair skin accurately across -2EV to +1_8EV and hits target sRGB`() {
        val w = 80; val h = 80
        for ((label, scale, expectedState) in listOf(
            Triple("-2 EV", 0.25f, AutoEditEngine.FaceExposureState.UNDEREXPOSED),
            Triple("0 EV", 1.0f, AutoEditEngine.FaceExposureState.NORMAL),
            Triple("+1.8 EV", 3.48f, AutoEditEngine.FaceExposureState.OVERBLOWN),
        )) {
            val buf = makePortrait(w, h, r = 0.56f * scale, g = 0.36f * scale, b = 0.26f * scale, bg = 0.18f * scale, hair = 0.03f * scale)
            val ae = AutoEditEngine.analyzeLinear(buf, w, h)
            val wb = AutoWbEngine.analyzeLinear(buf, w, h)
            assertTrue("Expected face detected at $label", ae.faceDetected)
            assertEquals("Expected Fair skin band at $label", AutoEditEngine.SkinToneBand.FAIR, ae.skinToneBand)
            assertEquals("Expected $expectedState at $label", expectedState, ae.faceState)
            assertEquals("Projected skin sRGB should hit Fair target at $label", 0.68f, ae.projectedSkinSrgb ?: 0f, 0.03f)
            assertTrue("Neutral portrait WB should stay balanced at $label, got ${wb.diagnosis}", wb.alreadyBalanced)
        }
    }

    @Test
    fun `deep skin and split-lit medium portraits protect identity and highlight headroom`() {
        val w = 80; val h = 80
        val deepBuf = makePortrait(w, h, r = 0.20f, g = 0.115f, b = 0.072f, bg = 0.14f, hair = 0.025f)
        val deepAe = AutoEditEngine.analyzeLinear(deepBuf, w, h)
        assertTrue(deepAe.faceDetected)
        assertEquals(AutoEditEngine.SkinToneBand.DEEP, deepAe.skinToneBand)
        assertEquals(0.54f, deepAe.projectedSkinSrgb ?: 0f, 0.03f)
        assertTrue("Deep skin should keep gentle blacks, got ${deepAe.blacks}", deepAe.blacks >= -18f)

        val splitBuf = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                if (x in 26..54 && y in 18..50) {
                    val mod = 0.85f + 0.15f * sin(x * 0.45f) * cos(y * 0.35f)
                    val lit = if (x < 40) 0.26f else 1.45f
                    splitBuf[p] = 0.42f * lit * mod; splitBuf[p + 1] = 0.26f * lit * mod; splitBuf[p + 2] = 0.18f * lit * mod
                } else {
                    splitBuf[p] = 0.55f; splitBuf[p + 1] = 0.72f; splitBuf[p + 2] = 0.98f
                }
            }
        }
        val splitAe = AutoEditEngine.analyzeLinear(splitBuf, w, h)
        assertTrue(splitAe.faceDetected)
        assertEquals(AutoEditEngine.SkinToneBand.MEDIUM, splitAe.skinToneBand)
        assertEquals(AutoEditEngine.FaceExposureState.SPLIT_LIT, splitAe.faceState)
        assertTrue("Split-lit portrait must strongly recover highlights, got ${splitAe.highlights}", splitAe.highlights <= -45f)
        assertTrue("Split-lit portrait must lift shadows, got ${splitAe.shadows}", splitAe.shadows >= 40f)
    }

    @Test
    fun `auto edit rejects uniform beige walls and night streetlamps while protecting snow`() {
        val w = 80; val h = 80

        // Uniform beige wall must never trigger portrait mode
        val wall = FloatArray(w * h * 3)
        for (i in 0 until w * h) {
            wall[i * 3] = 0.48f; wall[i * 3 + 1] = 0.37f; wall[i * 3 + 2] = 0.29f
        }
        assertFalse("Uniform beige wall must not be detected as face", AutoEditEngine.analyzeLinear(wall, w, h).faceDetected)

        // Night city with warm streetlamps must be NIGHT, never Portrait
        val night = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                val isLamp = hypot(x - 20f, y - 20f) < 5f || hypot(x - 60f, y - 25f) < 4f
                if (isLamp) {
                    night[p] = 1.6f; night[p + 1] = 1.25f; night[p + 2] = 0.7f
                } else {
                    night[p] = 0.015f; night[p + 1] = 0.018f; night[p + 2] = 0.028f
                }
            }
        }
        val nightAe = AutoEditEngine.analyzeLinear(night, w, h)
        assertFalse("Night streetlamps must not trigger face detection", nightAe.faceDetected)
        assertEquals(AutoEditEngine.SceneType.NIGHT, nightAe.sceneType)
        assertTrue("Night lamps must trigger highlight recovery", nightAe.highlights <= -40f)

        // High-key snow must stay bright and crisp
        val snow = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                val v = if (y > 60 && x in 30..50) 0.14f else 0.72f + 0.06f * sin(x * 0.1f)
                snow[p] = v; snow[p + 1] = v; snow[p + 2] = v * 1.02f
            }
        }
        val snowAe = AutoEditEngine.analyzeLinear(snow, w, h)
        assertEquals(AutoEditEngine.SceneType.HIGH_KEY, snowAe.sceneType)
        assertTrue("Snow must not be darkened dramatically, got ${snowAe.exposure}", snowAe.exposure >= -0.45f)
    }

    @Test
    fun `auto wb keeps foliage plus sky neutral and removes heavy casts below 6 percent residual`() {
        val w = 80; val h = 80

        // Lush foliage + blue sky must stay balanced
        val foliage = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                if (y < 20) {
                    foliage[p] = 0.26f; foliage[p + 1] = 0.46f; foliage[p + 2] = 0.78f
                } else {
                    val v = 0.7f + 0.3f * sin(x * 0.5f + y * 0.3f)
                    foliage[p] = 0.08f * v; foliage[p + 1] = 0.28f * v; foliage[p + 2] = 0.06f * v
                }
            }
        }
        val foliageWb = AutoWbEngine.analyzeLinear(foliage, w, h)
        assertTrue("Foliage+sky must stay balanced, got ${foliageWb.diagnosis}", foliageWb.alreadyBalanced)

        // Heavy illuminant casts
        val casts = listOf(
            "Tungsten" to floatArrayOf(1.65f, 1.00f, 0.52f),
            "Shade Blue" to floatArrayOf(0.55f, 0.88f, 1.58f),
            "Fluorescent Green" to floatArrayOf(0.86f, 1.32f, 0.84f),
            "Magenta" to floatArrayOf(1.22f, 0.74f, 1.18f),
        )
        for ((name, mult) in casts) {
            val buf = makePortrait(w, h, r = 0.45f, g = 0.30f, b = 0.21f, bg = 0.22f, hair = 0.04f)
            for (i in 0 until w * h) {
                buf[i * 3] *= mult[0]; buf[i * 3 + 1] *= mult[1]; buf[i * 3 + 2] *= mult[2]
            }
            val wb = AutoWbEngine.analyzeLinear(buf, w, h)
            val after = buf.copyOf()
            LinearEditProcessor.processLinearBuffer(after, w, h, EditParams(warmth = wb.warmth, tint = wb.tint))
            val bgIdx = (10 * w + 10) * 3
            val maxErr = max(
                abs(after[bgIdx] - after[bgIdx + 1]),
                max(abs(after[bgIdx + 1] - after[bgIdx + 2]), abs(after[bgIdx] - after[bgIdx + 2])),
            )
            val relErr = maxErr / max(LinearMath.luminance(after[bgIdx], after[bgIdx + 1], after[bgIdx + 2]), 1e-4f)
            assertTrue("Residual error on $name too high: ${"%.1f%%".format(relErr * 100f)} (wb=${wb.warmth},${wb.tint})", relErr < 0.06f)
        }
    }

    @Test
    fun `optical pipeline guarantees zero wb drift symmetric bokeh working optics and pureraw energy safety`() {
        // 1. WB luma drift == 0% across ±100 warmth and ±100 tint
        val l0 = 0.18f
        for (wVal in floatArrayOf(-100f, -50f, 0f, 50f, 100f)) {
            for (tVal in floatArrayOf(-100f, 0f, 100f)) {
                val buf = FloatArray(4 * 4 * 3) { l0 }
                LinearEditProcessor.processLinearBuffer(buf, 4, 4, EditParams(warmth = wVal, tint = tVal))
                val lOut = LinearMath.luminance(buf[0], buf[1], buf[2])
                assertEquals("WB luma drift at ($wVal,$tVal)", l0, lOut, 1e-4f)
            }
        }

        // 2. Bokeh vertical symmetry & horizontal spread
        val bw = 31; val bh = 31
        val bokehBuf = FloatArray(bw * bh * 3)
        val cx = 4; val cy = 15
        bokehBuf[(cy * bw + cx) * 3] = 1f; bokehBuf[(cy * bw + cx) * 3 + 1] = 1f; bokehBuf[(cy * bw + cx) * 3 + 2] = 1f
        LinearEditProcessor.processLinearBuffer(bokehBuf, bw, bh, EditParams(bokeh = 100f))
        val above = bokehBuf[((cy - 1) * bw + cx) * 3]
        val below = bokehBuf[((cy + 1) * bw + cx) * 3]
        val right = bokehBuf[(cy * bw + (cx + 1)) * 3]
        assertEquals("Bokeh must be vertically symmetric", above, below, 1e-5f)
        assertTrue("Bokeh must blur horizontally too", right > 0.005f)

        // 3. Optics sliders genuinely warp geometry & shift lateral chromatic aberration
        val ow = 40; val oh = 40
        val grid = FloatArray(ow * oh * 3)
        for (y in 0 until oh) for (x in 0 until ow) {
            val v = if (x == 6 || x == 33) 1f else 0.1f
            val p = (y * ow + x) * 3
            grid[p] = v; grid[p + 1] = v; grid[p + 2] = v
        }
        val distBuf = grid.copyOf()
        LinearEditProcessor.processLinearBuffer(distBuf, ow, oh, EditParams(lensDistortion = 80f))
        val diffDist = grid.indices.sumOf { abs(distBuf[it] - grid[it]).toDouble() }
        assertTrue("Lens distortion must measurably transform pixels", diffDist > 5.0)

        val caBuf = grid.copyOf()
        LinearEditProcessor.processLinearBuffer(caBuf, ow, oh, EditParams(chromaticAberration = 100f))
        // Sample one pixel off the line center (x=7): R and B shift in opposite directions across the step edge
        val edgeIdx = (4 * ow + 7) * 3
        assertTrue(
            "Lateral CA must shift R and B radially relative to each other, got R=${caBuf[edgeIdx]} B=${caBuf[edgeIdx + 2]}",
            abs(caBuf[edgeIdx] - caBuf[edgeIdx + 2]) > 0.05f,
        )

        // 4. PureRAW energy preservation on saturated blue/red edge
        val pw = 16; val ph = 16
        val prBuf = FloatArray(pw * ph * 3)
        for (y in 0 until ph) for (x in 0 until pw) {
            val p = (y * pw + x) * 3
            if (x < 8) { prBuf[p] = 0f; prBuf[p + 1] = 0f; prBuf[p + 2] = 0.9f }
            else { prBuf[p] = 0.9f; prBuf[p + 1] = 0f; prBuf[p + 2] = 0f }
        }
        val origL = LinearMath.luminance(prBuf[(8 * pw + 7) * 3], prBuf[(8 * pw + 7) * 3 + 1], prBuf[(8 * pw + 7) * 3 + 2])
        PureRawEngine.processInPlace(prBuf, pw, ph, pureDenoise01 = 0.8f, pureDetail01 = 0f, classicNr01 = 0f, classicCnr01 = 0.8f, classicSharpen01 = 0f)
        val newL = LinearMath.luminance(prBuf[(8 * pw + 7) * 3], prBuf[(8 * pw + 7) * 3 + 1], prBuf[(8 * pw + 7) * 3 + 2])
        assertEquals("PureRAW must not spike luminance on saturated edges", origL, newL, 0.005f)
    }

    private fun makePortrait(
        w: Int,
        h: Int,
        r: Float,
        g: Float,
        b: Float,
        bg: Float,
        hair: Float,
    ): FloatArray {
        val buf = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                val isHair = x in 24..56 && y in 12..24
                val isFace = x in 26..54 && y in 20..50
                val isShirt = x in 22..58 && y in 51..78
                when {
                    isHair -> { buf[p] = hair; buf[p + 1] = hair; buf[p + 2] = hair * 1.05f }
                    isFace -> {
                        val isEye = (x in 32..36 || x in 44..48) && y in 29..32
                        val shade = if (isEye) 0.45f else (0.90f + 0.14f * cos((x - 40f) * 0.12f) - 0.08f * ((y - 34f) / 16f).pow(2))
                        buf[p] = r * shade; buf[p + 1] = g * shade; buf[p + 2] = b * shade
                    }
                    isShirt -> { buf[p] = hair * 1.5f; buf[p + 1] = hair * 1.6f; buf[p + 2] = hair * 1.9f }
                    else -> { buf[p] = bg; buf[p + 1] = bg; buf[p + 2] = bg }
                }
            }
        }
        return buf
    }

    private fun hypot(x: Float, y: Float): Float = sqrt(x * x + y * y)
}
