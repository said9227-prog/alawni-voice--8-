package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [CommandAliasEntity::class, CommandHistoryEntity::class, KeytermEntity::class],
    version = 2,
    exportSchema = false
)
abstract class AlawniDatabase : RoomDatabase() {
    abstract fun commandAliasDao(): CommandAliasDao
    abstract fun commandHistoryDao(): CommandHistoryDao
    abstract fun keytermDao(): KeytermDao

    companion object {
        @Volatile
        private var instance: AlawniDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `keyterms` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `term` TEXT NOT NULL,
                        `normalizedTerm` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): AlawniDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AlawniDatabase::class.java,
                    "alawni_voice.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
