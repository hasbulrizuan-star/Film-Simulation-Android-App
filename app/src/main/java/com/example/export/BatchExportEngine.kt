package com.example.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.data.ExportConfig
import com.example.data.ExportFormat
import com.example.data.PhotoItem
import com.example.editor.pipeline.LinearEditProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Streams edited photos directly to Scoped Storage MediaStore (DCIM/FilmSim)
 * with unique collision-safe filenames.
 */
object BatchExportEngine {

    suspend fun exportSinglePhoto(
        context: Context,
        photo: PhotoItem,
        config: ExportConfig,
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            val srcBitmap = loadSourceBitmap(context, photo)
                ?: error("Unable to decode ${photo.displayName}")

            val rendered = LinearEditProcessor.renderBitmap(
                source = srcBitmap,
                params = photo.editParams,
                maxEdgePx = config.resizePreset.maxEdgePx,
            ).bitmap

            val safeStem = photo.displayName.substringBeforeLast('.')
                .replace(Regex("[^A-Za-z0-9_-]"), "_")
                .ifBlank { "FilmSim" }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val fileName = "${safeStem}_${photo.editParams.filmSim.shortName.replace(" ", "")}_$stamp.${config.format.extension}"

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, config.format.mimeType)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/FilmSim")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore failed to allocate output URI")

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

            resolver.openOutputStream(uri)?.use { out ->
                rendered.compress(compressFormat, config.quality.coerceIn(50, 100), out)
            } ?: error("Cannot open output stream for $uri")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
            }
            uri
        }
    }

    private fun loadSourceBitmap(context: Context, photo: PhotoItem): Bitmap? {
        if (photo.drawableResId != null) {
            return BitmapFactory.decodeResource(context.resources, photo.drawableResId)
        }
        val uriStr = photo.sourceUri ?: return null
        val uri = Uri.parse(uriStr)
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it)
        }
    }
}
