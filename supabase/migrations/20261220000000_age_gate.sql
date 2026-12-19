-- Age verification for 18+ sources. Birth date lives on the profile so
-- the gate follows the account, not the device. Locked after first set
-- by trigger: changing it needs a support flow, not a settings toggle.
alter table public.profiles
    add column if not exists birth_date date,
    add column if not exists age_verified_at timestamptz,
    add constraint profiles_birth_date_sane
        check (birth_date is null or (birth_date <= current_date and birth_date > current_date - interval '130 years'));

create or replace function public.lock_birth_date()
returns trigger
language plpgsql
as $$
begin
    if old.birth_date is not null and new.birth_date is distinct from old.birth_date then
        raise exception 'birth_date is locked after verification';
    end if;
    if old.birth_date is null and new.birth_date is not null then
        new.age_verified_at := now();
    end if;
    return new;
end;
$$;

drop trigger if exists profiles_lock_birth_date on public.profiles;
create trigger profiles_lock_birth_date
    before update on public.profiles
    for each row execute function public.lock_birth_date();
