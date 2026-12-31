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
}

@Database(
    entities = [EditHistoryEntity::class, SavedRecipeEntity::class],
    version = 1,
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
                ).fallbackToDestructiveMigration(dropAllTables = true).build().also { instance = it }
            }
    }
}

class FilmSimRepository(private val dao: FilmSimDao) {
    val history: Flow<List<EditHistoryEntity>> = dao.observeHistory()
    val recipes: Flow<List<SavedRecipeEntity>> = dao.observeRecipes()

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
}
