package com.hmy0901.yuadl.core.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DatabaseMigrationTest {

    @Test
    fun migration1To2To3To4CoversAllAddedColumnsNonDestructively() {
        val schemaDir = File("schemas/com.hmy0901.yuadl.core.database.YuaDatabase")
        val v1File = File(schemaDir, "1.json")
        val v2File = File(schemaDir, "2.json")
        val v3File = File(schemaDir, "3.json")
        val v4File = File(schemaDir, "4.json")
        assertTrue("Expected Room schema 1.json at ${v1File.absolutePath}", v1File.exists())
        assertTrue("Expected Room schema 2.json at ${v2File.absolutePath}", v2File.exists())
        assertTrue("Expected Room schema 3.json at ${v3File.absolutePath}", v3File.exists())
        assertTrue("Expected Room schema 4.json at ${v4File.absolutePath}", v4File.exists())

        val v1Json = v1File.readText()
        val v2Json = v2File.readText()
        val v3Json = v3File.readText()
        val v4Json = v4File.readText()

        val v1Columns = extractColumnsByTable(v1Json)
        val v2Columns = extractColumnsByTable(v2Json)
        val v3Columns = extractColumnsByTable(v3Json)
        val v4Columns = extractColumnsByTable(v4Json)

        // Ensure ZERO columns were removed or renamed across v1 -> v2 -> v3 -> v4
        for ((table, cols1) in v1Columns) {
            val cols2 = v2Columns[table].orEmpty()
            val cols3 = v3Columns[table].orEmpty()
            val cols4 = v4Columns[table].orEmpty()
            for (c in cols1) {
                assertTrue("Legacy v1 column $table.$c must be preserved in v2", c in cols2)
                assertTrue("Legacy v1 column $table.$c must be preserved in v3", c in cols3)
                assertTrue("Legacy v1 column $table.$c must be preserved in v4", c in cols4)
            }
        }
        for ((table, cols2) in v2Columns) {
            val cols3 = v3Columns[table].orEmpty()
            val cols4 = v4Columns[table].orEmpty()
            for (c in cols2) {
                assertTrue("Beta.5 v2 column $table.$c must be preserved in v3", c in cols3)
                assertTrue("Beta.5 v2 column $table.$c must be preserved in v4", c in cols4)
            }
        }
        for ((table, cols3) in v3Columns) {
            val cols4 = v4Columns[table].orEmpty()
            for (c in cols3) {
                assertTrue("Beta.6 v3 column $table.$c must be preserved in v4", c in cols4)
            }
        }

        // Verify EVERY v2 column is covered by MIGRATION_1_2_STATEMENTS
        val m12Joined = YuaDatabase.MIGRATION_1_2_STATEMENTS.joinToString("\n")
        for ((table, cols2) in v2Columns) {
            val added = cols2 - v1Columns[table].orEmpty()
            for (col in added) {
                assertTrue("Missing ALTER TABLE for $table.$col in MIGRATION_1_2_STATEMENTS", m12Joined.contains("ALTER TABLE $table ADD COLUMN $col "))
            }
        }

        // Verify EVERY v3 column is covered by MIGRATION_2_3_STATEMENTS
        val m23Joined = YuaDatabase.MIGRATION_2_3_STATEMENTS.joinToString("\n")
        for ((table, cols3) in v3Columns) {
            val added = cols3 - v2Columns[table].orEmpty()
            for (col in added) {
                assertTrue("Missing ALTER TABLE for $table.$col in MIGRATION_2_3_STATEMENTS", m23Joined.contains("ALTER TABLE $table ADD COLUMN $col "))
            }
        }

        // Verify EVERY v4 column is covered by MIGRATION_3_4_STATEMENTS
        val m34Joined = YuaDatabase.MIGRATION_3_4_STATEMENTS.joinToString("\n")
        for ((table, cols4) in v4Columns) {
            val added = cols4 - v3Columns[table].orEmpty()
            for (col in added) {
                assertTrue("Missing ALTER TABLE for $table.$col in MIGRATION_3_4_STATEMENTS", m34Joined.contains("ALTER TABLE $table ADD COLUMN $col "))
            }
        }

        // Verify ALL_MIGRATIONS registers 1->2, 2->3, and 3->4
        assertEquals(3, YuaDatabase.ALL_MIGRATIONS.size)
        assertEquals(1, YuaDatabase.ALL_MIGRATIONS[0].startVersion)
        assertEquals(2, YuaDatabase.ALL_MIGRATIONS[0].endVersion)
        assertEquals(2, YuaDatabase.ALL_MIGRATIONS[1].startVersion)
        assertEquals(3, YuaDatabase.ALL_MIGRATIONS[1].endVersion)
        assertEquals(3, YuaDatabase.ALL_MIGRATIONS[2].startVersion)
        assertEquals(4, YuaDatabase.ALL_MIGRATIONS[2].endVersion)

        // Execute REAL SQLite3 migration test across all upgrade paths:
        // Path A: Beta.1–Beta.4 (v1) -> v2 -> v3 -> v4
        // Path B: Beta.5 (v2) -> v3 -> v4
        // Path C: Beta.6 (v3) -> v4
        val v1Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v1Json).map { it.groupValues[1] }.toList()
        val v2Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v2Json).map { it.groupValues[1] }.toList()
        val v3Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v3Json).map { it.groupValues[1] }.toList()
        assertEquals(2, v1Creates.size)
        assertEquals(2, v2Creates.size)
        assertEquals(2, v3Creates.size)

        val pyScript = """
            import sqlite3
            # Path A: v1 -> v2 -> v3 -> v4
            conn1 = sqlite3.connect(':memory:')
            c1 = conn1.cursor()
            c1.execute(${pyQuote(v1Creates[0].replace("\${TABLE_NAME}", "download_tasks"))})
            c1.execute(${pyQuote(v1Creates[1].replace("\${TABLE_NAME}", "download_history"))})
            c1.execute("INSERT INTO download_history VALUES ('h1','DOUYIN','7371419627584326947','dy_play_default','https://v.douyin.com/x','https://www.douyin.com/video/7371419627584326947','4K Video','Author','https://c.jpg','v.mp4','content://m/1','Movies/YuaDL/v.mp4',5660126,6500,2160,3840,30.0,'HEVC','AAC',6588000,125500,6720000,'SDR','mp4','NO_WATERMARK',1,1700000000000)")
            for stmt in ${YuaDatabase.MIGRATION_1_2_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}:
                c1.execute(stmt)
            for stmt in ${YuaDatabase.MIGRATION_2_3_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}:
                c1.execute(stmt)
            for stmt in ${YuaDatabase.MIGRATION_3_4_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}:
                c1.execute(stmt)
            r1 = c1.execute("SELECT id, title, mediaType, isLocallySynthesized, description, diagnosticReport FROM download_history WHERE id='h1'").fetchone()
            assert r1 == ('h1', '4K Video', 'VIDEO', 0, '', None), f'Unexpected v1->v4 row: {r1}'

            # Path B: v2 (Beta.5) -> v3 -> v4
            conn2 = sqlite3.connect(':memory:')
            c2 = conn2.cursor()
            c2.execute(${pyQuote(v2Creates[0].replace("\${TABLE_NAME}", "download_tasks"))})
            c2.execute(${pyQuote(v2Creates[1].replace("\${TABLE_NAME}", "download_history"))})
            c2.execute("INSERT INTO download_history VALUES ('h5','DOUYIN','7725127792552019593','p1','https://v.douyin.com/VydVa8AHacg/','https://www.douyin.com/note/7725127792552019593','Photo 1','Author','https://c.jpg','p1.jpg','content://m/2','Pictures/YuaDL/p1.jpg',650000,NULL,3238,2160,NULL,'NA','NA',NULL,NULL,NULL,'UNKNOWN','jpeg','NO_WATERMARK',1,1750000000000,'IMAGE','image/jpeg',0)")
            for stmt in ${YuaDatabase.MIGRATION_2_3_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}:
                c2.execute(stmt)
            for stmt in ${YuaDatabase.MIGRATION_3_4_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}:
                c2.execute(stmt)
            r2 = c2.execute("SELECT id, mediaType, width, height, description FROM download_history WHERE id='h5'").fetchone()
            assert r2 == ('h5', 'IMAGE', 3238, 2160, ''), f'Unexpected v2->v4 row: {r2}'
            c2.execute("UPDATE download_history SET description = ? WHERE platform = ? AND itemId = ? AND (description = '' OR description IS NULL)", ('Full original caption #tag', 'DOUYIN', '7725127792552019593'))
            r3 = c2.execute("SELECT description FROM download_history WHERE id='h5'").fetchone()
            assert r3 == ('Full original caption #tag',), f'Backfill failed: {r3}'

            # Path C: v3 (Beta.6) -> v4 (Beta.7)
            conn3 = sqlite3.connect(':memory:')
            c3 = conn3.cursor()
            c3.execute(${pyQuote(v3Creates[0].replace("\${TABLE_NAME}", "download_tasks"))})
            c3.execute(${pyQuote(v3Creates[1].replace("\${TABLE_NAME}", "download_history"))})
            c3.execute("INSERT INTO download_tasks (taskId, platform, itemId, formatId, sourceUrl, canonicalUrl, title, authorName, formatLabel, qualityTier, videoUrl, backupUrlsJson, headersJson, deliveryType, watermarkStatus, targetFileName, tempFilePath, status, downloadedBytes, speedBytesPerSec, createdAtEpochMs, updatedAtEpochMs, mediaType, description, verifiedWidth, verifiedHeight) VALUES ('t6','DOUYIN','7725127792552019593','synth1','https://v.douyin.com/VydVa8AHacg/','https://www.douyin.com/note/7725127792552019593','58 Photos','Author','Slideshow','ORIGINAL_MAX','https://p','[]','{}','LOCAL_SLIDESHOW_SYNTH','NO_WATERMARK','out.mp4','/tmp/o','COMPLETED',100,0,1,2,'SYNTH_VIDEO','Full copy',3240,2160)")
            for stmt in ${YuaDatabase.MIGRATION_3_4_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}:
                c3.execute(stmt)
            r4 = c3.execute("SELECT taskId, verifiedWidth, verifiedHeight, verifiedDurationMs FROM download_tasks WHERE taskId='t6'").fetchone()
            assert r4 == ('t6', 3240, 2160, None), f'Unexpected v3->v4 row: {r4}'
            c3.execute("UPDATE download_tasks SET verifiedDurationMs = 57000 WHERE taskId='t6'")
            r5 = c3.execute("SELECT verifiedDurationMs FROM download_tasks WHERE taskId='t6'").fetchone()
            assert r5 == (57000,), f'Update verifiedDurationMs failed: {r5}'
            print('SQLITE_MIGRATION_1_2_3_4_OK')
        """.trimIndent()
        val proc = ProcessBuilder("python3", "-c", pyScript).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        assertEquals("Real SQLite v1->v2->v3->v4 migration failed: $out", 0, code)
        assertTrue("Expected SQLITE_MIGRATION_1_2_3_4_OK, got: $out", out.contains("SQLITE_MIGRATION_1_2_3_4_OK"))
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
