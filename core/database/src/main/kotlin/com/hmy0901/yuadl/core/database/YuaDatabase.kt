package com.hmy0901.yuadl.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DownloadTaskEntity::class, HistoryEntity::class],
    version = 6,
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
         * Non-destructive migration from v2 (Beta.5) to v3 (Beta.6):
         * adds full original description, structured error stage, privacy-sanitized diagnostic report,
         * staging directory path (for slideshow asset reuse), verified media specs on tasks, and fallback notice
         * while preserving 100% of Beta.1–Beta.5 download queue & history rows.
         */
        val MIGRATION_2_3_STATEMENTS: List<String> = listOf(
            "ALTER TABLE download_tasks ADD COLUMN description TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE download_tasks ADD COLUMN errorStage TEXT",
            "ALTER TABLE download_tasks ADD COLUMN diagnosticReport TEXT",
            "ALTER TABLE download_tasks ADD COLUMN stagingDirPath TEXT",
            "ALTER TABLE download_tasks ADD COLUMN verifiedWidth INTEGER",
            "ALTER TABLE download_tasks ADD COLUMN verifiedHeight INTEGER",
            "ALTER TABLE download_tasks ADD COLUMN verifiedFps REAL",
            "ALTER TABLE download_tasks ADD COLUMN verifiedVideoCodec TEXT",
            "ALTER TABLE download_tasks ADD COLUMN verifiedAudioCodec TEXT",
            "ALTER TABLE download_tasks ADD COLUMN verifiedBitrateBps INTEGER",
            "ALTER TABLE download_tasks ADD COLUMN fallbackNotice TEXT",
            "ALTER TABLE download_history ADD COLUMN description TEXT NOT NULL DEFAULT ''",
            "ALTER TABLE download_history ADD COLUMN diagnosticReport TEXT"
        )

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_2_3_STATEMENTS.forEach { sql -> db.execSQL(sql) }
            }
        }

        /**
         * Non-destructive migration from v3 (Beta.6) to v4 (Beta.7):
         * adds verifiedDurationMs on download_tasks so post-mux measured duration is persisted
         * consistently across tasks, history, details, and filenames while preserving 100% of
         * Beta.1–Beta.6 download queue & history rows.
         */
        val MIGRATION_3_4_STATEMENTS: List<String> = listOf(
            "ALTER TABLE download_tasks ADD COLUMN verifiedDurationMs INTEGER"
        )

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_3_4_STATEMENTS.forEach { sql -> db.execSQL(sql) }
            }
        }

        /**
         * Non-destructive migration from v4 (Beta.7) to v5 (Beta.8):
         * adds motion photo pairing & output metadata, companion URI/filename on history,
         * staged progress stage label, and transfer telemetry summary while preserving 100%
         * of Beta.1–Beta.7 download queue & history rows.
         */
        val MIGRATION_4_5_STATEMENTS: List<String> = listOf(
            "ALTER TABLE download_tasks ADD COLUMN pairId TEXT",
            "ALTER TABLE download_tasks ADD COLUMN motionType TEXT",
            "ALTER TABLE download_tasks ADD COLUMN motionOutputMode TEXT",
            "ALTER TABLE download_tasks ADD COLUMN motionVideoUrl TEXT",
            "ALTER TABLE download_tasks ADD COLUMN motionBackupUrlsJson TEXT",
            "ALTER TABLE download_tasks ADD COLUMN telemetrySummary TEXT",
            "ALTER TABLE download_tasks ADD COLUMN progressStage TEXT",
            "ALTER TABLE download_history ADD COLUMN pairId TEXT",
            "ALTER TABLE download_history ADD COLUMN motionType TEXT",
            "ALTER TABLE download_history ADD COLUMN companionUri TEXT",
            "ALTER TABLE download_history ADD COLUMN companionFileName TEXT"
        )

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_4_5_STATEMENTS.forEach { sql -> db.execSQL(sql) }
            }
        }

        /**
         * Non-destructive migration from v5 (Beta.8) to v6 (Beta.9):
         * adds persistent background-recovery metadata (autoRetryCount, waitReason, nextRetryAtEpochMs,
         * lastHttpStatus, expectedValidator, backgroundEventsJson) while preserving 100% of Beta.1–Beta.8
         * download queue & history rows.
         */
        val MIGRATION_5_6_STATEMENTS: List<String> = listOf(
            "ALTER TABLE download_tasks ADD COLUMN autoRetryCount INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE download_tasks ADD COLUMN waitReason TEXT",
            "ALTER TABLE download_tasks ADD COLUMN nextRetryAtEpochMs INTEGER",
            "ALTER TABLE download_tasks ADD COLUMN lastHttpStatus INTEGER",
            "ALTER TABLE download_tasks ADD COLUMN expectedValidator TEXT",
            "ALTER TABLE download_tasks ADD COLUMN backgroundEventsJson TEXT"
        )

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_5_6_STATEMENTS.forEach { sql -> db.execSQL(sql) }
            }
        }

        /**
         * Explicit migrations array. Never enable fallbackToDestructiveMigration() in production
         * so in-app updates ALWAYS preserve user download queue and history.
         */
        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)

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
