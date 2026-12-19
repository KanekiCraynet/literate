-- App contract fix (19 Dec 2026): the app calls two RPCs that the tahap-0
-- schema never defined, so the post-login username dialog could never
-- enable its save button (isAvailable stayed null). The profile payload
-- also uses name/email/profile_music_json, which profiles lacked.

alter table public.profiles
  add column if not exists name text,
  add column if not exists email text,
  add column if not exists profile_music_json jsonb;

-- App stores usernames with a leading @ in some paths; allow it.
alter table public.profiles drop constraint if exists profiles_username_check;
alter table public.profiles add constraint profiles_username_check
  check (username ~ '^@?[a-z0-9_]{3,30}$');

create or replace function public.is_username_available(
  p_username text,
  p_exclude_user_id uuid default null
) returns boolean
language sql
security definer
set search_path = public
as $$
  select not exists (
    select 1 from public.profiles
    where lower(ltrim(username, '@')) = lower(ltrim(p_username, '@'))
      and (p_exclude_user_id is null or user_id <> p_exclude_user_id)
  );
$$;

create or replace function public.resolve_email_by_username(
  p_identifier text
) returns text
language sql
security definer
set search_path = public
as $$
  select email from public.profiles
  where lower(ltrim(username, '@')) = lower(ltrim(p_identifier, '@'))
  limit 1;
$$;

revoke all on function public.is_username_available(text, uuid) from public;
revoke all on function public.resolve_email_by_username(text) from public;
grant execute on function public.is_username_available(text, uuid) to anon, authenticated;
grant execute on function public.resolve_email_by_username(text) to anon, authenticated;
