package com.hmy0901.yuadl.core.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DatabaseMigrationTest {

    @Test
    fun migration1To2CoversAllAddedColumnsNonDestructively() {
        val schemaDir = File("schemas/com.hmy0901.yuadl.core.database.YuaDatabase")
        val v1File = File(schemaDir, "1.json")
        val v2File = File(schemaDir, "2.json")
        assertTrue("Expected Room schema 1.json at ${v1File.absolutePath}", v1File.exists())
        assertTrue("Expected Room schema 2.json at ${v2File.absolutePath}", v2File.exists())

        val v1Json = v1File.readText()
        val v2Json = v2File.readText()

        val v1Columns = extractColumnsByTable(v1Json)
        val v2Columns = extractColumnsByTable(v2Json)

        // Ensure ZERO columns were removed or renamed (strictly non-destructive upgrade!)
        for ((table, cols1) in v1Columns) {
            val cols2 = v2Columns[table].orEmpty()
            for (c in cols1) {
                assertTrue("Legacy v1 column $table.$c must be preserved in v2", c in cols2)
            }
        }

        // Ensure EVERY new column added in v2 is explicitly present in MIGRATION_1_2_STATEMENTS
        val statementsJoined = YuaDatabase.MIGRATION_1_2_STATEMENTS.joinToString("\n")
        for ((table, cols2) in v2Columns) {
            val cols1 = v1Columns[table].orEmpty()
            val added = cols2 - cols1
            for (col in added) {
                assertTrue(
                    "Missing ALTER TABLE statement for $table.$col in MIGRATION_1_2_STATEMENTS",
                    statementsJoined.contains("ALTER TABLE $table ADD COLUMN $col ")
                )
            }
        }

        // Verify ALL_MIGRATIONS registers MIGRATION_1_2 (1 -> 2)
        assertEquals(1, YuaDatabase.ALL_MIGRATIONS.size)
        assertEquals(1, YuaDatabase.ALL_MIGRATIONS[0].startVersion)
        assertEquals(2, YuaDatabase.ALL_MIGRATIONS[0].endVersion)

        // If host has python3 sqlite3, execute real SQLite v1 DDL -> insert legacy Beta.4 rows -> run MIGRATION_1_2 -> assert zero data loss!
        val v1Creates = Regex(""""createSql":\s*"(CREATE TABLE[^"]+)"""").findAll(v1Json).map { it.groupValues[1] }.toList()
        assertEquals(2, v1Creates.size)
        val tasksCreate = v1Creates[0].replace("\${TABLE_NAME}", "download_tasks")
        val historyCreate = v1Creates[1].replace("\${TABLE_NAME}", "download_history")

        val pyScript = """
            import sqlite3
            conn = sqlite3.connect(':memory:')
            c = conn.cursor()
            c.execute(${pyQuote(tasksCreate)})
            c.execute(${pyQuote(historyCreate)})
            c.execute("INSERT INTO download_history VALUES ('h1','DOUYIN','7371419627584326947','dy_play_default','https://v.douyin.com/x','https://www.douyin.com/video/7371419627584326947','4K Video','Author','https://c.jpg','v.mp4','content://m/1','Movies/YuaDL/v.mp4',5660126,6500,2160,3840,30.0,'HEVC','AAC',6588000,125500,6720000,'SDR','mp4','NO_WATERMARK',1,1700000000000)")
            for stmt in ${YuaDatabase.MIGRATION_1_2_STATEMENTS.joinToString(prefix = "[", postfix = "]") { pyQuote(it) }}:
                c.execute(stmt)
            row = c.execute("SELECT id, title, mediaType, mimeType, isLocallySynthesized FROM download_history WHERE id='h1'").fetchone()
            assert row == ('h1', '4K Video', 'VIDEO', None, 0), f'Unexpected migrated row: {row}'
            print('SQLITE_MIGRATION_1_2_OK')
        """.trimIndent()
        val proc = ProcessBuilder("python3", "-c", pyScript).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        assertEquals("Real SQLite v1->v2 migration failed: $out", 0, code)
        assertTrue("Expected SQLITE_MIGRATION_1_2_OK, got: $out", out.contains("SQLITE_MIGRATION_1_2_OK"))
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
