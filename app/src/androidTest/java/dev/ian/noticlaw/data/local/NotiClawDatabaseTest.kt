package dev.ian.noticlaw.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotiClawDatabaseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "migration-test.db"

    private inline fun withDatabase(block: (NotiClawDatabase) -> Unit) {
        val room = NotiClawDatabase.open(context, name)
        try {
            block(room)
        } finally {
            room.close()
        }
    }

    @After
    fun cleanUp() {
        context.deleteDatabase(name)
    }

    @Test
    fun upgradesV10WithoutLosingCorpusRows() = runBlocking {
        withDatabase { room ->
            // Only corpus_entries changed after v10. Rebuild its old schema in the test DB.
            val db = room.openHelper.writableDatabase
            db.execSQL("DROP TABLE corpus_entries")
            NotiClawDatabase.MIGRATION_6_7.migrate(db)
            NotiClawDatabase.MIGRATION_7_8.migrate(db)
            db.execSQL(
                """
                INSERT INTO corpus_entries (
                    fingerprint, text, category, difficulty, style, status, cjkCharCount,
                    estimatedDurationSec, tags, qualityScore, occurrenceCount, createdAt, lastSeenAt
                ) VALUES ('fixture', 'test', '', '', '', 'approved', 0, 1.0, '', 1, 1, 1, 1)
                """.trimIndent()
            )
            db.version = 10
        }

        withDatabase { room ->
            val row = requireNotNull(room.corpusDao().findByFingerprint("fixture"))
            assertEquals("test", row.text)
            assertNull(row.learnedDate)
            assertNull(row.keyPhrasesJson)
            assertNull(row.learningSource)
        }
    }

    @Test
    fun matchesShippedEarSchemaAtVersion11() {
        withDatabase { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(11, db.version)
            // Room checks this identity on open without running migrations at the same version.
            db.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use { cursor ->
                check(cursor.moveToFirst())
                assertEquals("030906e5518bfb44390d144ca0c08cfe", cursor.getString(0))
            }
        }
    }
}
