-- RLS proof: two users + anon (OWASP API1 BOLA).
-- Run after 00_auth_stub.sql and all migrations, as a superuser:
--   psql -v ON_ERROR_STOP=1 -f supabase/tests/rls_test.sql
-- Any failed assertion raises and fails the run.

\set ON_ERROR_STOP on

-- Seed two users; the signup trigger must provision profile + settings.
insert into auth.users (id, raw_user_meta_data) values
  ('11111111-1111-1111-1111-111111111111', '{"username":"alice","full_name":"Alice"}'),
  ('22222222-2222-2222-2222-222222222222', '{"username":"bob"}');

do $$
begin
  if (select count(*) from public.profiles) <> 2 then
    raise exception 'signup trigger did not create 2 profiles';
  end if;
  if (select count(*) from public.user_settings) <> 2 then
    raise exception 'signup trigger did not create 2 settings rows';
  end if;
end
$$;

insert into public.collections (user_id, source, external_id, item_type, bookshelf, title)
values ('11111111-1111-1111-1111-111111111111', 'sanka', 'novel-1', 'novel', 'currently_reading', 'Alice Novel');
insert into public.reading_progress (user_id, source, external_id, item_type, current_chapter)
values ('11111111-1111-1111-1111-111111111111', 'sanka', 'novel-1', 'novel', 10.5);

-- Server-filled timestamps: a forged future created_at/updated_at on
-- insert is overwritten, so it cannot win last-write-wins.
insert into public.collections
  (user_id, source, external_id, item_type, bookshelf, title, created_at, updated_at)
values ('22222222-2222-2222-2222-222222222222', 'sanka', 'novel-9', 'novel',
        'read', 'Forged Time', now() + interval '10 years',
        now() + interval '10 years');
do $$
begin
  if exists (select 1 from public.collections
             where external_id = 'novel-9'
               and (created_at > now() or updated_at > now())) then
    raise exception 'forged future timestamp survived insert';
  end if;
end
$$;

-- --- As Alice: sees and writes only her own rows. ---
set role authenticated;
set request.jwt.claim.sub = '11111111-1111-1111-1111-111111111111';

do $$
begin
  if (select count(*) from public.profiles) <> 1 then
    raise exception 'alice must see exactly her own profile';
  end if;
  if (select username from public.profiles) <> 'alice' then
    raise exception 'alice sees the wrong profile';
  end if;
  if (select count(*) from public.collections) <> 1 then
    raise exception 'alice must see her collection row';
  end if;
end
$$;

-- Alice cannot insert a row owned by Bob.
do $$
begin
  begin
    insert into public.collections (user_id, source, external_id, item_type, bookshelf, title)
    values ('22222222-2222-2222-2222-222222222222', 'sanka', 'novel-2', 'novel', 'read', 'Forged');
    raise exception 'alice inserted a row for bob — RLS insert policy broken';
  exception when insufficient_privilege or check_violation then
    null; -- expected: RLS with-check rejection
  end;
end
$$;

-- Alice cannot update or delete Bob's profile (zero rows affected).
do $$
declare
  n int;
begin
  update public.profiles set bio = 'hacked'
   where user_id = '22222222-2222-2222-2222-222222222222';
  get diagnostics n = row_count;
  if n <> 0 then raise exception 'alice updated bob profile'; end if;

  delete from public.profiles
   where user_id = '22222222-2222-2222-2222-222222222222';
  get diagnostics n = row_count;
  if n <> 0 then raise exception 'alice deleted bob profile'; end if;
end
$$;

-- --- As Bob: Alice's rows are invisible. ---
set request.jwt.claim.sub = '22222222-2222-2222-2222-222222222222';

do $$
begin
  if (select count(*) from public.collections) <> 1 then
    raise exception 'bob must see only his own collection';
  end if;
  if (select count(*) from public.reading_progress) <> 0 then
    raise exception 'bob must not see alice progress';
  end if;
  if (select count(*) from public.user_settings) <> 1 then
    raise exception 'bob must see only his settings';
  end if;
end
$$;

-- --- As anon: no grants at all on user tables. ---
reset role;
set role anon;
set request.jwt.claim.sub = '';

do $$
begin
  begin
    perform count(*) from public.profiles;
    raise exception 'anon could read profiles — grants broken';
  exception when insufficient_privilege then
    null; -- expected
  end;
  begin
    insert into public.collections (user_id, source, external_id, item_type, bookshelf, title)
    values ('11111111-1111-1111-1111-111111111111', 'sanka', 'x', 'novel', 'read', 'Anon');
    raise exception 'anon could insert collections — grants broken';
  exception when insufficient_privilege then
    null; -- expected
  end;
end
$$;

reset role;

-- --- Account deletion cascade: deleting the auth user removes everything. ---
delete from auth.users where id = '11111111-1111-1111-1111-111111111111';

do $$
begin
  if exists (select 1 from public.profiles
             where user_id = '11111111-1111-1111-1111-111111111111') then
    raise exception 'profile survived account deletion';
  end if;
  if exists (select 1 from public.collections
             where user_id = '11111111-1111-1111-1111-111111111111') then
    raise exception 'collections survived account deletion';
  end if;
  if exists (select 1 from public.reading_progress
             where user_id = '11111111-1111-1111-1111-111111111111') then
    raise exception 'progress survived account deletion';
  end if;
  if exists (select 1 from public.user_settings
             where user_id = '11111111-1111-1111-1111-111111111111') then
    raise exception 'settings survived account deletion';
  end if;
end
$$;

select 'RLS TESTS PASSED' as result;
