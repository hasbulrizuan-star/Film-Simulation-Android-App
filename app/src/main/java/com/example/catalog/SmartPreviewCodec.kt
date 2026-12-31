package com.example.catalog

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * Compact binary Linear IEEE 754 Half-Float (FP16) Smart Preview codec (".fsp").
 *
 * Modeled after Adobe Lightroom Classic's Smart Preview DNG concept:
 * - Stores scene-linear RGB in 16-bit floating point (preserving HDR highlight headroom > 1.0
 *   and preventing 8-bit quantization banding during aggressive EV / Highlights / Shadows edits).
 * - ~50% smaller than FP32 and ~85-90% smaller than a 45MP RAW original.
 * - Uses physically linear area-averaging when downscaling above 2560px max edge so editing
 *   tonal response, contrast, and color closely matches the full-resolution original RAW export.
 */
object SmartPreviewCodec {
    const val MAGIC = 0x46535031 // "FSP1"
    const val FORMAT_VERSION = 1

    data class FspImage(
        val width: Int,
        val height: Int,
        val originalWidth: Int,
        val originalHeight: Int,
        val sourceSizeBytes: Long,
        val sourceLastModified: Long,
        val isFullSensorLinear: Boolean,
        val linearRgb: FloatArray,
    )

    data class FspHeader(
        val width: Int,
        val height: Int,
        val originalWidth: Int,
        val originalHeight: Int,
        val sourceSizeBytes: Long,
        val sourceLastModified: Long,
        val isFullSensorLinear: Boolean,
    )

    fun floatToHalfBits(value: Float): Short {
        val fbits = java.lang.Float.floatToRawIntBits(if (value.isFinite()) value else 0f)
        val sign = (fbits ushr 16) and 0x8000
        var exp = ((fbits ushr 23) and 0xFF) - 127 + 15
        var mant = fbits and 0x007FFFFF

        return when {
            exp <= 0 -> {
                if (exp < -10) return sign.toShort()
                mant = mant or 0x00800000
                val shift = 14 - exp
                var halfMant = mant ushr shift
                if (((mant ushr (shift - 1)) and 1) != 0) halfMant++
                (sign or halfMant).toShort()
            }
            exp >= 31 -> {
                // Saturate to largest finite FP16 value (65504.0) to keep linear edits finite
                (sign or 0x7BFF).toShort()
            }
            else -> {
                var half = sign or (exp shl 10) or (mant ushr 13)
                if ((mant and 0x00001000) != 0) half++
                half.toShort()
            }
        }
    }

    fun halfBitsToFloat(half: Short): Float {
        val h = half.toInt() and 0xFFFF
        val sign = (h and 0x8000) shl 16
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x03FF

        val outBits = when (exp) {
            0 -> {
                if (mant == 0) {
                    sign
                } else {
                    var m = mant
                    var e = -14
                    while ((m and 0x0400) == 0) {
                        m = m shl 1
                        e--
                    }
                    m = m and 0x03FF
                    sign or ((e + 127) shl 23) or (m shl 13)
                }
            }
            31 -> {
                // Finite fallback
                sign or (0xFE shl 23)
            }
            else -> {
                sign or ((exp - 15 + 127) shl 23) or (mant shl 13)
            }
        }
        return java.lang.Float.intBitsToFloat(outBits)
    }

    /**
     * Physically linear box/area-average downscaler.
     * Avoids gamma-space darkening and aliasing artifacts when creating 2560px Smart Previews.
     */
    fun downscaleLinearArea(
        src: FloatArray,
        srcW: Int,
        srcH: Int,
        maxEdgePx: Int,
    ): Triple<Int, Int, FloatArray> {
        val maxDim = max(srcW, srcH)
        if (maxEdgePx <= 0 || maxDim <= maxEdgePx) {
            return Triple(srcW, srcH, src)
        }
        val scale = maxEdgePx.toFloat() / maxDim.toFloat()
        val dstW = (srcW * scale).toInt().coerceAtLeast(1)
        val dstH = (srcH * scale).toInt().coerceAtLeast(1)
        val dst = FloatArray(dstW * dstH * 3)

        val xRatio = srcW.toFloat() / dstW.toFloat()
        val yRatio = srcH.toFloat() / dstH.toFloat()

        for (dy in 0 until dstH) {
            val sy0 = (dy * yRatio).toInt().coerceIn(0, srcH - 1)
            val sy1 = min(srcH, max(sy0 + 1, ((dy + 1) * yRatio).toInt()))
            for (dx in 0 until dstW) {
                val sx0 = (dx * xRatio).toInt().coerceIn(0, srcW - 1)
                val sx1 = min(srcW, max(sx0 + 1, ((dx + 1) * xRatio).toInt()))
                var sumR = 0f
                var sumG = 0f
                var sumB = 0f
                var count = 0
                for (sy in sy0 until sy1) {
                    val rowOff = sy * srcW
                    for (sx in sx0 until sx1) {
                        val p = (rowOff + sx) * 3
                        sumR += src[p]
                        sumG += src[p + 1]
                        sumB += src[p + 2]
                        count++
                    }
                }
                val inv = if (count > 0) 1f / count else 1f
                val out = (dy * dstW + dx) * 3
                dst[out] = sumR * inv
                dst[out + 1] = sumG * inv
                dst[out + 2] = sumB * inv
            }
        }
        return Triple(dstW, dstH, dst)
    }

    fun writeFsp(file: File, image: FspImage): Long {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        val pixelCount = image.width * image.height
        val rowFloats = image.width * 3
        val rowBytes = ByteBuffer.allocate(rowFloats * 2).order(ByteOrder.LITTLE_ENDIAN)

        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 64 * 1024)).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(FORMAT_VERSION)
            out.writeInt(image.width)
            out.writeInt(image.height)
            out.writeInt(image.originalWidth)
            out.writeInt(image.originalHeight)
            out.writeLong(image.sourceSizeBytes)
            out.writeLong(image.sourceLastModified)
            out.writeByte(if (image.isFullSensorLinear) 1 else 0)

            var offset = 0
            for (y in 0 until image.height) {
                rowBytes.clear()
                for (i in 0 until rowFloats) {
                    rowBytes.putShort(floatToHalfBits(image.linearRgb[offset + i]))
                }
                out.write(rowBytes.array(), 0, rowFloats * 2)
                offset += rowFloats
            }
            out.flush()
        }
        check(pixelCount > 0) { "Empty smart preview buffer" }
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        return file.length()
    }

    fun readHeader(file: File): FspHeader? = runCatching {
        if (!file.exists() || file.length() < 41L) return null
        DataInputStream(BufferedInputStream(FileInputStream(file), 4096)).use { inp ->
            if (inp.readInt() != MAGIC) return null
            if (inp.readInt() != FORMAT_VERSION) return null
            val w = inp.readInt()
            val h = inp.readInt()
            val origW = inp.readInt()
            val origH = inp.readInt()
            val srcSize = inp.readLong()
            val srcMod = inp.readLong()
            val isLinear = inp.readByte().toInt() != 0
            if (w <= 0 || h <= 0 || origW <= 0 || origH <= 0) return null
            FspHeader(w, h, origW, origH, srcSize, srcMod, isLinear)
        }
    }.getOrNull()

    fun readFsp(file: File): FspImage? = runCatching {
        if (!file.exists() || file.length() < 41L) return null
        DataInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { inp ->
            if (inp.readInt() != MAGIC) return null
            if (inp.readInt() != FORMAT_VERSION) return null
            val w = inp.readInt()
            val h = inp.readInt()
            val origW = inp.readInt()
            val origH = inp.readInt()
            val srcSize = inp.readLong()
            val srcMod = inp.readLong()
            val isLinear = inp.readByte().toInt() != 0
            if (w <= 0 || h <= 0 || origW <= 0 || origH <= 0) return null

            val totalFloats = w * h * 3
            val expectedPayloadBytes = totalFloats.toLong() * 2L
            if (file.length() < 41L + expectedPayloadBytes) return null

            val linear = FloatArray(totalFloats)
            val rowByteLen = w * 3 * 2
            val rawRow = ByteArray(rowByteLen)
            val bb = ByteBuffer.wrap(rawRow).order(ByteOrder.LITTLE_ENDIAN)
            var offset = 0
            for (y in 0 until h) {
                inp.readFully(rawRow)
                bb.position(0)
                for (i in 0 until w * 3) {
                    linear[offset + i] = halfBitsToFloat(bb.short)
                }
                offset += w * 3
            }
            FspImage(w, h, origW, origH, srcSize, srcMod, isLinear, linear)
        }
    }.getOrNull()
}
