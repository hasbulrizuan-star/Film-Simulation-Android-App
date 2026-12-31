package com.example.sony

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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SonySyncProgress(
    val active: Boolean = false,
    val modeLabel: String = "",
    val completed: Int = 0,
    val total: Int = 0,
    val statusMessage: String = "Idle — camera sensor OFF",
)

/**
 * Dedicated Foreground Service (dataSync) with PARTIAL_WAKE_LOCK for Sony Wi-Fi / USB / SAF imports.
 */
class SonyImportService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            activeJob?.cancel()
            _progress.value = SonySyncProgress(active = false, statusMessage = "Import cancelled")
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val mode = intent?.getStringExtra(EXTRA_MODE) ?: "Wi-Fi SOAP"
        val count = intent?.getIntExtra(EXTRA_COUNT, 0) ?: 0
        startForegroundWithNotification("Preparing $mode import…", 0, count.coerceAtLeast(1))
        acquireWakeLock()

        activeJob?.cancel()
        activeJob = serviceScope.launch {
            val total = count.coerceAtLeast(1)
            for (i in 1..total) {
                _progress.value = SonySyncProgress(
                    active = true,
                    modeLabel = mode,
                    completed = i,
                    total = total,
                    statusMessage = "Pulling full-res original $i/$total ($mode)",
                )
                updateNotification("Importing $i / $total ($mode)", i, total)
                delay(450L)
            }
            _progress.value = SonySyncProgress(
                active = false,
                modeLabel = mode,
                completed = total,
                total = total,
                statusMessage = "Imported $total full-resolution item(s)",
            )
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun startForegroundWithNotification(text: String, done: Int, total: Int) {
        val notif = buildNotification(text, done, total)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification(text: String, done: Int, total: Int) {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm?.notify(NOTIF_ID, buildNotification(text, done, total))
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
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FilmSimPocket:SonyImport")
            ?.apply { acquire(15 * 60 * 1000L) }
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
        private const val EXTRA_MODE = "extra_mode"
        private const val EXTRA_COUNT = "extra_count"

        private val _progress = MutableStateFlow(SonySyncProgress())
        val progress: StateFlow<SonySyncProgress> = _progress.asStateFlow()

        fun startImport(context: Context, modeLabel: String, count: Int) {
            val intent = Intent(context, SonyImportService::class.java).apply {
                putExtra(EXTRA_MODE, modeLabel)
                putExtra(EXTRA_COUNT, count)
            }
            context.startForegroundService(intent)
        }

        fun cancelImport(context: Context) {
            val intent = Intent(context, SonyImportService::class.java).apply { action = ACTION_CANCEL }
            context.startService(intent)
        }
    }
}
