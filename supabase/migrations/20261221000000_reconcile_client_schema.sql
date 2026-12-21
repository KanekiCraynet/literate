-- Reconcile the schema with the payload the app actually sends
-- (21 Dec 2026 review). The tahap-0 schema and the client drifted apart:
--
--   * collections / reading_progress: client keys rows by
--     (user_id, item_type, item_id) and never sends source/external_id,
--     which were NOT NULL, so every upsert failed. Client bookshelf
--     values are BookshelfType enum names (uppercase), the check only
--     allowed lowercase.
--   * user_settings: client writes app_settings_json /
--     notification_settings_json / privacy_settings_json; the table
--     only had the *_settings columns.
--   * profiles: client writes/reads avatar_url / banner_url (table had
--     avatar_path / banner_path) and sends avatar_color / banner_color
--     as JSON numbers (table had text), and reads a numeric uid.
--   * storage bucket profile-media never existed, so avatar/banner
--     uploads always fell back to inline data URLs.
--
-- Everything here is idempotent: safe to re-run against a database that
-- already has some or all of it. Old migrations are untouched; legacy
-- columns (source, external_id, avatar_path, banner_path, *_settings)
-- stay for compatibility but are no longer required.

-- ---------------------------------------------------------------------------
-- profiles: avatar_url / banner_url / uid, numeric colors
-- ---------------------------------------------------------------------------

alter table public.profiles
  add column if not exists avatar_url text,
  add column if not exists banner_url text,
  add column if not exists uid bigint;

-- Client sends avatar_color/banner_color as Long (ARGB) and reads them
-- with optLong; a text column rejects the JSON number. Convert in place,
-- keeping values that are already numeric strings.
do $$
begin
  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public' and table_name = 'profiles'
      and column_name = 'avatar_color' and data_type = 'text'
  ) then
    alter table public.profiles
      alter column avatar_color type bigint
      using (case when avatar_color ~ '^-?[0-9]{1,19}$'
                  then avatar_color::bigint else null end);
  end if;
  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public' and table_name = 'profiles'
      and column_name = 'banner_color' and data_type = 'text'
  ) then
    alter table public.profiles
      alter column banner_color type bigint
      using (case when banner_color ~ '^-?[0-9]{1,19}$'
                  then banner_color::bigint else null end);
  end if;
end;
$$;

-- ---------------------------------------------------------------------------
-- collections: item_id key, uppercase bookshelf enum names
-- ---------------------------------------------------------------------------

alter table public.collections
  add column if not exists item_id text;

-- Preserve original updated_at: set_updated_at would stamp every
-- backfilled row with now(), erasing edit order before the dedupe
-- below picks the survivor by (updated_at, id).
do $$
begin
  if exists (select 1 from pg_trigger
             where tgname = 'collections_set_updated_at'
               and tgrelid = 'public.collections'::regclass
               and not tgisinternal) then
    alter table public.collections disable trigger collections_set_updated_at;
  end if;
end $$;

update public.collections
  set item_id = external_id
  where item_id is null and external_id is not null;

-- Drop the lowercase check before rewriting values, otherwise the
-- UPDATE itself violates it on first run.
alter table public.collections
  drop constraint if exists collections_bookshelf_check;

update public.collections
  set bookshelf = upper(bookshelf)
  where bookshelf <> upper(bookshelf);

alter table public.collections
  add constraint collections_bookshelf_check
  check (bookshelf in ('WANT_TO_READ', 'CURRENTLY_READING', 'READ', 'DNF'));

-- Client never sends these; they must not block its upserts.
alter table public.collections
  alter column source drop not null,
  alter column external_id drop not null,
  alter column item_id set not null;

-- Client identity is (user_id, item_type, item_id) only: rows that
-- differed only by source collide under it. Keep the newest.
delete from public.collections c
using public.collections d
where c.user_id = d.user_id
  and c.item_type = d.item_type
  and c.item_id = d.item_id
  and (c.updated_at, c.id) < (d.updated_at, d.id);

do $$
begin
  if exists (select 1 from pg_trigger
             where tgname = 'collections_set_updated_at'
               and tgrelid = 'public.collections'::regclass
               and not tgisinternal) then
    alter table public.collections enable trigger collections_set_updated_at;
  end if;
end $$;

-- Required for the client's on_conflict=user_id,item_type,item_id upsert.
create unique index if not exists collections_user_item_key
  on public.collections (user_id, item_type, item_id);

-- ---------------------------------------------------------------------------
-- reading_progress: item_id key
-- ---------------------------------------------------------------------------

alter table public.reading_progress
  add column if not exists item_id text;

-- Preserve original updated_at: set_updated_at would stamp every
-- backfilled row with now(), erasing edit order before the dedupe
-- below picks the survivor by (updated_at, id).
do $$
begin
  if exists (select 1 from pg_trigger
             where tgname = 'reading_progress_set_updated_at'
               and tgrelid = 'public.reading_progress'::regclass
               and not tgisinternal) then
    alter table public.reading_progress disable trigger reading_progress_set_updated_at;
  end if;
end $$;

update public.reading_progress
  set item_id = external_id
  where item_id is null and external_id is not null;

alter table public.reading_progress
  alter column source drop not null,
  alter column external_id drop not null,
  alter column item_id set not null;

delete from public.reading_progress c
using public.reading_progress d
where c.user_id = d.user_id
  and c.item_type = d.item_type
  and c.item_id = d.item_id
  and (c.updated_at, c.id) < (d.updated_at, d.id);

do $$
begin
  if exists (select 1 from pg_trigger
             where tgname = 'reading_progress_set_updated_at'
               and tgrelid = 'public.reading_progress'::regclass
               and not tgisinternal) then
    alter table public.reading_progress enable trigger reading_progress_set_updated_at;
  end if;
end $$;

create unique index if not exists reading_progress_user_item_key
  on public.reading_progress (user_id, item_type, item_id);

-- ---------------------------------------------------------------------------
-- user_settings: *_json columns the client writes
-- ---------------------------------------------------------------------------

alter table public.user_settings
  add column if not exists app_settings_json jsonb not null default '{}',
  add column if not exists notification_settings_json jsonb not null default '{}',
  add column if not exists privacy_settings_json jsonb not null default '{}';

-- Preserve original updated_at: set_updated_at would stamp every
-- backfilled row with now(), erasing edit order before the dedupe
-- below picks the survivor by (updated_at, id).
do $$
begin
  if exists (select 1 from pg_trigger
             where tgname = 'user_settings_set_updated_at'
               and tgrelid = 'public.user_settings'::regclass
               and not tgisinternal) then
    alter table public.user_settings disable trigger user_settings_set_updated_at;
  end if;
end $$;

-- Carry over anything stored under the legacy column names.
update public.user_settings
  set app_settings_json = app_settings
  where app_settings_json = '{}'::jsonb and app_settings <> '{}'::jsonb;
update public.user_settings
  set notification_settings_json = notification_settings
  where notification_settings_json = '{}'::jsonb
    and notification_settings <> '{}'::jsonb;
update public.user_settings
  set privacy_settings_json = privacy_settings
  where privacy_settings_json = '{}'::jsonb
    and privacy_settings <> '{}'::jsonb;

do $$
begin
  if exists (select 1 from pg_trigger
             where tgname = 'user_settings_set_updated_at'
               and tgrelid = 'public.user_settings'::regclass
               and not tgisinternal) then
    alter table public.user_settings enable trigger user_settings_set_updated_at;
  end if;
end $$;

-- ---------------------------------------------------------------------------
-- Storage: profile-media bucket, per-user folder policies.
-- Client uploads to profile-media/<uid>/avatar|banner.(jpg|png) with
-- x-upsert and reads via the public URL, so the bucket is public-read
-- and writes are restricted to the owner's folder.
-- ---------------------------------------------------------------------------

do $$
begin
  if to_regclass('storage.buckets') is not null and to_regclass('storage.objects') is not null then
    execute $storage$
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
  'profile-media', 'profile-media', true,
  5242880, array['image/jpeg', 'image/png']
)
on conflict (id) do update
  set public = excluded.public,
      file_size_limit = excluded.file_size_limit,
      allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists profile_media_select_public on storage.objects;
create policy profile_media_select_public
  on storage.objects
  for select
  to public
  using (bucket_id = 'profile-media');

drop policy if exists profile_media_insert_own on storage.objects;
create policy profile_media_insert_own
  on storage.objects
  for insert
  to authenticated
  with check (
    bucket_id = 'profile-media'
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );

drop policy if exists profile_media_update_own on storage.objects;
create policy profile_media_update_own
  on storage.objects
  for update
  to authenticated
  using (
    bucket_id = 'profile-media'
    and (storage.foldername(name))[1] = (select auth.uid())::text
  )
  with check (
    bucket_id = 'profile-media'
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );

drop policy if exists profile_media_delete_own on storage.objects;
create policy profile_media_delete_own
  on storage.objects
  for delete
  to authenticated
  using (
    bucket_id = 'profile-media'
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );
$storage$;
  end if;
end $$;

-- ---------------------------------------------------------------------------
-- Signup provisioning: the client sends username metadata with a leading
-- '@' ("@clean"), which the old handle_new_user rejected as malformed,
-- silently falling back to a placeholder. Accept and store the '@' form
-- the client reads back.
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
      values (new.id, candidate, new.raw_user_meta_data ->> 'full_name')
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

-- Malformed usernames are never "available" (null used to return true).
create or replace function public.is_username_available(
  p_username text,
  p_exclude_user_id uuid default null
) returns boolean
language sql
security definer
set search_path = public
as $$
  select lower(ltrim(coalesce(p_username, ''), '@')) ~ '^[a-z0-9_]{3,30}$'
     and not exists (
       select 1 from public.profiles
       where lower(ltrim(username, '@'))
             = lower(ltrim(coalesce(p_username, ''), '@'))
         and (p_exclude_user_id is null or user_id <> p_exclude_user_id)
     );
$$;

revoke all on function public.is_username_available(text, uuid) from public;
grant execute on function public.is_username_available(text, uuid)
  to anon, authenticated;

-- ---------------------------------------------------------------------------
-- verify_username_login hardening (21 Dec 2026 review):
--
--   * Timing oracle: unknown username (or OAuth-only account with no
--     password hash) returned immediately while a wrong password paid
--     a bcrypt, so response time revealed whether the account exists.
--     Now exactly one bcrypt runs on every path: against the real hash
--     when present, against a fixed dummy hash otherwise.
--   * Victim lockout: the old throttle counted attempts per username
--     and returned null after 10/hour even for the correct password,
--     so anyone could lock a victim out of username login. Attempts
--     are now keyed by (username, client IP) and the throttle only
--     adds delay; a correct password always succeeds, from any IP.
--   * Format validation: username must match the profile pattern and
--     the password is length-capped before it reaches bcrypt (a huge
--     password is a cheap hashing DoS). Invalid input still burns one
--     dummy bcrypt so timing stays uniform.
-- ---------------------------------------------------------------------------

create schema if not exists extensions;
create extension if not exists pgcrypto with schema extensions;

create table if not exists public.username_login_throttle (
  username text not null,
  ip text not null,
  attempts int not null default 0,
  window_start timestamptz not null default now(),
  primary key (username, ip)
);
alter table public.username_login_throttle enable row level security;
revoke all on public.username_login_throttle from public, anon, authenticated;

-- Superseded by the (username, ip) throttle above.
drop table if exists public.username_login_attempts;

create or replace function public.verify_username_login(
  p_username text,
  p_password text
) returns text
language plpgsql
security definer
set search_path = public, auth, extensions
as $$
declare
  -- Fixed cost-10 bcrypt hash (same cost GoTrue uses) so the dummy
  -- verification takes the same time as a real one.
  c_dummy_hash constant text :=
    '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy';
  v_user text := lower(ltrim(coalesce(p_username, ''), '@'));
  v_ip text := 'unknown';
  v_headers text := current_setting('request.headers', true);
  v_email text;
  v_hash text;
  v_ok boolean;
  v_pair_attempts int := 0;
  v_total_attempts int := 0;
begin
  if v_headers is not null and v_headers <> '' then
    v_ip := coalesce(
      nullif(trim(split_part(
        coalesce(v_headers::jsonb ->> 'x-forwarded-for', ''), ',', 1)), ''),
      'unknown');
    if v_ip !~ '^[0-9a-fA-F:.]{1,64}$' then
      v_ip := 'unknown';
    end if;
  end if;

  if v_user !~ '^[a-z0-9_]{3,30}$'
     or p_password is null
     or length(p_password) = 0
     or octet_length(p_password) > 512 then
    perform extensions.crypt(coalesce(p_password, ''), c_dummy_hash);
    return null;
  end if;

  -- Slow down a (username, ip) pair that keeps failing, before
  -- verifying. Delay only, never a lock: the correct password below
  -- still succeeds, and other IPs (the victim's) are unaffected.
  select attempts into v_pair_attempts
  from public.username_login_throttle
  where username = v_user and ip = v_ip
    and window_start > now() - interval '1 hour';
  if coalesce(v_pair_attempts, 0) >= 10 then
    perform pg_sleep(2.0);
  end if;

  select u.email, u.encrypted_password into v_email, v_hash
  from public.profiles p
  join auth.users u on u.id = p.user_id
  where lower(ltrim(p.username, '@')) = v_user
  limit 1;

  -- Exactly one bcrypt on every path: real hash when the account has
  -- one, dummy otherwise, so timing does not reveal existence.
  v_ok := extensions.crypt(p_password, coalesce(nullif(v_hash, ''), c_dummy_hash))
          = coalesce(nullif(v_hash, ''), c_dummy_hash);
  if v_hash is null or v_hash = '' then
    v_ok := false;
  end if;

  if v_ok then
    delete from public.username_login_throttle
    where username = v_user and ip = v_ip;
    return v_email;
  end if;

  insert into public.username_login_throttle (username, ip, attempts, window_start)
  values (v_user, v_ip, 1, now())
  on conflict (username, ip) do update
    set attempts = case
          when username_login_throttle.window_start < now() - interval '1 hour'
          then 1
          else username_login_throttle.attempts + 1 end,
        window_start = case
          when username_login_throttle.window_start < now() - interval '1 hour'
          then now()
          else username_login_throttle.window_start end
  returning attempts into v_pair_attempts;

  -- Opportunistic cleanup so the table cannot grow unbounded.
  delete from public.username_login_throttle
  where username = v_user
    and window_start < now() - interval '1 day';

  select coalesce(sum(attempts), 0) into v_total_attempts
  from public.username_login_throttle
  where username = v_user
    and window_start > now() - interval '1 hour';

  -- Progressive delay on failure: per-pair after 5 failures, plus a
  -- global component so distributed guessing against one account also
  -- slows down. Correct passwords are never blocked by this.
  perform pg_sleep(
    least(0.25 * greatest(v_pair_attempts - 5, 0), 2.0)
    + case when v_total_attempts > 50 then 1.0 else 0.0 end
  );
  return null;
end;
$$;

revoke all on function public.verify_username_login(text, text) from public;
grant execute on function public.verify_username_login(text, text)
  to anon, authenticated;

-- The email-enumeration RPC stays closed (re-asserted; idempotent).
revoke execute on function public.resolve_email_by_username(text)
  from public, anon, authenticated;
