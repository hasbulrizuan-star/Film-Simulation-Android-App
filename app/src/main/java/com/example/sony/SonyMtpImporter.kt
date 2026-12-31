package com.example.sony

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.mtp.MtpConstants
import android.mtp.MtpDevice
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class DetectedUsbCamera(
    val deviceName: String,
    val productName: String,
    val vendorId: Int,
    val productId: Int,
    val isSony: Boolean,
)

data class ImportedFolderFile(
    val uri: Uri,
    val displayName: String,
    val isRaw: Boolean,
    val sizeBytes: Long,
)

/**
 * USB/MTP camera detector + SAF SD card folder sync importer.
 * Never activates the phone camera sensor.
 */
class SonyMtpImporter(private val context: Context) {
    private val usbManager = context.getSystemService(UsbManager::class.java)

    fun scanConnectedUsbCameras(): List<DetectedUsbCamera> {
        val devices = usbManager?.deviceList?.values ?: return emptyList()
        return devices.map { d: UsbDevice ->
            DetectedUsbCamera(
                deviceName = d.deviceName,
                productName = d.productName ?: "USB Camera (${d.vendorId}:${d.productId})",
                vendorId = d.vendorId,
                productId = d.productId,
                isSony = d.vendorId == 0x054C, // Sony Corp USB Vendor ID
            )
        }
    }

    suspend fun listMtpPhotoHandles(deviceName: String): Result<IntArray> = withContext(Dispatchers.IO) {
        runCatching {
            val device = usbManager?.deviceList?.get(deviceName) ?: error("USB device not attached")
            val conn = usbManager.openDevice(device) ?: error("USB permission required")
            val mtp = MtpDevice(device)
            if (!mtp.open(conn)) error("Unable to open MTP session")
            try {
                val storageIds = mtp.storageIds ?: return@runCatching IntArray(0)
                val all = ArrayList<Int>()
                for (sid in storageIds) {
                    val handles = mtp.getObjectHandles(sid, MtpConstants.FORMAT_EXIF_JPEG, 0)
                    handles?.forEach { all.add(it) }
                    val rawHandles = mtp.getObjectHandles(sid, MtpConstants.FORMAT_UNDEFINED, 0)
                    rawHandles?.forEach { all.add(it) }
                }
                all.toIntArray()
            } finally {
                mtp.close()
            }
        }
    }

    suspend fun scanSafFolderTree(treeUri: Uri): Result<List<ImportedFolderFile>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val supported = setOf("jpg", "jpeg", "png", "webp", "dng", "arw", "cr2", "cr3", "nef", "raf", "rw2", "orf", "pef")
                val rawExts = setOf("dng", "arw", "cr2", "cr3", "nef", "raf", "rw2", "orf", "pef")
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
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                    while (cursor.moveToNext()) {
                        val docId = cursor.getString(idIdx)
                        val name = cursor.getString(nameIdx) ?: continue
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (ext in supported) {
                            results.add(
                                ImportedFolderFile(
                                    uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
                                    displayName = name,
                                    isRaw = ext in rawExts,
                                    sizeBytes = cursor.getLong(sizeIdx),
                                ),
                            )
                        }
                    }
                }
                results
            }
        }
}
