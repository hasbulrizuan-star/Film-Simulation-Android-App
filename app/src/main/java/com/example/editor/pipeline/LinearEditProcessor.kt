package com.example.editor.pipeline

import android.graphics.Bitmap
import android.graphics.Color
import com.example.data.EditParams
import com.example.data.HslBand
import com.example.data.LocalMask
import com.example.editor.masking.MaskEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Full non-destructive linear-light editing pipeline matching both live preview and full-res export.
 * Zero 8-bit JPEG intermediates: decodes straight to linear float RGB buffers, runs all math in
 * linear space (preserving hue & preventing banding), and encodes once at the very end.
 */
object LinearEditProcessor {

    data class HistogramData(
        val r: FloatArray = FloatArray(64),
        val g: FloatArray = FloatArray(64),
        val b: FloatArray = FloatArray(64),
        val luma: FloatArray = FloatArray(64),
        val highlightClipPct: Float = 0f,
        val shadowClipPct: Float = 0f,
    )

    data class RenderResult(
        val bitmap: Bitmap,
        val histogram: HistogramData,
        val renderTimeMs: Long,
        val usedNativeEngine: Boolean,
    )

    /**
     * Converts a scene-linear float RGB buffer directly into a displayable sRGB ARGB_8888 Bitmap.
     */
    fun linearToBitmap(
        linearRgb: FloatArray,
        width: Int,
        height: Int,
        maxEdgePx: Int? = null,
    ): Bitmap {
        val (w, h, buf) = if (maxEdgePx != null && maxEdgePx > 0 && max(width, height) > maxEdgePx) {
            com.example.catalog.SmartPreviewCodec.downscaleLinearArea(linearRgb, width, height, maxEdgePx)
        } else {
            Triple(width, height, linearRgb)
        }
        val n = w * h
        val outPixels = IntArray(n)
        for (i in 0 until n) {
            val rawR = buf[i * 3]
            val rawG = buf[i * 3 + 1]
            val rawB = buf[i * 3 + 2]
            val ri = (LinearMath.linearToSrgb(if (rawR.isFinite()) rawR else 0f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val gi = (LinearMath.linearToSrgb(if (rawG.isFinite()) rawG else 0f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val bi = (LinearMath.linearToSrgb(if (rawB.isFinite()) rawB else 0f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            outPixels[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, w, 0, 0, w, h)
        }
    }

    /**
     * Renders directly from a linear floating-point RGB buffer (Smart Preview FP16 catalog or
     * full-sensor LibRaw output) with ZERO 8-bit sRGB intermediate roundtrips.
     *
     * Note: Does NOT mutate [sourceLinear].
     */
    suspend fun renderLinearBuffer(
        sourceLinear: FloatArray,
        sourceWidth: Int,
        sourceHeight: Int,
        params: EditParams,
        customLut: FilmSimLibrary.CubeLut3D? = null,
        showMaskOverlayId: String? = null,
        maxEdgePx: Int? = null,
    ): RenderResult = withContext(Dispatchers.Default) {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val startMs = System.currentTimeMillis()
        require(sourceWidth > 0 && sourceHeight > 0 && sourceLinear.size >= sourceWidth * sourceHeight * 3) {
            "Invalid linear RGB buffer dimensions"
        }

        val (width, height, workingLinear) = if (maxEdgePx != null && maxEdgePx > 0 && max(sourceWidth, sourceHeight) > maxEdgePx) {
            com.example.catalog.SmartPreviewCodec.downscaleLinearArea(sourceLinear, sourceWidth, sourceHeight, maxEdgePx)
        } else {
            Triple(sourceWidth, sourceHeight, sourceLinear.copyOf(sourceWidth * sourceHeight * 3))
        }
        val n = width * height

        ctx.ensureActive()

        val hasKotlinOnlyFeatures = params.filmSim != com.example.data.FilmSimProfile.NATURAL ||
            abs(params.warmth) > 0.5f || abs(params.tint) > 0.5f ||
            abs(params.vibrance) > 0.5f || abs(params.saturation) > 0.5f || params.blackAndWhite ||
            abs(params.clarity) > 0.5f || abs(params.texture) > 0.5f || abs(params.dehaze) > 0.5f ||
            params.filmGrain > 0.5f || params.halation > 0.5f || params.bloom > 0.5f || params.bokeh > 0.5f ||
            abs(params.vignetteAmount) > 0.5f || abs(params.lensDistortion) > 0.5f ||
            params.chromaticAberration > 0.5f || !params.toneCurves.isIdentity() ||
            params.masks.any { it.enabled } || customLut != null || showMaskOverlayId != null ||
            params.hsl.values.any { abs(it.hue) > 0.5f || abs(it.saturation) > 0.5f || abs(it.luminance) > 0.5f } ||
            params.colorGrading.shadows.saturation > 0.005f ||
            params.colorGrading.midtones.saturation > 0.005f ||
            params.colorGrading.highlights.saturation > 0.005f
        val usedNative = !hasKotlinOnlyFeatures && NativeBridge.tryProcessLinearBuffer(workingLinear, width, height, params)
        if (!usedNative) {
            processLinearBuffer(workingLinear, width, height, params, customLut, showMaskOverlayId)
        }

        ctx.ensureActive()

        // Histogram + encode row-by-row to ARGB_8888 output (lower peak RAM for 24–50 MP exports)
        val rBins = IntArray(64)
        val gBins = IntArray(64)
        val bBins = IntArray(64)
        val lBins = IntArray(64)
        var hiClip = 0
        var shClip = 0

        val outBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val rowPixels = IntArray(width)
        var rowOffset = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p3 = (rowOffset + x) * 3
                val rawR = workingLinear[p3]
                val rawG = workingLinear[p3 + 1]
                val rawB = workingLinear[p3 + 2]
                val r = LinearMath.linearToSrgb(if (rawR.isFinite()) rawR else 0f)
                val g = LinearMath.linearToSrgb(if (rawG.isFinite()) rawG else 0f)
                val b = LinearMath.linearToSrgb(if (rawB.isFinite()) rawB else 0f)
                val ri = (r * 255f + 0.5f).toInt().coerceIn(0, 255)
                val gi = (g * 255f + 0.5f).toInt().coerceIn(0, 255)
                val bi = (b * 255f + 0.5f).toInt().coerceIn(0, 255)
                val li = (0.2126f * ri + 0.7152f * gi + 0.0722f * bi).toInt().coerceIn(0, 255)

                rBins[ri shr 2]++
                gBins[gi shr 2]++
                bBins[bi shr 2]++
                lBins[li shr 2]++
                if (ri >= 253 || gi >= 253 || bi >= 253) hiClip++
                if (ri <= 2 && gi <= 2 && bi <= 2) shClip++

                rowPixels[x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
            outBitmap.setPixels(rowPixels, 0, width, 0, y, width, 1)
            rowOffset += width
        }

        val maxBin = maxOf(
            rBins.maxOrNull() ?: 1,
            gBins.maxOrNull() ?: 1,
            bBins.maxOrNull() ?: 1,
            lBins.maxOrNull() ?: 1,
            1,
        ).toFloat()

        val hist = HistogramData(
            r = FloatArray(64) { rBins[it] / maxBin },
            g = FloatArray(64) { gBins[it] / maxBin },
            b = FloatArray(64) { bBins[it] / maxBin },
            luma = FloatArray(64) { lBins[it] / maxBin },
            highlightClipPct = hiClip * 100f / max(n, 1),
            shadowClipPct = shClip * 100f / max(n, 1),
        )

        val transformed = applyCropAndGeometry(outBitmap, params)

        RenderResult(
            bitmap = transformed,
            histogram = hist,
            renderTimeMs = System.currentTimeMillis() - startMs,
            usedNativeEngine = usedNative,
        )
    }

    suspend fun renderBitmap(
        source: Bitmap,
        params: EditParams,
        customLut: FilmSimLibrary.CubeLut3D? = null,
        showMaskOverlayId: String? = null,
        maxEdgePx: Int? = null,
    ): RenderResult = withContext(Dispatchers.Default) {
        currentCoroutineContext().ensureActive()
        require(!source.isRecycled && source.width > 0 && source.height > 0) {
            "Source bitmap is recycled or empty"
        }

        val working = prepareWorkingBitmap(source, maxEdgePx)
        val width = working.width
        val height = working.height
        val linear = SafeBitmapDecoder.bitmapToLinearFloat(working)
        if (working !== source && !working.isRecycled) {
            working.recycle()
        }

        renderLinearBuffer(
            sourceLinear = linear,
            sourceWidth = width,
            sourceHeight = height,
            params = params,
            customLut = customLut,
            showMaskOverlayId = showMaskOverlayId,
            maxEdgePx = null,
        )
    }

    fun processLinearBuffer(
        linear: FloatArray,
        width: Int,
        height: Int,
        params: EditParams,
        customLut: FilmSimLibrary.CubeLut3D? = null,
        showMaskOverlayId: String? = null,
    ) {
        val n = width * height
        if (n <= 0) return

        val exposureMul = 2.0f.pow(params.exposure.coerceIn(-4f, 4f))
        val contrastNorm = params.contrast / 100f
        val highlightsNorm = params.highlights / 100f
        val shadowsNorm = params.shadows / 100f
        val whitesNorm = params.whites / 100f
        val blacksNorm = params.blacks / 100f

        // Luma-preserving exponential Von Kries white balance gains (0% neutral gray drift)
        val wb = LinearMath.wbGains(params.warmth, params.tint)
        val wbR = wb[0]
        val wbG = wb[1]
        val wbB = wb[2]

        val satMul = 1f + params.saturation / 100f
        val vibNorm = params.vibrance / 100f
        val dehazeNorm = params.dehaze / 100f
        val clarityNorm = params.clarity / 100f
        val textureNorm = params.texture / 100f
        val filmSimStr = params.filmSimStrength / 100f
        val lutStr = params.customLutStrength / 100f

        val hasCurves = !params.toneCurves.isIdentity()
        val masterLut = if (hasCurves) LinearMath.buildCurveLut(params.toneCurves.master) else null
        val redLut = if (hasCurves) LinearMath.buildCurveLut(params.toneCurves.red) else null
        val greenLut = if (hasCurves) LinearMath.buildCurveLut(params.toneCurves.green) else null
        val blueLut = if (hasCurves) LinearMath.buildCurveLut(params.toneCurves.blue) else null

        val hasHsl = params.hsl.values.any { abs(it.hue) > 0.5f || abs(it.saturation) > 0.5f || abs(it.luminance) > 0.5f }
        val cg = params.colorGrading
        val hasGrading = cg.shadows.saturation > 0.005f || cg.midtones.saturation > 0.005f || cg.highlights.saturation > 0.005f ||
            abs(cg.shadows.luminance) > 0.005f || abs(cg.midtones.luminance) > 0.005f || abs(cg.highlights.luminance) > 0.005f
        val sRgb = wheelToRgb(cg.shadows.hueDeg, cg.shadows.saturation)
        val mRgb = wheelToRgb(cg.midtones.hueDeg, cg.midtones.saturation)
        val hRgb = wheelToRgb(cg.highlights.hueDeg, cg.highlights.saturation)
        val balanceShift = cg.balance / 250f

        // 0. Optics: Brown-Conrady radial lens distortion & lateral chromatic aberration correction
        if (abs(params.lensDistortion) > 0.5f || params.chromaticAberration > 0.5f) {
            applyOpticsInPlace(linear, width, height, params.lensDistortion / 100f, params.chromaticAberration / 100f)
        }

        // 1. PureRAW Engine runs BEFORE aggressive tone/contrast stretches on clean linear sensor data
        PureRawEngine.processInPlace(
            rgb = linear,
            width = width,
            height = height,
            pureDenoise01 = params.pureDenoise / 100f,
            pureDetail01 = params.pureDetail / 100f,
            classicNr01 = params.noiseReduction / 100f,
            classicCnr01 = params.colorNoiseReduction / 100f,
            classicSharpen01 = params.sharpen / 100f,
        )

        // 2. Precompute active mask alpha maps (up to 8 masks)
        val activeMasks = params.masks.filter { it.enabled }.take(EditParams.MAX_MASKS)
        val maskMaps = activeMasks.map { mask ->
            mask to MaskEngine.buildMaskAlphaMap(linear, width, height, mask)
        }
        val overlayMaskPair = showMaskOverlayId?.let { id -> maskMaps.find { it.first.id == id } }

        val invW = 1f / max(width - 1, 1)
        val invH = 1f / max(height - 1, 1)
        val vigAmt = params.vignetteAmount / 100f
        val vigMid = params.vignetteMidpoint / 100f
        val vigFeather = (params.vignetteFeather / 100f).coerceAtLeast(0.08f)
        val grainAmt = params.filmGrain / 100f
        val halationAmt = params.halation / 100f
        val bloomAmt = params.bloom / 100f
        val bokehAmt = params.bokeh / 100f

        // Pass A: Exposure, WB, Dehaze, Zone-Isolated Tone Curves, Contrast
        for (i in 0 until n) {
            val p3 = i * 3
            var r = max(0f, linear[p3] * exposureMul * wbR)
            var g = max(0f, linear[p3 + 1] * exposureMul * wbG)
            var b = max(0f, linear[p3 + 2] * exposureMul * wbB)

            if (abs(dehazeNorm) > 0.005f) {
                val hazeFloor = dehazeNorm * 0.032f
                val gain = 1f + dehazeNorm * 0.24f
                r = max(0f, (r - hazeFloor) * gain)
                g = max(0f, (g - hazeFloor) * gain)
                b = max(0f, (b - hazeFloor) * gain)
            }

            val lIn = LinearMath.luminance(r, g, b)
            var lOut = LinearMath.applyZoneTone(
                lIn = lIn,
                blacksNorm = blacksNorm,
                shadowsNorm = shadowsNorm,
                highlightsNorm = highlightsNorm,
                whitesNorm = whitesNorm,
            )
            lOut = LinearMath.applyContrast(lOut, contrastNorm)
            val scaled = LinearMath.scaleRgbPreserveHue(r, g, b, lOut)
            linear[p3] = scaled[0]
            linear[p3 + 1] = scaled[1]
            linear[p3 + 2] = scaled[2]
        }

        // Pass B: Post-tone separable local contrast (Texture r=1, Clarity/Halation/Bloom r=3)
        // Computing on post-tone luminance guarantees Exposure/Highlights directly affect bloom/halation!
        val needsLocalLuma = abs(clarityNorm) > 0.02f || abs(textureNorm) > 0.02f ||
            halationAmt > 0.01f || bloomAmt > 0.01f
        if (needsLocalLuma) {
            val lumaSnap = FloatArray(n) { i ->
                LinearMath.luminance(linear[i * 3], linear[i * 3 + 1], linear[i * 3 + 2])
            }
            val blur1 = separableBoxBlur(lumaSnap, width, height, radius = 1)
            val blur3 = if (abs(clarityNorm) > 0.02f || halationAmt > 0.01f || bloomAmt > 0.01f) {
                separableBoxBlur(blur1, width, height, radius = 2)
            } else blur1

            for (i in 0 until n) {
                val p3 = i * 3
                var r = linear[p3]
                var g = linear[p3 + 1]
                var b = linear[p3 + 2]
                val lCur = lumaSnap[i]

                if (abs(textureNorm) > 0.02f) {
                    val tDelta = (lCur - blur1[i]) * textureNorm * 0.72f
                    r = max(0f, r + tDelta)
                    g = max(0f, g + tDelta)
                    b = max(0f, b + tDelta)
                }
                if (abs(clarityNorm) > 0.02f) {
                    val midWeight = (1f - abs(LinearMath.linearToSrgb(lCur) - 0.5f) * 1.6f).coerceAtLeast(0.10f)
                    val cDelta = (lCur - blur3[i]) * clarityNorm * 0.95f * midWeight
                    r = max(0f, r + cDelta)
                    g = max(0f, g + cDelta)
                    b = max(0f, b + cDelta)
                }
                if (halationAmt > 0.01f && blur3[i] > 0.62f) {
                    val glow = (blur3[i] - 0.62f) * halationAmt * 0.55f
                    r += glow * 1.35f
                    g += glow * 0.22f
                    b += glow * 0.06f
                }
                if (bloomAmt > 0.01f && blur3[i] > 0.55f) {
                    val glow = (blur3[i] - 0.55f) * bloomAmt * 0.35f
                    r += glow
                    g += glow
                    b += glow
                }
                linear[p3] = r
                linear[p3 + 1] = g
                linear[p3 + 2] = b
            }
        }

        // Pass C: Film Sim, Curves, 3D LUT, Color Grading, HSL, Vibrance/Sat/B&W, Local Masks
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val i = rowOff + x
                val p3 = i * 3
                var r = linear[p3]
                var g = linear[p3 + 1]
                var b = linear[p3 + 2]

                // Film Simulation (linear light)
                val sim = FilmSimLibrary.applyFilmSimLinear(r, g, b, params.filmSim, filmSimStr)
                r = sim[0]; g = sim[1]; b = sim[2]

                // Master & RGB Tone Curves
                if (hasCurves && masterLut != null && redLut != null && greenLut != null && blueLut != null) {
                    val sr = LinearMath.linearToSrgb(r)
                    val sg = LinearMath.linearToSrgb(g)
                    val sb = LinearMath.linearToSrgb(b)
                    r = LinearMath.srgbToLinear(sampleLut(redLut, sampleLut(masterLut, sr)))
                    g = LinearMath.srgbToLinear(sampleLut(greenLut, sampleLut(masterLut, sg)))
                    b = LinearMath.srgbToLinear(sampleLut(blueLut, sampleLut(masterLut, sb)))
                }

                // Optional custom .cube 3D LUT
                if (customLut != null && lutStr > 0.005f) {
                    val lutOut = customLut.sample(
                        LinearMath.linearToSrgb(r),
                        LinearMath.linearToSrgb(g),
                        LinearMath.linearToSrgb(b),
                    )
                    r += (LinearMath.srgbToLinear(lutOut[0]) - r) * lutStr
                    g += (LinearMath.srgbToLinear(lutOut[1]) - g) * lutStr
                    b += (LinearMath.srgbToLinear(lutOut[2]) - b) * lutStr
                }

                // 3-Way Color Grading Wheels + Balance
                if (hasGrading) {
                    val l = LinearMath.linearToSrgb(LinearMath.luminance(r, g, b))
                    val split = (0.5f + balanceShift).coerceIn(0.15f, 0.85f)
                    val wS = ((split - l) / split).coerceIn(0f, 1f)
                    val wH = ((l - split) / (1f - split)).coerceIn(0f, 1f)
                    val wM = (1f - wS - wH).coerceAtLeast(0f)

                    val gStrength = 0.22f
                    val lumShift = (cg.shadows.luminance * wS + cg.midtones.luminance * wM + cg.highlights.luminance * wH) * 0.08f
                    r = max(0f, r + (sRgb[0] * wS + mRgb[0] * wM + hRgb[0] * wH) * gStrength + lumShift)
                    g = max(0f, g + (sRgb[1] * wS + mRgb[1] * wM + hRgb[1] * wH) * gStrength + lumShift)
                    b = max(0f, b + (sRgb[2] * wS + mRgb[2] * wM + hRgb[2] * wH) * gStrength + lumShift)
                }

                // 8-band HSL selective adjustments
                if (hasHsl) {
                    val hsl = LinearMath.rgbToHsl(
                        LinearMath.linearToSrgb(r),
                        LinearMath.linearToSrgb(g),
                        LinearMath.linearToSrgb(b),
                    )
                    if (hsl[1] > 0.04f) {
                        var dH = 0f; var dS = 0f; var dL = 0f
                        for (band in HslBand.entries) {
                            val adj = params.hsl[band] ?: continue
                            if (abs(adj.hue) < 0.5f && abs(adj.saturation) < 0.5f && abs(adj.luminance) < 0.5f) continue
                            var diff = abs(hsl[0] - band.centerHueDeg)
                            if (diff > 180f) diff = 360f - diff
                            val w = (1f - diff / 42f).coerceIn(0f, 1f)
                            if (w > 0f) {
                                val sw = w * w
                                dH += adj.hue * 0.35f * sw
                                dS += (adj.saturation / 100f) * sw
                                dL += (adj.luminance / 100f) * 0.25f * sw
                            }
                        }
                        if (abs(dH) > 0.01f || abs(dS) > 0.001f || abs(dL) > 0.001f) {
                            val rgbOut = LinearMath.hslToRgb(
                                hsl[0] + dH,
                                (hsl[1] * (1f + dS)).coerceIn(0f, 1f),
                                (hsl[2] + dL).coerceIn(0f, 1f),
                            )
                            r = LinearMath.srgbToLinear(rgbOut[0])
                            g = LinearMath.srgbToLinear(rgbOut[1])
                            b = LinearMath.srgbToLinear(rgbOut[2])
                        }
                    }
                }

                // Vibrance (protects saturated colors & warm skin hues) & Saturation & explicit B&W toggle
                if (params.blackAndWhite) {
                    val mono = LinearMath.luminance(r, g, b)
                    r = mono; g = mono; b = mono
                } else {
                    if (abs(vibNorm) > 0.005f) {
                        val l = LinearMath.luminance(r, g, b)
                        val cMax = max(r, max(g, b))
                        val cMin = min(r, min(g, b))
                        val estSat = if (cMax > 1e-4f) (cMax - cMin) / cMax else 0f
                        val skinProtect = if (r > g && g > b && (r - b) > 0.04f) 0.55f else 1.0f
                        val vAmt = 1f + vibNorm * (1f - estSat) * 0.85f * skinProtect
                        r = max(0f, l + (r - l) * vAmt)
                        g = max(0f, l + (g - l) * vAmt)
                        b = max(0f, l + (b - l) * vAmt)
                    }
                    if (abs(satMul - 1f) > 0.005f) {
                        val l = LinearMath.luminance(r, g, b)
                        r = max(0f, l + (r - l) * satMul)
                        g = max(0f, l + (g - l) * satMul)
                        b = max(0f, l + (b - l) * satMul)
                    }
                }

                // Local Mask Adjustments (up to 8 masks)
                for ((mask, alphaMap) in maskMaps) {
                    val a = alphaMap[i] * (mask.amount / 100f)
                    if (a < 0.005f) continue
                    val applied = applyMaskToPixel(r, g, b, mask)
                    r += (applied[0] - r) * a
                    g += (applied[1] - g) * a
                    b += (applied[2] - b) * a
                }

                linear[p3] = r
                linear[p3 + 1] = g
                linear[p3 + 2] = b
            }
        }

        // Pass D: Read-only snapshot circular disc Bokeh (eliminates in-place vertical streaking!)
        if (bokehAmt > 0.02f && width >= 3 && height >= 3) {
            val snap = linear.copyOf()
            for (y in 0 until height) {
                val ny = y * invH
                val rowOff = y * width
                for (x in 0 until width) {
                    val nx = x * invW
                    val dist = hypot((nx - 0.5f) * 1.6f, (ny - 0.5f) * 1.6f)
                    val blurW = ((dist - 0.45f) / 0.65f).coerceIn(0f, 1f) * bokehAmt * 0.72f
                    if (blurW <= 0.01f) continue

                    var sr = 0f; var sg = 0f; var sb = 0f; var wSum = 0f
                    for (dy in -1..1) {
                        val sy = (y + dy).coerceIn(0, height - 1)
                        val sRow = sy * width
                        for (dx in -1..1) {
                            val sx = (x + dx).coerceIn(0, width - 1)
                            val kw = if (dx == 0 && dy == 0) 2f else if (dx == 0 || dy == 0) 1.2f else 0.8f
                            val sp = (sRow + sx) * 3
                            sr += snap[sp] * kw
                            sg += snap[sp + 1] * kw
                            sb += snap[sp + 2] * kw
                            wSum += kw
                        }
                    }
                    val p3 = (rowOff + x) * 3
                    linear[p3] = snap[p3] * (1f - blurW) + (sr / wSum) * blurW
                    linear[p3 + 1] = snap[p3 + 1] * (1f - blurW) + (sg / wSum) * blurW
                    linear[p3 + 2] = snap[p3 + 2] * (1f - blurW) + (sb / wSum) * blurW
                }
            }
        }

        // Pass E: Vignette, Analog Film Grain, and optional Mask Overlay
        if (abs(vigAmt) > 0.005f || grainAmt > 0.005f || overlayMaskPair != null) {
            for (y in 0 until height) {
                val ny = y * invH
                val rowOff = y * width
                for (x in 0 until width) {
                    val nx = x * invW
                    val i = rowOff + x
                    val p3 = i * 3
                    var r = linear[p3]
                    var g = linear[p3 + 1]
                    var b = linear[p3 + 2]

                    if (abs(vigAmt) > 0.005f) {
                        val dist = hypot(nx - 0.5f, ny - 0.5f) * 1.4142f
                        val t = ((dist - vigMid * 0.85f) / vigFeather).coerceIn(0f, 1f)
                        val smooth = t * t * (3f - 2f * t)
                        val mul = (1f + vigAmt * 0.85f * smooth).coerceIn(0.1f, 1.8f)
                        r *= mul; g *= mul; b *= mul
                    }
                    if (grainAmt > 0.005f) {
                        val l = LinearMath.linearToSrgb(LinearMath.luminance(r, g, b))
                        val midMask = 4f * l * (1f - l)
                        val delta = hashNoise(x, y) * grainAmt * 0.09f * (0.35f + 0.65f * midMask)
                        r = max(0f, r + delta)
                        g = max(0f, g + delta)
                        b = max(0f, b + delta)
                    }
                    if (overlayMaskPair != null) {
                        val ma = overlayMaskPair.second[i]
                        if (ma > 0.02f) {
                            val tint = ma * 0.42f
                            r = r * (1f - tint) + 0.92f * tint
                            g = g * (1f - tint) + 0.25f * tint
                            b = b * (1f - tint) + 0.04f * tint
                        }
                    }

                    linear[p3] = r
                    linear[p3 + 1] = g
                    linear[p3 + 2] = b
                }
            }
        }
    }

    /**
     * Brown-Conrady radial lens distortion + lateral R/B chromatic aberration correction
     * with bilinear linear-light interpolation.
     */
    private fun applyOpticsInPlace(
        linear: FloatArray,
        width: Int,
        height: Int,
        distortionNorm: Float,
        caNorm: Float,
    ) {
        if (width < 4 || height < 4) return
        val snap = linear.copyOf()
        val k1 = -distortionNorm.coerceIn(-1f, 1f) * 0.26f
        val caShift = caNorm.coerceIn(0f, 1f) * 0.012f
        val cx = (width - 1) * 0.5f
        val cy = (height - 1) * 0.5f
        val normR = max(hypot(cx, cy), 1f)

        for (y in 0 until height) {
            val dy = (y - cy) / normR
            val rowOff = y * width
            for (x in 0 until width) {
                val dx = (x - cx) / normR
                val r2 = dx * dx + dy * dy
                val baseScale = 1f + k1 * r2
                val rScale = baseScale * (1f - caShift * r2)
                val bScale = baseScale * (1f + caShift * r2)

                val p3 = (rowOff + x) * 3
                linear[p3] = sampleChannelBilinear(snap, width, height, cx + dx * rScale * normR, cy + dy * rScale * normR, 0)
                linear[p3 + 1] = sampleChannelBilinear(snap, width, height, cx + dx * baseScale * normR, cy + dy * baseScale * normR, 1)
                linear[p3 + 2] = sampleChannelBilinear(snap, width, height, cx + dx * bScale * normR, cy + dy * bScale * normR, 2)
            }
        }
    }

    private fun sampleChannelBilinear(
        buf: FloatArray,
        width: Int,
        height: Int,
        fx: Float,
        fy: Float,
        channel: Int,
    ): Float {
        val cx = fx.coerceIn(0f, (width - 1).toFloat())
        val cy = fy.coerceIn(0f, (height - 1).toFloat())
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val tx = cx - x0
        val ty = cy - y0

        val v00 = buf[(y0 * width + x0) * 3 + channel]
        val v10 = buf[(y0 * width + x1) * 3 + channel]
        val v01 = buf[(y1 * width + x0) * 3 + channel]
        val v11 = buf[(y1 * width + x1) * 3 + channel]
        val top = v00 + (v10 - v00) * tx
        val bot = v01 + (v11 - v01) * tx
        return top + (bot - top) * ty
    }

    private fun separableBoxBlur(src: FloatArray, width: Int, height: Int, radius: Int): FloatArray {
        val tmp = FloatArray(src.size)
        val dst = FloatArray(src.size)
        val diam = (radius * 2 + 1).toFloat()
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var sum = 0f
                for (dx in -radius..radius) {
                    sum += src[row + (x + dx).coerceIn(0, width - 1)]
                }
                tmp[row + x] = sum / diam
            }
        }
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var sum = 0f
                for (dy in -radius..radius) {
                    sum += tmp[(y + dy).coerceIn(0, height - 1) * width + x]
                }
                dst[row + x] = sum / diam
            }
        }
        return dst
    }

    private fun applyMaskToPixel(rIn: Float, gIn: Float, bIn: Float, mask: LocalMask): FloatArray {
        val evMul = 2.0f.pow(mask.exposure.coerceIn(-3f, 3f))
        val wb = LinearMath.wbGains(mask.warmth, mask.tint)
        var r = max(0f, rIn * evMul * wb[0])
        var g = max(0f, gIn * evMul * wb[1])
        var b = max(0f, bIn * evMul * wb[2])

        val lIn = LinearMath.luminance(r, g, b)
        var lOut = LinearMath.applyZoneTone(
            lIn = lIn,
            blacksNorm = mask.blacks / 100f,
            shadowsNorm = mask.shadows / 100f,
            highlightsNorm = mask.highlights / 100f,
            whitesNorm = mask.whites / 100f,
        )
        lOut = LinearMath.applyContrast(lOut, mask.contrast / 100f)
        val scaled = LinearMath.scaleRgbPreserveHue(r, g, b, lOut)
        r = scaled[0]; g = scaled[1]; b = scaled[2]

        if (abs(mask.dehaze) > 1f) {
            val d = mask.dehaze / 100f
            r = max(0f, (r - d * 0.025f) * (1f + d * 0.2f))
            g = max(0f, (g - d * 0.025f) * (1f + d * 0.2f))
            b = max(0f, (b - d * 0.025f) * (1f + d * 0.2f))
        }
        if (abs(mask.saturation) > 1f) {
            val l = LinearMath.luminance(r, g, b)
            val s = 1f + mask.saturation / 100f
            r = max(0f, l + (r - l) * s)
            g = max(0f, l + (g - l) * s)
            b = max(0f, l + (b - l) * s)
        }
        return floatArrayOf(r, g, b)
    }

    private fun wheelToRgb(hueDeg: Float, sat: Float): FloatArray {
        if (sat < 0.005f) return floatArrayOf(0f, 0f, 0f)
        val rad = Math.toRadians(hueDeg.toDouble())
        val r = (cos(rad) * 0.8 + 0.2).toFloat() * sat
        val g = (cos(rad - 2.0943951) * 0.8 + 0.2).toFloat() * sat
        val b = (sin(rad - 0.5235988) * 0.8 + 0.2).toFloat() * sat
        return floatArrayOf(r, g, b)
    }

    private fun sampleLut(lut: FloatArray, x: Float): Float {
        val pos = x.coerceIn(0f, 1f) * (lut.size - 1)
        val i0 = pos.toInt()
        val i1 = min(i0 + 1, lut.size - 1)
        val f = pos - i0
        return lut[i0] + (lut[i1] - lut[i0]) * f
    }

    private fun hashNoise(x: Int, y: Int): Float {
        var h = x * 374761393 + y * 668265263
        h = (h xor (h shr 13)) * 1274126177
        h = h xor (h shr 16)
        return ((h and 0xFFFF) / 32767.5f) - 1f
    }

    private fun prepareWorkingBitmap(src: Bitmap, maxEdgePx: Int?): Bitmap {
        val soft = if (src.config != Bitmap.Config.ARGB_8888) {
            src.copy(Bitmap.Config.ARGB_8888, false) ?: src
        } else src
        if (maxEdgePx == null || maxEdgePx <= 0) return soft
        val maxDim = max(soft.width, soft.height)
        if (maxDim <= maxEdgePx) return soft
        val scale = maxEdgePx.toFloat() / maxDim
        val w = (soft.width * scale).toInt().coerceAtLeast(1)
        val h = (soft.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(soft, w, h, true)
        if (soft !== src && scaled !== soft && !soft.isRecycled) soft.recycle()
        return scaled
    }

    private fun applyCropAndGeometry(bitmap: Bitmap, params: EditParams): Bitmap {
        val c = params.crop
        val isIdentityCrop = c.left <= 0.001f && c.top <= 0.001f && c.right >= 0.999f && c.bottom >= 0.999f &&
            c.rotationDeg == 0 && abs(c.straightenDeg) < 0.05f && !c.flipHorizontal && !c.flipVertical
        if (isIdentityCrop) return bitmap

        val bw = bitmap.width.coerceAtLeast(1)
        val bh = bitmap.height.coerceAtLeast(1)
        val left = (if (c.left.isFinite()) c.left else 0f).coerceIn(0f, 0.95f)
        val top = (if (c.top.isFinite()) c.top else 0f).coerceIn(0f, 0.95f)
        val right = (if (c.right.isFinite()) c.right else 1f).coerceIn(left + 0.01f, 1f)
        val bottom = (if (c.bottom.isFinite()) c.bottom else 1f).coerceIn(top + 0.01f, 1f)

        val x = (left * bw).toInt().coerceIn(0, max(bw - 1, 0))
        val y = (top * bh).toInt().coerceIn(0, max(bh - 1, 0))
        val w = ((right - left) * bw).toInt().coerceIn(1, max(bw - x, 1))
        val h = ((bottom - top) * bh).toInt().coerceIn(1, max(bh - y, 1))

        val cropped = runCatching {
            Bitmap.createBitmap(bitmap, x, y, w, h)
        }.getOrElse { return bitmap }
        if (cropped !== bitmap && !bitmap.isRecycled) {
            bitmap.recycle()
        }

        val straighten = if (c.straightenDeg.isFinite()) c.straightenDeg.coerceIn(-45f, 45f) else 0f
        if (c.rotationDeg % 360 == 0 && abs(straighten) < 0.05f && !c.flipHorizontal && !c.flipVertical) {
            return cropped
        }

        val matrix = android.graphics.Matrix().apply {
            val sx = if (c.flipHorizontal) -1f else 1f
            val sy = if (c.flipVertical) -1f else 1f
            postScale(sx, sy)
            postRotate(c.rotationDeg.toFloat() + straighten)
        }
        val transformed = runCatching {
            Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, matrix, true)
        }.getOrElse { return cropped }
        if (transformed !== cropped && !cropped.isRecycled) {
            cropped.recycle()
        }
        return transformed
    }

    /** Utility to generate synthetic linear-light histogram test color pixels */
    fun colorToLinear(color: Int): FloatArray = floatArrayOf(
        LinearMath.srgbToLinear(Color.red(color) / 255f),
        LinearMath.srgbToLinear(Color.green(color) / 255f),
        LinearMath.srgbToLinear(Color.blue(color) / 255f),
    )
}
