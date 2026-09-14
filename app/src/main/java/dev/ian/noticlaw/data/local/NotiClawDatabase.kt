package dev.ian.noticlaw.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [AuditLogEntity::class, RawNotificationEntity::class],
    version = 3,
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
                    .addMigrations(MIGRATION_2_3)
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
    }
}
