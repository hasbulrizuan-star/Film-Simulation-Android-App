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

    @Test
    fun `sunset and golden hour scenes stay rich and moody without bleached skies`() {
        val w = 80; val h = 80
        val sunset = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                if (y < 44) {
                    // Rich warm orange/gold upper sky
                    val grad = 1f - (y / 44f) * 0.35f
                    sunset[p] = 0.85f * grad; sunset[p + 1] = 0.30f * grad; sunset[p + 2] = 0.08f * grad
                } else {
                    // Dark foreground silhouette
                    sunset[p] = 0.025f; sunset[p + 1] = 0.020f; sunset[p + 2] = 0.025f
                }
            }
        }
        val ae = AutoEditEngine.analyzeLinear(sunset, w, h)
        assertEquals(AutoEditEngine.SceneType.SUNSET, ae.sceneType)
        assertTrue("Sunset EV must not bleach sky, got ${ae.exposure}", ae.exposure <= 0.35f)
        assertTrue("Sunset must recover highlights, got ${ae.highlights}", ae.highlights <= -28f)
        assertEquals("Sunset must keep whites neutral", 0f, ae.whites, 1e-4f)
        assertTrue("Sunset must keep silhouettes moody, got shadows=${ae.shadows}", ae.shadows <= 20f)
    }

    @Test
    fun `low-key spotlight scenes preserve dark drama and protect bright subject highlights`() {
        val w = 80; val h = 80
        val buf = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                val inSpot = hypot(x - 40f, y - 40f) < 15f // ~8.8% bright spotlight -> pushes p95 >= 0.42
                if (inSpot) {
                    buf[p] = 0.65f; buf[p + 1] = 0.68f; buf[p + 2] = 0.72f
                } else {
                    buf[p] = 0.015f; buf[p + 1] = 0.015f; buf[p + 2] = 0.020f
                }
            }
        }
        val ae = AutoEditEngine.analyzeLinear(buf, w, h)
        assertEquals(AutoEditEngine.SceneType.LOW_KEY, ae.sceneType)
        assertTrue("Low-key EV must stay restrained, got ${ae.exposure}", ae.exposure <= 0.45f)
        assertTrue("Low-key must protect spotlight highlights, got ${ae.highlights}", ae.highlights <= -48f)
        assertEquals("Low-key must not crush blacks", 0f, ae.blacks, 1e-4f)
    }

    @Test
    fun `already balanced general scene receives subtle restraint and highlight clip guard caps p98`() {
        val w = 80; val h = 80
        // Balanced neutral textured frame (p50 ~ 0.20, p15 > 0.04, p98 < 0.96)
        val balanced = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                val v = 0.10f + 0.20f * (y.toFloat() / h) + 0.02f * sin(x * 0.3f)
                balanced[p] = v; balanced[p + 1] = v; balanced[p + 2] = v
            }
        }
        val balAe = AutoEditEngine.analyzeLinear(balanced, w, h)
        assertEquals(AutoEditEngine.SceneType.GENERAL, balAe.sceneType)
        assertTrue("Balanced EV should be minimal, got ${balAe.exposure}", abs(balAe.exposure) <= 0.15f)
        assertTrue("Balanced contrast should stay subtle, got ${balAe.contrast}", balAe.contrast <= 8f)
        assertTrue("Balanced shadows should stay subtle, got ${balAe.shadows}", balAe.shadows <= 8f)
        assertEquals("Balanced whites should remain 0", 0f, balAe.whites, 1e-4f)

        // Bright specular frame where p98 is high (1.15) while median is moderate (0.14)
        val highContrast = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                val isBright = y < 12 && x < 24 // ~4.5% bright sky/specular patch
                val v = if (isBright) 1.15f else 0.14f
                highContrast[p] = v; highContrast[p + 1] = v; highContrast[p + 2] = v
            }
        }
        val hcAe = AutoEditEngine.analyzeLinear(highContrast, w, h)
        val simP98 = LinearMath.applyContrast(
            LinearMath.applyZoneTone(
                lIn = 1.15f * 2f.pow(hcAe.exposure),
                blacksNorm = 0f,
                shadowsNorm = hcAe.shadows / 100f,
                highlightsNorm = hcAe.highlights / 100f,
                whitesNorm = hcAe.whites / 100f,
            ),
            hcAe.contrast / 100f,
        )
        assertTrue("Highlight-clip guard must keep simulated p98 safe, got $simP98", simP98 <= 1.00f)
    }

    @Test
    fun `AutoEditResult applyTo blends smoothly across 0 50 and 100 percent strength`() {
        val base = EditParams(exposure = 0.2f, contrast = 10f, shadows = 0f, highlights = 0f)
        val ae = AutoEditEngine.AutoEditResult(
            exposure = 1.0f,
            contrast = 30f,
            highlights = -40f,
            shadows = 20f,
            whites = 10f,
            blacks = -12f,
            clarity = 16f,
            vibrance = 14f,
            saturation = 4f,
            dehaze = 8f,
            faceDetected = false,
            faceState = AutoEditEngine.FaceExposureState.NONE,
            skinToneBand = null,
            sceneType = AutoEditEngine.SceneType.GENERAL,
            darkAnchorFound = false,
            projectedSkinSrgb = null,
            diagnosis = "Test",
        )
        val s0 = ae.applyTo(base, 0f)
        assertEquals(base.exposure, s0.exposure, 1e-4f)
        assertEquals(base.contrast, s0.contrast, 1e-4f)
        assertEquals(base.highlights, s0.highlights, 1e-4f)

        val s50 = ae.applyTo(base, 0.5f)
        assertEquals(0.6f, s50.exposure, 1e-4f)
        assertEquals(20f, s50.contrast, 1e-4f)
        assertEquals(-20f, s50.highlights, 1e-4f)
        assertEquals(10f, s50.shadows, 1e-4f)
        assertEquals(-6f, s50.blacks, 1e-4f)

        val s100 = ae.applyTo(base, 1f)
        assertEquals(1.0f, s100.exposure, 1e-4f)
        assertEquals(30f, s100.contrast, 1e-4f)
        assertEquals(-40f, s100.highlights, 1e-4f)
    }

    @Test
    fun `white cat in front of saturated blue or red wall never turns orange or cyan`() {
        val w = 100; val h = 100

        // Case 1: Pure white cat (~6% of frame) in front of a massive saturated blue wall (~94%)
        val blueWallCat = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                val isCat = hypot(x - 50f, y - 56f) < 14f // ~6.1% of frame
                if (isCat) {
                    blueWallCat[p] = 0.68f; blueWallCat[p + 1] = 0.68f; blueWallCat[p + 2] = 0.69f
                } else {
                    blueWallCat[p] = 0.08f; blueWallCat[p + 1] = 0.22f; blueWallCat[p + 2] = 0.62f
                }
            }
        }
        val wb1 = AutoWbEngine.analyzeLinear(blueWallCat, w, h)
        assertTrue(
            "White cat on blue wall must NOT turn orange! got warmth=${wb1.warmth}, tint=${wb1.tint} (${wb1.diagnosis})",
            abs(wb1.warmth) <= 6f && abs(wb1.tint) <= 6f,
        )

        // Case 2: White cat with subtle cool ambient blue bounce (chroma ~0.21) on saturated blue wall
        val bouncedCat = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                val isCat = hypot(x - 50f, y - 56f) < 14f
                if (isCat) {
                    bouncedCat[p] = 0.52f; bouncedCat[p + 1] = 0.57f; bouncedCat[p + 2] = 0.66f
                } else {
                    bouncedCat[p] = 0.07f; bouncedCat[p + 1] = 0.20f; bouncedCat[p + 2] = 0.60f
                }
            }
        }
        val wb2 = AutoWbEngine.analyzeLinear(bouncedCat, w, h)
        assertTrue(
            "Cool-bounced white cat on blue wall must stay restrained (never +60 orange), got warmth=${wb2.warmth}, tint=${wb2.tint} (${wb2.diagnosis})",
            wb2.warmth in -5f..22f && abs(wb2.tint) <= 16f,
        )

        // Case 3: Pure white cat in front of a massive warm red/orange wall
        val redWallCat = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = (y * w + x) * 3
                val isCat = hypot(x - 50f, y - 56f) < 14f
                if (isCat) {
                    redWallCat[p] = 0.68f; redWallCat[p + 1] = 0.67f; redWallCat[p + 2] = 0.66f
                } else {
                    redWallCat[p] = 0.62f; redWallCat[p + 1] = 0.16f; redWallCat[p + 2] = 0.08f
                }
            }
        }
        val wb3 = AutoWbEngine.analyzeLinear(redWallCat, w, h)
        assertTrue(
            "White cat on red wall must NOT turn cyan! got warmth=${wb3.warmth}, tint=${wb3.tint} (${wb3.diagnosis})",
            abs(wb3.warmth) <= 6f && abs(wb3.tint) <= 6f,
        )
    }

    @Test
    fun `severely crushed or hard-clipped face falls back to highlight priority instead of weird skin tones`() {
        val w = 80; val h = 80

        // 1. Severely underexposed crushed face (~-4.5 EV) with bright window highlight
        val crushed = makePortrait(w, h, r = 0.018f, g = 0.0115f, b = 0.0082f, bg = 0.02f, hair = 0.004f)
        // Bright window patch along top border
        for (y in 0 until 12) for (x in 0 until 32) {
            val p = (y * w + x) * 3
            crushed[p] = 0.92f; crushed[p + 1] = 0.92f; crushed[p + 2] = 0.95f
        }
        val crushedAe = AutoEditEngine.analyzeLinear(crushed, w, h)
        assertTrue("Face should still be detected", crushedAe.faceDetected)
        assertEquals(AutoEditEngine.FaceRecoveryMode.HIGHLIGHT_FALLBACK_UNDEREXPOSED, crushedAe.faceRecoveryMode)
        assertTrue("Should protect window highlights instead of slamming +2.2 EV, got ${crushedAe.exposure}", crushedAe.exposure <= 0.95f)
        assertTrue("Should apply highlight protection, got ${crushedAe.highlights}", crushedAe.highlights <= -30f)

        // 2. Hard-clipped 8-bit/sensor overexposed face (channels pinned at 1.0 wall)
        val clipped = makePortrait(w, h, r = 1.0f, g = 0.96f, b = 0.92f, bg = 0.98f, hair = 0.35f)
        for (y in 20..50) for (x in 26..54) {
            val p = (y * w + x) * 3
            clipped[p] = 1.0f
            clipped[p + 1] = 0.95f
            clipped[p + 2] = 0.90f
        }
        val clippedAe = AutoEditEngine.analyzeLinear(clipped, w, h)
        assertTrue("Face should still be detected", clippedAe.faceDetected)
        assertEquals(AutoEditEngine.FaceRecoveryMode.HIGHLIGHT_FALLBACK_OVEREXPOSED, clippedAe.faceRecoveryMode)
        assertTrue("Should prioritize highlight pullback, got highlights=${clippedAe.highlights}", clippedAe.highlights <= -60f)
        assertTrue("Should gently restrain saturation to avoid orange-peel clipping, got ${clippedAe.saturation}", clippedAe.saturation <= 0f)

        // 3. Normal recoverable portrait still prioritizes face FIRST
        val normalFair = makePortrait(w, h, r = 0.56f * 0.5f, g = 0.36f * 0.5f, b = 0.26f * 0.5f, bg = 0.18f, hair = 0.03f)
        val normalAe = AutoEditEngine.analyzeLinear(normalFair, w, h)
        assertEquals(AutoEditEngine.FaceRecoveryMode.FACE_PRIMARY, normalAe.faceRecoveryMode)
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
