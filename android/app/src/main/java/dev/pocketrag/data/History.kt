package dev.pocketrag.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "conversations")
data class Conversation(
    @PrimaryKey val id: String,
    val scope: String,
    val title: String,
    val selected: String,
    val messages: String,
    val updatedAt: Long
)

@Dao
interface History {
    @Query("SELECT * FROM conversations WHERE scope = :scope ORDER BY updatedAt DESC")
    fun observe(scope: String): Flow<List<Conversation>>

    @Upsert suspend fun save(item: Conversation)
    @Delete suspend fun delete(item: Conversation)
    @Query("DELETE FROM conversations") suspend fun clear()
}

@Database(entities = [Conversation::class], version = 1, exportSchema = false)
abstract class PocketDatabase : RoomDatabase() {
    abstract fun history(): History
}
