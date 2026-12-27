package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [MemoryEntry::class, ConversationMessage::class, ActionLog::class],
    version = 1,
    exportSchema = false
)
abstract class SaraDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
    abstract fun messageDao(): MessageDao
    abstract fun actionLogDao(): ActionLogDao

    companion object {
        @Volatile
        private var instance: SaraDatabase? = null

        private val MIGRATIONS = arrayOf<androidx.room.migration.Migration>(
            // Add explicit Migration(oldVer, newVer) objects here whenever bumping DB version
        )

        fun getInstance(context: Context): SaraDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    SaraDatabase::class.java,
                    "sara_local.db"
                )
                    .addMigrations(*MIGRATIONS)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
