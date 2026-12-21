package com.literate.novel.data

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Contract test between the client payload (SupabaseSync) and the
 * reconciliation migration (21 Dec 2026 review). The schema and the
 * client drifted once already — item_id, uppercase bookshelf enum
 * names, *_settings_json, avatar_url/banner_url and the profile-media
 * bucket were all missing server-side — so the migration that fixes
 * them is pinned here.
 */
class MigrationContractTest {

    private fun migrationSql(
        name: String =
            "20261221000000_reconcile_client_schema.sql"
    ): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(
                dir,
                "supabase/migrations/$name"
            )
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        fail("migration $name not found above ${System.getProperty("user.dir")}")
        return ""
    }

    @Test
    fun `migration covers every client payload field`() {
        val sql = migrationSql()
        // collections / reading_progress keyed by item_id (on_conflict target)
        assertTrue(sql.contains("add column if not exists item_id"))
        assertTrue(sql.contains("collections_user_item_key"))
        assertTrue(sql.contains("reading_progress_user_item_key"))
        assertTrue(sql.contains("(user_id, item_type, item_id)"))
        // BookshelfType enum names, uppercase
        for (shelf in listOf("WANT_TO_READ", "CURRENTLY_READING", "READ", "DNF")) {
            assertTrue("bookshelf $shelf", sql.contains("'$shelf'"))
        }
        // user_settings *_json columns
        for (col in listOf(
            "app_settings_json", "notification_settings_json", "privacy_settings_json"
        )) {
            assertTrue(col, sql.contains("add column if not exists $col"))
        }
        // profiles media + numeric colors/uid
        assertTrue(sql.contains("add column if not exists avatar_url"))
        assertTrue(sql.contains("add column if not exists banner_url"))
        assertTrue(sql.contains("alter column avatar_color type bigint"))
        assertTrue(sql.contains("alter column banner_color type bigint"))
    }

    @Test
    fun `migration creates profile-media bucket with per-user folder policies`() {
        val sql = migrationSql()
        assertTrue(sql.contains("'profile-media'"))
        assertTrue(sql.contains("storage.foldername(name)"))
        assertTrue(sql.contains("auth.uid()"))
    }

    @Test
    fun `verify_username_login has dummy bcrypt and no victim lockout`() {
        val sql = migrationSql()
        // Timing oracle closed: dummy hash compared when no real hash.
        assertTrue(sql.contains("c_dummy_hash"))
        assertTrue(sql.contains("coalesce(nullif(v_hash, ''), c_dummy_hash)"))
        // Throttle keyed by (username, ip), delay-only.
        assertTrue(sql.contains("username_login_throttle"))
        assertTrue(sql.contains("primary key (username, ip)"))
        assertTrue(sql.contains("pg_sleep"))
        // Old per-username hard lockout must not come back.
        assertTrue(!sql.contains("v_attempts > 10"))
        // Format validation before bcrypt.
        assertTrue(sql.contains("octet_length(p_password) > 512"))
    }

    @Test
    fun `backfill preserves edit order for dedupe`() {
        val sql = migrationSql()
        for (table in listOf("collections", "reading_progress")) {
            val disable = sql.indexOf(
                "alter table public.$table disable trigger ${table}_set_updated_at"
            )
            val backfill = sql.indexOf("update public.$table\n  set item_id")
            val dedupe = sql.indexOf("delete from public.$table")
            val enable = sql.indexOf(
                "alter table public.$table enable trigger ${table}_set_updated_at"
            )
            assertTrue("$table disable before backfill", disable in 0 until backfill)
            assertTrue("$table dedupe after backfill", backfill < dedupe)
            assertTrue("$table enable after dedupe", dedupe < enable)
        }
    }

    @Test
    fun `migration is idempotent by construction`() {
        val sql = migrationSql()
        // Re-runnable guards on the destructive/creating statements.
        assertTrue(sql.contains("create unique index if not exists"))
        assertTrue(sql.contains("drop policy if exists"))
        assertTrue(sql.contains("on conflict (id) do update"))
        assertTrue(sql.contains("create table if not exists public.username_login_throttle"))
    }

    @Test
    fun `validate caps migration cleans validates and caps rows`() {
        val sql = migrationSql(
            "20261221030000_validate_caps_row_limits.sql"
        )
        // Legacy oversized rows cleaned, then constraints validated.
        assertTrue(sql.contains("validate constraint"))
        assertTrue(sql.contains("profiles_avatar_url_size"))
        assertTrue(sql.contains("catalog_cache_payload_size"))
        assertTrue(sql.contains("delete from public.catalog_cache"))
        // Per-user row caps matching the client pull MAX_ROWS,
        // with re-upsert of an existing row allowed at the cap.
        assertTrue(sql.contains("collections_row_cap"))
        assertTrue(sql.contains("reading_progress_row_cap"))
        assertTrue(sql.contains("limit 50000"))
        assertTrue(sql.contains("pg_advisory_xact_lock"))
        assertTrue(sql.contains("catalog_cache_prune_expired"))
    }
}
