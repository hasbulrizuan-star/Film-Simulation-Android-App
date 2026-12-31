package com.example.export

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import com.example.data.ExportConfig
import com.example.data.ExportFormat
import com.example.data.PhotoItem
import com.example.editor.pipeline.LinearEditProcessor
import com.example.editor.pipeline.SafeBitmapDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Streams edited photos directly to Scoped Storage MediaStore (DCIM/FilmSim)
 * with sampled OOM-safe decoding, EXIF orientation, unique collision-safe filenames,
 * and IS_PENDING cleanup on failure.
 */
object BatchExportEngine {

    private const val MAX_SAFE_EXPORT_EDGE = 4096

    suspend fun exportSinglePhoto(
        context: Context,
        photo: PhotoItem,
        config: ExportConfig,
    ): Result<Uri> = withContext(Dispatchers.IO) {
        val maxEdge = (config.resizePreset.maxEdgePx ?: MAX_SAFE_EXPORT_EDGE)
            .coerceAtMost(MAX_SAFE_EXPORT_EDGE)

        var srcBitmap: Bitmap? = null
        var renderedBitmap: Bitmap? = null
        try {
            srcBitmap = loadSourceBitmap(context, photo, maxEdge)
                ?: return@withContext Result.failure(IllegalStateException("Unable to decode ${photo.displayName}"))

            val rendered = LinearEditProcessor.renderBitmap(
                source = srcBitmap,
                params = photo.editParams,
                maxEdgePx = config.resizePreset.maxEdgePx,
            ).bitmap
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

    private fun loadSourceBitmap(context: Context, photo: PhotoItem, maxEdgePx: Int): Bitmap? {
        if (photo.drawableResId != null) {
            return SafeBitmapDecoder.decodeResourceSampled(context, photo.drawableResId, maxEdgePx)
        }
        val uriStr = photo.sourceUri ?: return null
        return SafeBitmapDecoder.decodeUriSampled(context, Uri.parse(uriStr), maxEdgePx)
    }
}
