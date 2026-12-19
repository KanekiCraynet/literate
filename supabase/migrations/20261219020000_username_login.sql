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
