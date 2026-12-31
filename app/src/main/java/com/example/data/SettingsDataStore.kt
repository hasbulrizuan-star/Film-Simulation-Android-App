package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.filmSimDataStore: DataStore<Preferences> by preferencesDataStore(name = "filmsim_settings")

class SettingsDataStore(private val context: Context) {
    private object Keys {
        val COPY_FIELDS = stringSetPreferencesKey("copy_fields")
        val EXPORT_FORMAT = stringPreferencesKey("export_format")
        val EXPORT_QUALITY = intPreferencesKey("export_quality")
        val RESIZE_PRESET = stringPreferencesKey("resize_preset")
        val RAW_DECODE_MODE = stringPreferencesKey("raw_decode_mode")
        val EXPORT_THREADS = intPreferencesKey("export_threads")
        val DEFAULT_BURST_COUNT = intPreferencesKey("default_burst_count")
    }

    val copySettingsMask: Flow<CopySettingsMask> = context.filmSimDataStore.data.map { prefs ->
        val raw = prefs[Keys.COPY_FIELDS]
        if (raw == null) {
            CopySettingsMask(CopySettingsMask.PRESET_LOOK)
        } else {
            val fields = raw.mapNotNull { key -> CopyField.entries.find { it.key == key } }.toSet()
            CopySettingsMask(fields)
        }
    }

    val exportConfig: Flow<ExportConfig> = context.filmSimDataStore.data.map { prefs ->
        val format = prefs[Keys.EXPORT_FORMAT]?.let { runCatching { ExportFormat.valueOf(it) }.getOrNull() }
            ?: ExportFormat.JPEG
        val resize = prefs[Keys.RESIZE_PRESET]?.let { runCatching { ResizePreset.valueOf(it) }.getOrNull() }
            ?: ResizePreset.FULL
        val decodeMode = prefs[Keys.RAW_DECODE_MODE]?.let { runCatching { RawDecodeMode.valueOf(it) }.getOrNull() }
            ?: RawDecodeMode.FULL_SENSOR
        val quality = prefs[Keys.EXPORT_QUALITY] ?: 92
        val threads = prefs[Keys.EXPORT_THREADS] ?: Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
        ExportConfig(
            format = format,
            quality = quality.coerceIn(50, 100),
            resizePreset = resize,
            threadCount = threads.coerceIn(1, 8),
            rawDecodeMode = decodeMode,
        )
    }

    val defaultBurstCount: Flow<Int> = context.filmSimDataStore.data.map { prefs ->
        prefs[Keys.DEFAULT_BURST_COUNT] ?: 3
    }

    suspend fun saveCopySettings(mask: CopySettingsMask) {
        context.filmSimDataStore.edit { prefs ->
            prefs[Keys.COPY_FIELDS] = mask.fields.map { it.key }.toSet()
        }
    }

    suspend fun saveExportConfig(config: ExportConfig) {
        context.filmSimDataStore.edit { prefs ->
            prefs[Keys.EXPORT_FORMAT] = config.format.name
            prefs[Keys.EXPORT_QUALITY] = config.quality
            prefs[Keys.RESIZE_PRESET] = config.resizePreset.name
            prefs[Keys.RAW_DECODE_MODE] = config.rawDecodeMode.name
            prefs[Keys.EXPORT_THREADS] = config.threadCount
        }
    }

    suspend fun saveBurstCount(count: Int) {
        context.filmSimDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_BURST_COUNT] = count
        }
    }
}
