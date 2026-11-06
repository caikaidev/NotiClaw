package dev.ian.noticlaw.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [AuditLogEntity::class, RawNotificationEntity::class],
    version = 6,
    exportSchema = false
)
abstract class NotiClawDatabase : RoomDatabase() {

    abstract fun auditLogDao(): AuditLogDao
    abstract fun rawNotificationDao(): RawNotificationDao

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
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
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
    }
}
