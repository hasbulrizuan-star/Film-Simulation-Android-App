package com.example.editor.pipeline

import com.example.data.EditParams

/**
 * JNI bridge to libfilmsim_native.so (C++ NDK + LibRaw + multi-threaded PureRAW).
 * Gracefully detects absence of the native library in pure JVM / non-NDK builds and
 * falls back to the bit-matched Kotlin linear-light engine.
 */
object NativeBridge {
    val isNativeLoaded: Boolean = try {
        System.loadLibrary("filmsim_native")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun engineLabel(): String =
        if (isNativeLoaded) "C++ NDK + LibRaw (MT)" else "Linear Float Engine (GL/KT)"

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

    fun decodeRawToLinear(filePath: String, fullSensor: Boolean): FloatArray? {
        if (!isNativeLoaded) return null
        return runCatching { nativeDecodeRaw(filePath, fullSensor) }.getOrNull()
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

    private external fun nativeDecodeRaw(filePath: String, fullSensor: Boolean): FloatArray?
}
