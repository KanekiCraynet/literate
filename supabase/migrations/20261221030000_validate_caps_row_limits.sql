-- Validate the size caps + bound server row counts
-- (21 Dec 2026 re-check, Rendah/utang).
--
-- The size-cap migration added its constraints NOT VALID, so a
-- legacy oversized row was still stored and still pulled to
-- every client, and nothing bounded how many collections /
-- reading_progress rows one account could create server-side
-- (the client pull cap only fails the pull after the fact).
--
-- This migration:
--   1. Cleans rows that violate the caps. Only values the client
--      itself never sends are touched: display text is truncated
--      to the cap, oversized URLs/settings/media fall back to
--      null/empty, rows whose identity fields exceed the cap are
--      deleted (the client cannot key them), expired/oversized
--      catalog_cache rows are deleted (disposable cache).
--   2. VALIDATEs every size-cap constraint, so the caps bind
--      existing rows too, not only new writes.
--   3. Caps collections and reading_progress at 10,000 rows per
--      user (the client pull MAX_ROWS), enforced on insert of a
--      genuinely new row; re-upserting an existing row at the
--      cap still works, so sync never breaks at the limit.
--   4. catalog_cache deletes its expired rows on insert, so the
--      table cannot grow without bound between writer runs.
--
-- Idempotent: safe to re-run.

-- ---------------------------------------------------------------------------
-- 1. Cleanup of cap-violating legacy rows
-- ---------------------------------------------------------------------------

update public.profiles set
  display_name = left(display_name, 200),
  name = left(name, 200)
where char_length(display_name) > 200
   or char_length(name) > 200;

update public.profiles set email = null
where char_length(email) > 320;

update public.profiles set avatar_path = null
where char_length(avatar_path) > 1024;
update public.profiles set banner_path = null
where char_length(banner_path) > 1024;
-- Inline data-URL fallback is a compressed 320/720px JPEG, far
-- under 1 MiB; anything larger is not a client-written avatar.
update public.profiles set avatar_url = null
where char_length(avatar_url) > 1048576;
update public.profiles set banner_url = null
where char_length(banner_url) > 1048576;
update public.profiles set favorite_genres = '{}'
where pg_column_size(favorite_genres) > 8192;
update public.profiles set profile_music_json = null
where pg_column_size(profile_music_json) > 16384;

delete from public.collections
where char_length(source) > 512
   or char_length(external_id) > 512
   or char_length(item_id) > 512;
update public.collections set title = left(title, 1000)
where char_length(title) > 1000;
update public.collections set cover_url = null
where char_length(cover_url) > 4096;

delete from public.reading_progress
where char_length(source) > 512
   or char_length(external_id) > 512
   or char_length(item_id) > 512;
update public.reading_progress set
  current_chapter = least(current_chapter, 1000000),
  total_chapters = least(total_chapters, 1000000)
where current_chapter > 1000000
   or total_chapters > 1000000;

update public.user_settings set app_settings = '{}'
where pg_column_size(app_settings) > 32768;
update public.user_settings set notification_settings = '{}'
where pg_column_size(notification_settings) > 32768;
update public.user_settings set privacy_settings = '{}'
where pg_column_size(privacy_settings) > 32768;
update public.user_settings set app_settings_json = '{}'
where pg_column_size(app_settings_json) > 32768;
update public.user_settings set notification_settings_json = '{}'
where pg_column_size(notification_settings_json) > 32768;
update public.user_settings set privacy_settings_json = '{}'
where pg_column_size(privacy_settings_json) > 32768;

delete from public.catalog_cache
where expires_at <= now()
   or char_length(source) > 512
   or char_length(cache_key) > 512
   or pg_column_size(payload) > 2097152;

delete from public.username_login_throttle
where char_length(username) > 64
   or char_length(ip) > 64;

-- ---------------------------------------------------------------------------
-- 2. Validate every size-cap constraint
-- ---------------------------------------------------------------------------

do $$
declare
  target record;
begin
  for target in
    select * from (values
      ('profiles', 'profiles_display_name_size'),
      ('profiles', 'profiles_name_size'),
      ('profiles', 'profiles_email_size'),
      ('profiles', 'profiles_avatar_path_size'),
      ('profiles', 'profiles_banner_path_size'),
      ('profiles', 'profiles_avatar_url_size'),
      ('profiles', 'profiles_banner_url_size'),
      ('profiles', 'profiles_favorite_genres_size'),
      ('profiles', 'profiles_profile_music_size'),
      ('collections', 'collections_source_size'),
      ('collections', 'collections_external_id_size'),
      ('collections', 'collections_item_id_size'),
      ('collections', 'collections_title_size'),
      ('collections', 'collections_cover_url_size'),
      ('reading_progress', 'reading_progress_source_size'),
      ('reading_progress', 'reading_progress_external_id_size'),
      ('reading_progress', 'reading_progress_item_id_size'),
      ('reading_progress', 'reading_progress_chapter_cap'),
      ('user_settings', 'user_settings_app_settings_size'),
      ('user_settings', 'user_settings_notification_settings_size'),
      ('user_settings', 'user_settings_privacy_settings_size'),
      ('user_settings', 'user_settings_app_settings_json_size'),
      ('user_settings', 'user_settings_notification_settings_json_size'),
      ('user_settings', 'user_settings_privacy_settings_json_size'),
      ('catalog_cache', 'catalog_cache_source_size'),
      ('catalog_cache', 'catalog_cache_cache_key_size'),
      ('catalog_cache', 'catalog_cache_payload_size'),
      ('username_login_throttle', 'username_login_throttle_username_size'),
      ('username_login_throttle', 'username_login_throttle_ip_size')
    ) as t(table_name, constraint_name)
  loop
    if exists (
      select 1 from pg_constraint
      where conname = target.constraint_name
        and conrelid = ('public.' || target.table_name)::regclass
        and not convalidated
    ) then
      execute format(
        'alter table public.%I validate constraint %I',
        target.table_name, target.constraint_name
      );
    end if;
  end loop;
end;
$$;

-- ---------------------------------------------------------------------------
-- 3. Per-user row caps (10,000 = client pull MAX_ROWS)
-- ---------------------------------------------------------------------------

create or replace function public.enforce_user_row_cap()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  existing_count bigint;
begin
  -- Re-upsert of an existing row is not growth: sync at the cap
  -- must keep working.
  if tg_table_name = 'collections' then
    if exists (
      select 1 from public.collections
      where user_id = new.user_id
        and item_type = new.item_type
        and item_id = new.item_id
    ) then
      return new;
    end if;
    select count(*) into existing_count from (
      select 1 from public.collections
      where user_id = new.user_id
      limit 10000
    ) capped;
  else
    if exists (
      select 1 from public.reading_progress
      where user_id = new.user_id
        and item_type = new.item_type
        and item_id = new.item_id
    ) then
      return new;
    end if;
    select count(*) into existing_count from (
      select 1 from public.reading_progress
      where user_id = new.user_id
      limit 10000
    ) capped;
  end if;
  if existing_count >= 10000 then
    raise exception 'row cap exceeded for % (max 10000 per user)',
      tg_table_name
      using errcode = 'check_violation';
  end if;
  return new;
end;
$$;

revoke execute on function public.enforce_user_row_cap()
  from public, anon, authenticated;

drop trigger if exists collections_row_cap on public.collections;
create trigger collections_row_cap
  before insert on public.collections
  for each row execute function public.enforce_user_row_cap();

drop trigger if exists reading_progress_row_cap
  on public.reading_progress;
create trigger reading_progress_row_cap
  before insert on public.reading_progress
  for each row execute function public.enforce_user_row_cap();

-- ---------------------------------------------------------------------------
-- 4. catalog_cache: expired rows die on the next writer insert
-- ---------------------------------------------------------------------------

create or replace function public.prune_expired_catalog_cache()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
begin
  delete from public.catalog_cache where expires_at <= now();
  return new;
end;
$$;

revoke execute on function public.prune_expired_catalog_cache()
  from public, anon, authenticated;

drop trigger if exists catalog_cache_prune_expired
  on public.catalog_cache;
create trigger catalog_cache_prune_expired
  before insert on public.catalog_cache
  for each row execute function public.prune_expired_catalog_cache();
