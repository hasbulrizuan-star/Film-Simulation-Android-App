package com.example

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.example.data.AspectPreset
import com.example.data.BrushStroke
import com.example.data.ColorGrading
import com.example.data.ColorWheelValue
import com.example.data.CropSettings
import com.example.data.CurvePoint
import com.example.data.EditParams
import com.example.data.EditParamsSerializer
import com.example.data.FilmSimProfile
import com.example.data.HslAdjustment
import com.example.data.HslBand
import com.example.data.LocalMask
import com.example.data.MaskType
import com.example.data.ToneCurves
import com.example.editor.auto.AutoEditEngine
import com.example.editor.auto.AutoWbEngine
import com.example.editor.pipeline.LinearEditProcessor
import com.example.editor.pipeline.SafeBitmapDecoder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FilmSimCrashRegressionTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `EditParamsSerializer round-trips all fields enums brush pairs and survives NaN and malformed json`() {
        val original = EditParams(
            filmSim = FilmSimProfile.CINESTILL_800T,
            filmSimStrength = 82f,
            customLutName = "TealOrange",
            customLutPath = "content://lut/test.cube",
            customLutStrength = 65f,
            exposure = 0.75f,
            contrast = 22f,
            highlights = -45f,
            shadows = 38f,
            whites = 15f,
            blacks = -18f,
            toneCurves = ToneCurves(
                master = listOf(CurvePoint(0f, 0.04f), CurvePoint(0.5f, 0.56f), CurvePoint(1f, 0.96f)),
            ),
            warmth = -12f,
            tint = 8f,
            vibrance = 14f,
            saturation = -6f,
            blackAndWhite = false,
            hsl = HslBand.entries.associateWith { HslAdjustment(hue = 5f, saturation = -4f, luminance = 3f) },
            colorGrading = ColorGrading(
                shadows = ColorWheelValue(210f, 0.2f, -0.05f),
                midtones = ColorWheelValue(35f, 0.1f, 0.0f),
                highlights = ColorWheelValue(48f, 0.15f, 0.04f),
                balance = 12f,
            ),
            pureDenoise = 42f,
            pureDetail = 28f,
            crop = CropSettings(
                left = 0.05f,
                top = 0.05f,
                right = 0.95f,
                bottom = 0.90f,
                rotationDeg = 90,
                straightenDeg = 2.5f,
                flipHorizontal = true,
                aspectPreset = AspectPreset.RATIO_4_5,
            ),
            masks = listOf(
                LocalMask(
                    name = "Brush 1",
                    type = MaskType.BRUSH,
                    brushStrokes = listOf(
                        BrushStroke(
                            points = listOf(0.2f to 0.3f, 0.4f to 0.5f),
                            radius = 0.12f,
                            erase = false,
                        ),
                    ),
                    exposure = -0.6f,
                ),
            ),
        )

        val json = EditParamsSerializer.toJson(original)
        val decoded = EditParamsSerializer.fromJson(json)
        assertNotNull(decoded)
        assertEquals(FilmSimProfile.CINESTILL_800T, decoded!!.filmSim)
        assertEquals(0.75f, decoded.exposure, 1e-4f)
        assertEquals(90, decoded.crop.rotationDeg)
        assertTrue(decoded.crop.flipHorizontal)
        assertEquals(AspectPreset.RATIO_4_5, decoded.crop.aspectPreset)
        assertEquals(5f, decoded.hsl[HslBand.ORANGE]!!.hue, 1e-4f)
        assertEquals(1, decoded.masks.size)
        assertEquals(2, decoded.masks.first().brushStrokes.first().points.size)
        assertEquals(0.2f, decoded.masks.first().brushStrokes.first().points[0].first, 1e-4f)

        // NaN/Infinity must serialize safely instead of collapsing to "{}"
        val nanParams = original.copy(exposure = Float.NaN, warmth = Float.POSITIVE_INFINITY)
        val nanJson = EditParamsSerializer.toJson(nanParams)
        val nanDecoded = EditParamsSerializer.fromJson(nanJson)
        assertNotNull(nanDecoded)
        assertEquals(0f, nanDecoded!!.exposure, 1e-4f)
        assertEquals(0f, nanDecoded.warmth, 1e-4f)

        // Malformed JSON returns null cleanly
        assertNull(EditParamsSerializer.fromJson("{broken json"))
    }

    @Test
    fun `LinearEditProcessor renders RGB_565 tiny bitmaps all FilmSims all MaskTypes and extreme settings safely`() = runTest {
        val tiny1x1 = Bitmap.createBitmap(1, 1, Bitmap.Config.RGB_565).apply { eraseColor(Color.rgb(180, 120, 90)) }
        val tiny2x2 = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(60, 140, 210)) }
        val small8x8 = Bitmap.createBitmap(8, 8, Bitmap.Config.RGB_565).apply { eraseColor(Color.rgb(200, 150, 115)) }

        // Test 1x1 RGB_565 & 2x2 ARGB_8888
        for (bmp in listOf(tiny1x1, tiny2x2)) {
            val res = LinearEditProcessor.renderBitmap(
                source = bmp,
                params = EditParams(
                    exposure = 4f,
                    contrast = 100f,
                    highlights = -100f,
                    shadows = 100f,
                    whites = 100f,
                    blacks = -100f,
                    pureDenoise = 100f,
                    pureDetail = 100f,
                    clarity = 100f,
                    texture = 100f,
                    halation = 100f,
                    bloom = 100f,
                    bokeh = 100f,
                    vignetteAmount = -100f,
                    filmGrain = 100f,
                    crop = CropSettings(left = 0.2f, top = 0.2f, right = 0.9f, bottom = 0.9f, rotationDeg = 90, straightenDeg = 12f, flipHorizontal = true),
                ),
            )
            assertFalse(res.bitmap.isRecycled)
            assertTrue(res.histogram.luma.all { it.isFinite() })
        }

        // All 9 Film Sims
        for (sim in FilmSimProfile.entries) {
            val res = LinearEditProcessor.renderBitmap(small8x8, EditParams(filmSim = sim, filmSimStrength = 100f))
            assertFalse(res.bitmap.isRecycled)
        }

        // All 11 Mask Types
        for (type in MaskType.entries) {
            val mask = LocalMask(
                name = type.label,
                type = type,
                exposure = 0.8f,
                brushStrokes = if (type == MaskType.BRUSH) listOf(BrushStroke(listOf(0.5f to 0.5f), 0.3f)) else emptyList(),
            )
            val res = LinearEditProcessor.renderBitmap(
                small8x8,
                EditParams(masks = listOf(mask)),
                showMaskOverlayId = mask.id,
            )
            assertFalse(res.bitmap.isRecycled)
        }

        // AutoEdit & AutoWb must not crash on 1x1 RGB_565
        val autoRes = AutoEditEngine.analyzeBitmap(tiny1x1)
        assertTrue(autoRes.exposure.isFinite())
        val wbRes = AutoWbEngine.analyzeBitmap(tiny1x1)
        assertTrue(wbRes.warmth.isFinite())

        // SafeBitmapDecoder computes downsampling factor for 50 MP image
        val sample = SafeBitmapDecoder.computeInSampleSize(8640, 5760, 1280)
        assertTrue("Expected inSampleSize >= 4 for 50MP image, got $sample", sample >= 4)
    }

    @Test
    fun `MainActivity navigation tabs editor controls masks and modals do not crash`() {
        composeRule.waitForIdle()

        // Exercise Editor tabs & Auto/Mask controls
        composeRule.onNodeWithTag("auto_edit_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("auto_wb_button").performClick()
        composeRule.waitForIdle()

        for (tab in listOf("light", "color", "detail", "effects", "masks", "optics", "crop", "film")) {
            composeRule.onNodeWithTag("editor_tabs_row")
                .performScrollToNode(hasTestTag("tab_$tab"))
            composeRule.onNodeWithTag("tab_$tab").performClick()
            composeRule.waitForIdle()
        }

        // Add & delete a local mask
        composeRule.onNodeWithTag("editor_tabs_row")
            .performScrollToNode(hasTestTag("tab_masks"))
        composeRule.onNodeWithTag("tab_masks").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mask_types_row")
            .performScrollToNode(hasTestTag("add_mask_sky"))
        composeRule.onNodeWithTag("add_mask_sky").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mask_overlay_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("delete_mask_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Copy & Export modals
        composeRule.onNodeWithTag("editor_copy_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()

        // Undo / Redo / Reset
        composeRule.onNodeWithTag("editor_undo_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_reset_button").performClick()
        composeRule.waitForIdle()

        // Switch through all 4 top-level destinations (Camera -> Sony Sync -> Batch -> Darkroom)
        composeRule.onNodeWithTag("nav_camera").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_sony").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_batch").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("batch_save_recipe_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_editor").performClick()
        composeRule.waitForIdle()
    }
}
