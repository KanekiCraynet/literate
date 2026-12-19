-- Close email enumeration (19 Dec 2026): resolve_email_by_username let
-- anyone fetch a user's email by username without logging in. The app
-- now calls verify_username_login, which only returns the auth email
-- when the supplied password matches auth.users.encrypted_password.
create schema if not exists extensions;
create extension if not exists pgcrypto with schema extensions;

create or replace function public.verify_username_login(
  p_username text,
  p_password text
) returns text
language sql
security definer
set search_path = public, auth, extensions
as $$
  select u.email
  from public.profiles p
  join auth.users u on u.id = p.user_id
  where lower(ltrim(p.username, '@')) = lower(ltrim(p_username, '@'))
    and u.encrypted_password is not null
    and u.encrypted_password = extensions.crypt(p_password, u.encrypted_password)
  limit 1;
$$;

revoke all on function public.verify_username_login(text, text) from public;
grant execute on function public.verify_username_login(text, text) to anon, authenticated;

-- Old app versions still call resolve_email_by_username; keep the
-- function but stop anon from executing it once the new build ships.
revoke execute on function public.resolve_email_by_username(text) from anon;

-- Copilot review fixes: normalized-username uniqueness, revoke the old
-- RPC from authenticated too, and throttle password verification.
create unique index if not exists profiles_username_normalized_key
  on public.profiles (lower(ltrim(username, '@')));

revoke execute on function public.resolve_email_by_username(text) from authenticated;

create table if not exists public.username_login_attempts (
  username text primary key,
  attempts int not null default 0,
  window_start timestamptz not null default now()
);
alter table public.username_login_attempts enable row level security;
revoke all on public.username_login_attempts from public, anon, authenticated;

create or replace function public.verify_username_login(
  p_username text,
  p_password text
) returns text
language plpgsql
security definer
set search_path = public, auth, extensions
as $$
declare
  v_user text := lower(ltrim(p_username, '@'));
  v_attempts int;
  v_email text;
begin
  insert into public.username_login_attempts (username, attempts, window_start)
  values (v_user, 1, now())
  on conflict (username) do update
    set attempts = case
          when username_login_attempts.window_start < now() - interval '1 hour' then 1
          else username_login_attempts.attempts + 1 end,
        window_start = case
          when username_login_attempts.window_start < now() - interval '1 hour' then now()
          else username_login_attempts.window_start end
  returning attempts into v_attempts;

  if v_attempts > 10 then
    return null;
  end if;

  select u.email into v_email
  from public.profiles p
  join auth.users u on u.id = p.user_id
  where lower(ltrim(p.username, '@')) = v_user
    and u.encrypted_password is not null
    and u.encrypted_password = extensions.crypt(p_password, u.encrypted_password)
  limit 1;

  if v_email is not null then
    delete from public.username_login_attempts where username = v_user;
  end if;
  return v_email;
end;
$$;
