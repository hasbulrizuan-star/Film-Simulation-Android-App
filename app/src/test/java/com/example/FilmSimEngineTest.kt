package com.example

import com.example.camera.BurstPlanner
import com.example.camera.CompMode
import com.example.data.CopyField
import com.example.data.CopySettingsMask
import com.example.data.CurvePoint
import com.example.data.EditParams
import com.example.data.FilmSimProfile
import com.example.data.LocalMask
import com.example.data.MaskType
import com.example.data.SelectiveCopyPaste
import com.example.editor.auto.AutoEditEngine
import com.example.editor.auto.AutoWbEngine
import com.example.editor.pipeline.FilmSimLibrary
import com.example.editor.pipeline.LinearMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FilmSimEngineTest {

    @Test
    fun `zone tone curves are strictly monotonic across extreme slider values`() {
        val extremes = floatArrayOf(-1f, -0.5f, 0f, 0.5f, 1f)
        for (blacks in extremes) {
            for (shadows in extremes) {
                for (highlights in extremes) {
                    for (whites in extremes) {
                        var prev = -1f
                        for (i in 0..300) {
                            val l = i / 200f // [0.0, 1.5] linear
                            val out = LinearMath.applyZoneTone(l, blacks, shadows, highlights, whites)
                            assertTrue(
                                "Non-monotonic output at l=$l (b=$blacks s=$shadows h=$highlights w=$whites): prev=$prev out=$out",
                                out >= prev - 1e-6f,
                            )
                            prev = out
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `midtones 0_19 to 0_36 linear stay untouched by shadows and highlights sliders`() {
        val testMidtones = floatArrayOf(0.19f, 0.22f, 0.25f, 0.30f, 0.36f)
        for (l in testMidtones) {
            val outLift = LinearMath.applyZoneTone(l, blacksNorm = 0f, shadowsNorm = 1f, highlightsNorm = -1f, whitesNorm = 0f)
            val outDark = LinearMath.applyZoneTone(l, blacksNorm = 0f, shadowsNorm = -1f, highlightsNorm = 1f, whitesNorm = 0f)
            assertEquals("Midtone $l altered by lifted shadows/recovered highlights", l, outLift, 1e-5f)
            assertEquals("Midtone $l altered by darkened shadows/boosted highlights", l, outDark, 1e-5f)
        }
    }

    @Test
    fun `tone curve Fritsch-Carlson LUT preserves strict monotonicity`() {
        val pts = listOf(
            CurvePoint(0f, 0.05f),
            CurvePoint(0.25f, 0.18f),
            CurvePoint(0.55f, 0.62f),
            CurvePoint(0.8f, 0.85f),
            CurvePoint(1f, 0.96f),
        )
        val lut = LinearMath.buildCurveLut(pts, 256)
        for (i in 1 until lut.size) {
            assertTrue("LUT inverted at $i: ${lut[i - 1]} -> ${lut[i]}", lut[i] >= lut[i - 1] - 1e-6f)
        }
    }

    @Test
    fun `face aware auto edit lifts underexposed face and protects overblown skin`() {
        val w = 80
        val h = 80

        // Underexposed face patch centered in a dark scene
        val under = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = (y * w + x) * 3
                val isFace = x in 26..54 && y in 18..48
                if (isFace) {
                    under[i] = 0.14f; under[i + 1] = 0.095f; under[i + 2] = 0.072f
                } else {
                    under[i] = 0.03f; under[i + 1] = 0.03f; under[i + 2] = 0.035f
                }
            }
        }
        val underRes = AutoEditEngine.analyzeLinear(under, w, h)
        assertTrue("Expected face detected in underexposed portrait", underRes.faceDetected)
        assertTrue("Expected positive EV lift on underexposed face, got ${underRes.exposure}", underRes.exposure > 0.4f)
        assertTrue("Expected dark object anchor detected", underRes.darkAnchorFound)

        // Overblown highlight face patch
        val over = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = (y * w + x) * 3
                val isFace = x in 26..54 && y in 18..48
                if (isFace) {
                    over[i] = 0.96f; over[i + 1] = 0.78f; over[i + 2] = 0.65f
                } else {
                    over[i] = 0.25f; over[i + 1] = 0.25f; over[i + 2] = 0.25f
                }
            }
        }
        val overRes = AutoEditEngine.analyzeLinear(over, w, h)
        assertTrue("Expected highlight recovery negative on overblown face", overRes.highlights < -10f)
    }

    @Test
    fun `multi cue auto wb detects casts respects soft caps and identifies balanced scene`() {
        val w = 64
        val h = 64

        // Neutral gray balanced image
        val balanced = FloatArray(w * h * 3) { 0.22f }
        val balRes = AutoWbEngine.analyzeLinear(balanced, w, h)
        assertTrue("Neutral image should report Already balanced, got ${balRes.diagnosis}", balRes.alreadyBalanced)

        // Strong blue-cast image
        val blueCast = FloatArray(w * h * 3)
        for (i in 0 until w * h) {
            blueCast[i * 3] = 0.14f
            blueCast[i * 3 + 1] = 0.20f
            blueCast[i * 3 + 2] = 0.42f
        }
        val blueRes = AutoWbEngine.analyzeLinear(blueCast, w, h)
        assertFalse(blueRes.alreadyBalanced)
        assertTrue("Blue cast should apply positive warmth fix, got ${blueRes.warmth}", blueRes.warmth > 15f)
        assertTrue("Warmth must respect ±72 soft cap", abs(blueRes.warmth) <= AutoWbEngine.MAX_WARMTH)
        assertTrue("Tint must respect ±52 soft cap", abs(blueRes.tint) <= AutoWbEngine.MAX_TINT)
    }

    @Test
    fun `selective copy paste copies only selected fields and deep clones masks`() {
        val srcMask = LocalMask(name = "Sky", type = MaskType.SKY, exposure = -0.8f, dehaze = 30f)
        val source = EditParams(
            filmSim = FilmSimProfile.VELVIA_50,
            exposure = 1.25f,
            warmth = 24f,
            tint = -10f,
            pureDenoise = 65f,
            masks = listOf(srcMask),
        )
        val target = EditParams(
            filmSim = FilmSimProfile.PORTRA_400,
            exposure = -0.3f,
            warmth = 0f,
            tint = 0f,
            pureDenoise = 10f,
            masks = emptyList(),
        )

        // WB only preset
        val wbOnly = SelectiveCopyPaste.apply(source, target, CopySettingsMask(CopySettingsMask.PRESET_WB_ONLY))
        assertEquals(24f, wbOnly.warmth, 1e-4f)
        assertEquals(-10f, wbOnly.tint, 1e-4f)
        assertEquals(FilmSimProfile.PORTRA_400, wbOnly.filmSim)
        assertEquals(-0.3f, wbOnly.exposure, 1e-4f)
        assertTrue(wbOnly.masks.isEmpty())

        // All preset deep-clones masks with fresh unique IDs
        val copiedAll = SelectiveCopyPaste.apply(source, target, CopySettingsMask(CopyField.entries.toSet()))
        assertEquals(FilmSimProfile.VELVIA_50, copiedAll.filmSim)
        assertEquals(1, copiedAll.masks.size)
        assertNotEquals("Copied mask must deep-clone with unique ID", srcMask.id, copiedAll.masks.first().id)
        assertEquals(-0.8f, copiedAll.masks.first().exposure, 1e-4f)
    }

    @Test
    fun `burst planner deduplicates 0 EV base frame and cube LUT parses cleanly`() {
        val hdr5 = BurstPlanner.plan(CompMode.HDR, 5)
        assertEquals(5, hdr5.size)
        assertEquals(1, hdr5.count { it.isBaseFrame })
        assertEquals(0f, hdr5.first { it.isBaseFrame }.evOffset, 1e-4f)

        val cubeText = """
            TITLE "Identity 2x2x2"
            LUT_3D_SIZE 2
            0 0 0
            1 0 0
            0 1 0
            1 1 0
            0 0 1
            1 0 1
            0 1 1
            1 1 1
        """.trimIndent()
        val lut = FilmSimLibrary.parseCubeLut(cubeText)
        assertNotNull(lut)
        val mid = lut!!.sample(0.5f, 0.5f, 0.5f)
        assertEquals(0.5f, mid[0], 1e-3f)
        assertEquals(0.5f, mid[1], 1e-3f)
        assertEquals(0.5f, mid[2], 1e-3f)
    }
}
