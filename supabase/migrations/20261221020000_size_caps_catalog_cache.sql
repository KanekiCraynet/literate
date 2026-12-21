-- Size caps + catalog_cache lockdown (review 21 Dec 2026, Rendah/utang).
--
-- Findings: no size cap on any text/jsonb column (a client could store
-- megabytes per row in profiles/collections/user_settings and every
-- pull would drag it back), and catalog_cache was publicly readable
-- forever, expired rows included, while no client reads it at all.
--
-- Caps are sized from what the client actually sends, with headroom:
--   * avatar_url/banner_url keep room for the inline data-URL fallback
--     (compressed 720px JPEG, base64) used when the storage upload
--     fails; 1 MiB of text is several times that payload.
--   * settings/music jsonb are small key-value objects; 32/16 KiB is
--     orders of magnitude above the real payloads.
--   * catalog payloads are upstream list responses; 2 MiB bounds a
--     runaway writer without rejecting a real catalog page.
--
-- Constraints are added NOT VALID: they bind every new insert/update
-- immediately, but applying this migration cannot fail on a legacy
-- oversized row. Validate later, after checking for violations:
--   alter table public.<t> validate constraint <name>;
-- Idempotent: safe to re-run.

-- ---------------------------------------------------------------------------
-- profiles
-- ---------------------------------------------------------------------------

alter table public.profiles
  drop constraint if exists profiles_display_name_size,
  drop constraint if exists profiles_name_size,
  drop constraint if exists profiles_email_size,
  drop constraint if exists profiles_avatar_path_size,
  drop constraint if exists profiles_banner_path_size,
  drop constraint if exists profiles_avatar_url_size,
  drop constraint if exists profiles_banner_url_size,
  drop constraint if exists profiles_favorite_genres_size,
  drop constraint if exists profiles_profile_music_size;

alter table public.profiles
  add constraint profiles_display_name_size
    check (display_name is null or char_length(display_name) <= 200) not valid,
  add constraint profiles_name_size
    check (name is null or char_length(name) <= 200) not valid,
  add constraint profiles_email_size
    check (email is null or char_length(email) <= 320) not valid,
  add constraint profiles_avatar_path_size
    check (avatar_path is null or char_length(avatar_path) <= 1024) not valid,
  add constraint profiles_banner_path_size
    check (banner_path is null or char_length(banner_path) <= 1024) not valid,
  add constraint profiles_avatar_url_size
    check (avatar_url is null or char_length(avatar_url) <= 1048576) not valid,
  add constraint profiles_banner_url_size
    check (banner_url is null or char_length(banner_url) <= 1048576) not valid,
  add constraint profiles_favorite_genres_size
    check (pg_column_size(favorite_genres) <= 8192) not valid,
  add constraint profiles_profile_music_size
    check (profile_music_json is null
           or pg_column_size(profile_music_json) <= 16384) not valid;

-- ---------------------------------------------------------------------------
-- collections / reading_progress
-- ---------------------------------------------------------------------------

alter table public.collections
  drop constraint if exists collections_source_size,
  drop constraint if exists collections_external_id_size,
  drop constraint if exists collections_item_id_size,
  drop constraint if exists collections_title_size,
  drop constraint if exists collections_cover_url_size;

alter table public.collections
  add constraint collections_source_size
    check (source is null or char_length(source) <= 512) not valid,
  add constraint collections_external_id_size
    check (external_id is null or char_length(external_id) <= 512) not valid,
  add constraint collections_item_id_size
    check (char_length(item_id) <= 512) not valid,
  add constraint collections_title_size
    check (char_length(title) <= 1000) not valid,
  add constraint collections_cover_url_size
    check (cover_url is null or char_length(cover_url) <= 4096) not valid;

alter table public.reading_progress
  drop constraint if exists reading_progress_source_size,
  drop constraint if exists reading_progress_external_id_size,
  drop constraint if exists reading_progress_item_id_size,
  drop constraint if exists reading_progress_chapter_cap;

alter table public.reading_progress
  add constraint reading_progress_source_size
    check (source is null or char_length(source) <= 512) not valid,
  add constraint reading_progress_external_id_size
    check (external_id is null or char_length(external_id) <= 512) not valid,
  add constraint reading_progress_item_id_size
    check (char_length(item_id) <= 512) not valid,
  add constraint reading_progress_chapter_cap
    check (current_chapter <= 1000000
           and (total_chapters is null or total_chapters <= 1000000)) not valid;

-- ---------------------------------------------------------------------------
-- user_settings: legacy and *_json columns alike
-- ---------------------------------------------------------------------------

alter table public.user_settings
  drop constraint if exists user_settings_app_settings_size,
  drop constraint if exists user_settings_notification_settings_size,
  drop constraint if exists user_settings_privacy_settings_size,
  drop constraint if exists user_settings_app_settings_json_size,
  drop constraint if exists user_settings_notification_settings_json_size,
  drop constraint if exists user_settings_privacy_settings_json_size;

alter table public.user_settings
  add constraint user_settings_app_settings_size
    check (pg_column_size(app_settings) <= 32768) not valid,
  add constraint user_settings_notification_settings_size
    check (pg_column_size(notification_settings) <= 32768) not valid,
  add constraint user_settings_privacy_settings_size
    check (pg_column_size(privacy_settings) <= 32768) not valid,
  add constraint user_settings_app_settings_json_size
    check (pg_column_size(app_settings_json) <= 32768) not valid,
  add constraint user_settings_notification_settings_json_size
    check (pg_column_size(notification_settings_json) <= 32768) not valid,
  add constraint user_settings_privacy_settings_json_size
    check (pg_column_size(privacy_settings_json) <= 32768) not valid;

-- ---------------------------------------------------------------------------
-- catalog_cache: caps, and no public read until a client reader exists.
-- The writer is a server-side job (service_role bypasses RLS). When a
-- client reader ships, grant select back with a fresh-rows-only policy
-- (expires_at > now()) in the same migration that adds the reader.
-- ---------------------------------------------------------------------------

alter table public.catalog_cache
  drop constraint if exists catalog_cache_source_size,
  drop constraint if exists catalog_cache_cache_key_size,
  drop constraint if exists catalog_cache_payload_size;

alter table public.catalog_cache
  add constraint catalog_cache_source_size
    check (char_length(source) <= 512) not valid,
  add constraint catalog_cache_cache_key_size
    check (char_length(cache_key) <= 512) not valid,
  add constraint catalog_cache_payload_size
    check (pg_column_size(payload) <= 2097152) not valid;

drop policy if exists catalog_cache_select_public on public.catalog_cache;
revoke all on public.catalog_cache from public, anon, authenticated;
-- RLS stays enabled with no policies: anon/authenticated get nothing,
-- service_role (the writer) bypasses RLS as before.

-- ---------------------------------------------------------------------------
-- username_login_throttle: keys are already bounded by the RPC, bound
-- the table too so nothing else can grow it.
-- ---------------------------------------------------------------------------

alter table public.username_login_throttle
  drop constraint if exists username_login_throttle_username_size,
  drop constraint if exists username_login_throttle_ip_size;

alter table public.username_login_throttle
  add constraint username_login_throttle_username_size
    check (char_length(username) <= 64) not valid,
  add constraint username_login_throttle_ip_size
    check (char_length(ip) <= 64) not valid;

-- ---------------------------------------------------------------------------
-- Signup provisioning must not fail on the new display_name cap: the
-- client validates the name length, but OAuth metadata or another
-- client can still send a longer full_name. Truncate server-side
-- instead of failing the whole signup inside the trigger.
-- (Same function as the reconcile migration, only the insert changes.)
-- ---------------------------------------------------------------------------

create or replace function public.handle_new_user()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  wanted text := lower(ltrim(coalesce(new.raw_user_meta_data ->> 'username', ''), '@'));
  placeholder text := 'user_' || left(replace(new.id::text, '-', ''), 12);
  candidate text;
  attempt int;
begin
  if wanted !~ '^[a-z0-9_]{3,30}$'
     or exists (select 1 from public.profiles
                where lower(ltrim(username, '@')) = wanted) then
    candidate := placeholder;
  else
    candidate := '@' || wanted;
  end if;

  for attempt in 1..3 loop
    begin
      insert into public.profiles (user_id, username, display_name)
      values (new.id, candidate,
              left(new.raw_user_meta_data ->> 'full_name', 200))
      on conflict (user_id) do nothing;
      exit;
    exception when unique_violation then
      candidate := placeholder || '_' || attempt;
    end;
  end loop;

  if not exists (select 1 from public.profiles where user_id = new.id) then
    raise exception 'could not provision profile for new user';
  end if;

  insert into public.user_settings (user_id)
  values (new.id)
  on conflict (user_id) do nothing;

  return new;
end;
$$;

revoke execute on function public.handle_new_user()
  from public, anon, authenticated;
