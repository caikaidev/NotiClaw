package dev.ian.noticlaw.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageSampleDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: MessageSampleEntity): Long

    @Query("SELECT * FROM message_samples ORDER BY postedAt ASC, id ASC")
    suspend fun getAll(): List<MessageSampleEntity>

    @Query("SELECT COUNT(*) FROM message_samples")
    fun observeCount(): Flow<Int>

    @Query("SELECT labels, COUNT(*) AS count FROM message_samples GROUP BY labels")
    fun observeLabelCounts(): Flow<List<LabelCount>>

    @Query(
        "DELETE FROM message_samples WHERE id NOT IN " +
            "(SELECT id FROM message_samples ORDER BY postedAt DESC, id DESC LIMIT :keep)"
    )
    suspend fun trimTo(keep: Int): Int

    @Query("DELETE FROM message_samples")
    suspend fun clear(): Int
}
