-- Close the delete+insert bypass of the birth_date lock (review 21 Dec
-- 2026). The age-gate trigger only fired BEFORE UPDATE, while RLS lets a
-- user delete and re-insert their own profile row, so the "locked"
-- birth_date could be replaced at will.
--
-- Design: the lock lives in its own table the client cannot read or
-- write at all. A security-definer trigger on profiles (insert, update,
-- delete) is the only writer:
--   * first non-null birth_date (insert or update) creates the lock and
--     stamps age_verified_at server-side;
--   * afterwards birth_date must equal the lock — update to another
--     value or to null, delete of the profile, and re-insert with a
--     different value are all rejected; re-insert with null (profile
--     re-provisioning after a support-side delete) restores the locked
--     value instead of unlocking;
--   * age_verified_at is always forced from the lock, never client-set;
--   * account deletion still works: the lock row and the profile both
--     cascade from auth.users, and the delete guard stands down once
--     the auth user itself is gone. A genuinely new account (new UUID)
--     starts unlocked, as it should.
-- Support correction flow (manual, service role / SQL editor): update
-- public.birth_date_locks and public.profiles in one transaction, lock
-- first; the trigger then accepts the profile change because it matches
-- the lock. Idempotent: safe to re-run.

create table if not exists public.birth_date_locks (
  user_id uuid primary key references auth.users (id) on delete cascade,
  birth_date date not null,
  locked_at timestamptz not null default now()
);

alter table public.birth_date_locks enable row level security;
revoke all on public.birth_date_locks from public, anon, authenticated;
-- No policies: authenticated/anon get nothing. service_role (support
-- flow) keeps explicit access; the trigger writes as its owner.
grant select, insert, update, delete on public.birth_date_locks
  to service_role;

-- Block profile writes for the rest of this transaction (the migrate
-- workflow applies each file --single-transaction): without it, a
-- birth_date first set after the backfill snapshot but before the new
-- trigger lands would get no lock row. SHARE ROW EXCLUSIVE blocks
-- insert/update/delete while reads continue.
lock table public.profiles in share row exclusive mode;

-- Backfill locks for birth dates already set before this migration.
insert into public.birth_date_locks (user_id, birth_date, locked_at)
select user_id, birth_date, coalesce(age_verified_at, now())
  from public.profiles
 where birth_date is not null
on conflict (user_id) do nothing;

create or replace function public.lock_birth_date()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  locked public.birth_date_locks%rowtype;
begin
  if tg_op = 'DELETE' then
    -- Block deleting a locked profile while the account exists. During
    -- account deletion the auth.users row is already gone (FK cascade),
    -- so the delete proceeds and the lock cascades away with it.
    if (old.birth_date is not null or exists (
          select 1 from public.birth_date_locks
           where user_id = old.user_id))
       and exists (select 1 from auth.users where id = old.user_id) then
      raise exception 'birth_date is locked after verification'
        using errcode = '42501';
    end if;
    return old;
  end if;

  if tg_op = 'UPDATE' and new.user_id is distinct from old.user_id
     and old.birth_date is not null then
    raise exception 'birth_date is locked after verification'
      using errcode = '42501';
  end if;

  select * into locked
    from public.birth_date_locks
   where user_id = new.user_id;

  if not found and tg_op = 'UPDATE' and old.birth_date is not null then
    -- A dated profile with no lock row (set before this migration in a
    -- window the backfill could not see): the existing value is the
    -- lock, never a free first set.
    insert into public.birth_date_locks (user_id, birth_date, locked_at)
    values (new.user_id, old.birth_date,
            coalesce(old.age_verified_at, now()))
    on conflict (user_id) do nothing
    returning * into locked;
    if locked.user_id is null then
      select * into locked
        from public.birth_date_locks
       where user_id = new.user_id;
    end if;
  end if;

  if locked.user_id is not null then
    if new.birth_date is null and tg_op = 'INSERT' then
      -- Re-provisioning a deleted profile restores the locked value.
      new.birth_date := locked.birth_date;
    elsif new.birth_date is distinct from locked.birth_date then
      raise exception 'birth_date is locked after verification'
        using errcode = '42501';
    end if;
    new.age_verified_at := locked.locked_at;
    return new;
  end if;

  if new.birth_date is null then
    -- No lock, no birth date: a client-supplied age_verified_at is a
    -- forgery, never keep it.
    new.age_verified_at := null;
    return new;
  end if;

  -- First set: create the lock. ON CONFLICT + re-read serializes two
  -- concurrent first-sets; the loser must match the winner's value.
  insert into public.birth_date_locks (user_id, birth_date)
  values (new.user_id, new.birth_date)
  on conflict (user_id) do nothing
  returning * into locked;

  if locked.user_id is null then
    select * into locked
      from public.birth_date_locks
     where user_id = new.user_id;
    if locked.birth_date is distinct from new.birth_date then
      raise exception 'birth_date is locked after verification'
        using errcode = '42501';
    end if;
  end if;

  new.age_verified_at := locked.locked_at;
  return new;
end;
$$;

revoke execute on function public.lock_birth_date()
  from public, anon, authenticated;

drop trigger if exists profiles_lock_birth_date on public.profiles;
create trigger profiles_lock_birth_date
    before insert or update or delete on public.profiles
    for each row execute function public.lock_birth_date();
