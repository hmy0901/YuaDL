package com.hmy0901.yuadl.core.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DatabaseMigrationTest {

    @Test
    fun migration1To2To3To4To5To6CoversAllAddedColumnsNonDestructively() {
        val schemaDir = File("schemas/com.hmy0901.yuadl.core.database.YuaDatabase")
        val v1File = File(schemaDir, "1.json")
        val v2File = File(schemaDir, "2.json")
        val v3File = File(schemaDir, "3.json")
        val v4File = File(schemaDir, "4.json")
        val v5File = File(schemaDir, "5.json")
        val v6File = File(schemaDir, "6.json")
        assertTrue("Expected Room schema 1.json at ${v1File.absolutePath}", v1File.exists())
        assertTrue("Expected Room schema 2.json at ${v2File.absolutePath}", v2File.exists())
        assertTrue("Expected Room schema 3.json at ${v3File.absolutePath}", v3File.exists())
        assertTrue("Expected Room schema 4.json at ${v4File.absolutePath}", v4File.exists())
        assertTrue("Expected Room schema 5.json at ${v5File.absolutePath}", v5File.exists())
        assertTrue("Expected Room schema 6.json at ${v6File.absolutePath}", v6File.exists())

        val v1Json = v1File.readText()
        val v2Json = v2File.readText()
        val v3Json = v3File.readText()
        val v4Json = v4File.readText()
        val v5Json = v5File.readText()
        val v6Json = v6File.readText()

        val v1Columns = extractColumnsByTable(v1Json)
        val v2Columns = extractColumnsByTable(v2Json)
        val v3Columns = extractColumnsByTable(v3Json)
        val v4Columns = extractColumnsByTable(v4Json)
        val v5Columns = extractColumnsByTable(v5Json)
        val v6Columns = extractColumnsByTable(v6Json)

        // Ensure ZERO columns were removed or renamed across v1 -> v2 -> v3 -> v4 -> v5 -> v6
        val versions = listOf(
            1 to v1Columns,
            2 to v2Columns,
            3 to v3Columns,
            4 to v4Columns,
            5 to v5Columns,
            6 to v6Columns
        )
        for (i in 0 until versions.size - 1) {
            val (fromVer, fromMap) = versions[i]
            val (toVer, toMap) = versions[i + 1]
            for ((table, cols) in fromMap) {
                val nextCols = toMap[table].orEmpty()
                for (c in cols) {
                    assertTrue("Column $table.$c from v$fromVer must be preserved in v$toVer", c in nextCols)
                }
            }
        }

        // Verify EVERY added column is covered by its corresponding MIGRATION_*_STATEMENTS
        fun verifyCovered(prev: Map<String, Set<String>>, next: Map<String, Set<String>>, stmts: List<String>, label: String) {
            val joined = stmts.joinToString("\n")
            for ((table, cols) in next) {
                val added = cols - prev[table].orEmpty()
                for (col in added) {
                    assertTrue("Missing ALTER TABLE for $table.$col in $label", joined.contains("ALTER TABLE $table ADD COLUMN $col "))
                }
            }
        }
        verifyCovered(v1Columns, v2Columns, YuaDatabase.MIGRATION_1_2_STATEMENTS, "MIGRATION_1_2_STATEMENTS")
        verifyCovered(v2Columns, v3Columns, YuaDatabase.MIGRATION_2_3_STATEMENTS, "MIGRATION_2_3_STATEMENTS")
        verifyCovered(v3Columns, v4Columns, YuaDatabase.MIGRATION_3_4_STATEMENTS, "MIGRATION_3_4_STATEMENTS")
        verifyCovered(v4Columns, v5Columns, YuaDatabase.MIGRATION_4_5_STATEMENTS, "MIGRATION_4_5_STATEMENTS")
        verifyCovered(v5Columns, v6Columns, YuaDatabase.MIGRATION_5_6_STATEMENTS, "MIGRATION_5_6_STATEMENTS")

        // Verify ALL_MIGRATIONS registers 1->2, 2->3, 3->4, 4->5, and 5->6
        assertEquals(5, YuaDatabase.ALL_MIGRATIONS.size)
        assertEquals(1, YuaDatabase.ALL_MIGRATIONS[0].startVersion)
        assertEquals(2, YuaDatabase.ALL_MIGRATIONS[0].endVersion)
        assertEquals(2, YuaDatabase.ALL_MIGRATIONS[1].startVersion)
        assertEquals(3, YuaDatabase.ALL_MIGRATIONS[1].endVersion)
        assertEquals(3, YuaDatabase.ALL_MIGRATIONS[2].startVersion)
        assertEquals(4, YuaDatabase.ALL_MIGRATIONS[2].endVersion)
        assertEquals(4, YuaDatabase.ALL_MIGRATIONS[3].startVersion)
        assertEquals(5, YuaDatabase.ALL_MIGRATIONS[3].endVersion)
        assertEquals(5, YuaDatabase.ALL_MIGRATIONS[4].startVersion)
        assertEquals(6, YuaDatabase.ALL_MIGRATIONS[4].endVersion)

        // Execute REAL SQLite3 migration test across all 5 upgrade paths:
        // Path A: Beta.1–Beta.4 (v1) -> v6
        // Path B: Beta.5 (v2) -> v6
        // Path C: Beta.6 (v3) -> v6
        // Path D: Beta.7 (v4) -> v6
        // Path E: Beta.8 (v5) -> v6
        val v1Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v1Json).map { it.groupValues[1] }.toList()
        val v2Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v2Json).map { it.groupValues[1] }.toList()
        val v3Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v3Json).map { it.groupValues[1] }.toList()
        val v4Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v4Json).map { it.groupValues[1] }.toList()
        val v5Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v5Json).map { it.groupValues[1] }.toList()
        assertEquals(2, v1Creates.size)
        assertEquals(2, v2Creates.size)
        assertEquals(2, v3Creates.size)
        assertEquals(2, v4Creates.size)
        assertEquals(2, v5Creates.size)

        val pyScript = """
            import sqlite3
            m12 = ${YuaDatabase.MIGRATION_1_2_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}
            m23 = ${YuaDatabase.MIGRATION_2_3_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}
            m34 = ${YuaDatabase.MIGRATION_3_4_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}
            m45 = ${YuaDatabase.MIGRATION_4_5_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}
            m56 = ${YuaDatabase.MIGRATION_5_6_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}

            # Path A: v1 -> v6
            conn1 = sqlite3.connect(':memory:')
            c1 = conn1.cursor()
            c1.execute(${pyQuote(v1Creates[0].replace("\${TABLE_NAME}", "download_tasks"))})
            c1.execute(${pyQuote(v1Creates[1].replace("\${TABLE_NAME}", "download_history"))})
            c1.execute("INSERT INTO download_history VALUES ('h1','DOUYIN','7371419627584326947','dy_play_default','https://v.douyin.com/x','https://www.douyin.com/video/7371419627584326947','4K Video','Author','https://c.jpg','v.mp4','content://m/1','Movies/YuaDL/v.mp4',5660126,6500,2160,3840,30.0,'HEVC','AAC',6588000,125500,6720000,'SDR','mp4','NO_WATERMARK',1,1700000000000)")
            for stmt in m12 + m23 + m34 + m45 + m56:
                c1.execute(stmt)
            r1 = c1.execute("SELECT id, title, mediaType, isLocallySynthesized, description, pairId, motionType, companionUri FROM download_history WHERE id='h1'").fetchone()
            assert r1 == ('h1', '4K Video', 'VIDEO', 0, '', None, None, None), f'Unexpected v1->v6 row: {r1}'

            # Path B: v2 (Beta.5) -> v6
            conn2 = sqlite3.connect(':memory:')
            c2 = conn2.cursor()
            c2.execute(${pyQuote(v2Creates[0].replace("\${TABLE_NAME}", "download_tasks"))})
            c2.execute(${pyQuote(v2Creates[1].replace("\${TABLE_NAME}", "download_history"))})
            c2.execute("INSERT INTO download_history VALUES ('h5','DOUYIN','7725127792552019593','p1','https://v.douyin.com/VydVa8AHacg/','https://www.douyin.com/note/7725127792552019593','Photo 1','Author','https://c.jpg','p1.jpg','content://m/2','Pictures/YuaDL/p1.jpg',650000,NULL,3238,2160,NULL,'NA','NA',NULL,NULL,NULL,'UNKNOWN','jpeg','NO_WATERMARK',1,1750000000000,'IMAGE','image/jpeg',0)")
            for stmt in m23 + m34 + m45 + m56:
                c2.execute(stmt)
            r2 = c2.execute("SELECT id, mediaType, width, height, description, pairId FROM download_history WHERE id='h5'").fetchone()
            assert r2 == ('h5', 'IMAGE', 3238, 2160, '', None), f'Unexpected v2->v6 row: {r2}'

            # Path C: v3 (Beta.6) -> v6
            conn3 = sqlite3.connect(':memory:')
            c3 = conn3.cursor()
            c3.execute(${pyQuote(v3Creates[0].replace("\${TABLE_NAME}", "download_tasks"))})
            c3.execute(${pyQuote(v3Creates[1].replace("\${TABLE_NAME}", "download_history"))})
            c3.execute("INSERT INTO download_tasks (taskId, platform, itemId, formatId, sourceUrl, canonicalUrl, title, authorName, formatLabel, qualityTier, videoUrl, backupUrlsJson, headersJson, deliveryType, watermarkStatus, targetFileName, tempFilePath, status, downloadedBytes, speedBytesPerSec, createdAtEpochMs, updatedAtEpochMs, mediaType, description, verifiedWidth, verifiedHeight) VALUES ('t6','DOUYIN','7725127792552019593','synth1','https://v.douyin.com/VydVa8AHacg/','https://www.douyin.com/note/7725127792552019593','58 Photos','Author','Slideshow','ORIGINAL_MAX','https://p','[]','{}','LOCAL_SLIDESHOW_SYNTH','NO_WATERMARK','out.mp4','/tmp/o','COMPLETED',100,0,1,2,'SYNTH_VIDEO','Full copy',3240,2160)")
            for stmt in m34 + m45 + m56:
                c3.execute(stmt)
            r3 = c3.execute("SELECT taskId, verifiedWidth, verifiedHeight, autoRetryCount, waitReason FROM download_tasks WHERE taskId='t6'").fetchone()
            assert r3 == ('t6', 3240, 2160, 0, None), f'Unexpected v3->v6 row: {r3}'

            # Path D: v4 (Beta.7) -> v6
            conn4 = sqlite3.connect(':memory:')
            c4 = conn4.cursor()
            c4.execute(${pyQuote(v4Creates[0].replace("\${TABLE_NAME}", "download_tasks"))})
            c4.execute(${pyQuote(v4Creates[1].replace("\${TABLE_NAME}", "download_history"))})
            c4.execute("INSERT INTO download_tasks (taskId, platform, itemId, formatId, sourceUrl, canonicalUrl, title, authorName, formatLabel, qualityTier, videoUrl, backupUrlsJson, headersJson, deliveryType, watermarkStatus, targetFileName, tempFilePath, status, downloadedBytes, speedBytesPerSec, createdAtEpochMs, updatedAtEpochMs, mediaType, description, verifiedWidth, verifiedHeight, verifiedDurationMs) VALUES ('t7','DOUYIN','7725127792552019593','synth7','https://v.douyin.com/VydVa8AHacg/','https://www.douyin.com/note/7725127792552019593','58 Photos','Author','Slideshow','ORIGINAL_MAX','https://p','[]','{}','LOCAL_SLIDESHOW_SYNTH','NO_WATERMARK','out.mp4','/tmp/o','COMPLETED',100,0,1,2,'SYNTH_VIDEO','Full copy',3240,5760,57000)")
            for stmt in m45 + m56:
                c4.execute(stmt)
            r4 = c4.execute("SELECT taskId, verifiedWidth, verifiedHeight, verifiedDurationMs, autoRetryCount, expectedValidator FROM download_tasks WHERE taskId='t7'").fetchone()
            assert r4 == ('t7', 3240, 5760, 57000, 0, None), f'Unexpected v4->v6 row: {r4}'

            # Path E: v5 (Beta.8) -> v6 (Beta.9)
            conn5 = sqlite3.connect(':memory:')
            c5 = conn5.cursor()
            c5.execute(${pyQuote(v5Creates[0].replace("\${TABLE_NAME}", "download_tasks"))})
            c5.execute(${pyQuote(v5Creates[1].replace("\${TABLE_NAME}", "download_history"))})
            c5.execute("INSERT INTO download_tasks (taskId, platform, itemId, formatId, sourceUrl, canonicalUrl, title, authorName, formatLabel, qualityTier, videoUrl, backupUrlsJson, headersJson, deliveryType, watermarkStatus, targetFileName, tempFilePath, status, downloadedBytes, speedBytesPerSec, createdAtEpochMs, updatedAtEpochMs, mediaType, description, pairId, motionType, progressStage) VALUES ('t8','DOUYIN','7725308479224946662','m1','https://v.douyin.com/b8','https://www.douyin.com/note/7725308479224946662','Live Post','Author','Live Photo','1080p','https://p','[]','{}','MOTION_PHOTO_PAIR','NO_WATERMARK','p1.jpg','/tmp/p1','PAUSED',512,0,10,20,'MOTION_PHOTO','Copy','7725308479224946662_p001','LIVE_PHOTO_PAIR','1/2')")
            for stmt in m56:
                c5.execute(stmt)
            r5 = c5.execute("SELECT taskId, status, pairId, motionType, autoRetryCount, waitReason, nextRetryAtEpochMs, lastHttpStatus, expectedValidator, backgroundEventsJson FROM download_tasks WHERE taskId='t8'").fetchone()
            assert r5 == ('t8', 'PAUSED', '7725308479224946662_p001', 'LIVE_PHOTO_PAIR', 0, None, None, None, None, None), f'Unexpected v5->v6 row: {r5}'
            c5.execute("UPDATE download_tasks SET status='WAITING_FOR_SYSTEM', waitReason='DOZE_IDLE', autoRetryCount=2, nextRetryAtEpochMs=999999, lastHttpStatus=503, expectedValidator='\"etag-1\"', backgroundEventsJson='[]' WHERE taskId='t8'")
            r6 = c5.execute("SELECT status, waitReason, autoRetryCount, lastHttpStatus, expectedValidator FROM download_tasks WHERE taskId='t8'").fetchone()
            assert r6 == ('WAITING_FOR_SYSTEM', 'DOZE_IDLE', 2, 503, '\"etag-1\"'), f'Update v6 columns failed: {r6}'
            print('SQLITE_MIGRATION_1_2_3_4_5_6_OK')
        """.trimIndent()
        val proc = ProcessBuilder("python3", "-c", pyScript).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        assertEquals("Real SQLite v1..v5->v6 migration failed: $out", 0, code)
        assertTrue("Expected SQLITE_MIGRATION_1_2_3_4_5_6_OK, got: $out", out.contains("SQLITE_MIGRATION_1_2_3_4_5_6_OK"))
    }

    private fun extractColumnsByTable(schemaJson: String): Map<String, Set<String>> {
        val result = linkedMapOf<String, Set<String>>()
        val tableRegex = Regex(""""tableName":\s*"(\w+)"[\s\S]*?"createSql":\s*"CREATE TABLE IF NOT EXISTS `\$\{TABLE_NAME\}` \(([^)]+)\)""")
        for (match in tableRegex.findAll(schemaJson)) {
            val table = match.groupValues[1]
            val colsDef = match.groupValues[2]
            val colNames = Regex("""`(\w+)`\s+(?:TEXT|INTEGER|REAL|BLOB)""").findAll(colsDef)
                .map { it.groupValues[1] }
                .toSet()
            result[table] = colNames
        }
        return result
    }

    private fun pyQuote(s: String): String =
        "\"\"\"" + s.replace("\\", "\\\\").replace("\"\"\"", "\\\"\\\"\\\"") + "\"\"\""
}
