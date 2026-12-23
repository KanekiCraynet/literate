# Backend

Literate's own backend (December 2026): Supabase Postgres with
SQL migrations in this repo, RLS on every table from the first
migration, and GitHub Actions workflows for migrate/backup
behind a reviewer environment. The client syncs against it
(`SupabaseSync`: auth, collections, progress, profile media);
migrations have since added the catalog cache, username
login RPC, age-gate/birth-date lock and size caps — see
`supabase/migrations/` for the current schema, which is the
source of truth over this summary.

## Decisions

1. **Identity and ownership.** Every user row carries
   `user_id uuid references auth.users(id) on delete cascade`. RLS is
   owner-only, `(select auth.uid()) = user_id`. The anon key ships in the
   APK, so RLS + grants are the only fence; `anon` gets no grants on user
   tables at all. Username login is resolved server-side by RPC
   (`20261219010000_username_rpc.sql`,
   `20261219020000_username_login.sql`) without exposing email
   to the client.
2. **Stable catalog keys and sync.** Collections and progress point at
   `(source, external_id, item_type)` (e.g. `sanka` + the API id/slug +
   `novel`/`comic` — the same slug can exist as both), never at titles.
   `updated_at` is server-filled by trigger. Conflict rule:
   last-write-wins per row on server `updated_at`; clients send the
   `updated_at` they last saw so the server can detect stale writes.
   Deletes are hard deletes in tahap 0; tombstones (`deleted_at`) are
   added only if multi-device sync proves it needs them.
3. **Account deletion.** Deleting the `auth.users` row cascades to
   profiles, collections, reading_progress, and user_settings in one
   transaction. Storage media (avatar/banner) does not cascade and is
   deleted explicitly first by the server-side deletion function, which
   runs with `service_role` — never from the client. Deletion must be
   reachable in-app and on the web (Play requirement) before launch.
   Nothing is silently anonymized in tahap 0.

## Schema (first migration)

| Table | Purpose |
|---|---|
| `profiles` | One row per user; unique case-insensitive username; avatar/banner are storage paths, never public URLs or base64 |
| `collections` | Bookshelves; unique `(user_id, source, external_id, item_type)`; shelf values mirror the app's `BookshelfType` |
| `reading_progress` | Chapter (numeric, fractional chapters exist), scroll position, `last_read_at`; unique `(user_id, source, external_id, item_type)` |
| `user_settings` | App/notification/privacy JSONB; local-only values (custom font path) must not sync |

Signup provisioning is a trigger on `auth.users` creating the profile and
settings rows. Reviews/comments are undecided and intentionally absent;
if they become cloud data they need moderation, anti-spam, and a
cascade-vs-anonymize decision first. Catalog cache tables arrive with
the Sanka integration (tahap 1): TTL, backoff, dedup, and response
validation, treating the API as untrusted input.

## Expand-contract migrations

Schema changes follow expand-contract so old app versions keep working:

1. **Expand** — add new columns/tables/policies; never rename or drop in
   the same migration that introduces the replacement.
2. **Migrate** — ship app code reading/writing both shapes; backfill.
3. **Contract** — drop the old shape in a later migration, only after
   the old app version is out of circulation.

Migrations are append-only files in `supabase/migrations/`, applied in
filename order by the migrate workflow, which records applied files in
`public.schema_migrations`. A migration that has run anywhere is never
edited; fix forward with a new file.

## Workflows and secrets

- `db.yml` — CI proof on plain Postgres: auth stub, all migrations, then
  `supabase/tests/rls_test.sql` (two users + anon, OWASP API1 BOLA).
  Runs on PRs touching `supabase/**`.
- `db-migrate.yml` — manual dispatch only, `database` environment with
  required reviewer. Secret: `SUPABASE_DB_URL` (session pooler, port
  5432; the transaction pooler breaks advisory locks). Never automatic
  on push to main.
- `db-backup.yml` — scheduled + dispatch, separate `database-backup`
  environment with no required reviewer (a scheduled job behind the
  migrate reviewer gate would wait for a human instead of running).
  `pg_dump`
  encrypted to `BACKUP_GPG_PUBLIC_KEY`, uploaded as an artifact (90-day
  retention; artifacts are not a permanent archive). Free-tier Supabase
  has no automatic backups and pauses after a week idle, so this backup
  plus a tested restore are obligations, not extras.

Database secrets live only in the `database` / `database-backup`
environments, never repo-level. The `public.schema_migrations` ledger
has RLS enabled and all grants revoked from `public`/`anon`/
`authenticated`, so the anon key cannot read or forge it. `service_role` never ships in the APK.

## Not yet

In-app/web account deletion UI and the move to Supabase Pro
before real users depend on it. (Catalog cache, username login,
age gate and Credential Manager sign-in have since landed; see
the migrations and `SupabaseSync`.)
