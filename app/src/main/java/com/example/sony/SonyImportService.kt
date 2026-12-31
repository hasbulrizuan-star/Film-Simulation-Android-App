package com.example.sony

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.FilmSimApp
import com.example.MainActivity
import com.example.editor.pipeline.SafeBitmapDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SonySyncProgress(
    val active: Boolean = false,
    val modeLabel: String = "",
    val completed: Int = 0,
    val total: Int = 0,
    val statusMessage: String = "Idle — camera sensor OFF",
)

data class SonyImportedEvent(
    val uri: Uri,
    val displayName: String,
    val isRaw: Boolean,
)

sealed interface SonyImportJob {
    val label: String
    val count: Int

    data class Wifi(val items: List<SonyRemoteMediaItem>) : SonyImportJob {
        override val label = "Wi-Fi SOAP"
        override val count get() = items.size
    }

    data class Saf(val files: List<ImportedFolderFile>) : SonyImportJob {
        override val label = "SD / SAF"
        override val count get() = files.size
    }

    data class Mtp(val items: List<MtpPhotoRef>) : SonyImportJob {
        override val label = "USB / MTP"
        override val count get() = items.size
    }
}

/**
 * Dedicated Foreground Service (dataSync) with PARTIAL_WAKE_LOCK performing real
 * Sony Wi-Fi SOAP downloads, USB/MTP object imports, and SAF SD card stream copies
 * into Scoped Storage MediaStore (DCIM/FilmSim).
 */
class SonyImportService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val job = pendingJob

        val inForeground = startForegroundSafe(
            buildNotification(
                text = if (action == ACTION_CANCEL) "Cancelling import…" else "Preparing ${job?.label ?: "Sony"} import…",
                done = 0,
                total = job?.count?.coerceAtLeast(1) ?: 1,
            ),
        )

        if (action == ACTION_CANCEL || cancelRequested) {
            activeJob?.cancel()
            _progress.value = SonySyncProgress(active = false, statusMessage = "Import cancelled")
            finishService(inForeground)
            return START_NOT_STICKY
        }

        if (job == null || job.count == 0) {
            finishService(inForeground)
            return START_NOT_STICKY
        }

        cancelRequested = false
        acquireWakeLock()

        activeJob?.cancel()
        activeJob = serviceScope.launch {
            val total = job.count
            var savedCount = 0
            try {
                when (job) {
                    is SonyImportJob.Wifi -> {
                        val ssdp = SonySsdpClient(applicationContext)
                        for ((idx, item) in job.items.withIndex()) {
                            if (!isActive || cancelRequested) break
                            _progress.value = SonySyncProgress(
                                active = true,
                                modeLabel = job.label,
                                completed = idx,
                                total = total,
                                statusMessage = "Pulling ${item.title} (${idx + 1}/$total)…",
                            )
                            updateNotification("Downloading ${item.title} (${idx + 1}/$total)", idx, total)
                            val res = SafeBitmapDecoder.saveToDcimFilmSim(
                                context = applicationContext,
                                displayName = item.title,
                                mimeType = item.mimeType,
                            ) { out ->
                                ssdp.downloadFullResOriginalToStream(item, out).isSuccess
                            }
                            res.onSuccess { uri ->
                                savedCount++
                                _importedEvents.tryEmit(SonyImportedEvent(uri, item.title, item.isRaw))
                            }
                        }
                    }

                    is SonyImportJob.Saf -> {
                        for ((idx, file) in job.files.withIndex()) {
                            if (!isActive || cancelRequested) break
                            _progress.value = SonySyncProgress(
                                active = true,
                                modeLabel = job.label,
                                completed = idx,
                                total = total,
                                statusMessage = "Copying ${file.displayName} (${idx + 1}/$total)…",
                            )
                            updateNotification("Copying ${file.displayName} (${idx + 1}/$total)", idx, total)
                            val mime = if (file.isRaw) "image/x-sony-arw" else "image/jpeg"
                            val res = SafeBitmapDecoder.saveToDcimFilmSim(
                                context = applicationContext,
                                displayName = file.displayName,
                                mimeType = mime,
                            ) { out ->
                                contentResolver.openInputStream(file.uri)?.use { input ->
                                    SafeBitmapDecoder.copyStream(input, out)
                                    true
                                } ?: false
                            }
                            res.onSuccess { uri ->
                                savedCount++
                                _importedEvents.tryEmit(SonyImportedEvent(uri, file.displayName, file.isRaw))
                            }
                        }
                    }

                    is SonyImportJob.Mtp -> {
                        val mtp = SonyMtpImporter(applicationContext)
                        for ((idx, ref) in job.items.withIndex()) {
                            if (!isActive || cancelRequested) break
                            _progress.value = SonySyncProgress(
                                active = true,
                                modeLabel = job.label,
                                completed = idx,
                                total = total,
                                statusMessage = "Pulling MTP ${ref.displayName} (${idx + 1}/$total)…",
                            )
                            updateNotification("Importing ${ref.displayName} (${idx + 1}/$total)", idx, total)
                            val res = mtp.importMtpObjectToDcim(ref)
                            res.onSuccess { uri ->
                                savedCount++
                                _importedEvents.tryEmit(SonyImportedEvent(uri, ref.displayName, ref.isRaw))
                            }
                        }
                    }
                }

                _progress.value = SonySyncProgress(
                    active = false,
                    modeLabel = job.label,
                    completed = savedCount,
                    total = total,
                    statusMessage = if (cancelRequested) {
                        "Import cancelled ($savedCount/$total saved)"
                    } else {
                        "Imported $savedCount/$total full-res item(s) to DCIM/FilmSim"
                    },
                )
            } catch (_: CancellationException) {
                _progress.value = SonySyncProgress(active = false, statusMessage = "Import cancelled")
            } catch (t: Throwable) {
                _progress.value = SonySyncProgress(
                    active = false,
                    statusMessage = "Import failed: ${t.message ?: "unknown"}",
                )
            } finally {
                pendingJob = null
                finishService(inForeground)
            }
        }

        return START_NOT_STICKY
    }

    private fun startForegroundSafe(notif: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            true
        } catch (t: Throwable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t is ForegroundServiceStartNotAllowedException) {
                false
            } else if (t is SecurityException || t is IllegalStateException) {
                false
            } else {
                false
            }
        }
    }

    private fun finishService(wasForeground: Boolean) {
        releaseWakeLock()
        if (wasForeground) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        }
        runCatching { stopSelf() }
    }

    private fun updateNotification(text: String, done: Int, total: Int) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID, buildNotification(text, done, total))
        }
    }

    private fun buildNotification(text: String, done: Int, total: Int) =
        NotificationCompat.Builder(this, FilmSimApp.CHANNEL_SONY)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Sony a6400 Sync")
            .setContentText(text)
            .setOngoing(true)
            .setProgress(total.coerceAtLeast(1), done.coerceAtLeast(0), done == 0)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .addAction(
                0,
                "Cancel",
                PendingIntent.getService(
                    this,
                    1,
                    Intent(this, SonyImportService::class.java).apply { action = ACTION_CANCEL },
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FilmSimPocket:SonyImport")
                ?.apply { acquire(15 * 60 * 1000L) }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    override fun onDestroy() {
        activeJob?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 2042
        private const val ACTION_CANCEL = "com.example.sony.ACTION_CANCEL"

        @Volatile
        private var pendingJob: SonyImportJob? = null

        @Volatile
        private var cancelRequested: Boolean = false

        private val _progress = MutableStateFlow(SonySyncProgress())
        val progress: StateFlow<SonySyncProgress> = _progress.asStateFlow()

        private val _importedEvents = MutableSharedFlow<SonyImportedEvent>(extraBufferCapacity = 64)
        val importedEvents: SharedFlow<SonyImportedEvent> = _importedEvents.asSharedFlow()

        fun startImportJob(context: Context, job: SonyImportJob): Boolean {
            if (job.count == 0) return false
            cancelRequested = false
            pendingJob = job
            val intent = Intent(context, SonyImportService::class.java)
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (t: Throwable) {
                _progress.value = SonySyncProgress(
                    active = false,
                    modeLabel = job.label,
                    statusMessage = "Unable to start import service: ${t.message ?: "restricted"}",
                )
                false
            }
        }

        fun cancelImport(context: Context) {
            cancelRequested = true
            _progress.value = _progress.value.copy(active = false, statusMessage = "Cancelling import…")
            runCatching {
                val intent = Intent(context, SonyImportService::class.java).apply { action = ACTION_CANCEL }
                context.startService(intent)
            }
        }
    }
}
