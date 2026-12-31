package com.example.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "edit_history")
data class EditHistoryEntity(
    @PrimaryKey val photoId: String,
    val displayName: String,
    val sourceUri: String?,
    val paramsJson: String,
    val filmSimName: String,
    val autoDiagnosis: String?,
    val autoWbDiagnosis: String?,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Entity(tableName = "saved_recipes")
data class SavedRecipeEntity(
    @PrimaryKey val id: String,
    val name: String,
    val category: String,
    val filmSimName: String,
    val paramsJson: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * Adobe Lightroom Classic-style catalog entry tracking the full-resolution original source
 * alongside its linear FP16 Smart Preview (.fsp) file in internal catalog storage.
 * Smart Previews are strictly for responsive linear editing and are NEVER exported.
 */
@Entity(tableName = "catalog_entries")
data class CatalogEntryEntity(
    @PrimaryKey val photoId: String,
    val displayName: String,
    val sourceUri: String?,
    val isRaw: Boolean,
    val rawFormat: String,
    val originalWidth: Int,
    val originalHeight: Int,
    val originalBytes: Long,
    val originalLastModified: Long,
    val smartPreviewPath: String,
    val smartPreviewWidth: Int,
    val smartPreviewHeight: Int,
    val smartPreviewBytes: Long,
    val isSmartPreviewScaled: Boolean,
    val isFullSensorLinear: Boolean,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Dao
interface FilmSimDao {
    @Query("SELECT * FROM edit_history ORDER BY updatedAtMs DESC")
    fun observeHistory(): Flow<List<EditHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHistory(entity: EditHistoryEntity)

    @Query("DELETE FROM edit_history WHERE photoId = :photoId")
    suspend fun deleteHistory(photoId: String)

    @Query("SELECT * FROM saved_recipes ORDER BY createdAtMs DESC")
    fun observeRecipes(): Flow<List<SavedRecipeEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecipe(recipe: SavedRecipeEntity)

    @Query("DELETE FROM saved_recipes WHERE id = :id")
    suspend fun deleteRecipe(id: String)

    @Query("SELECT * FROM catalog_entries WHERE photoId = :photoId LIMIT 1")
    suspend fun getCatalogEntry(photoId: String): CatalogEntryEntity?

    @Query("SELECT * FROM catalog_entries ORDER BY updatedAtMs DESC")
    fun observeCatalogEntries(): Flow<List<CatalogEntryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCatalogEntry(entry: CatalogEntryEntity)

    @Query("DELETE FROM catalog_entries WHERE photoId = :photoId")
    suspend fun deleteCatalogEntry(photoId: String)
}

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `catalog_entries` (
                `photoId` TEXT NOT NULL,
                `displayName` TEXT NOT NULL,
                `sourceUri` TEXT,
                `isRaw` INTEGER NOT NULL,
                `rawFormat` TEXT NOT NULL,
                `originalWidth` INTEGER NOT NULL,
                `originalHeight` INTEGER NOT NULL,
                `originalBytes` INTEGER NOT NULL,
                `originalLastModified` INTEGER NOT NULL,
                `smartPreviewPath` TEXT NOT NULL,
                `smartPreviewWidth` INTEGER NOT NULL,
                `smartPreviewHeight` INTEGER NOT NULL,
                `smartPreviewBytes` INTEGER NOT NULL,
                `isSmartPreviewScaled` INTEGER NOT NULL,
                `isFullSensorLinear` INTEGER NOT NULL,
                `updatedAtMs` INTEGER NOT NULL,
                PRIMARY KEY(`photoId`)
            )
            """.trimIndent(),
        )
    }
}

@Database(
    entities = [EditHistoryEntity::class, SavedRecipeEntity::class, CatalogEntryEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class FilmSimDatabase : RoomDatabase() {
    abstract fun filmSimDao(): FilmSimDao

    companion object {
        @Volatile
        private var instance: FilmSimDatabase? = null

        fun getInstance(context: Context): FilmSimDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    FilmSimDatabase::class.java,
                    "filmsim_pocket.db",
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
    }
}

class FilmSimRepository(private val dao: FilmSimDao) {
    val history: Flow<List<EditHistoryEntity>> = dao.observeHistory()
    val recipes: Flow<List<SavedRecipeEntity>> = dao.observeRecipes()
    val catalogEntries: Flow<List<CatalogEntryEntity>> = dao.observeCatalogEntries()

    suspend fun savePhotoEdit(
        photoId: String,
        displayName: String,
        sourceUri: String?,
        paramsJson: String,
        filmSimName: String,
        autoDiagnosis: String?,
        autoWbDiagnosis: String?,
    ) {
        dao.upsertHistory(
            EditHistoryEntity(
                photoId = photoId,
                displayName = displayName,
                sourceUri = sourceUri,
                paramsJson = paramsJson,
                filmSimName = filmSimName,
                autoDiagnosis = autoDiagnosis,
                autoWbDiagnosis = autoWbDiagnosis,
            ),
        )
    }

    suspend fun deletePhotoHistory(photoId: String) = dao.deleteHistory(photoId)

    suspend fun saveRecipe(recipe: SavedRecipeEntity) = dao.upsertRecipe(recipe)
    suspend fun deleteRecipe(id: String) = dao.deleteRecipe(id)

    suspend fun getCatalogEntry(photoId: String): CatalogEntryEntity? = dao.getCatalogEntry(photoId)
    suspend fun saveCatalogEntry(entry: CatalogEntryEntity) = dao.upsertCatalogEntry(entry)
    suspend fun deleteCatalogEntry(photoId: String) = dao.deleteCatalogEntry(photoId)
}
