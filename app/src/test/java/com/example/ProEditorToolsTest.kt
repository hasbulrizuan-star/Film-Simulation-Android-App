package com.example

import android.graphics.Bitmap
import android.graphics.Color
import com.example.data.CurvePoint
import com.example.editor.metadata.ExifReader
import com.example.ui.components.MAX_TONE_CURVE_POINTS
import com.example.ui.components.addToneCurvePoint
import com.example.ui.components.removeToneCurvePoint
import com.example.data.EditParams
import com.example.data.FilmSimProfile
import com.example.data.LocalMask
import com.example.data.MaskType
import com.example.ui.components.formatSliderRawNumber
import com.example.ui.components.parseSliderNumericInput
import com.example.ui.components.sliderStepSizes
import com.example.ui.editor.computeClippingOverlayBitmap
import com.example.ui.editor.summarizeEditParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProEditorToolsTest {

    @Test
    fun `clipping overlay flags crushed shadows blue blown highlights red and leaves midtones transparent`() {
        val bmp = Bitmap.createBitmap(4, 1, Bitmap.Config.ARGB_8888)
        bmp.setPixel(0, 0, Color.rgb(0, 1, 2))       // Crushed shadow
        bmp.setPixel(1, 0, Color.rgb(120, 128, 134)) // Safe midtone
        bmp.setPixel(2, 0, Color.rgb(254, 255, 253)) // Blown highlight
        bmp.setPixel(3, 0, Color.rgb(255, 200, 120)) // Saturated orange, not pure blown white

        val overlay = computeClippingOverlayBitmap(
            source = bmp,
            showShadowClip = true,
            showHighlightClip = true,
        )
        assertNotNull(overlay)
        val out = overlay!!

        val pShadow = out.getPixel(0, 0)
        assertTrue("Shadow pixel should be marked blue", Color.blue(pShadow) > Color.red(pShadow) && Color.alpha(pShadow) > 150)

        val pMid = out.getPixel(1, 0)
        assertEquals("Midtone pixel must stay transparent", 0, Color.alpha(pMid))

        val pHigh = out.getPixel(2, 0)
        assertTrue("Blown highlight should be marked red", Color.red(pHigh) > Color.blue(pHigh) && Color.alpha(pHigh) > 150)

        val pOrange = out.getPixel(3, 0)
        assertEquals("Non-white saturated pixel must stay transparent", 0, Color.alpha(pOrange))

        // Disabled overlay returns null cleanly
        assertNull(computeClippingOverlayBitmap(bmp, showShadowClip = false, showHighlightClip = false))

        // Safe midtone-only bitmap returns null cleanly
        val midOnly = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(110, 115, 120))
        }
        assertNull(computeClippingOverlayBitmap(midOnly, showShadowClip = true, showHighlightClip = true))
    }

    @Test
    fun `tone curve helpers sort added points cap max count and protect endpoints`() {
        var pts = listOf(CurvePoint(0f, 0f), CurvePoint(1f, 1f))

        // Add middle point
        pts = addToneCurvePoint(pts, 0.5f, 0.6f)
        assertEquals(3, pts.size)
        assertEquals(0.5f, pts[1].x, 1e-4f)

        // Adding unsorted earlier point keeps ascending x order
        pts = addToneCurvePoint(pts, 0.25f, 0.2f)
        assertEquals(4, pts.size)
        assertEquals(0.25f, pts[1].x, 1e-4f)
        assertEquals(0.5f, pts[2].x, 1e-4f)

        // Too close to existing point is ignored
        val unchanged = addToneCurvePoint(pts, 0.27f, 0.3f)
        assertEquals(4, unchanged.size)

        // Fill up to max points and verify cap
        pts = addToneCurvePoint(pts, 0.12f, 0.1f)
        pts = addToneCurvePoint(pts, 0.72f, 0.78f)
        pts = addToneCurvePoint(pts, 0.88f, 0.92f)
        assertEquals(MAX_TONE_CURVE_POINTS, pts.size)
        val capped = addToneCurvePoint(pts, 0.38f, 0.4f)
        assertEquals(MAX_TONE_CURVE_POINTS, capped.size)

        // Endpoints cannot be removed
        assertEquals(MAX_TONE_CURVE_POINTS, removeToneCurvePoint(pts, 0).size)
        assertEquals(MAX_TONE_CURVE_POINTS, removeToneCurvePoint(pts, pts.lastIndex).size)

        // Interior point removes cleanly
        val removed = removeToneCurvePoint(pts, 1)
        assertEquals(MAX_TONE_CURVE_POINTS - 1, removed.size)
        assertEquals(0f, removed.first().x, 1e-4f)
        assertEquals(1f, removed.last().x, 1e-4f)
    }

    @Test
    fun `ExifReader formats shutter speeds and file sizes cleanly`() {
        assertEquals("1/250s", ExifReader.formatShutter("0.004"))
        assertEquals("1/1000s", ExifReader.formatShutter("0.001"))
        assertEquals("0.5s", ExifReader.formatShutter("0.5"))
        assertEquals("2s", ExifReader.formatShutter("2.0"))
        assertEquals("—", ExifReader.formatShutter(null))
        assertEquals("—", ExifReader.formatShutter("0"))

        assertEquals("—", ExifReader.formatFileSize(-1L))
        assertEquals("512 B", ExifReader.formatFileSize(512L))
        assertEquals("2.0 KB", ExifReader.formatFileSize(2048L))
        assertEquals("24.50 MB", ExifReader.formatFileSize((24.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun `precision slider helpers parse signed decimals clamp bounds and pick step sizes`() {
        val evRange = -4f..4f
        val toneRange = -100f..100f
        val straightenRange = -15f..15f

        assertEquals(0.05f to 0.25f, sliderStepSizes(evRange))
        assertEquals(0.5f to 2.0f, sliderStepSizes(straightenRange))
        assertEquals(1f to 10f, sliderStepSizes(toneRange))

        assertEquals(-0.35f, parseSliderNumericInput("-0.35", evRange)!!, 1e-4f)
        assertEquals(1.25f, parseSliderNumericInput("+1,25", evRange)!!, 1e-4f)
        assertEquals(4f, parseSliderNumericInput("9.9", evRange)!!, 1e-4f)
        assertEquals(-100f, parseSliderNumericInput("-250", toneRange)!!, 1e-4f)

        assertNull(parseSliderNumericInput("", evRange))
        assertNull(parseSliderNumericInput("-", evRange))
        assertNull(parseSliderNumericInput("abc", evRange))
        assertNull(parseSliderNumericInput("NaN", evRange))

        assertEquals("0.35", formatSliderRawNumber(0.35f, evRange))
        assertEquals("-2.5", formatSliderRawNumber(-2.5f, straightenRange))
        assertEquals("42", formatSliderRawNumber(42.4f, toneRange))
    }

    @Test
    fun `summarizeEditParams formats concise readable edit history labels`() {
        val neutral = EditParams()
        assertEquals("Natural", summarizeEditParams(neutral))

        val rich = EditParams(
            filmSim = FilmSimProfile.CLASSIC_CHROME,
            exposure = 0.35f,
            warmth = 12f,
            tint = -4f,
            masks = listOf(LocalMask(name = "Sky 1", type = MaskType.SKY)),
        )
        val summary = summarizeEditParams(rich)
        assertTrue(summary.contains(FilmSimProfile.CLASSIC_CHROME.shortName))
        assertTrue(summary.contains("+0.35 EV"))
        assertTrue(summary.contains("W+12 T-4"))
        assertTrue(summary.contains("1 mask"))
    }
}
