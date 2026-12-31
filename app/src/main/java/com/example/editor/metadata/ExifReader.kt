package com.example.editor.metadata

import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import kotlin.math.roundToInt

/**
 * Lightweight on-device EXIF reader using the built-in Android framework ExifInterface
 * (zero extra dependencies, works safely on JPEG/PNG/WebP/DNG and degrades gracefully on RAWs).
 */
data class PhotoExifInfo(
    val displayName: String = "",
    val formatLabel: String = "",
    val dimensionsLabel: String = "—",
    val fileSizeLabel: String = "—",
    val cameraLabel: String = "—",
    val lensLabel: String = "—",
    val focalLengthLabel: String = "—",
    val apertureLabel: String = "—",
    val shutterLabel: String = "—",
    val isoLabel: String = "—",
    val exposureBiasLabel: String = "—",
    val dateTakenLabel: String = "—",
    val whiteBalanceLabel: String = "—",
)

object ExifReader {

    fun read(
        context: Context,
        uriString: String?,
        displayName: String,
        formatLabel: String,
        fallbackWidth: Int = 0,
        fallbackHeight: Int = 0,
        fallbackIso: Int = 0,
        fallbackShutter: String = "",
    ): PhotoExifInfo {
        val base = PhotoExifInfo(
            displayName = displayName,
            formatLabel = formatLabel,
            dimensionsLabel = if (fallbackWidth > 0 && fallbackHeight > 0) "${fallbackWidth} × ${fallbackHeight} px" else "—",
            isoLabel = if (fallbackIso > 0) "ISO $fallbackIso" else "—",
            shutterLabel = fallbackShutter.ifBlank { "—" },
        )
        if (uriString.isNullOrBlank()) return base

        return runCatching {
            val uri = Uri.parse(uriString)
            var sizeBytes = -1L
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !c.isNull(idx)) sizeBytes = c.getLong(idx)
                }
            }

            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                val w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0).takeIf { it > 0 } ?: fallbackWidth
                val h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0).takeIf { it > 0 } ?: fallbackHeight
                val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
                val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
                val camera = when {
                    model.isEmpty() && make.isEmpty() -> "—"
                    model.startsWith(make, ignoreCase = true) -> model
                    else -> "$make $model".trim()
                }
                val lens = exif.getAttribute("LensModel")?.trim().orEmpty().ifEmpty { "—" }
                val focal = formatRational(exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH), suffix = " mm")
                val aperture = exif.getAttribute(ExifInterface.TAG_F_NUMBER)
                    ?.toDoubleOrNull()
                    ?.let { "f/${"%.1f".format(it)}" }
                    ?: formatRational(exif.getAttribute(ExifInterface.TAG_APERTURE_VALUE), prefix = "f/")
                val shutter = formatShutter(exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME))
                    .takeIf { it != "—" } ?: base.shutterLabel
                val isoAttr = exif.getAttribute("PhotographicSensitivity")
                    ?: exif.getAttribute("ISOSpeedRatings")
                val iso = isoAttr?.trim()?.takeIf { it.isNotEmpty() }?.let { "ISO $it" } ?: base.isoLabel
                val evBias = formatRational(
                    exif.getAttribute(ExifInterface.TAG_EXPOSURE_BIAS_VALUE),
                    signed = true,
                    suffix = " EV",
                )
                val date = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                    ?: "—"
                val wb = when (exif.getAttributeInt(ExifInterface.TAG_WHITE_BALANCE, -1)) {
                    ExifInterface.WHITEBALANCE_AUTO -> "Auto"
                    ExifInterface.WHITEBALANCE_MANUAL -> "Manual"
                    else -> "—"
                }

                base.copy(
                    dimensionsLabel = if (w > 0 && h > 0) "${w} × ${h} px" else base.dimensionsLabel,
                    fileSizeLabel = formatFileSize(sizeBytes),
                    cameraLabel = camera,
                    lensLabel = lens,
                    focalLengthLabel = focal,
                    apertureLabel = aperture,
                    shutterLabel = shutter,
                    isoLabel = iso,
                    exposureBiasLabel = evBias,
                    dateTakenLabel = date,
                    whiteBalanceLabel = wb,
                )
            } ?: base.copy(fileSizeLabel = formatFileSize(sizeBytes))
        }.getOrDefault(base)
    }

    fun formatShutter(exposureTimeAttr: String?): String {
        val sec = exposureTimeAttr?.toDoubleOrNull() ?: return "—"
        if (sec <= 0.0 || !sec.isFinite()) return "—"
        return if (sec >= 0.4) {
            if (sec == sec.roundToInt().toDouble()) "${sec.roundToInt()}s" else "${"%.1f".format(sec)}s"
        } else {
            val denom = (1.0 / sec).roundToInt().coerceAtLeast(1)
            "1/${denom}s"
        }
    }

    fun formatFileSize(bytes: Long): String = when {
        bytes <= 0L -> "—"
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${"%.1f".format(bytes / 1024.0)} KB"
        else -> "${"%.2f".format(bytes / (1024.0 * 1024.0))} MB"
    }

    private fun formatRational(
        raw: String?,
        prefix: String = "",
        suffix: String = "",
        signed: Boolean = false,
    ): String {
        if (raw.isNullOrBlank()) return "—"
        val value = if (raw.contains('/')) {
            val parts = raw.split('/')
            val num = parts.getOrNull(0)?.toDoubleOrNull() ?: return "—"
            val den = parts.getOrNull(1)?.toDoubleOrNull() ?: return "—"
            if (den == 0.0) return "—"
            num / den
        } else {
            raw.toDoubleOrNull() ?: return "—"
        }
        if (!value.isFinite()) return "—"
        val signStr = if (signed && value > 0.001) "+" else ""
        val numStr = if (kotlin.math.abs(value - value.roundToInt()) < 0.05) {
            value.roundToInt().toString()
        } else {
            "%.1f".format(value)
        }
        return "$prefix$signStr$numStr$suffix"
    }
}
