package dev.ian.noticlaw.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class ForwardQueueStateCount(val state: String, val count: Int)

@Dao
interface ForwardQueueDao {
    @Insert
    suspend fun insert(entity: ForwardQueueEntity): Long

    @Update
    suspend fun update(entity: ForwardQueueEntity)

    @Query("SELECT * FROM forward_queue WHERE id = :id")
    suspend fun get(id: Long): ForwardQueueEntity?

    @Query(
        "SELECT * FROM forward_queue WHERE contentHash = :contentHash AND target = :target " +
            "AND createdAt >= :since"
    )
    suspend fun findByHash(contentHash: String, target: String, since: Long): List<ForwardQueueEntity>

    @Query("SELECT * FROM forward_queue WHERE state IN (:states) ORDER BY createdAt ASC")
    suspend fun inStates(states: List<String>): List<ForwardQueueEntity>

    @Query("DELETE FROM forward_queue WHERE state IN (:states) AND updatedAt < :cutoff")
    suspend fun deleteUpdatedBefore(states: List<String>, cutoff: Long): Int

    @Query("SELECT state, COUNT(*) AS count FROM forward_queue GROUP BY state")
    fun observeStateCounts(): Flow<List<ForwardQueueStateCount>>
}
