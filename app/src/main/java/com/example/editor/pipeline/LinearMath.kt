package com.example.editor.pipeline

import com.example.data.CurvePoint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure linear-light math utilities matching the native C++ engine bit-for-bit in structure.
 * All tone curves are strictly monotonic and C1-smooth across zone boundaries:
 * - Blacks:     [0.00, 0.08] linear
 * - Shadows:    [0.00, 0.19] linear
 * - Midtones:   [0.19, 0.36] linear (100% untouched by Highlights & Shadows sliders)
 * - Highlights: (0.36, inf)  linear
 * - Whites:     (0.52, inf)  linear
 */
object LinearMath {
    const val BLACKS_END = 0.08f
    const val SHADOWS_END = 0.19f
    const val MIDTONES_END = 0.36f
    const val WHITES_START = 0.52f

    // Precomputed LUT for blazing fast 8-bit sRGB -> linear decoding
    val SRGB_TO_LINEAR_LUT = FloatArray(256) { i ->
        srgbToLinear(i / 255f)
    }

    fun srgbToLinear(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    fun linearToSrgb(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f
    }

    fun luminance(r: Float, g: Float, b: Float): Float =
        0.2126f * r + 0.7152f * g + 0.0722f * b

    /**
     * Strictly monotonic C1-smooth shadow curve on u in [0, 1]:
     * g(u) = u + k * u * (1 - u)^2
     * Note: g(0) = 0, g(1) = 1, g'(1) = 1 (C1 match into untouched midtones!)
     * For monotonicity g'(u) = 1 + k*(1-u)*(1-3u) >= 0:
     *   - k in [-1.0, 3.0] guarantees strict monotonicity everywhere on [0, 1].
     * With k = s*1.75 (lift) and k = s*0.85 (darken), for s in [-1, 1], k in [-0.85, 1.75].
     */
    fun evalZoneShadow(l: Float, shadowsNorm: Float, zoneEnd: Float = SHADOWS_END, liftK: Float = 1.75f, darkenK: Float = 0.85f): Float {
        if (l <= 0f || l >= zoneEnd || abs(shadowsNorm) < 1e-5f) return l
        val u = l / zoneEnd
        val k = if (shadowsNorm >= 0f) shadowsNorm * liftK else shadowsNorm * darkenK
        val oneMinusU = 1f - u
        val g = u + k * u * oneMinusU * oneMinusU
        return g * zoneEnd
    }

    /**
     * Strictly monotonic C1-smooth Blacks curve on [0, 0.08] linear:
     * k = b*1.55 (lift) / b*0.88 (darken), with a gentle toe lift when lifting blacks.
     */
    fun evalZoneBlacks(l: Float, blacksNorm: Float): Float {
        if (l <= 0f || abs(blacksNorm) < 1e-5f) return l
        val base = if (l < BLACKS_END) {
            val u = l / BLACKS_END
            val k = if (blacksNorm >= 0f) blacksNorm * 1.55f else blacksNorm * 0.88f
            val oneMinusU = 1f - u
            (u + k * u * oneMinusU * oneMinusU) * BLACKS_END
        } else {
            l
        }
        // Gentle toe lift only for positive blacks fading smoothly to zero at 0.14 linear
        return if (blacksNorm > 0f && base < 0.14f) {
            val t = (1f - base / 0.14f).coerceIn(0f, 1f)
            base + blacksNorm * 0.012f * t * t
        } else {
            base
        }
    }

    /**
     * Strictly monotonic C1-smooth Highlight curve on (0.36, inf):
     * - Negative recovery: d / (1 + (-h) * 1.85 * d)
     *   f(0) = 0, f'(0) = 1 (C1 match at 0.36!), f'(d) = 1 / (1 + a*d)^2 > 0 always.
     * - Positive boost: d * (1 + h * 1.15 * d / (d + 0.35))
     *   f(0) = 0, f'(0) = 1 (C1 match at 0.36!), strictly increasing for all h >= 0.
     */
    fun evalZoneHighlight(l: Float, highlightsNorm: Float, zoneStart: Float = MIDTONES_END): Float {
        if (l <= zoneStart || abs(highlightsNorm) < 1e-5f) return l
        val d = l - zoneStart
        val dOut = if (highlightsNorm < 0f) {
            val a = (-highlightsNorm) * 1.85f
            d / (1f + a * d)
        } else {
            val a = highlightsNorm * 1.15f
            d * (1f + a * d / (d + 0.35f))
        }
        return zoneStart + dOut
    }

    /**
     * Strictly monotonic C1-smooth Whites curve on (0.52, inf).
     */
    fun evalZoneWhites(l: Float, whitesNorm: Float): Float {
        if (l <= WHITES_START || abs(whitesNorm) < 1e-5f) return l
        val d = l - WHITES_START
        val dOut = if (whitesNorm < 0f) {
            val a = (-whitesNorm) * 1.65f
            d / (1f + a * d)
        } else {
            val a = whitesNorm * 1.25f
            d * (1f + a * d / (d + 0.30f))
        }
        return WHITES_START + dOut
    }

    /**
     * Combined zone-isolated monotonic luminance transform.
     * Guarantees midtones [0.19, 0.36] are 100% invariant to Highlights and Shadows sliders.
     */
    fun applyZoneTone(
        lIn: Float,
        blacksNorm: Float,
        shadowsNorm: Float,
        highlightsNorm: Float,
        whitesNorm: Float,
    ): Float {
        if (lIn <= 0f) return 0f
        var l = evalZoneBlacks(lIn, blacksNorm.coerceIn(-1f, 1f))
        l = evalZoneShadow(l, shadowsNorm.coerceIn(-1f, 1f))
        l = evalZoneHighlight(l, highlightsNorm.coerceIn(-1f, 1f))
        l = evalZoneWhites(l, whitesNorm.coerceIn(-1f, 1f))
        return max(0f, l)
    }

    /**
     * Hue-preserving luminance scaling with clipped-spike highlight desaturation:
     * Only desaturates when prePeak > 1.0 && l > 0.52, capped at max 0.28.
     */
    fun scaleRgbPreserveHue(
        r: Float,
        g: Float,
        b: Float,
        lOut: Float,
    ): FloatArray {
        val l = max(luminance(r, g, b), 1e-6f)
        val prePeak = max(r, max(g, b))
        val ratio = lOut / l
        var nr = r * ratio
        var ng = g * ratio
        var nb = b * ratio

        if (prePeak > 1.0f && l > WHITES_START) {
            val desatFactor = min(0.28f, (prePeak - 1.0f) * 0.22f * ((l - WHITES_START) / 0.48f).coerceIn(0f, 1f))
            val outL = luminance(nr, ng, nb)
            nr = nr + (outL - nr) * desatFactor
            ng = ng + (outL - ng) * desatFactor
            nb = nb + (outL - nb) * desatFactor
        }
        return floatArrayOf(max(0f, nr), max(0f, ng), max(0f, nb))
    }

    /**
     * Builds a 256-entry strictly monotonic piecewise cubic Hermite (Fritsch-Carlson) curve LUT.
     */
    fun buildCurveLut(points: List<CurvePoint>, size: Int = 256): FloatArray {
        val sorted = points.sortedBy { it.x }.distinctBy { it.x }.ifEmpty {
            listOf(CurvePoint(0f, 0f), CurvePoint(1f, 1f))
        }
        val n = sorted.size
        if (n == 1) {
            val y = sorted[0].y.coerceIn(0f, 1f)
            return FloatArray(size) { y }
        }
        val xs = FloatArray(n) { sorted[it].x.coerceIn(0f, 1f) }
        val ys = FloatArray(n) { sorted[it].y.coerceIn(0f, 1f) }
        val dx = FloatArray(n - 1)
        val m = FloatArray(n - 1)
        for (i in 0 until n - 1) {
            dx[i] = max(xs[i + 1] - xs[i], 1e-5f)
            m[i] = (ys[i + 1] - ys[i]) / dx[i]
        }
        val t = FloatArray(n)
        t[0] = m[0]
        t[n - 1] = m[n - 2]
        for (i in 1 until n - 1) {
            t[i] = if (m[i - 1] * m[i] <= 0f) 0f else (m[i - 1] + m[i]) * 0.5f
        }
        // Fritsch-Carlson monotonicity constraint
        for (i in 0 until n - 1) {
            if (abs(m[i]) < 1e-6f) {
                t[i] = 0f
                t[i + 1] = 0f
            } else {
                val a = t[i] / m[i]
                val b = t[i + 1] / m[i]
                val s = a * a + b * b
                if (s > 9f) {
                    val tau = 3f / kotlin.math.sqrt(s)
                    t[i] = tau * a * m[i]
                    t[i + 1] = tau * b * m[i]
                }
            }
        }
        val lut = FloatArray(size)
        for (k in 0 until size) {
            val x = k / (size - 1f)
            if (x <= xs[0]) {
                lut[k] = ys[0]
                continue
            }
            if (x >= xs[n - 1]) {
                lut[k] = ys[n - 1]
                continue
            }
            var idx = 0
            while (idx < n - 2 && x > xs[idx + 1]) idx++
            val h = dx[idx]
            val u = (x - xs[idx]) / h
            val u2 = u * u
            val u3 = u2 * u
            val h00 = 2f * u3 - 3f * u2 + 1f
            val h10 = u3 - 2f * u2 + u
            val h01 = -2f * u3 + 3f * u2
            val h11 = u3 - u2
            lut[k] = (h00 * ys[idx] + h10 * h * t[idx] + h01 * ys[idx + 1] + h11 * h * t[idx + 1]).coerceIn(0f, 1f)
        }
        return lut
    }

    /**
     * Gentle S-curve contrast around middle gray (0.18 linear).
     */
    fun applyContrast(l: Float, contrastNorm: Float): Float {
        if (l <= 0f || abs(contrastNorm) < 1e-5f) return l
        val pivot = 0.18f
        val exponent = 1f + contrastNorm * 0.55f
        return (pivot * (l / pivot).coerceAtLeast(1e-6f).pow(exponent.coerceIn(0.45f, 1.75f)))
    }

    fun rgbToHsl(r: Float, g: Float, b: Float): FloatArray {
        val cMax = max(r, max(g, b))
        val cMin = min(r, min(g, b))
        val delta = cMax - cMin
        val l = (cMax + cMin) * 0.5f
        if (delta < 1e-6f) return floatArrayOf(0f, 0f, l)
        val s = if (l < 0.5f) delta / (cMax + cMin + 1e-6f) else delta / (2f - cMax - cMin + 1e-6f)
        val h = when (cMax) {
            r -> 60f * (((g - b) / delta) % 6f)
            g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        val hWrapped = if (h < 0f) h + 360f else h
        return floatArrayOf(hWrapped, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
    }

    fun hslToRgb(hDeg: Float, s: Float, l: Float): FloatArray {
        val h = ((hDeg % 360f) + 360f) % 360f
        val c = (1f - abs(2f * l - 1f)) * s.coerceIn(0f, 1f)
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = l - c * 0.5f
        val (rp, gp, bp) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return floatArrayOf((rp + m).coerceIn(0f, 1f), (gp + m).coerceIn(0f, 1f), (bp + m).coerceIn(0f, 1f))
    }
}
