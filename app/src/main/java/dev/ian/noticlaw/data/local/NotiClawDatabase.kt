package dev.ian.noticlaw.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [AuditLogEntity::class], version = 1, exportSchema = false)
abstract class NotiClawDatabase : RoomDatabase() {

    abstract fun auditLogDao(): AuditLogDao

    companion object {
        @Volatile
        private var INSTANCE: NotiClawDatabase? = null

        fun getInstance(context: Context): NotiClawDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    NotiClawDatabase::class.java,
                    "noticlaw.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
