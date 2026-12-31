package com.example.editor.pipeline

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.max

/**
 * Pure Android framework bitmap decoding, EXIF orientation normalization,
 * OpenableColumns display-name lookup, and Scoped Storage MediaStore helpers.
 */
object SafeBitmapDecoder {

    fun decodeResourceSampled(
        context: Context,
        resId: Int,
        maxEdgePx: Int,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(context.resources, resId, bounds)
        val initialSample = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
        var sample = initialSample
        while (sample <= 32) {
            try {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val raw = BitmapFactory.decodeResource(context.resources, resId, opts) ?: return null
                return ensureArgb8888(raw)
            } catch (_: OutOfMemoryError) {
                sample *= 2
            }
        }
        return null
    }

    fun decodeUriSampled(
        context: Context,
        uri: Uri,
        maxEdgePx: Int,
    ): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
        }
        val initialSample = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
        val orientation = readExifOrientation(context, uri)

        var sample = initialSample
        while (sample <= 32) {
            try {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = resolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                } ?: return null
                val oriented = applyExifOrientation(decoded, orientation)
                return ensureArgb8888(oriented)
            } catch (_: OutOfMemoryError) {
                sample *= 2
            } catch (_: SecurityException) {
                return null
            } catch (_: Throwable) {
                return null
            }
        }
        return null
    }

    fun readExifOrientation(context: Context, uri: Uri): Int = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return runCatching {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap && !bitmap.isRecycled) bitmap.recycle()
            rotated
        }.getOrDefault(bitmap)
    }

    fun ensureArgb8888(bitmap: Bitmap): Bitmap {
        if (bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        val copy = runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return bitmap
        if (copy !== bitmap && !bitmap.isRecycled) bitmap.recycle()
        return copy
    }

    fun computeInSampleSize(outWidth: Int, outHeight: Int, maxEdgePx: Int): Int {
        if (outWidth <= 0 || outHeight <= 0 || maxEdgePx <= 0) return 1
        var sample = 1
        val maxDim = max(outWidth, outHeight)
        while ((maxDim / sample) > maxEdgePx * 1.35f) {
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    fun queryDisplayName(context: Context, uri: Uri, fallback: String): String {
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: fallback
    }

    /**
     * Streams arbitrary media bytes directly into Scoped Storage MediaStore (DCIM/FilmSim)
     * with IS_PENDING protection and automatic cleanup if writing fails.
     */
    inline fun saveToDcimFilmSim(
        context: Context,
        displayName: String,
        mimeType: String,
        writer: (OutputStream) -> Boolean,
    ): Result<Uri> = runCatching {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/FilmSim")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore failed to allocate output URI")

        var ok = false
        try {
            val stream = resolver.openOutputStream(uri)
                ?: error("Cannot open output stream for $uri")
            stream.use { out ->
                ok = writer(out)
            }
            if (!ok) error("Failed writing media bytes for $displayName")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
            }
            uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    fun copyStream(input: InputStream, output: OutputStream): Long {
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
            total += read
        }
        output.flush()
        return total
    }
}
