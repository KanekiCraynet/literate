-- verify_username_login: drop the sleeps from the anon-callable RPC
-- (23 Dec 2026 whole-repo review). The function body is otherwise
-- identical to 20261221000000: same throttle counting, same single
-- cost-10 bcrypt on every path, same grants. Only the two sleeps
-- are gone, so an unauthenticated caller can no longer hold a
-- pooled connection open for up to ~5 s per request.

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

  -- No sleep in this anon-callable RPC: sleeping would let
  -- unauthenticated callers pin pooled database connections for
  -- seconds per request (pool-exhaustion DoS). The cost-10 bcrypt
  -- below is the per-attempt brake and failures are still counted
  -- in username_login_throttle; real rate limiting belongs at the
  -- API edge, not in a held connection.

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
          else username_login_throttle.window_start end;

  -- Opportunistic cleanup so the table cannot grow unbounded.
  delete from public.username_login_throttle
  where username = v_user
    and window_start < now() - interval '1 day';

  return null;
end;
$$;

revoke all on function public.verify_username_login(text, text) from public;
grant execute on function public.verify_username_login(text, text)
  to anon, authenticated;
