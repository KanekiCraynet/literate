#!/usr/bin/env bash
# Apply pending Supabase migrations with a checksum ledger.
#
# Usage: apply-migrations.sh [connection-string]
# Without an argument, psql uses the PG* environment (CI service).
#
# Ledger: public.schema_migrations(name, checksum, applied_at).
# - Pending migration: applied in one transaction together with its
#   ledger row, so a failure records nothing.
# - Already applied, checksum matches: skipped.
# - Already applied, checksum differs: hard failure. An applied
#   migration file was edited after the fact; that is drift, and
#   silently skipping it would hide a schema that no longer matches
#   the repository. Fix by adding a new migration, never by editing.
# - Already applied before checksums existed (checksum IS NULL):
#   the current file hash is recorded with a warning. This is
#   trust-on-first-use for rows that predate the ledger upgrade;
#   every later edit is caught.
# - Ledger row whose file is gone: hard failure (deleted migration).
set -euo pipefail

cd "$(dirname "$0")/.."
CONN="${1:-}"

psql_cmd() {
  if [ -n "$CONN" ]; then
    psql "$CONN" -v ON_ERROR_STOP=1 "$@"
  else
    psql -v ON_ERROR_STOP=1 "$@"
  fi
}

psql_cmd -q -c "
  create table if not exists public.schema_migrations (
    name text primary key,
    checksum text,
    applied_at timestamptz not null default now()
  );
  alter table public.schema_migrations
    add column if not exists checksum text;
  alter table public.schema_migrations enable row level security;
  revoke all on public.schema_migrations
    from public, anon, authenticated;"

# Deleted-file drift check before applying anything new.
recorded_names="$(psql_cmd -tA -c \
  "select name from public.schema_migrations order by name")"
while IFS= read -r recorded; do
  [ -n "$recorded" ] || continue
  if [ ! -f "supabase/migrations/$recorded" ]; then
    echo "::error::Ledger records $recorded but the file is gone." \
      "Restore the file; applied migrations are never deleted."
    exit 1
  fi
done <<EOF
$recorded_names
EOF

for f in supabase/migrations/*.sql; do
  name="$(basename "$f")"
  case "$name" in
    *[!A-Za-z0-9_.-]*)
      echo "::error::Unsafe migration filename: $name"
      exit 1
      ;;
  esac
  checksum="$(sha256sum "$f" | awk '{print $1}')"
  recorded="$(psql_cmd -tA -c \
    "select coalesce(checksum, '') from public.schema_migrations where name = '$name'")"
  applied="$(psql_cmd -tA -c \
    "select count(*) from public.schema_migrations where name = '$name'")"

  if [ "$applied" != "0" ]; then
    if [ -z "$recorded" ]; then
      echo "::warning::Backfilling checksum for $name" \
        "(applied before checksums existed; trust-on-first-use)."
      psql_cmd -q -c \
        "update public.schema_migrations set checksum = '$checksum' where name = '$name'"
    elif [ "$recorded" != "$checksum" ]; then
      echo "::error::Checksum mismatch for $name:" \
        "ledger=$recorded file=$checksum." \
        "An applied migration was edited; add a new migration instead."
      exit 1
    else
      echo "Skip $name (already applied, checksum ok)"
    fi
    continue
  fi

  echo "Applying $name"
  psql_cmd --single-transaction -f "$f" \
    -c "insert into public.schema_migrations (name, checksum) values ('$name', '$checksum')"
done

echo "Migrations up to date."
