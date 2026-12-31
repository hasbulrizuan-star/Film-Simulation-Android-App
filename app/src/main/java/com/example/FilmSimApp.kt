package com.example

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.example.data.FilmSimDatabase
import com.example.data.FilmSimRepository
import com.example.data.SettingsDataStore

class FilmSimApp : Application() {
    lateinit var database: FilmSimDatabase
        private set
    lateinit var repository: FilmSimRepository
        private set
    lateinit var settingsStore: SettingsDataStore
        private set

    override fun onCreate() {
        super.onCreate()
        database = FilmSimDatabase.getInstance(this)
        repository = FilmSimRepository(database.filmSimDao())
        settingsStore = SettingsDataStore(this)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val exportChannel = NotificationChannel(
            CHANNEL_EXPORT,
            getString(R.string.channel_export_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.channel_export_desc)
            setShowBadge(false)
        }
        val sonyChannel = NotificationChannel(
            CHANNEL_SONY,
            getString(R.string.channel_sony_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.channel_sony_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(exportChannel)
        manager.createNotificationChannel(sonyChannel)
    }

    companion object {
        const val CHANNEL_EXPORT = "filmsim_export"
        const val CHANNEL_SONY = "filmsim_sony_sync"
    }
}
