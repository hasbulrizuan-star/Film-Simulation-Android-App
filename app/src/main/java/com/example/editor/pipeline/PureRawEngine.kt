package com.example.editor.pipeline

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Extensible delegate hook for optional quantized TFLite / ONNX RAW denoise models
 * running on NNAPI / GPU delegate on flagship devices.
 */
interface ExternalDenoiserDelegate {
    val name: String
    fun isAvailable(): Boolean
    fun denoiseLinearRgb(buffer: FloatArray, width: Int, height: Int, strength01: Float): Boolean
}

/**
 * PureRAW Engine:
 * - Pure Denoise (0-100%): perceptual gamma space sqrt(luma), adaptive local flatness/step-edge
 *   detection, multi-scale Non-Local Means (NLM) patch similarity with luma & chroma edge gates,
 *   plus separate wide-radius outlier-rejected chrominance denoiser.
 * - Pure Detail (0-100%): two-scale Difference-of-Gaussians (fine optical + micro-contrast acutance)
 *   strictly on denoised luminance, noise-floor coring scaled by denoiser strength, and strict
 *   local 3x3 min/max asymmetric overshoot clamping (zero ringing halos).
 */
object PureRawEngine {
    var externalDelegate: ExternalDenoiserDelegate? = null

    fun processInPlace(
        rgb: FloatArray, // linear RGB floats, length = width * height * 3
        width: Int,
        height: Int,
        pureDenoise01: Float,
        pureDetail01: Float,
        classicNr01: Float,
        classicCnr01: Float,
        classicSharpen01: Float,
    ) {
        val totalPixels = width * height
        if (totalPixels < 9) return

        val effectiveDenoise = max(pureDenoise01.coerceIn(0f, 1f), classicNr01.coerceIn(0f, 1f) * 0.7f)
        val effectiveChromaNr = max(pureDenoise01.coerceIn(0f, 1f), classicCnr01.coerceIn(0f, 1f))
        val effectiveDetail = pureDetail01.coerceIn(0f, 1f)
        val effectiveSharpen = classicSharpen01.coerceIn(0f, 1f)

        if (effectiveDenoise < 0.005f && effectiveChromaNr < 0.005f &&
            effectiveDetail < 0.005f && effectiveSharpen < 0.005f
        ) {
            return
        }

        // Optional NNAPI/TFLite/ONNX RAW denoise hook
        if (effectiveDenoise > 0.01f && externalDelegate?.isAvailable() == true) {
            if (externalDelegate?.denoiseLinearRgb(rgb, width, height, effectiveDenoise) == true) {
                if (effectiveDetail > 0.005f || effectiveSharpen > 0.005f) {
                    applyPureDetail(rgb, width, height, effectiveDetail, effectiveSharpen, effectiveDenoise)
                }
                return
            }
        }

        // Step 1: Pure Denoise (luma NLM in sqrt(luma) perceptual space + outlier-rejected chroma)
        if (effectiveDenoise > 0.005f || effectiveChromaNr > 0.005f) {
            applyPureDenoise(rgb, width, height, effectiveDenoise, effectiveChromaNr)
        }

        // Step 2: Pure Detail (two-scale DoG strictly on denoised luminance + 3x3 overshoot clamp)
        if (effectiveDetail > 0.005f || effectiveSharpen > 0.005f) {
            applyPureDetail(rgb, width, height, effectiveDetail, effectiveSharpen, effectiveDenoise)
        }
    }

    private fun applyPureDenoise(
        rgb: FloatArray,
        width: Int,
        height: Int,
        lumaStrength: Float,
        chromaStrength: Float,
    ) {
        val n = width * height
        val sqrtL = FloatArray(n)
        val crBuf = FloatArray(n)
        val cbBuf = FloatArray(n)

        for (i in 0 until n) {
            val r = rgb[i * 3]
            val g = rgb[i * 3 + 1]
            val b = rgb[i * 3 + 2]
            val l = max(LinearMath.luminance(r, g, b), 0f)
            val s = sqrt(l)
            sqrtL[i] = s
            // Perceptual opponent color channels
            crBuf[i] = sqrt(max(r, 0f)) - s
            cbBuf[i] = sqrt(max(b, 0f)) - s
        }

        val outSqrtL = if (lumaStrength > 0.005f) FloatArray(n) else sqrtL
        val outCr = if (chromaStrength > 0.005f) FloatArray(n) else crBuf
        val outCb = if (chromaStrength > 0.005f) FloatArray(n) else cbBuf

        // Precompute adaptive NLM parameters
        val hLuma = 0.018f + lumaStrength * 0.085f
        val invHLuma2 = 1f / (hLuma * hLuma)
        val hChroma = 0.025f + chromaStrength * 0.11f
        val invHChroma2 = 1f / (hChroma * hChroma)
        val searchRadius = if (lumaStrength > 0.55f) 2 else 1
        val chromaRadius = if (chromaStrength > 0.45f) 3 else 2

        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val idx = rowOffset + x
                val cL = sqrtL[idx]
                val cCr = crBuf[idx]
                val cCb = cbBuf[idx]

                if (lumaStrength > 0.005f) {
                    // Adaptive local flatness / step-edge detection
                    val xl = max(0, x - 1)
                    val xr = min(width - 1, x + 1)
                    val yt = max(0, y - 1)
                    val yb = min(height - 1, y + 1)
                    val gx = abs(sqrtL[rowOffset + xr] - sqrtL[rowOffset + xl])
                    val gy = abs(sqrtL[yb * width + x] - sqrtL[yt * width + x])
                    val edgeStrength = (gx + gy)
                    val flatness = exp(-edgeStrength * 14f) // 1 = flat sky/wall, 0 = crisp directional edge

                    var wSum = 1f
                    var vSum = cL
                    // Multi-scale NLM patch-similarity loop with luma + chroma edge gates
                    for (dy in -searchRadius..searchRadius) {
                        val ny = (y + dy).coerceIn(0, height - 1)
                        val nRow = ny * width
                        for (dx in -searchRadius..searchRadius) {
                            if (dx == 0 && dy == 0) continue
                            val nx = (x + dx).coerceIn(0, width - 1)
                            val nIdx = nRow + nx

                            // Quick 3-tap patch difference
                            val dl = sqrtL[nIdx] - cL
                            val dlRight = sqrtL[nRow + min(width - 1, nx + 1)] - sqrtL[rowOffset + min(width - 1, x + 1)]
                            val dlDown = sqrtL[min(height - 1, ny + 1) * width + nx] - sqrtL[min(height - 1, y + 1) * width + x]
                            val patchDist = (dl * dl * 2f + dlRight * dlRight + dlDown * dlDown) * 0.25f

                            val dCr = crBuf[nIdx] - cCr
                            val dCb = cbBuf[nIdx] - cCb
                            val chromaDist = dCr * dCr + dCb * dCb

                            // Tighter gate on directional edges to preserve hair & eyelashes
                            val edgeGate = 0.55f + 0.95f * flatness
                            val w = exp(-(patchDist * invHLuma2 + chromaDist * invHChroma2 * 0.5f) / edgeGate)
                            vSum += sqrtL[nIdx] * w
                            wSum += w
                        }
                    }
                    val denoised = vSum / wSum
                    outSqrtL[idx] = cL + (denoised - cL) * lumaStrength * (0.65f + 0.35f * flatness)
                }

                if (chromaStrength > 0.005f) {
                    // Separate wide-radius outlier-rejected chrominance denoiser
                    var cwSum = 1f
                    var crSum = cCr
                    var cbSum = cCb
                    for (dy in -chromaRadius..chromaRadius) {
                        val ny = (y + dy).coerceIn(0, height - 1)
                        val nRow = ny * width
                        for (dx in -chromaRadius..chromaRadius) {
                            if (dx == 0 && dy == 0) continue
                            val nx = (x + dx).coerceIn(0, width - 1)
                            val nIdx = nRow + nx
                            val dl = abs(sqrtL[nIdx] - cL)
                            if (dl > 0.14f) continue // strong luma barrier stops color bleeding
                            val dCr = crBuf[nIdx] - cCr
                            val dCb = cbBuf[nIdx] - cCb
                            val cDist = dCr * dCr + dCb * dCb
                            // Reject extreme hot-pixel / magenta blotch outliers softly
                            val outlierGate = if (cDist > 0.06f) 0.15f else 1f
                            val w = exp(-cDist * invHChroma2) * exp(-dl * dl * 28f) * outlierGate
                            crSum += crBuf[nIdx] * w
                            cbSum += cbBuf[nIdx] * w
                            cwSum += w
                        }
                    }
                    val dCrOut = crSum / cwSum
                    val dCbOut = cbSum / cwSum
                    outCr[idx] = cCr + (dCrOut - cCr) * chromaStrength
                    outCb[idx] = cCb + (dCbOut - cCb) * chromaStrength
                }
            }
        }

        // Reconstruct linear RGB preserving hue & micro-structure
        for (i in 0 until n) {
            val oldS = sqrtL[i]
            val newS = outSqrtL[i].coerceAtLeast(0f)
            val newL = newS * newS
            val oldL = oldS * oldS

            val r0 = rgb[i * 3]
            val g0 = rgb[i * 3 + 1]
            val b0 = rgb[i * 3 + 2]

            if (chromaStrength > 0.005f) {
                val sr = (newS + outCr[i]).coerceAtLeast(0f)
                val sb = (newS + outCb[i]).coerceAtLeast(0f)
                var nr = sr * sr
                var nb = sb * sb
                var ng = (newL - 0.2126f * nr - 0.0722f * nb) / 0.7152f
                if (ng < 0f) {
                    // Energy-preserving chroma pullback toward newL instead of hard clipping ng to 0
                    val excess = 0.2126f * nr + 0.0722f * nb
                    if (excess > 1e-6f) {
                        val pull = (newL / excess).coerceIn(0f, 1f)
                        nr *= pull
                        nb *= pull
                    }
                    ng = 0f
                }
                rgb[i * 3] = nr
                rgb[i * 3 + 1] = ng
                rgb[i * 3 + 2] = nb
            } else if (oldL > 1e-6f) {
                val ratio = newL / oldL
                rgb[i * 3] = r0 * ratio
                rgb[i * 3 + 1] = g0 * ratio
                rgb[i * 3 + 2] = b0 * ratio
            }
        }
    }

    private fun applyPureDetail(
        rgb: FloatArray,
        width: Int,
        height: Int,
        pureDetail01: Float,
        classicSharpen01: Float,
        activeDenoise01: Float,
    ) {
        val n = width * height
        val sqrtL = FloatArray(n)
        for (i in 0 until n) {
            sqrtL[i] = sqrt(max(LinearMath.luminance(rgb[i * 3], rgb[i * 3 + 1], rgb[i * 3 + 2]), 0f))
        }

        // Noise-floor coring scales upward with active denoiser strength so noise is never re-amplified
        val coringThreshold = 0.003f + activeDenoise01 * 0.016f
        val fineGain = pureDetail01 * 0.85f + classicSharpen01 * 0.55f
        val microGain = pureDetail01 * 0.45f

        for (y in 0 until height) {
            val yt = max(0, y - 1)
            val yb = min(height - 1, y + 1)
            val yt2 = max(0, y - 2)
            val yb2 = min(height - 1, y + 2)
            val row = y * width

            for (x in 0 until width) {
                val xl = max(0, x - 1)
                val xr = min(width - 1, x + 1)
                val xl2 = max(0, x - 2)
                val xr2 = min(width - 1, x + 2)
                val idx = row + x
                val c = sqrtL[idx]

                // Local 3x3 min/max for strict asymmetric overshoot clamping (eliminates ringing halos)
                var localMin = c
                var localMax = c
                var blur3 = 0f
                for (ky in yt..yb) {
                    val kRow = ky * width
                    for (kx in xl..xr) {
                        val v = sqrtL[kRow + kx]
                        blur3 += v
                        if (v < localMin) localMin = v
                        if (v > localMax) localMax = v
                    }
                }
                blur3 /= 9f

                // Wider radius blur approximation for micro-contrast acutance
                val blur5 = (
                    blur3 * 4f +
                        sqrtL[yt2 * width + x] +
                        sqrtL[yb2 * width + x] +
                        sqrtL[row + xl2] +
                        sqrtL[row + xr2]
                    ) / 8f

                // Two-scale Difference-of-Gaussians
                val fineDog = c - blur3
                val microDog = blur3 - blur5

                // Soft coring (suppress tiny noise residual below threshold)
                val coredFine = softCore(fineDog, coringThreshold)
                val coredMicro = softCore(microDog, coringThreshold * 1.4f)

                var sharpenedS = c + coredFine * fineGain + coredMicro * microGain
                // Strict asymmetric overshoot clamp: max 15% of local span beyond 3x3 bounds
                val span = localMax - localMin
                val pad = span * 0.12f
                sharpenedS = sharpenedS.coerceIn(max(0f, localMin - pad), localMax + pad)

                val oldL = c * c
                val newL = sharpenedS * sharpenedS
                if (oldL > 1e-6f) {
                    val ratio = (newL / oldL).coerceIn(0.4f, 2.5f)
                    rgb[idx * 3] = rgb[idx * 3] * ratio
                    rgb[idx * 3 + 1] = rgb[idx * 3 + 1] * ratio
                    rgb[idx * 3 + 2] = rgb[idx * 3 + 2] * ratio
                }
            }
        }
    }

    private fun softCore(v: Float, threshold: Float): Float {
        val av = abs(v)
        if (av <= threshold) return 0f
        return if (v > 0f) av - threshold else -(av - threshold)
    }
}
