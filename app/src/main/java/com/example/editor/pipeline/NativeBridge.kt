package com.example.editor.pipeline

import com.example.data.EditParams

/**
 * Full-sensor linear floating-point RGB buffer returned from native LibRaw or full-res decode.
 */
data class RawLinearBuffer(
    val width: Int,
    val height: Int,
    val linearRgb: FloatArray,
)

/**
 * JNI bridge to libfilmsim_native.so (C++ NDK + LibRaw + multi-threaded PureRAW).
 * RAW decoding strictly targets full native sensor resolution with zero preview fallbacks.
 */
object NativeBridge {
    val isNativeLoaded: Boolean = try {
        System.loadLibrary("filmsim_native")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun engineLabel(): String =
        if (isNativeLoaded) "C++ NDK + LibRaw (MT)" else "Linear Float Engine (KT)"

    fun tryProcessLinearBuffer(
        linearRgb: FloatArray,
        width: Int,
        height: Int,
        params: EditParams,
    ): Boolean {
        if (!isNativeLoaded) return false
        return try {
            nativeProcessLinearBuffer(
                linearRgb = linearRgb,
                width = width,
                height = height,
                exposureEv = params.exposure,
                contrast = params.contrast / 100f,
                highlights = params.highlights / 100f,
                shadows = params.shadows / 100f,
                whites = params.whites / 100f,
                blacks = params.blacks / 100f,
                warmth = params.warmth / 100f,
                tint = params.tint / 100f,
                pureDenoise = params.pureDenoise / 100f,
                pureDetail = params.pureDetail / 100f,
                filmSimId = params.filmSim.ordinal,
                filmSimStrength = params.filmSimStrength / 100f,
            )
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Always decodes RAW at full native sensor resolution directly to linear float RGB.
     * Returns null when the native LibRaw library is unavailable or cannot decode the file.
     */
    fun decodeRawFullSensor(filePath: String): RawLinearBuffer? {
        if (!isNativeLoaded) return null
        val dims = IntArray(2)
        val data = runCatching { nativeDecodeRawFullSensor(filePath, dims) }.getOrNull() ?: return null
        val w = dims[0]
        val h = dims[1]
        if (w <= 0 || h <= 0 || data.size < w * h * 3) return null
        return RawLinearBuffer(w, h, data)
    }

    fun supportedRawExtensions(): Set<String> =
        setOf("dng", "arw", "cr2", "cr3", "nef", "raf", "rw2", "orf", "pef")

    private external fun nativeProcessLinearBuffer(
        linearRgb: FloatArray,
        width: Int,
        height: Int,
        exposureEv: Float,
        contrast: Float,
        highlights: Float,
        shadows: Float,
        whites: Float,
        blacks: Float,
        warmth: Float,
        tint: Float,
        pureDenoise: Float,
        pureDetail: Float,
        filmSimId: Int,
        filmSimStrength: Float,
    )

    private external fun nativeDecodeRawFullSensor(filePath: String, outDims: IntArray): FloatArray?
}
