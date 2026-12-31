package com.example.catalog

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.example.data.CatalogEntryEntity
import com.example.data.FilmSimRepository
import com.example.data.PhotoItem
import com.example.editor.pipeline.SafeBitmapDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * In-memory linear floating-point working buffer backed by either the full 1:1 original
 * or the Lightroom-class 2560px FP16 linear Smart Preview (.fsp) in the catalog cache.
 */
data class CatalogWorkingBuffer(
    val width: Int,
    val height: Int,
    val originalWidth: Int,
    val originalHeight: Int,
    val isSmartPreviewScaled: Boolean,
    val isFullSensorLinear: Boolean,
    val smartPreviewPath: String,
    val linearRgb: FloatArray,
)

/**
 * Adobe Lightroom Classic-style Smart Preview Catalog Manager.
 *
 * Architecture:
 * - Maintains a persistent catalog folder (`filesDir/filmsim_catalog/smart_previews/`)
 *   plus Room metadata (`catalog_entries`).
 * - Whenever a photo is opened for editing, decodes the ORIGINAL full-resolution file
 *   (LibRaw full-sensor linear float first, else full-res 1:1 framework decode — NEVER
 *   reads embedded EXIF/RAW thumbnails).
 * - If the original exceeds 2560px (Adobe Lightroom Classic Smart Preview standard) or 12 MB,
 *   builds a compact 16-bit IEEE 754 half-float linear-light Smart Preview (`.fsp`) using
 *   physically linear area-averaging so edits accurately simulate the final full-res export.
 * - **STRICT SEPARATION**: Smart Previews are used exclusively for responsive display editing
 *   and Auto Edit / Auto WB analysis. `BatchExportEngine` NEVER reads from this catalog cache
 *   and always re-decodes the original full-resolution source file.
 */
object SmartCatalogManager {
    const val SMART_PREVIEW_MAX_EDGE = 2560
    const val SMART_PREVIEW_BYTE_THRESHOLD = 12L * 1024L * 1024L

    fun catalogDir(context: Context): File =
        File(context.filesDir, "filmsim_catalog/smart_previews").apply { mkdirs() }

    fun smartPreviewFile(context: Context, photoId: String): File {
        val safeId = photoId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(catalogDir(context), "$safeId.fsp")
    }

    /**
     * Pure helper deciding whether an original image requires a scaled 2560px Smart Preview.
     */
    fun shouldBuildScaledSmartPreview(widthPx: Int, heightPx: Int, fileSizeBytes: Long): Boolean {
        return max(widthPx, heightPx) > SMART_PREVIEW_MAX_EDGE ||
            fileSizeBytes > SMART_PREVIEW_BYTE_THRESHOLD
    }

    /**
     * Loads the linear FP16 working buffer from the Smart Preview catalog if valid and up-to-date,
     * otherwise decodes the ORIGINAL full-resolution file, generates the `.fsp` catalog cache,
     * persists metadata to Room, and returns the ready-to-edit linear buffer.
     */
    suspend fun loadOrBuildWorkingBuffer(
        context: Context,
        photo: PhotoItem,
        repository: FilmSimRepository,
    ): CatalogWorkingBuffer? = withContext(Dispatchers.IO) {
        val cacheFile = smartPreviewFile(context, photo.id)
        val uri = photo.sourceUri?.let(Uri::parse)

        val meta = if (uri != null) {
            SafeBitmapDecoder.readSourceMetadata(context, uri)
        } else null

        // 1. Reuse existing valid Smart Preview if source size & modification timestamp match
        val existingEntry = runCatching { repository.getCatalogEntry(photo.id) }.getOrNull()
        val cachedHeader = SmartPreviewCodec.readHeader(cacheFile)
        val isCacheFresh = cachedHeader != null && (
            meta == null || (
                (meta.sizeBytes == 0L || cachedHeader.sourceSizeBytes == meta.sizeBytes) &&
                    (meta.lastModifiedMs == 0L || cachedHeader.sourceLastModified == meta.lastModifiedMs)
                )
            )
        if (isCacheFresh && (existingEntry == null || existingEntry.smartPreviewPath == cacheFile.absolutePath)) {
            val loaded = SmartPreviewCodec.readFsp(cacheFile)
            if (loaded != null) {
                val isScaled = loaded.width < loaded.originalWidth || loaded.height < loaded.originalHeight
                return@withContext CatalogWorkingBuffer(
                    width = loaded.width,
                    height = loaded.height,
                    originalWidth = loaded.originalWidth,
                    originalHeight = loaded.originalHeight,
                    isSmartPreviewScaled = isScaled,
                    isFullSensorLinear = loaded.isFullSensorLinear,
                    smartPreviewPath = cacheFile.absolutePath,
                    linearRgb = loaded.linearRgb,
                )
            }
        }

        // 2. Decode from ORIGINAL full-resolution source (NEVER embedded preview/thumbnail)
        var origW = 0
        var origH = 0
        var isFullSensorLinear = false
        var fullLinear: FloatArray? = null

        if (uri != null && photo.isRaw) {
            val rawBuf = SafeBitmapDecoder.decodeRawFullSensorViaNative(context, uri, photo.rawFormat)
            if (rawBuf != null) {
                origW = rawBuf.width
                origH = rawBuf.height
                fullLinear = rawBuf.linearRgb
                isFullSensorLinear = true
            }
        }

        if (fullLinear == null) {
            val fullBmp: Bitmap? = when {
                photo.drawableResId != null -> SafeBitmapDecoder.decodeResourceFullResolution(context, photo.drawableResId)
                uri != null -> SafeBitmapDecoder.decodeUriFullResolution(context, uri)
                else -> null
            }
            if (fullBmp == null || fullBmp.isRecycled) return@withContext null
            origW = fullBmp.width
            origH = fullBmp.height
            fullLinear = SafeBitmapDecoder.bitmapToLinearFloat(fullBmp)
            if (!fullBmp.isRecycled) fullBmp.recycle()
        }

        // 3. Build 2560px Linear FP16 Smart Preview only when original exceeds threshold;
        //    otherwise cache the exact 1:1 original linear buffer.
        val needsScale = shouldBuildScaledSmartPreview(origW, origH, meta?.sizeBytes ?: 0L)
        val (spW, spH, spLinear) = if (needsScale && max(origW, origH) > SMART_PREVIEW_MAX_EDGE) {
            SmartPreviewCodec.downscaleLinearArea(fullLinear, origW, origH, SMART_PREVIEW_MAX_EDGE)
        } else {
            Triple(origW, origH, fullLinear)
        }
        val isScaled = spW < origW || spH < origH

        val fsp = SmartPreviewCodec.FspImage(
            width = spW,
            height = spH,
            originalWidth = origW,
            originalHeight = origH,
            sourceSizeBytes = meta?.sizeBytes ?: 0L,
            sourceLastModified = meta?.lastModifiedMs ?: 0L,
            isFullSensorLinear = isFullSensorLinear,
            linearRgb = spLinear,
        )
        val fspBytes = runCatching { SmartPreviewCodec.writeFsp(cacheFile, fsp) }.getOrDefault(0L)

        runCatching {
            repository.saveCatalogEntry(
                CatalogEntryEntity(
                    photoId = photo.id,
                    displayName = photo.displayName,
                    sourceUri = photo.sourceUri,
                    isRaw = photo.isRaw,
                    rawFormat = photo.rawFormat,
                    originalWidth = origW,
                    originalHeight = origH,
                    originalBytes = meta?.sizeBytes ?: 0L,
                    originalLastModified = meta?.lastModifiedMs ?: 0L,
                    smartPreviewPath = cacheFile.absolutePath,
                    smartPreviewWidth = spW,
                    smartPreviewHeight = spH,
                    smartPreviewBytes = fspBytes,
                    isSmartPreviewScaled = isScaled,
                    isFullSensorLinear = isFullSensorLinear,
                ),
            )
        }

        CatalogWorkingBuffer(
            width = spW,
            height = spH,
            originalWidth = origW,
            originalHeight = origH,
            isSmartPreviewScaled = isScaled,
            isFullSensorLinear = isFullSensorLinear,
            smartPreviewPath = cacheFile.absolutePath,
            linearRgb = spLinear,
        )
    }

    suspend fun deleteCatalogEntry(
        context: Context,
        photoId: String,
        repository: FilmSimRepository,
    ) = withContext(Dispatchers.IO) {
        runCatching { smartPreviewFile(context, photoId).delete() }
        runCatching { repository.deleteCatalogEntry(photoId) }
    }

    fun totalCacheBytes(context: Context): Long {
        val dir = catalogDir(context)
        return dir.listFiles()?.sumOf { it.length() } ?: 0L
    }
}
