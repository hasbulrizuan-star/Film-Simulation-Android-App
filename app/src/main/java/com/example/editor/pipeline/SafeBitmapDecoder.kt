package com.example.editor.pipeline

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.max

/**
 * Metadata read from the original full-resolution source without decoding pixels.
 */
data class SourceFileMetadata(
    val sizeBytes: Long = 0L,
    val lastModifiedMs: Long = 0L,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
)

/**
 * Pure Android framework bitmap decoding, full-resolution original RAW/photo loading,
 * EXIF orientation normalization, OpenableColumns metadata lookup, and Scoped Storage MediaStore helpers.
 */
object SafeBitmapDecoder {

    /**
     * Reads original source file size, last-modified timestamp, and native image dimensions.
     */
    fun readSourceMetadata(context: Context, uri: Uri): SourceFileMetadata {
        val resolver = context.contentResolver
        var sizeBytes = 0L
        var lastModified = 0L
        runCatching {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                    }
                    val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (modIdx >= 0 && !cursor.isNull(modIdx)) {
                        lastModified = cursor.getLong(modIdx).coerceAtLeast(0L)
                    }
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
        }
        return SourceFileMetadata(
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModified,
            widthPx = bounds.outWidth.coerceAtLeast(0),
            heightPx = bounds.outHeight.coerceAtLeast(0),
        )
    }

    /**
     * Decodes a RAW file at FULL native sensor resolution into linear floating-point RGB
     * using native LibRaw when compiled into the APK.
     * Returns null if LibRaw is unavailable or refuses to decode — never extracts embedded thumbnails.
     */
    fun decodeRawFullSensorViaNative(context: Context, uri: Uri, extHint: String = "dng"): RawLinearBuffer? {
        if (!NativeBridge.isNativeLoaded) return null
        val safeExt = extHint.lowercase().filter { it.isLetterOrDigit() }.ifBlank { "dng" }
        val tmpDir = File(context.cacheDir, "raw_tmp").apply { mkdirs() }
        val tmpFile = File(tmpDir, "export_${System.nanoTime()}.$safeExt")
        return try {
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    copyStream(input, output)
                }
            } ?: return null
            if (copied <= 0L) return null
            NativeBridge.decodeRawFullSensor(tmpFile.absolutePath)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    /**
     * Decodes the ORIGINAL source image at EXACT 1:1 FULL native resolution.
     * Zero inSampleSize downsampling, zero setTargetSize resizing, zero embedded thumbnail fallback.
     */
    fun decodeUriFullResolution(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        // API 28+ ImageDecoder decodes OS-supported RAW/DNG, HEIC, JPEG, PNG, WebP cleanly at 1:1 native size
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                val source = ImageDecoder.createSource(resolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                    decoder.isUnpremultipliedRequired = false
                }
            }.getOrNull()
            if (decoded != null && !decoded.isRecycled && decoded.width > 0 && decoded.height > 0) {
                return ensureArgb8888(decoded)
            }
        }
        // Fallback: BitmapFactory strictly at inSampleSize = 1, inScaled = false
        val orientation = readExifOrientation(context, uri)
        val raw = runCatching {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = 1
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }.getOrNull() ?: return null
        val oriented = applyExifOrientation(raw, orientation)
        return ensureArgb8888(oriented)
    }

    /**
     * Converts a Bitmap directly into a scene-linear float RGB buffer (sRGB -> linear LUT).
     */
    fun bitmapToLinearFloat(bitmap: Bitmap): FloatArray {
        val soft = ensureArgb8888(bitmap)
        val w = soft.width
        val h = soft.height
        val n = w * h
        val argb = IntArray(n)
        soft.getPixels(argb, 0, w, 0, 0, w, h)
        if (soft !== bitmap && !soft.isRecycled) soft.recycle()
        val linear = FloatArray(n * 3)
        for (i in 0 until n) {
            val px = argb[i]
            linear[i * 3] = LinearMath.SRGB_TO_LINEAR_LUT[(px shr 16) and 0xFF]
            linear[i * 3 + 1] = LinearMath.SRGB_TO_LINEAR_LUT[(px shr 8) and 0xFF]
            linear[i * 3 + 2] = LinearMath.SRGB_TO_LINEAR_LUT[px and 0xFF]
        }
        return linear
    }

    fun decodeResourceFullResolution(context: Context, resId: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = 1
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeResource(context.resources, resId, opts) ?: return null
        return ensureArgb8888(raw)
    }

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
