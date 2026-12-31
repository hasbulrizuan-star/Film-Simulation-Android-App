package com.example.editor.pipeline

import com.example.data.FilmSimProfile
import java.io.BufferedReader
import java.io.StringReader
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/**
 * Built-in 9 Film Simulations plus .cube 3D LUT parser and trilinear sampler.
 */
object FilmSimLibrary {

    data class CubeLut3D(
        val title: String,
        val size: Int,
        val data: FloatArray, // size^3 * 3 packed RGB floats
    ) {
        fun sample(rIn: Float, gIn: Float, bIn: Float): FloatArray {
            val maxIdx = size - 1
            val r = rIn.coerceIn(0f, 1f) * maxIdx
            val g = gIn.coerceIn(0f, 1f) * maxIdx
            val b = bIn.coerceIn(0f, 1f) * maxIdx

            val r0 = floor(r).toInt().coerceIn(0, maxIdx)
            val g0 = floor(g).toInt().coerceIn(0, maxIdx)
            val b0 = floor(b).toInt().coerceIn(0, maxIdx)
            val r1 = (r0 + 1).coerceAtMost(maxIdx)
            val g1 = (g0 + 1).coerceAtMost(maxIdx)
            val b1 = (b0 + 1).coerceAtMost(maxIdx)

            val fr = r - r0
            val fg = g - g0
            val fb = b - b0

            fun at(ri: Int, gi: Int, bi: Int, c: Int): Float =
                data[((bi * size + gi) * size + ri) * 3 + c]

            val out = FloatArray(3)
            for (c in 0..2) {
                val c000 = at(r0, g0, b0, c)
                val c100 = at(r1, g0, b0, c)
                val c010 = at(r0, g1, b0, c)
                val c110 = at(r1, g1, b0, c)
                val c001 = at(r0, g0, b1, c)
                val c101 = at(r1, g0, b1, c)
                val c011 = at(r0, g1, b1, c)
                val c111 = at(r1, g1, b1, c)

                val c00 = c000 + (c100 - c000) * fr
                val c10 = c010 + (c110 - c010) * fr
                val c01 = c001 + (c101 - c001) * fr
                val c11 = c011 + (c111 - c011) * fr

                val c0 = c00 + (c10 - c00) * fg
                val c1 = c01 + (c11 - c01) * fg
                out[c] = c0 + (c1 - c0) * fb
            }
            return out
        }
    }

    fun parseCubeLut(cubeContent: String, fallbackName: String = "Custom LUT"): CubeLut3D? {
        var size = 0
        var title = fallbackName
        val values = ArrayList<Float>(33 * 33 * 33 * 3)
        BufferedReader(StringReader(cubeContent)).useLines { lines ->
            lines.forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                when {
                    line.startsWith("TITLE", ignoreCase = true) -> {
                        title = line.substringAfter(" ").trim().trim('"').ifBlank { fallbackName }
                    }
                    line.startsWith("LUT_3D_SIZE", ignoreCase = true) -> {
                        size = line.substringAfterLast(" ").toIntOrNull() ?: 0
                    }
                    line.startsWith("DOMAIN_", ignoreCase = true) -> { /* default 0..1 */ }
                    else -> {
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size >= 3) {
                            val r = parts[0].toFloatOrNull()
                            val g = parts[1].toFloatOrNull()
                            val b = parts[2].toFloatOrNull()
                            if (r != null && g != null && b != null) {
                                values.add(r)
                                values.add(g)
                                values.add(b)
                            }
                        }
                    }
                }
            }
        }
        val expected = size * size * size * 3
        if (size < 2 || values.size < expected) return null
        return CubeLut3D(
            title = title,
            size = size,
            data = FloatArray(expected) { values[it] },
        )
    }

    /**
     * Applies a built-in Film Simulation directly in linear RGB space, blended by [strength01].
     */
    fun applyFilmSimLinear(
        r: Float,
        g: Float,
        b: Float,
        profile: FilmSimProfile,
        strength01: Float,
    ): FloatArray {
        val s = strength01.coerceIn(0f, 1f)
        if (profile == FilmSimProfile.NATURAL || s < 1e-4f) return floatArrayOf(r, g, b)

        var nr = r
        var ng = g
        var nb = b

        when (profile) {
            FilmSimProfile.CLASSIC_CHROME -> {
                // Documentary muted primaries, crisp cool shadow roll, subtle teal sky
                val l = LinearMath.luminance(nr, ng, nb)
                nr = l + (nr - l) * 0.80f
                ng = l + (ng - l) * 0.84f
                nb = l + (nb - l) * 0.88f
                // Soft filmic shadow toe & highlight compression
                val toe = (1f - l.coerceIn(0f, 0.3f) / 0.3f)
                nb += toe * 0.008f
                nr += (1f - toe) * 0.012f
                // Contrast punch around midgray
                val cr = 0.18f * (nr / 0.18f).coerceAtLeast(1e-5f).pow(1.09f)
                val cg = 0.18f * (ng / 0.18f).coerceAtLeast(1e-5f).pow(1.08f)
                val cb = 0.18f * (nb / 0.18f).coerceAtLeast(1e-5f).pow(1.07f)
                nr = cr; ng = cg; nb = cb
            }

            FilmSimProfile.VELVIA_50 -> {
                // Vivid slide film: deep saturation, rich emerald greens & cobalt blues, dramatic shadows
                val l = LinearMath.luminance(nr, ng, nb)
                val boost = 1.32f
                nr = l + (nr - l) * boost
                ng = l + (ng - l) * (boost + 0.06f)
                nb = l + (nb - l) * (boost + 0.08f)
                nr = 0.18f * (nr / 0.18f).coerceAtLeast(1e-5f).pow(1.16f)
                ng = 0.18f * (ng / 0.18f).coerceAtLeast(1e-5f).pow(1.16f)
                nb = 0.18f * (nb / 0.18f).coerceAtLeast(1e-5f).pow(1.18f)
                // Gentle magenta shadow hint
                if (l < 0.12f) {
                    val w = (1f - l / 0.12f)
                    nr += w * 0.004f
                    nb += w * 0.006f
                }
            }

            FilmSimProfile.PORTRA_400 -> {
                // Luminous warm skin tones, gentle rolled highlights, open creamy shadows
                val l = LinearMath.luminance(nr, ng, nb)
                val matR = nr * 1.035f + ng * 0.015f
                val matG = ng * 1.005f + nr * 0.012f
                val matB = nb * 0.965f + ng * 0.015f
                nr = matR; ng = matG; nb = matB
                // Lift deepest shadow toe slightly for signature pastel latitude
                val toe = (1f - (l / 0.25f).coerceIn(0f, 1f))
                nr += toe * 0.009f
                ng += toe * 0.008f
                nb += toe * 0.007f
                // Soft highlight shoulder
                if (nr > 0.6f) nr = 0.6f + (nr - 0.6f) / (1f + (nr - 0.6f) * 0.45f)
                if (ng > 0.6f) ng = 0.6f + (ng - 0.6f) / (1f + (ng - 0.6f) * 0.45f)
                if (nb > 0.6f) nb = 0.6f + (nb - 0.6f) / (1f + (nb - 0.6f) * 0.48f)
                val newL = LinearMath.luminance(nr, ng, nb)
                nr = newL + (nr - newL) * 0.94f
                ng = newL + (ng - newL) * 0.95f
                nb = newL + (nb - newL) * 0.90f
            }

            FilmSimProfile.KODAK_GOLD_200 -> {
                // Golden-hour nostalgia: amber mids, warm yellows, cyan-leaning cool shadows
                nr *= 1.08f
                ng *= 1.01f
                nb *= 0.89f
                val l = LinearMath.luminance(nr, ng, nb)
                if (l < 0.14f) {
                    val w = 1f - l / 0.14f
                    ng += w * 0.006f
                    nb += w * 0.011f
                }
                nr = 0.18f * (nr / 0.18f).coerceAtLeast(1e-5f).pow(1.06f)
                ng = 0.18f * (ng / 0.18f).coerceAtLeast(1e-5f).pow(1.05f)
                nb = 0.18f * (nb / 0.18f).coerceAtLeast(1e-5f).pow(1.04f)
            }

            FilmSimProfile.CINESTILL_800T -> {
                // Tungsten cinema stock: cool cyan/teal shadows, warm amber highlights, subtle red push
                val l = LinearMath.luminance(nr, ng, nb)
                val shadowW = (1f - (l / 0.35f).coerceIn(0f, 1f))
                val highW = ((l - 0.35f) / 0.65f).coerceIn(0f, 1f)
                nr = nr * (0.94f + highW * 0.18f)
                ng = ng * (1.02f - highW * 0.02f) + shadowW * 0.008f
                nb = nb * (1.10f - highW * 0.16f) + shadowW * 0.018f
                nr = 0.18f * (nr / 0.18f).coerceAtLeast(1e-5f).pow(1.10f)
                ng = 0.18f * (ng / 0.18f).coerceAtLeast(1e-5f).pow(1.08f)
                nb = 0.18f * (nb / 0.18f).coerceAtLeast(1e-5f).pow(1.06f)
            }

            FilmSimProfile.ACROS_100_II -> {
                // Orthopanchromatic B&W: silky smooth midtones, deep rich blacks, refined red/green filter balance
                val mono = (0.30f * nr + 0.58f * ng + 0.12f * nb).coerceAtLeast(0f)
                val c = 0.18f * (mono / 0.18f).coerceAtLeast(1e-5f).pow(1.14f)
                // Subtle cool silver-gelatin paper tint
                nr = c * 0.99f
                ng = c * 1.00f
                nb = c * 1.015f
            }

            FilmSimProfile.TRIX_400 -> {
                // Classic gritty photojournalism B&W: high-contrast curve, pushed shadows, warm selenium paper base
                val mono = (0.34f * nr + 0.55f * ng + 0.11f * nb).coerceAtLeast(0f)
                val c = 0.18f * (mono / 0.18f).coerceAtLeast(1e-5f).pow(1.26f)
                val shoulder = if (c > 0.55f) 0.55f + (c - 0.55f) * 0.85f else c
                nr = shoulder * 1.015f
                ng = shoulder * 1.002f
                nb = shoulder * 0.985f
            }

            FilmSimProfile.NOSTALGIC_NEGATIVE -> {
                // Amber highlights, lifted warm shadows, muted teal-slate greens
                val l = LinearMath.luminance(nr, ng, nb)
                nr = nr * 1.06f + 0.008f
                ng = ng * 0.98f + 0.004f
                nb = nb * 0.91f
                val hiW = ((l - 0.25f) / 0.75f).coerceIn(0f, 1f)
                nr += hiW * 0.045f
                ng += hiW * 0.015f
                val newL = LinearMath.luminance(nr, ng, nb)
                nr = newL + (nr - newL) * 0.90f
                ng = newL + (ng - newL) * 0.88f
                nb = newL + (nb - newL) * 0.84f
            }

            FilmSimProfile.NATURAL -> Unit
        }

        if (s >= 1f - 1e-4f) {
            return floatArrayOf(nr.coerceAtLeast(0f), ng.coerceAtLeast(0f), nb.coerceAtLeast(0f))
        }

        // Blend in extended perceptual gamma-2.2 space so 0% -> 50% -> 100% feels visually linear
        // while preserving HDR linear values above 1.0 for downstream tone curves and shoulder compression.
        val oPr = r.coerceAtLeast(0f).pow(INV_BLEND_GAMMA)
        val oPg = g.coerceAtLeast(0f).pow(INV_BLEND_GAMMA)
        val oPb = b.coerceAtLeast(0f).pow(INV_BLEND_GAMMA)
        val sPr = nr.coerceAtLeast(0f).pow(INV_BLEND_GAMMA)
        val sPg = ng.coerceAtLeast(0f).pow(INV_BLEND_GAMMA)
        val sPb = nb.coerceAtLeast(0f).pow(INV_BLEND_GAMMA)

        val outR = (oPr + (sPr - oPr) * s).coerceAtLeast(0f).pow(BLEND_GAMMA)
        val outG = (oPg + (sPg - oPg) * s).coerceAtLeast(0f).pow(BLEND_GAMMA)
        val outB = (oPb + (sPb - oPb) * s).coerceAtLeast(0f).pow(BLEND_GAMMA)
        return if (abs(outR - r) + abs(outG - g) + abs(outB - b) < 1e-7f) {
            floatArrayOf(r, g, b)
        } else {
            floatArrayOf(outR, outG, outB)
        }
    }

    private const val BLEND_GAMMA = 2.2f
    private const val INV_BLEND_GAMMA = 1f / 2.2f
}
