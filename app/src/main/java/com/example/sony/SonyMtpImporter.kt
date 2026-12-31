package com.example.sony

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.mtp.MtpConstants
import android.mtp.MtpDevice
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import com.example.editor.pipeline.SafeBitmapDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

data class DetectedUsbCamera(
    val deviceName: String,
    val productName: String,
    val vendorId: Int,
    val productId: Int,
    val isSony: Boolean,
    val hasPermission: Boolean = false,
)

data class ImportedFolderFile(
    val uri: Uri,
    val displayName: String,
    val isRaw: Boolean,
    val sizeBytes: Long,
)

data class MtpPhotoRef(
    val deviceName: String,
    val handle: Int,
    val displayName: String,
    val isRaw: Boolean,
    val sizeBytes: Long,
)

/**
 * USB/MTP camera detector, permission requester, streaming importer + SAF SD card folder sync.
 * Never activates the phone camera sensor.
 */
class SonyMtpImporter(private val context: Context) {
    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(UsbManager::class.java)

    fun scanConnectedUsbCameras(): List<DetectedUsbCamera> {
        val manager = usbManager ?: return emptyList()
        val devices = runCatching { manager.deviceList?.values }.getOrNull() ?: return emptyList()
        return devices.map { d: UsbDevice ->
            DetectedUsbCamera(
                deviceName = d.deviceName,
                productName = runCatching { d.productName }.getOrNull()
                    ?: "USB Camera (${d.vendorId}:${d.productId})",
                vendorId = d.vendorId,
                productId = d.productId,
                isSony = d.vendorId == SONY_VENDOR_ID,
                hasPermission = runCatching { manager.hasPermission(d) }.getOrDefault(false),
            )
        }
    }

    fun requestUsbPermission(deviceName: String, onResult: (Boolean) -> Unit) {
        val manager = usbManager ?: run { onResult(false); return }
        val device = manager.deviceList?.get(deviceName) ?: run { onResult(false); return }
        if (manager.hasPermission(device)) {
            onResult(true)
            return
        }

        val action = "${appContext.packageName}.USB_PERMISSION"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != action) return
                runCatching { appContext.unregisterReceiver(this) }
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                onResult(granted)
            }
        }
        val filter = IntentFilter(action)
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(
            appContext,
            device.deviceId,
            Intent(action).setPackage(appContext.packageName),
            piFlags,
        )
        runCatching {
            manager.requestPermission(device, pi)
        }.onFailure {
            runCatching { appContext.unregisterReceiver(receiver) }
            onResult(false)
        }
    }

    suspend fun listMtpPhotos(deviceName: String): Result<List<MtpPhotoRef>> = withContext(Dispatchers.IO) {
        runCatching {
            val manager = usbManager ?: error("USB service unavailable")
            val device = manager.deviceList?.get(deviceName) ?: error("USB device not attached")
            if (!manager.hasPermission(device)) error("USB permission required")
            val conn = manager.openDevice(device) ?: error("Unable to open USB device")
            val mtp = MtpDevice(device)
            if (!mtp.open(conn)) {
                runCatching { conn.close() }
                error("Unable to open MTP session")
            }
            try {
                val storageIds = mtp.storageIds ?: return@runCatching emptyList()
                val refs = ArrayList<MtpPhotoRef>()
                for (sid in storageIds) {
                    val handles = (mtp.getObjectHandles(sid, MtpConstants.FORMAT_EXIF_JPEG, 0) ?: IntArray(0)) +
                        (mtp.getObjectHandles(sid, MtpConstants.FORMAT_UNDEFINED, 0) ?: IntArray(0))
                    for (h in handles.distinct()) {
                        val info = mtp.getObjectInfo(h) ?: continue
                        val name = info.name.ifBlank { "MTP_$h.jpg" }
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (ext !in SUPPORTED_EXTS) continue
                        refs.add(
                            MtpPhotoRef(
                                deviceName = deviceName,
                                handle = h,
                                displayName = name,
                                isRaw = ext in RAW_EXTS,
                                sizeBytes = info.compressedSizeLong.coerceAtLeast(0L),
                            ),
                        )
                    }
                }
                refs
            } finally {
                runCatching { mtp.close() }
            }
        }
    }

    /**
     * Streams a full-resolution MTP object via a temporary cache file directly into MediaStore (DCIM/FilmSim)
     * so large 24–50 MP RAW files never exceed app heap.
     */
    suspend fun importMtpObjectToDcim(ref: MtpPhotoRef): Result<Uri> = withContext(Dispatchers.IO) {
        val tempFile = File(appContext.cacheDir, "mtp_${ref.handle}_${System.currentTimeMillis()}.tmp")
        try {
            val manager = usbManager ?: return@withContext Result.failure(IllegalStateException("USB unavailable"))
            val device = manager.deviceList?.get(ref.deviceName)
                ?: return@withContext Result.failure(IllegalStateException("USB device disconnected"))
            if (!manager.hasPermission(device)) {
                return@withContext Result.failure(SecurityException("USB permission required"))
            }
            val conn = manager.openDevice(device)
                ?: return@withContext Result.failure(IllegalStateException("Cannot open USB device"))
            val mtp = MtpDevice(device)
            if (!mtp.open(conn)) {
                runCatching { conn.close() }
                return@withContext Result.failure(IllegalStateException("Cannot open MTP session"))
            }
            val imported = try {
                mtp.importFile(ref.handle, tempFile.absolutePath)
            } finally {
                runCatching { mtp.close() }
            }
            if (!imported || !tempFile.exists() || tempFile.length() == 0L) {
                return@withContext Result.failure(IllegalStateException("MTP import failed for ${ref.displayName}"))
            }
            val mime = if (ref.isRaw) "image/x-sony-arw" else "image/jpeg"
            SafeBitmapDecoder.saveToDcimFilmSim(
                context = appContext,
                displayName = ref.displayName,
                mimeType = mime,
            ) { out ->
                FileInputStream(tempFile).use { input ->
                    SafeBitmapDecoder.copyStream(input, out)
                }
                true
            }
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { if (tempFile.exists()) tempFile.delete() }
        }
    }

    suspend fun scanSafFolderTree(treeUri: Uri): Result<List<ImportedFolderFile>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                    treeUri,
                    DocumentsContract.getTreeDocumentId(treeUri),
                )
                val results = ArrayList<ImportedFolderFile>()
                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE,
                )
                appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    if (idIdx < 0 || nameIdx < 0) return@use
                    while (cursor.moveToNext()) {
                        val docId = cursor.getString(idIdx) ?: continue
                        val name = cursor.getString(nameIdx) ?: continue
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (ext in SUPPORTED_EXTS) {
                            val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                            results.add(
                                ImportedFolderFile(
                                    uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
                                    displayName = name,
                                    isRaw = ext in RAW_EXTS,
                                    sizeBytes = size,
                                ),
                            )
                        }
                    }
                }
                results
            }
        }

    companion object {
        private const val SONY_VENDOR_ID = 0x054C
        private val RAW_EXTS = setOf("dng", "arw", "cr2", "cr3", "nef", "raf", "rw2", "orf", "pef")
        private val SUPPORTED_EXTS = setOf("jpg", "jpeg", "png", "webp") + RAW_EXTS
    }
}
