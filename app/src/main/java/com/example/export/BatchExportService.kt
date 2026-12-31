package com.example.export

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.example.FilmSimApp
import com.example.MainActivity
import com.example.data.ExportConfig
import com.example.data.PhotoItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class BatchExportProgress(
    val active: Boolean = false,
    val completed: Int = 0,
    val total: Int = 0,
    val currentFile: String = "",
    val percent: Int = 0,
    val etaSeconds: Int = 0,
    val statusMessage: String = "Ready to export",
    val cancelled: Boolean = false,
)

/**
 * Foreground Service (dataSync) + PARTIAL_WAKE_LOCK running batch full-res exports
 * natively off the UI thread so minimizing the app or locking the screen never pauses progress.
 */
class BatchExportService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null
    private var exportJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            exportJob?.cancel()
            _progress.value = _progress.value.copy(
                active = false,
                cancelled = true,
                statusMessage = "Export cancelled",
            )
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val queue = pendingQueue.toList()
        val config = pendingConfig
        if (queue.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification("Starting export (0/${queue.size})…", 0, queue.size, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        acquireWakeLock()

        exportJob?.cancel()
        exportJob = serviceScope.launch {
            val startMs = System.currentTimeMillis()
            var succeeded = 0
            for ((index, photo) in queue.withIndex()) {
                if (!isActive) break
                val pct = ((index * 100f) / queue.size).toInt()
                val elapsedSec = (System.currentTimeMillis() - startMs) / 1000f
                val eta = if (index > 0) ((elapsedSec / index) * (queue.size - index)).toInt() else queue.size * 2

                _progress.value = BatchExportProgress(
                    active = true,
                    completed = index,
                    total = queue.size,
                    currentFile = photo.displayName,
                    percent = pct,
                    etaSeconds = eta,
                    statusMessage = "Exporting ${index + 1}/${queue.size} • ${photo.displayName}",
                )
                updateNotification("${photo.displayName} • $pct% • ETA ${eta}s", index, queue.size, pct)

                val res = BatchExportEngine.exportSinglePhoto(applicationContext, photo, config)
                if (res.isSuccess) succeeded++
            }

            _progress.value = BatchExportProgress(
                active = false,
                completed = succeeded,
                total = queue.size,
                percent = 100,
                etaSeconds = 0,
                statusMessage = "Exported $succeeded/${queue.size} to DCIM/FilmSim",
            )
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun updateNotification(text: String, done: Int, total: Int, pct: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIF_ID, buildNotification(text, done, total, pct))
    }

    private fun buildNotification(text: String, done: Int, total: Int, pct: Int) =
        NotificationCompat.Builder(this, FilmSimApp.CHANNEL_EXPORT)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("FilmSim Batch Export ($pct%)")
            .setContentText(text)
            .setOngoing(true)
            .setProgress(total.coerceAtLeast(1), done.coerceAtLeast(0), false)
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
                    2,
                    Intent(this, BatchExportService::class.java).apply { action = ACTION_CANCEL },
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FilmSimPocket:BatchExport")
            ?.apply { acquire(20 * 60 * 1000L) }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    override fun onDestroy() {
        exportJob?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 2041
        private const val ACTION_CANCEL = "com.example.export.ACTION_CANCEL"

        @Volatile
        private var pendingQueue: List<PhotoItem> = emptyList()

        @Volatile
        private var pendingConfig: ExportConfig = ExportConfig()

        private val _progress = MutableStateFlow(BatchExportProgress())
        val progress: StateFlow<BatchExportProgress> = _progress.asStateFlow()

        fun startBatch(context: Context, photos: List<PhotoItem>, config: ExportConfig) {
            pendingQueue = photos
            pendingConfig = config
            val intent = Intent(context, BatchExportService::class.java)
            context.startForegroundService(intent)
        }

        fun cancelBatch(context: Context) {
            val intent = Intent(context, BatchExportService::class.java).apply { action = ACTION_CANCEL }
            context.startService(intent)
        }
    }
}
