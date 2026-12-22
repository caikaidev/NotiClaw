package dev.ian.noticlaw.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AuditLogEntity::class,
        RawNotificationEntity::class,
        CorpusEntryEntity::class,
        ForwardQueueEntity::class,
        MessageSampleEntity::class
    ],
    version = 11,
    exportSchema = false
)
abstract class NotiClawDatabase : RoomDatabase() {

    abstract fun auditLogDao(): AuditLogDao
    abstract fun rawNotificationDao(): RawNotificationDao
    abstract fun corpusDao(): CorpusDao
    abstract fun forwardQueueDao(): ForwardQueueDao
    abstract fun messageSampleDao(): MessageSampleDao

    companion object {
        @Volatile
        private var INSTANCE: NotiClawDatabase? = null

        fun getInstance(context: Context): NotiClawDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    NotiClawDatabase::class.java,
                    "noticlaw.db"
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8,
                        MIGRATION_8_9,
                        MIGRATION_9_10,
                        MIGRATION_10_11
                    )
                    .build()
                    .also { INSTANCE = it }
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE raw_notifications ADD COLUMN notificationKey TEXT"
                )
                db.execSQL(
                    "ALTER TABLE raw_notifications ADD COLUMN observationStatus TEXT NOT NULL DEFAULT 'UNKNOWN'"
                )
                db.execSQL(
                    "ALTER TABLE raw_notifications ADD COLUMN observationReasons TEXT"
                )
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN observationStatus TEXT NOT NULL DEFAULT 'UNKNOWN'"
                )
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN decisionSource TEXT"
                )
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN confidence REAL"
                )
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN reason TEXT"
                )
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN fallbackReason TEXT"
                )
            }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS raw_notifications (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        packageName TEXT NOT NULL,
                        appName TEXT,
                        title TEXT,
                        content TEXT NOT NULL,
                        timestamp INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE raw_notifications ADD COLUMN normalizedPayload TEXT"
                )
                db.execSQL(
                    "ALTER TABLE raw_notifications ADD COLUMN capturedAt INTEGER"
                )
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN processingStartedAt INTEGER"
                )
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN processingDurationMillis INTEGER"
                )
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN notificationKey TEXT"
                )
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN rawNotificationId INTEGER"
                )
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN requestedAction TEXT"
                )
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE audit_log ADD COLUMN forwardTargets TEXT")
                db.execSQL("ALTER TABLE audit_log ADD COLUMN forwardStatus TEXT")
                db.execSQL("ALTER TABLE audit_log ADD COLUMN forwardDetail TEXT")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE audit_log ADD COLUMN modelDurationMillis INTEGER"
                )
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `corpus_entries` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `fingerprint` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `difficulty` TEXT NOT NULL,
                        `style` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `cjkCharCount` INTEGER NOT NULL,
                        `estimatedDurationSec` REAL NOT NULL,
                        `tags` TEXT NOT NULL,
                        `qualityScore` INTEGER NOT NULL,
                        `sourcePackage` TEXT,
                        `sourceAppName` TEXT,
                        `occurrenceCount` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `lastSeenAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_corpus_entries_fingerprint` ON `corpus_entries` (`fingerprint`)"
                )
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `corpus_entries` ADD COLUMN `titleZh` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `corpus_entries` ADD COLUMN `englishText` TEXT")
                db.execSQL("ALTER TABLE `corpus_entries` ADD COLUMN `vocalLabLevel` TEXT")
                db.execSQL("ALTER TABLE `corpus_entries` ADD COLUMN `ipaUs` TEXT")
                db.execSQL("ALTER TABLE `corpus_entries` ADD COLUMN `ipaUk` TEXT")
                db.execSQL("ALTER TABLE `corpus_entries` ADD COLUMN `focusHintZh` TEXT")
                db.execSQL("ALTER TABLE `corpus_entries` ADD COLUMN `chunksJson` TEXT")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `audit_log` ADD COLUMN `pluginTrace` TEXT")
            }
        }

        internal val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `forward_queue` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `auditId` INTEGER NOT NULL,
                        `target` TEXT NOT NULL,
                        `contentHash` TEXT NOT NULL,
                        `notificationKey` TEXT,
                        `highPriority` INTEGER NOT NULL,
                        `state` TEXT NOT NULL,
                        `attempts` INTEGER NOT NULL,
                        `rounds` INTEGER NOT NULL,
                        `nextAttemptAt` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `lastError` TEXT,
                        `title` TEXT,
                        `body` TEXT NOT NULL,
                        `sender` TEXT,
                        `packageName` TEXT NOT NULL,
                        `appName` TEXT,
                        `messageTimestamp` INTEGER NOT NULL,
                        `simSlot` INTEGER,
                        `source` TEXT NOT NULL,
                        `chargeKind` TEXT,
                        `chargeAmount` TEXT,
                        `chargeMerchant` TEXT,
                        `chargeKeyword` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_forward_queue_contentHash_target` " +
                        "ON `forward_queue` (`contentHash`, `target`)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_forward_queue_state` ON `forward_queue` (`state`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `message_samples` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `fingerprint` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `appName` TEXT,
                        `sender` TEXT,
                        `title` TEXT,
                        `body` TEXT NOT NULL,
                        `labels` TEXT NOT NULL,
                        `chargeAmount` TEXT,
                        `chargeMerchant` TEXT,
                        `simSlot` INTEGER,
                        `postedAt` INTEGER NOT NULL,
                        `collectedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_message_samples_fingerprint` " +
                        "ON `message_samples` (`fingerprint`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_message_samples_postedAt` ON `message_samples` (`postedAt`)"
                )
            }
        }

        internal val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `corpus_entries` ADD COLUMN `learnedDate` TEXT")
                db.execSQL("ALTER TABLE `corpus_entries` ADD COLUMN `keyPhrasesJson` TEXT")
                db.execSQL("ALTER TABLE `corpus_entries` ADD COLUMN `learningSource` TEXT")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_corpus_entries_learnedDate` ON `corpus_entries` (`learnedDate`)"
                )
            }
        }
    }
}
