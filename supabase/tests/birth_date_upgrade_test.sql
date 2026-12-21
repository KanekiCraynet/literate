-- Upgrade-path proof for 20261221010000_birth_date_lock.sql.
-- Run in a database where the auth stub and every migration BEFORE the
-- birth-date lock are applied and a dated profile is seeded (see the
-- DB workflow), then apply the lock migration, then this file:
--   psql -v ON_ERROR_STOP=1 -f supabase/tests/birth_date_upgrade_test.sql
-- The seeded profile (user 8888..., birth_date 1998-04-02,
-- age_verified_at 2026-12-20T00:00:00Z) must be backfilled into
-- birth_date_locks exactly, and later changes must be rejected.

\set ON_ERROR_STOP on

do $$
begin
  if not exists (
    select 1 from public.birth_date_locks
     where user_id = '88888888-8888-8888-8888-888888888888'
       and birth_date = '1998-04-02'::date
       and locked_at = '2026-12-20T00:00:00Z'::timestamptz
  ) then
    raise exception 'backfill did not lock the pre-existing birth_date';
  end if;
end
$$;

set role authenticated;
set request.jwt.claim.sub = '88888888-8888-8888-8888-888888888888';

do $$
begin
  begin
    update public.profiles set birth_date = '1990-04-02'
     where user_id = '88888888-8888-8888-8888-888888888888';
    raise exception 'backfilled birth_date was changed by update';
  exception when insufficient_privilege then
    null; -- expected: lock trigger
  end;
  begin
    delete from public.profiles
     where user_id = '88888888-8888-8888-8888-888888888888';
    raise exception 'backfilled profile was deleted';
  exception when insufficient_privilege then
    null;
  end;
  -- Ordinary edits keep the exact locked timestamp.
  update public.profiles
     set bio = 'upgraded', age_verified_at = now() + interval '10 years'
   where user_id = '88888888-8888-8888-8888-888888888888';
  if (select age_verified_at from public.profiles
       where user_id = '88888888-8888-8888-8888-888888888888')
     is distinct from '2026-12-20T00:00:00Z'::timestamptz then
    raise exception 'age_verified_at drifted from the backfilled lock';
  end if;
end
$$;

reset role;

select 'BIRTH DATE UPGRADE TESTS PASSED' as result;
