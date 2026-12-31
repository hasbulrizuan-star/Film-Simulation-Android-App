package com.example.export

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import com.example.data.ExportConfig
import com.example.data.ExportFormat
import com.example.data.PhotoItem
import com.example.data.ResizePreset
import com.example.editor.pipeline.LinearEditProcessor
import com.example.editor.pipeline.SafeBitmapDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-Resolution Original Export Engine.
 *
 * Strict guarantees:
 * - **NEVER** reads from `photo.smartPreviewPath`, Smart Preview `.fsp` caches, or embedded thumbnails.
 * - **NO** hidden 4096px clamp: full-resolution exports decode 1:1 native sensor pixels.
 * - For RAW photos (`photo.isRaw == true`), `resizePreset` is ALWAYS ignored — every RAW exports
 *   strictly at FULL native sensor resolution (LibRaw full-sensor linear float first, else
 *   full-resolution OS ImageDecoder / BitmapFactory `inSampleSize = 1`).
 * - If a proprietary RAW cannot be decoded at full resolution, export fails loudly rather than
 *   silently exporting a low-res embedded preview.
 */
object BatchExportEngine {

    /**
     * Resolves the effective export max edge for a given photo & config.
     * RAW photos ALWAYS return `null` (1:1 full native sensor resolution, never resized).
     */
    fun resolveEffectiveMaxEdge(isRaw: Boolean, resizePreset: ResizePreset): Int? {
        if (isRaw) return null
        return resizePreset.maxEdgePx
    }

    suspend fun exportSinglePhoto(
        context: Context,
        photo: PhotoItem,
        config: ExportConfig,
    ): Result<Uri> = withContext(Dispatchers.IO) {
        val effectiveMaxEdge = resolveEffectiveMaxEdge(photo.isRaw, config.resizePreset)
        var srcBitmap: Bitmap? = null
        var renderedBitmap: Bitmap? = null
        try {
            val uri = photo.sourceUri?.let(Uri::parse)

            // 1. For RAW originals, always try native LibRaw FULL-SENSOR linear float first
            val rawLinear = if (photo.isRaw && uri != null) {
                SafeBitmapDecoder.decodeRawFullSensorViaNative(context, uri, photo.rawFormat)
            } else null

            val rendered = if (rawLinear != null) {
                LinearEditProcessor.renderLinearBuffer(
                    sourceLinear = rawLinear.linearRgb,
                    sourceWidth = rawLinear.width,
                    sourceHeight = rawLinear.height,
                    params = photo.editParams,
                    maxEdgePx = null, // RAW ALWAYS exports full native sensor resolution
                ).bitmap
            } else {
                // 2. Load ORIGINAL file at EXACT 1:1 FULL resolution (zero inSampleSize, zero Smart Preview)
                srcBitmap = loadFullResolutionOriginal(context, photo)
                    ?: return@withContext Result.failure(
                        IllegalStateException(
                            if (photo.isRaw) {
                                "Cannot decode full-resolution RAW for ${photo.displayName} (.${photo.rawFormat}). Refusing to export a low-res preview."
                            } else {
                                "Unable to decode full-resolution original ${photo.displayName}"
                            },
                        ),
                    )
                LinearEditProcessor.renderBitmap(
                    source = srcBitmap,
                    params = photo.editParams,
                    maxEdgePx = effectiveMaxEdge,
                ).bitmap
            }
            renderedBitmap = rendered

            val safeStem = photo.displayName.substringBeforeLast('.')
                .replace(Regex("[^A-Za-z0-9_-]"), "_")
                .ifBlank { "FilmSim" }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val fileName = "${safeStem}_${photo.editParams.filmSim.shortName.replace(" ", "")}_$stamp.${config.format.extension}"

            val compressFormat = when (config.format) {
                ExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
                ExportFormat.PNG -> Bitmap.CompressFormat.PNG
                ExportFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
            }

            SafeBitmapDecoder.saveToDcimFilmSim(
                context = context,
                displayName = fileName,
                mimeType = config.format.mimeType,
            ) { out ->
                rendered.compress(compressFormat, config.quality.coerceIn(50, 100), out)
            }
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            if (renderedBitmap != null && renderedBitmap !== srcBitmap && !renderedBitmap.isRecycled) {
                renderedBitmap.recycle()
            }
            if (srcBitmap != null && !srcBitmap.isRecycled) {
                srcBitmap.recycle()
            }
        }
    }

    private fun loadFullResolutionOriginal(context: Context, photo: PhotoItem): Bitmap? {
        if (photo.drawableResId != null) {
            return SafeBitmapDecoder.decodeResourceFullResolution(context, photo.drawableResId)
        }
        val uriStr = photo.sourceUri ?: return null
        return SafeBitmapDecoder.decodeUriFullResolution(context, Uri.parse(uriStr))
    }
}
