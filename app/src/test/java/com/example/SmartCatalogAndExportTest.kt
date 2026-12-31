package com.example

import com.example.catalog.SmartCatalogManager
import com.example.catalog.SmartPreviewCodec
import com.example.data.EditParams
import com.example.data.RawDecodeMode
import com.example.data.ResizePreset
import com.example.editor.auto.AutoEditEngine
import com.example.editor.auto.AutoWbEngine
import com.example.editor.pipeline.LinearEditProcessor
import com.example.export.BatchExportEngine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SmartCatalogAndExportTest {

    @Test
    fun `FP16 SmartPreviewCodec roundtrip preserves HDR headroom above 1_0 and exact metadata`() {
        val tmp = File.createTempFile("test_smart_preview", ".fsp")
        try {
            val linear = floatArrayOf(
                0.0f, 0.18f, 1.0f,
                2.5f, 0.005f, 4.0f,
                0.5f, 0.5f, 0.5f,
                1.75f, 0.92f, 0.02f,
            )
            val fsp = SmartPreviewCodec.FspImage(
                width = 2,
                height = 2,
                originalWidth = 6000,
                originalHeight = 4000,
                sourceSizeBytes = 28_000_000L,
                sourceLastModified = 1_700_000_000L,
                isFullSensorLinear = true,
                linearRgb = linear,
            )
            val writtenBytes = SmartPreviewCodec.writeFsp(tmp, fsp)
            assertTrue("Expected compact .fsp payload", writtenBytes > 41L)

            val header = SmartPreviewCodec.readHeader(tmp)
            assertNotNull(header)
            assertEquals(2, header!!.width)
            assertEquals(2, header.height)
            assertEquals(6000, header.originalWidth)
            assertEquals(4000, header.originalHeight)
            assertEquals(28_000_000L, header.sourceSizeBytes)
            assertEquals(1_700_000_000L, header.sourceLastModified)
            assertTrue(header.isFullSensorLinear)

            val loaded = SmartPreviewCodec.readFsp(tmp)
            assertNotNull(loaded)
            for (i in linear.indices) {
                assertEquals(
                    "FP16 roundtrip mismatch at index $i",
                    linear[i],
                    loaded!!.linearRgb[i],
                    maxOf(0.002f, linear[i] * 0.002f),
                )
            }
            assertTrue("HDR highlight > 1.0 must survive roundtrip", loaded!!.linearRgb[3] > 2.4f)
            assertTrue("HDR highlight 4.0 must survive roundtrip", loaded.linearRgb[5] > 3.9f)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `downscaleLinearArea averages in true linear energy and scales to 2560 max edge`() {
        // 4x4 checkerboard of 0.0 and 1.0 linear -> 2x2 average must be exactly 0.50 linear
        val src = FloatArray(4 * 4 * 3)
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                val v = if ((x + y) % 2 == 0) 1.0f else 0.0f
                val p = (y * 4 + x) * 3
                src[p] = v; src[p + 1] = v; src[p + 2] = v
            }
        }
        val (dw, dh, down) = SmartPreviewCodec.downscaleLinearArea(src, 4, 4, maxEdgePx = 2)
        assertEquals(2, dw)
        assertEquals(2, dh)
        assertEquals("Linear area average must remain 0.5", 0.5f, down[0], 1e-4f)
        assertEquals(0.5f, down[3], 1e-4f)
        assertEquals(0.5f, down[6], 1e-4f)
        assertEquals(0.5f, down[9], 1e-4f)

        // Small image <= 2560 stays untouched
        val (uw, uh, same) = SmartPreviewCodec.downscaleLinearArea(src, 4, 4, maxEdgePx = SmartCatalogManager.SMART_PREVIEW_MAX_EDGE)
        assertEquals(4, uw)
        assertEquals(4, uh)
        assertArrayEquals(src, same, 0f)
    }

    @Test
    fun `smart catalog triggers 2560px proxy only for large files or high megapixel sensors`() {
        assertTrue(SmartCatalogManager.shouldBuildScaledSmartPreview(6000, 4000, 24_000_000L))
        assertTrue(SmartCatalogManager.shouldBuildScaledSmartPreview(8256, 5504, 5_000_000L))
        assertTrue(SmartCatalogManager.shouldBuildScaledSmartPreview(2000, 1500, 20_000_000L))
        assertFalse(SmartCatalogManager.shouldBuildScaledSmartPreview(2048, 1365, 3_000_000L))
    }

    @Test
    fun `RAW export strictly locks to full native sensor resolution with zero embedded preview option`() {
        // EMBEDDED_PREVIEW option must be completely removed
        assertEquals(listOf(RawDecodeMode.FULL_SENSOR), RawDecodeMode.entries)

        // RAW photos ALWAYS bypass resize presets and return null (1:1 full native sensor resolution)
        for (preset in ResizePreset.entries) {
            assertNull(
                "RAW export must never resize for preset $preset",
                BatchExportEngine.resolveEffectiveMaxEdge(isRaw = true, resizePreset = preset),
            )
        }

        // Non-RAW photos honor FULL as null (no 4096px clamp) and explicit web presets as requested
        assertNull(BatchExportEngine.resolveEffectiveMaxEdge(isRaw = false, resizePreset = ResizePreset.FULL))
        assertEquals(4096, BatchExportEngine.resolveEffectiveMaxEdge(isRaw = false, resizePreset = ResizePreset.PX_4096))
        assertEquals(2048, BatchExportEngine.resolveEffectiveMaxEdge(isRaw = false, resizePreset = ResizePreset.PX_2048))
    }

    @Test
    fun `renderLinearBuffer does not mutate catalog working buffer and preserves dimensions`() = runTest {
        val w = 16
        val h = 12
        val catalogBuf = FloatArray(w * h * 3) { 0.18f }
        val snapshot = catalogBuf.copyOf()

        val result = LinearEditProcessor.renderLinearBuffer(
            sourceLinear = catalogBuf,
            sourceWidth = w,
            sourceHeight = h,
            params = EditParams(exposure = 1.0f, contrast = 20f),
            maxEdgePx = null,
        )
        assertEquals(w, result.bitmap.width)
        assertEquals(h, result.bitmap.height)
        assertArrayEquals("Catalog working buffer must remain immutable", snapshot, catalogBuf, 0f)
        result.bitmap.recycle()
    }

    @Test
    fun `AutoEdit and AutoWb subsample 2560px smart previews accurately and keep small buffers exact`() {
        val smallW = 64
        val smallH = 48
        val small = FloatArray(smallW * smallH * 3) { 0.18f }
        val (sw, sh, same) = AutoEditEngine.downsampleForAnalysis(small, smallW, smallH, AutoEditEngine.ANALYSIS_MAX_EDGE)
        assertEquals(smallW, sw)
        assertEquals(smallH, sh)
        assertTrue(same === small)

        // Realistic 2560x1707 underexposed warm-cast Smart Preview
        val largeW = 2560
        val largeH = 1707
        val large = FloatArray(largeW * largeH * 3)
        for (i in 0 until largeW * largeH) {
            large[i * 3] = 0.08f
            large[i * 3 + 1] = 0.06f
            large[i * 3 + 2] = 0.04f
        }
        val (dw, dh, down) = AutoEditEngine.downsampleForAnalysis(large, largeW, largeH, AutoEditEngine.ANALYSIS_MAX_EDGE)
        assertEquals(256, dw)
        assertEquals(170, dh)
        assertEquals(0.08f, down[0], 1e-4f)
        assertEquals(0.06f, down[1], 1e-4f)
        assertEquals(0.04f, down[2], 1e-4f)

        val autoRes = AutoEditEngine.analyzeLinear(large, largeW, largeH)
        assertTrue("Underexposed Smart Preview should lift exposure, got ${autoRes.exposure}", autoRes.exposure > 0.5f)
        val wbRes = AutoWbEngine.analyzeLinear(large, largeW, largeH)
        assertTrue("Warm-cast Smart Preview should cool warmth, got ${wbRes.warmth}", wbRes.warmth < -5f)
    }
}
