-- Literate backend — initial schema (tahap 0, 16 Des 2026).
--
-- Design decisions (docs/backend.md):
--   1. Identity/ownership: every user row carries user_id -> auth.users,
--      RLS owner-only from the first migration. The anon key ships in the
--      APK, so RLS + grants are the only fence.
--   2. Stable catalog keys: collections/progress point at
--      (source, external_id, item_type) — the same slug can exist as
--      both a novel and a comic — never at titles. updated_at is server-filled;
--      conflict rule is last-write-wins per row on server updated_at.
--   3. Account deletion: on delete cascade from auth.users removes every
--      user row in one transaction. Storage media is deleted explicitly
--      by the server-side deletion function before the user row goes.
--
-- Reviews/comments are intentionally absent (undecided, see docs/backend.md).
-- Catalog cache tables arrive in tahap 1 with the Sanka integration.

-- ---------------------------------------------------------------------------
-- Helpers
-- ---------------------------------------------------------------------------

create or replace function public.set_updated_at()
returns trigger
language plpgsql
as $$
begin
  if tg_op = 'INSERT' then
    -- Server-filled: a client-supplied future timestamp must not win
    -- last-write-wins.
    new.created_at = now();
    new.updated_at = now();
  else
    new.created_at = old.created_at;
    new.updated_at = now();
  end if;
  return new;
end;
$$;

-- ---------------------------------------------------------------------------
-- profiles — one row per user, created by trigger on signup
-- ---------------------------------------------------------------------------

create table public.profiles (
  user_id uuid primary key references auth.users (id) on delete cascade,
  username text not null
    check (username ~ '^[a-z0-9_]{3,30}$'),
  display_name text,
  bio text check (bio is null or char_length(bio) <= 500),
  avatar_color text,
  banner_color text,
  -- Storage object paths, never permanent public URLs, never base64.
  avatar_path text,
  banner_path text,
  favorite_genres text[] not null default '{}',
  username_updated_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create unique index profiles_username_lower_key
  on public.profiles (lower(username));

create trigger profiles_set_updated_at
  before insert or update on public.profiles
  for each row execute function public.set_updated_at();

-- ---------------------------------------------------------------------------
-- collections — user bookshelves
-- ---------------------------------------------------------------------------

create table public.collections (
  id bigint generated always as identity primary key,
  user_id uuid not null references auth.users (id) on delete cascade,
  source text not null,
  external_id text not null,
  item_type text not null check (item_type in ('novel', 'comic')),
  -- Mirrors BookshelfType in the app (lowercase enum names).
  bookshelf text not null check (bookshelf in (
    'want_to_read', 'currently_reading', 'read', 'dnf'
  )),
  -- Display snapshot; may go stale, identity is the unique key below.
  title text not null,
  cover_url text,
  sort_order int not null default 0,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (user_id, source, external_id, item_type)
);

create index collections_user_shelf_idx
  on public.collections (user_id, bookshelf, sort_order);

create trigger collections_set_updated_at
  before insert or update on public.collections
  for each row execute function public.set_updated_at();

-- ---------------------------------------------------------------------------
-- reading_progress
-- ---------------------------------------------------------------------------

create table public.reading_progress (
  id bigint generated always as identity primary key,
  user_id uuid not null references auth.users (id) on delete cascade,
  source text not null,
  external_id text not null,
  item_type text not null check (item_type in ('novel', 'comic')),
  -- numeric: fractional chapters (e.g. 10.5) exist in comic catalogs.
  current_chapter numeric not null default 0 check (current_chapter >= 0),
  total_chapters int check (total_chapters is null or total_chapters >= 0),
  scroll_item_index int not null default 0 check (scroll_item_index >= 0),
  scroll_offset int not null default 0 check (scroll_offset >= 0),
  last_read_at timestamptz not null default now(),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (user_id, source, external_id, item_type)
);

create index reading_progress_user_recent_idx
  on public.reading_progress (user_id, last_read_at desc);

create trigger reading_progress_set_updated_at
  before insert or update on public.reading_progress
  for each row execute function public.set_updated_at();

-- ---------------------------------------------------------------------------
-- user_settings — one row per user; JSONB because settings are evolving
-- key-values. Local-only values (e.g. custom font path) must not be synced.
-- ---------------------------------------------------------------------------

create table public.user_settings (
  user_id uuid primary key references auth.users (id) on delete cascade,
  app_settings jsonb not null default '{}',
  notification_settings jsonb not null default '{}',
  privacy_settings jsonb not null default '{}',
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create trigger user_settings_set_updated_at
  before insert or update on public.user_settings
  for each row execute function public.set_updated_at();

-- ---------------------------------------------------------------------------
-- Signup provisioning: profile + settings rows for every new auth user.
-- Username comes from signup metadata when it matches the pattern and is
-- free; otherwise a generated placeholder the user can rename later.
-- ---------------------------------------------------------------------------

create or replace function public.handle_new_user()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  wanted text := lower(coalesce(new.raw_user_meta_data ->> 'username', ''));
  placeholder text := 'user_' || left(replace(new.id::text, '-', ''), 12);
  candidate text;
  attempt int;
begin
  if wanted !~ '^[a-z0-9_]{3,30}$'
     or exists (select 1 from public.profiles where lower(username) = wanted) then
    candidate := placeholder;
  else
    candidate := wanted;
  end if;

  -- The exists check above races with a concurrent signup claiming the
  -- same username (or the placeholder itself being taken): the loser
  -- must fall back to a placeholder, not fail the whole signup.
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

create trigger on_auth_user_created
  after insert on auth.users
  for each row execute function public.handle_new_user();

-- Trigger functions are not API surface: public-schema functions get
-- EXECUTE to PUBLIC by default, and handle_new_user is security definer.
-- Revoking does not stop triggers firing; it stops direct calls via
-- PostgREST (/rest/v1/rpc/...) by anon/authenticated.
revoke execute on function public.handle_new_user()
  from public, anon, authenticated;
revoke execute on function public.set_updated_at()
  from public, anon, authenticated;

-- ---------------------------------------------------------------------------
-- RLS + grants. Two layers: grants decide which operations are possible,
-- policies decide which rows. anon gets nothing on user tables; the public
-- catalog (tahap 1) will be the only anon-readable surface.
-- service_role bypasses RLS and must never ship in the APK.
-- ---------------------------------------------------------------------------

alter table public.profiles enable row level security;
alter table public.collections enable row level security;
alter table public.reading_progress enable row level security;
alter table public.user_settings enable row level security;

revoke all on public.profiles from anon, authenticated;
revoke all on public.collections from anon, authenticated;
revoke all on public.reading_progress from anon, authenticated;
revoke all on public.user_settings from anon, authenticated;

grant select, insert, update, delete on public.profiles to authenticated;
grant select, insert, update, delete on public.collections to authenticated;
grant select, insert, update, delete on public.reading_progress to authenticated;
grant select, insert, update, delete on public.user_settings to authenticated;

-- (select auth.uid()) is evaluated once per query, not once per row.
create policy profiles_select_own on public.profiles
  for select to authenticated
  using ((select auth.uid()) = user_id);
create policy profiles_insert_own on public.profiles
  for insert to authenticated
  with check ((select auth.uid()) = user_id);
create policy profiles_update_own on public.profiles
  for update to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);
create policy profiles_delete_own on public.profiles
  for delete to authenticated
  using ((select auth.uid()) = user_id);

create policy collections_select_own on public.collections
  for select to authenticated
  using ((select auth.uid()) = user_id);
create policy collections_insert_own on public.collections
  for insert to authenticated
  with check ((select auth.uid()) = user_id);
create policy collections_update_own on public.collections
  for update to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);
create policy collections_delete_own on public.collections
  for delete to authenticated
  using ((select auth.uid()) = user_id);

create policy reading_progress_select_own on public.reading_progress
  for select to authenticated
  using ((select auth.uid()) = user_id);
create policy reading_progress_insert_own on public.reading_progress
  for insert to authenticated
  with check ((select auth.uid()) = user_id);
create policy reading_progress_update_own on public.reading_progress
  for update to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);
create policy reading_progress_delete_own on public.reading_progress
  for delete to authenticated
  using ((select auth.uid()) = user_id);

create policy user_settings_select_own on public.user_settings
  for select to authenticated
  using ((select auth.uid()) = user_id);
create policy user_settings_insert_own on public.user_settings
  for insert to authenticated
  with check ((select auth.uid()) = user_id);
create policy user_settings_update_own on public.user_settings
  for update to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);
create policy user_settings_delete_own on public.user_settings
  for delete to authenticated
  using ((select auth.uid()) = user_id);
