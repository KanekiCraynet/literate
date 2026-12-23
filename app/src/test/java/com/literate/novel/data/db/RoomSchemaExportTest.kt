package com.literate.novel.data.db

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Pins the exported Room schemas under app/schemas. Both databases
 * declared exportSchema = true for a while with no schemaLocation,
 * so nothing was ever written and migrations could not be tested
 * from the repo. The identity hashes below are the gate: changing
 * an entity regenerates the JSON during the build, so a schema
 * change that is not committed (and reviewed) fails here instead
 * of silently drifting. Update the hash only together with the
 * committed schema JSON and a migration.
 */
@RunWith(RobolectricTestRunner::class)
class RoomSchemaExportTest {

    private fun schemaFile(dbClassName: String, version: Int): File {
        val relative = "schemas/$dbClassName/$version.json"
        // Gradle unit tests run with the module dir as working dir;
        // the app/ fallback covers running from the repo root.
        return listOf(File(relative), File("app/$relative"))
            .firstOrNull { it.isFile }
            ?: error("exported Room schema not found: $relative")
    }

    private fun schema(dbClassName: String, version: Int): JSONObject =
        JSONObject(schemaFile(dbClassName, version).readText())
            .getJSONObject("database")

    private fun tableNames(db: JSONObject): Set<String> {
        val entities = db.getJSONArray("entities")
        return (0 until entities.length())
            .map { entities.getJSONObject(it).getString("tableName") }
            .toSet()
    }

    private fun createSql(db: JSONObject, table: String): String {
        val entities = db.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            if (entity.getString("tableName") == table) {
                return entity.getString("createSql")
                    .replace("\${TABLE_NAME}", table)
            }
        }
        error("table $table not in exported schema")
    }

    /**
     * Highest exported version on disk. A version bump makes KSP
     * write a new JSON during the build; without this check the pin
     * tests below would keep reading the old files and pass while
     * the new schema stays uncommitted.
     */
    private fun highestExportedVersion(dbClassName: String): Int {
        val dir = listOf(File("schemas/$dbClassName"), File("app/schemas/$dbClassName"))
            .firstOrNull { it.isDirectory }
            ?: error("exported Room schema dir not found: $dbClassName")
        return dir.listFiles { f -> f.extension == "json" }
            ?.mapNotNull { it.nameWithoutExtension.toIntOrNull() }
            ?.maxOrNull()
            ?: error("no exported schemas in $dir")
    }

    @Test
    fun `literate database schema v2 is exported and pinned`() {
        val db = schema("com.literate.novel.data.db.LiterateDatabase", 2)
        assertEquals(2, db.getInt("version"))
        assertEquals("6e5da41e273a3980c13b783bf22b2802", db.getString("identityHash"))
        assertEquals(setOf("reading_progress", "bookshelves"), tableNames(db))
        assertEquals(
            "newer schema exported but not pinned/committed",
            2,
            highestExportedVersion("com.literate.novel.data.db.LiterateDatabase")
        )
    }

    @Test
    fun `literate database schema v1 is exported and pinned`() {
        // v1 was never exported when it shipped (review 23 Dec
        // 2026: schema v1 absent), so the migration test below had
        // to hardcode its starting point. This file was regenerated
        // by KSP from the exact v1 entity set (reading_progress
        // only); the hash is Room's own identity hash for it.
        val db = schema("com.literate.novel.data.db.LiterateDatabase", 1)
        assertEquals(1, db.getInt("version"))
        assertEquals("ebab37f36ab506a28cd1941889a53dec", db.getString("identityHash"))
        assertEquals(setOf("reading_progress"), tableNames(db))
    }

    @Test
    fun `catalog cache database schema v1 is exported and pinned`() {
        val db = schema("com.literate.novel.data.db.CatalogCacheDatabase", 1)
        assertEquals(1, db.getInt("version"))
        assertEquals("2e7847a031fd23e6df64f33653efc65e", db.getString("identityHash"))
        assertEquals(setOf("catalog_cache"), tableNames(db))
        assertEquals(
            "newer schema exported but not pinned/committed",
            1,
            highestExportedVersion("com.literate.novel.data.db.CatalogCacheDatabase")
        )
    }

    @Test
    fun `migration 1 to 2 creates bookshelves exactly as exported schema`() {
        val exported = schema("com.literate.novel.data.db.LiterateDatabase", 2)
        val exportedV1 = schema("com.literate.novel.data.db.LiterateDatabase", 1)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase("migration-test.db")
        // A v1 database built from the exported v1 schema, so the
        // starting point is the real v1 DDL and cannot drift with
        // the target schema (building it from the v2 export would
        // pre-create any column a future migration must add).
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name("migration-test.db")
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(createSql(exportedV1, "reading_progress"))
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )
        val db = helper.writableDatabase
        db.execSQL(
            "INSERT INTO reading_progress VALUES ('n1', 'novel', 3, 10, 'Chapter 3/10', 42)"
        )

        LiterateDatabase.MIGRATION_1_2.migrate(db)

        // The migrated table must match the exported v2 schema,
        // not just exist: Room validates this on open and would
        // crash-loop a real install on any drift.
        db.query(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'bookshelves'"
        ).use { cursor ->
            assertTrue("bookshelves table missing after migration", cursor.moveToFirst())
            val normalize = { sql: String ->
                sql.replace("IF NOT EXISTS ", "").replace(Regex("\\s+"), " ").trim()
            }
            assertEquals(
                normalize(createSql(exported, "bookshelves")),
                normalize(cursor.getString(0))
            )
        }
        db.query("SELECT currentChapter FROM reading_progress WHERE itemId = 'n1'")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(3, cursor.getInt(0))
            }
        db.execSQL("INSERT INTO bookshelves VALUES ('n1', 'novel', 'READ', 7)")
        helper.close()
        context.deleteDatabase("migration-test.db")
    }
}
