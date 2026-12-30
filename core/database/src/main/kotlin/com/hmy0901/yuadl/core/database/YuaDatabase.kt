package com.hmy0901.yuadl.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DownloadTaskEntity::class, HistoryEntity::class],
    version = 2,
    exportSchema = true
)
abstract class YuaDatabase : RoomDatabase() {
    abstract fun downloadTaskDao(): DownloadTaskDao
    abstract fun historyDao(): HistoryDao

    companion object {
        const val DB_NAME = "yuadl.db"

        /**
         * Non-destructive migration from v1 (Beta.1–Beta.4) to v2 (Beta.5):
         * adds photo/audio/slideshow mediaType, batch grouping metadata, mimeType,
         * and local-synthesis flag while preserving 100% of existing queue & history rows.
         */
        val MIGRATION_1_2_STATEMENTS: List<String> = listOf(
            "ALTER TABLE download_tasks ADD COLUMN mediaType TEXT NOT NULL DEFAULT 'VIDEO'",
            "ALTER TABLE download_tasks ADD COLUMN batchId TEXT",
            "ALTER TABLE download_tasks ADD COLUMN batchLabel TEXT",
            "ALTER TABLE download_tasks ADD COLUMN batchIndex INTEGER",
            "ALTER TABLE download_tasks ADD COLUMN batchTotal INTEGER",
            "ALTER TABLE download_tasks ADD COLUMN mimeType TEXT",
            "ALTER TABLE download_tasks ADD COLUMN composerPayloadJson TEXT",
            "ALTER TABLE download_history ADD COLUMN mediaType TEXT NOT NULL DEFAULT 'VIDEO'",
            "ALTER TABLE download_history ADD COLUMN mimeType TEXT",
            "ALTER TABLE download_history ADD COLUMN isLocallySynthesized INTEGER NOT NULL DEFAULT 0"
        )

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_1_2_STATEMENTS.forEach { sql -> db.execSQL(sql) }
            }
        }

        /**
         * Explicit migrations array. Never enable fallbackToDestructiveMigration() in production
         * so in-app updates ALWAYS preserve user download queue and history.
         */
        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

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
