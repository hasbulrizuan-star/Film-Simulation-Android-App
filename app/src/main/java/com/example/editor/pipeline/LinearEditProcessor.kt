package com.example.editor.pipeline

import android.graphics.Bitmap
import android.graphics.Color
import com.example.data.EditParams
import com.example.data.HslBand
import com.example.data.LocalMask
import com.example.editor.masking.MaskEngine
import kotlinx.coroutines.Dispatchers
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

    suspend fun renderBitmap(
        source: Bitmap,
        params: EditParams,
        customLut: FilmSimLibrary.CubeLut3D? = null,
        showMaskOverlayId: String? = null,
        maxEdgePx: Int? = null,
    ): RenderResult = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        val working = prepareWorkingBitmap(source, maxEdgePx)
        val width = working.width
        val height = working.height
        val n = width * height

        val argb = IntArray(n)
        working.getPixels(argb, 0, width, 0, 0, width, height)

        // Decode into true linear float RGB buffer
        val linear = FloatArray(n * 3)
        for (i in 0 until n) {
            val px = argb[i]
            linear[i * 3] = LinearMath.SRGB_TO_LINEAR_LUT[(px shr 16) and 0xFF]
            linear[i * 3 + 1] = LinearMath.SRGB_TO_LINEAR_LUT[(px shr 8) and 0xFF]
            linear[i * 3 + 2] = LinearMath.SRGB_TO_LINEAR_LUT[px and 0xFF]
        }

        val usedNative = NativeBridge.tryProcessLinearBuffer(linear, width, height, params)
        if (!usedNative) {
            processLinearBuffer(linear, width, height, params, customLut, showMaskOverlayId)
        }

        // Histogram + encode to ARGB_8888 output
        val rBins = IntArray(64)
        val gBins = IntArray(64)
        val bBins = IntArray(64)
        val lBins = IntArray(64)
        var hiClip = 0
        var shClip = 0

        val outPixels = IntArray(n)
        for (i in 0 until n) {
            val r = LinearMath.linearToSrgb(linear[i * 3])
            val g = LinearMath.linearToSrgb(linear[i * 3 + 1])
            val b = LinearMath.linearToSrgb(linear[i * 3 + 2])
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

            outPixels[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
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
            highlightClipPct = hiClip * 100f / n,
            shadowClipPct = shClip * 100f / n,
        )

        val outBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        outBitmap.setPixels(outPixels, 0, width, 0, 0, width, height)
        val transformed = applyCropAndGeometry(outBitmap, params)

        RenderResult(
            bitmap = transformed,
            histogram = hist,
            renderTimeMs = System.currentTimeMillis() - startMs,
            usedNativeEngine = usedNative,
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
        val exposureMul = 2.0f.pow(params.exposure.coerceIn(-4f, 4f))
        val contrastNorm = params.contrast / 100f
        val highlightsNorm = params.highlights / 100f
        val shadowsNorm = params.shadows / 100f
        val whitesNorm = params.whites / 100f
        val blacksNorm = params.blacks / 100f

        // White balance gains in linear space (soft perceptually calibrated scaling)
        val warmthNorm = params.warmth / 100f
        val tintNorm = params.tint / 100f
        val wbR = 1f + warmthNorm * 0.28f + tintNorm * 0.09f
        val wbG = 1f - tintNorm * 0.16f
        val wbB = 1f - warmthNorm * 0.28f + tintNorm * 0.09f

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

        // Optional local contrast blur buffer for Clarity & Texture
        val lumaSnap = if (abs(clarityNorm) > 0.02f || abs(textureNorm) > 0.02f || params.halation > 1f || params.bloom > 1f) {
            FloatArray(n) { i -> LinearMath.luminance(linear[i * 3], linear[i * 3 + 1], linear[i * 3 + 2]) }
        } else null

        val invW = 1f / max(width - 1, 1)
        val invH = 1f / max(height - 1, 1)
        val vigAmt = params.vignetteAmount / 100f
        val vigMid = params.vignetteMidpoint / 100f
        val vigFeather = (params.vignetteFeather / 100f).coerceAtLeast(0.08f)
        val grainAmt = params.filmGrain / 100f
        val halationAmt = params.halation / 100f
        val bloomAmt = params.bloom / 100f
        val bokehAmt = params.bokeh / 100f

        for (y in 0 until height) {
            val ny = y * invH
            val rowOff = y * width
            for (x in 0 until width) {
                val nx = x * invW
                val i = rowOff + x
                val p3 = i * 3

                // Exposure & White Balance in linear space
                var r = max(0f, linear[p3] * exposureMul * wbR)
                var g = max(0f, linear[p3 + 1] * exposureMul * wbG)
                var b = max(0f, linear[p3 + 2] * exposureMul * wbB)

                // Dehaze (mild atmospheric black-point + mid-contrast recovery)
                if (abs(dehazeNorm) > 0.005f) {
                    val hazeFloor = dehazeNorm * 0.032f
                    val gain = 1f + dehazeNorm * 0.24f
                    r = max(0f, (r - hazeFloor) * gain)
                    g = max(0f, (g - hazeFloor) * gain)
                    b = max(0f, (b - hazeFloor) * gain)
                }

                // Strictly monotonic C1-smooth zone-isolated Tone Curves + Contrast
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
                r = scaled[0]; g = scaled[1]; b = scaled[2]

                // Local Texture / Clarity / Halation / Bloom
                if (lumaSnap != null) {
                    val yt = max(0, y - 2)
                    val yb = min(height - 1, y + 2)
                    val xl = max(0, x - 2)
                    val xr = min(width - 1, x + 2)
                    val localAvg = (
                        lumaSnap[yt * width + x] +
                            lumaSnap[yb * width + x] +
                            lumaSnap[rowOff + xl] +
                            lumaSnap[rowOff + xr]
                        ) * 0.25f
                    val highFreq = lumaSnap[i] - localAvg

                    if (abs(clarityNorm) > 0.02f) {
                        val midWeight = 1f - abs(LinearMath.linearToSrgb(lumaSnap[i]) - 0.5f) * 1.6f
                        val cDelta = highFreq * clarityNorm * 0.9f * midWeight.coerceAtLeast(0.1f)
                        r = max(0f, r + cDelta)
                        g = max(0f, g + cDelta)
                        b = max(0f, b + cDelta)
                    }
                    if (abs(textureNorm) > 0.02f) {
                        val tDelta = highFreq * textureNorm * 0.6f
                        r = max(0f, r + tDelta)
                        g = max(0f, g + tDelta)
                        b = max(0f, b + tDelta)
                    }
                    if (halationAmt > 0.01f && localAvg > 0.62f) {
                        val glow = (localAvg - 0.62f) * halationAmt * 0.55f
                        r += glow * 1.35f
                        g += glow * 0.22f
                        b += glow * 0.06f
                    }
                    if (bloomAmt > 0.01f && localAvg > 0.55f) {
                        val glow = (localAvg - 0.55f) * bloomAmt * 0.35f
                        r += glow
                        g += glow
                        b += glow
                    }
                }

                // Film Simulation (linear light)
                val sim = FilmSimLibrary.applyFilmSimLinear(r, g, b, params.filmSim, filmSimStr)
                r = sim[0]; g = sim[1]; b = sim[2]

                // Master & RGB Tone Curves (evaluated smoothly via sRGB-mapped domain then back to linear)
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
                    val lr = LinearMath.linearToSrgb(r)
                    val lg = LinearMath.linearToSrgb(g)
                    val lb = LinearMath.linearToSrgb(b)
                    val lutOut = customLut.sample(lr, lg, lb)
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
                    r = max(0f, r + (sRgb[0] * wS + mRgb[0] * wM + hRgb[0] * wH) * gStrength +
                        (cg.shadows.luminance * wS + cg.midtones.luminance * wM + cg.highlights.luminance * wH) * 0.08f)
                    g = max(0f, g + (sRgb[1] * wS + mRgb[1] * wM + hRgb[1] * wH) * gStrength +
                        (cg.shadows.luminance * wS + cg.midtones.luminance * wM + cg.highlights.luminance * wH) * 0.08f)
                    b = max(0f, b + (sRgb[2] * wS + mRgb[2] * wM + hRgb[2] * wH) * gStrength +
                        (cg.shadows.luminance * wS + cg.midtones.luminance * wM + cg.highlights.luminance * wH) * 0.08f)
                }

                // 8-band HSL selective adjustments
                if (hasHsl) {
                    val sr = LinearMath.linearToSrgb(r)
                    val sg = LinearMath.linearToSrgb(g)
                    val sb = LinearMath.linearToSrgb(b)
                    val hsl = LinearMath.rgbToHsl(sr, sg, sb)
                    if (hsl[1] > 0.04f) {
                        var dH = 0f
                        var dS = 0f
                        var dL = 0f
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

                // Vibrance (protects saturated colors & warm skin hues) & Saturation & B&W toggle
                if (params.blackAndWhite || params.filmSim.isMonochrome) {
                    val mono = LinearMath.luminance(r, g, b)
                    if (!params.filmSim.isMonochrome) {
                        r = mono; g = mono; b = mono
                    }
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

                // Subtle edge bokeh softness simulation when requested
                if (bokehAmt > 0.02f) {
                    val dist = hypot((nx - 0.5f) * 1.6f, (ny - 0.5f) * 1.6f)
                    val blurW = ((dist - 0.45f) / 0.65f).coerceIn(0f, 1f) * bokehAmt * 0.55f
                    if (blurW > 0.01f && x > 1 && x < width - 2 && y > 1 && y < height - 2) {
                        val idxN = (y - 1) * width + x
                        val idxS = (y + 1) * width + x
                        r = r * (1f - blurW) + (linear[idxN * 3] + linear[idxS * 3]) * 0.5f * blurW
                        g = g * (1f - blurW) + (linear[idxN * 3 + 1] + linear[idxS * 3 + 1]) * 0.5f * blurW
                        b = b * (1f - blurW) + (linear[idxN * 3 + 2] + linear[idxS * 3 + 2]) * 0.5f * blurW
                    }
                }

                // Vignette (amount / midpoint / feather)
                if (abs(vigAmt) > 0.005f) {
                    val dist = hypot(nx - 0.5f, ny - 0.5f) * 1.4142f
                    val t = ((dist - vigMid * 0.85f) / vigFeather).coerceIn(0f, 1f)
                    val smooth = t * t * (3f - 2f * t)
                    val mul = (1f + vigAmt * 0.85f * smooth).coerceIn(0.1f, 1.8f)
                    r *= mul; g *= mul; b *= mul
                }

                // Analog silver-halide film grain (perceptually weighted toward midtones)
                if (grainAmt > 0.005f) {
                    val l = LinearMath.linearToSrgb(LinearMath.luminance(r, g, b))
                    val midMask = 4f * l * (1f - l)
                    val hash = hashNoise(x, y)
                    val delta = hash * grainAmt * 0.09f * (0.35f + 0.65f * midMask)
                    r = max(0f, r + delta)
                    g = max(0f, g + delta)
                    b = max(0f, b + delta)
                }

                // Optional red/amber mask overlay preview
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

    private fun applyMaskToPixel(rIn: Float, gIn: Float, bIn: Float, mask: LocalMask): FloatArray {
        val evMul = 2.0f.pow(mask.exposure.coerceIn(-3f, 3f))
        val wm = mask.warmth / 100f
        val tn = mask.tint / 100f
        var r = max(0f, rIn * evMul * (1f + wm * 0.24f + tn * 0.08f))
        var g = max(0f, gIn * evMul * (1f - tn * 0.14f))
        var b = max(0f, bIn * evMul * (1f - wm * 0.24f + tn * 0.08f))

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
        if (maxEdgePx == null) return src
        val maxDim = max(src.width, src.height)
        if (maxDim <= maxEdgePx) return src
        val scale = maxEdgePx.toFloat() / maxDim
        val w = (src.width * scale).toInt().coerceAtLeast(1)
        val h = (src.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private fun applyCropAndGeometry(bitmap: Bitmap, params: EditParams): Bitmap {
        val c = params.crop
        val isIdentityCrop = c.left <= 0.001f && c.top <= 0.001f && c.right >= 0.999f && c.bottom >= 0.999f &&
            c.rotationDeg == 0 && abs(c.straightenDeg) < 0.05f && !c.flipHorizontal && !c.flipVertical
        if (isIdentityCrop) return bitmap

        val x = (c.left.coerceIn(0f, 0.95f) * bitmap.width).toInt()
        val y = (c.top.coerceIn(0f, 0.95f) * bitmap.height).toInt()
        val w = ((c.right.coerceIn(0.05f, 1f) - c.left.coerceIn(0f, 0.95f)) * bitmap.width).toInt()
            .coerceIn(1, bitmap.width - x)
        val h = ((c.bottom.coerceIn(0.05f, 1f) - c.top.coerceIn(0f, 0.95f)) * bitmap.height).toInt()
            .coerceIn(1, bitmap.height - y)

        val cropped = Bitmap.createBitmap(bitmap, x, y, w, h)
        if (c.rotationDeg == 0 && abs(c.straightenDeg) < 0.05f && !c.flipHorizontal && !c.flipVertical) {
            return cropped
        }

        val matrix = android.graphics.Matrix().apply {
            val sx = if (c.flipHorizontal) -1f else 1f
            val sy = if (c.flipVertical) -1f else 1f
            postScale(sx, sy)
            postRotate(c.rotationDeg.toFloat() + c.straightenDeg)
        }
        return Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, matrix, true)
    }

    /** Utility to generate synthetic linear-light histogram test color pixels */
    fun colorToLinear(color: Int): FloatArray = floatArrayOf(
        LinearMath.srgbToLinear(Color.red(color) / 255f),
        LinearMath.srgbToLinear(Color.green(color) / 255f),
        LinearMath.srgbToLinear(Color.blue(color) / 255f),
    )
}
