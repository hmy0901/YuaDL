package com.hmy0901.yuadl.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

@Database(
    entities = [DownloadTaskEntity::class, HistoryEntity::class],
    version = 1,
    exportSchema = true
)
abstract class YuaDatabase : RoomDatabase() {
    abstract fun downloadTaskDao(): DownloadTaskDao
    abstract fun historyDao(): HistoryDao

    companion object {
        const val DB_NAME = "yuadl.db"

        /**
         * Explicit migrations array. Never enable fallbackToDestructiveMigration() in production
         * so in-app updates ALWAYS preserve user download queue and history.
         */
        val ALL_MIGRATIONS: Array<Migration> = emptyArray()

        @Volatile
        private var instance: YuaDatabase? = null

        fun getInstance(context: Context): YuaDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    YuaDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .build()
                    .also { instance = it }
            }
    }
}
