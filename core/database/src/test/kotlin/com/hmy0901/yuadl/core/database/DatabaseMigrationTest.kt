package com.hmy0901.yuadl.core.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DatabaseMigrationTest {

    @Test
    fun migration1To2And2To3CoverAllAddedColumnsNonDestructively() {
        val schemaDir = File("schemas/com.hmy0901.yuadl.core.database.YuaDatabase")
        val v1File = File(schemaDir, "1.json")
        val v2File = File(schemaDir, "2.json")
        val v3File = File(schemaDir, "3.json")
        assertTrue("Expected Room schema 1.json at ${v1File.absolutePath}", v1File.exists())
        assertTrue("Expected Room schema 2.json at ${v2File.absolutePath}", v2File.exists())
        assertTrue("Expected Room schema 3.json at ${v3File.absolutePath}", v3File.exists())

        val v1Json = v1File.readText()
        val v2Json = v2File.readText()
        val v3Json = v3File.readText()

        val v1Columns = extractColumnsByTable(v1Json)
        val v2Columns = extractColumnsByTable(v2Json)
        val v3Columns = extractColumnsByTable(v3Json)

        // Ensure ZERO columns were removed or renamed across v1 -> v2 -> v3
        for ((table, cols1) in v1Columns) {
            val cols2 = v2Columns[table].orEmpty()
            val cols3 = v3Columns[table].orEmpty()
            for (c in cols1) {
                assertTrue("Legacy v1 column $table.$c must be preserved in v2", c in cols2)
                assertTrue("Legacy v1 column $table.$c must be preserved in v3", c in cols3)
            }
        }
        for ((table, cols2) in v2Columns) {
            val cols3 = v3Columns[table].orEmpty()
            for (c in cols2) {
                assertTrue("Beta.5 v2 column $table.$c must be preserved in v3", c in cols3)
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

        // Verify ALL_MIGRATIONS registers both 1->2 and 2->3
        assertEquals(2, YuaDatabase.ALL_MIGRATIONS.size)
        assertEquals(1, YuaDatabase.ALL_MIGRATIONS[0].startVersion)
        assertEquals(2, YuaDatabase.ALL_MIGRATIONS[0].endVersion)
        assertEquals(2, YuaDatabase.ALL_MIGRATIONS[1].startVersion)
        assertEquals(3, YuaDatabase.ALL_MIGRATIONS[1].endVersion)

        // Execute REAL SQLite3 migration test:
        // Path A: Beta.1–Beta.4 (v1) -> v2 -> v3 with legacy history + legacy misclassified failed task
        // Path B: Beta.5 (v2) -> v3 with Beta.5 photo-note & slideshow rows
        val v1Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v1Json).map { it.groupValues[1] }.toList()
        val v2Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v2Json).map { it.groupValues[1] }.toList()
        assertEquals(2, v1Creates.size)
        assertEquals(2, v2Creates.size)

        val pyScript = """
            import sqlite3
            # Path A: v1 -> v2 -> v3
            conn1 = sqlite3.connect(':memory:')
            c1 = conn1.cursor()
            c1.execute(${pyQuote(v1Creates[0].replace("\${TABLE_NAME}", "download_tasks"))})
            c1.execute(${pyQuote(v1Creates[1].replace("\${TABLE_NAME}", "download_history"))})
            c1.execute("INSERT INTO download_history VALUES ('h1','DOUYIN','7371419627584326947','dy_play_default','https://v.douyin.com/x','https://www.douyin.com/video/7371419627584326947','4K Video','Author','https://c.jpg','v.mp4','content://m/1','Movies/YuaDL/v.mp4',5660126,6500,2160,3840,30.0,'HEVC','AAC',6588000,125500,6720000,'SDR','mp4','NO_WATERMARK',1,1700000000000)")
            for stmt in ${YuaDatabase.MIGRATION_1_2_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}:
                c1.execute(stmt)
            for stmt in ${YuaDatabase.MIGRATION_2_3_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}:
                c1.execute(stmt)
            r1 = c1.execute("SELECT id, title, mediaType, isLocallySynthesized, description, diagnosticReport FROM download_history WHERE id='h1'").fetchone()
            assert r1 == ('h1', '4K Video', 'VIDEO', 0, '', None), f'Unexpected v1->v3 row: {r1}'

            # Path B: v2 (Beta.5) -> v3 (Beta.6)
            conn2 = sqlite3.connect(':memory:')
            c2 = conn2.cursor()
            c2.execute(${pyQuote(v2Creates[0].replace("\${TABLE_NAME}", "download_tasks"))})
            c2.execute(${pyQuote(v2Creates[1].replace("\${TABLE_NAME}", "download_history"))})
            c2.execute("INSERT INTO download_history VALUES ('h5','DOUYIN','7725127792552019593','p1','https://v.douyin.com/VydVa8AHacg/','https://www.douyin.com/note/7725127792552019593','Photo 1','Author','https://c.jpg','p1.jpg','content://m/2','Pictures/YuaDL/p1.jpg',650000,NULL,3238,2160,NULL,'NA','NA',NULL,NULL,NULL,'UNKNOWN','jpeg','NO_WATERMARK',1,1750000000000,'IMAGE','image/jpeg',0)")
            for stmt in ${YuaDatabase.MIGRATION_2_3_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}:
                c2.execute(stmt)
            r2 = c2.execute("SELECT id, mediaType, width, height, description FROM download_history WHERE id='h5'").fetchone()
            assert r2 == ('h5', 'IMAGE', 3238, 2160, ''), f'Unexpected v2->v3 row: {r2}'
            # Verify backfill query works cleanly on migrated legacy row
            c2.execute("UPDATE download_history SET description = ? WHERE platform = ? AND itemId = ? AND (description = '' OR description IS NULL)", ('Full original caption #tag', 'DOUYIN', '7725127792552019593'))
            r3 = c2.execute("SELECT description FROM download_history WHERE id='h5'").fetchone()
            assert r3 == ('Full original caption #tag',), f'Backfill failed: {r3}'
            print('SQLITE_MIGRATION_1_2_3_OK')
        """.trimIndent()
        val proc = ProcessBuilder("python3", "-c", pyScript).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        assertEquals("Real SQLite v1->v2->v3 migration failed: $out", 0, code)
        assertTrue("Expected SQLITE_MIGRATION_1_2_3_OK, got: $out", out.contains("SQLITE_MIGRATION_1_2_3_OK"))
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
