package dev.ian.noticlaw.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CorpusDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entry: CorpusEntryEntity): Long

    @Update
    suspend fun update(entry: CorpusEntryEntity)

    @Query("SELECT * FROM corpus_entries ORDER BY lastSeenAt DESC, id DESC")
    fun observeAll(): Flow<List<CorpusEntryEntity>>

    @Query("SELECT * FROM corpus_entries ORDER BY createdAt ASC, id ASC")
    suspend fun getAllSnapshot(): List<CorpusEntryEntity>

    @Query("SELECT * FROM corpus_entries WHERE fingerprint = :fingerprint LIMIT 1")
    suspend fun findByFingerprint(fingerprint: String): CorpusEntryEntity?

    @Query("SELECT * FROM corpus_entries WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): CorpusEntryEntity?

    @Query("SELECT COUNT(*) FROM corpus_entries WHERE status != 'excluded'")
    fun observeActiveCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM corpus_entries WHERE status = 'approved'")
    fun observeApprovedCount(): Flow<Int>

    @Query("SELECT * FROM corpus_entries WHERE learnedDate = :date AND status != 'excluded' ORDER BY lastSeenAt DESC, id DESC")
    fun observeByLearnedDate(date: String): Flow<List<CorpusEntryEntity>>

    @Query("SELECT * FROM corpus_entries WHERE learnedDate = :date AND status != 'excluded' ORDER BY lastSeenAt ASC, id ASC")
    suspend fun getByLearnedDate(date: String): List<CorpusEntryEntity>

    @Query("SELECT * FROM corpus_entries WHERE learnedDate IS NOT NULL AND status != 'excluded' ORDER BY lastSeenAt DESC, id DESC LIMIT :limit")
    suspend fun getRecentLearned(limit: Int = 100): List<CorpusEntryEntity>

    @Query("SELECT COUNT(*) FROM corpus_entries WHERE learnedDate = :date AND status != 'excluded'")
    fun observeLearnedCountForDate(date: String): Flow<Int>

    @Query("UPDATE corpus_entries SET occurrenceCount = occurrenceCount + 1, lastSeenAt = :seenAt WHERE id = :id")
    suspend fun recordOccurrence(id: Long, seenAt: Long)

    @Query("UPDATE corpus_entries SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String)

    @Query("UPDATE corpus_entries SET category = :category WHERE id = :id")
    suspend fun updateCategory(id: Long, category: String)

    @Query("DELETE FROM corpus_entries WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM corpus_entries WHERE status = 'excluded'")
    suspend fun deleteExcluded(): Int
}
