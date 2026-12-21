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

insert into public.collections (user_id, source, external_id, item_id, item_type, bookshelf, title)
values ('11111111-1111-1111-1111-111111111111', 'sanka', 'novel-1', 'novel-1', 'novel', 'CURRENTLY_READING', 'Alice Novel');
insert into public.reading_progress (user_id, source, external_id, item_id, item_type, current_chapter)
values ('11111111-1111-1111-1111-111111111111', 'sanka', 'novel-1', 'novel-1', 'novel', 10.5);

-- Server-filled timestamps: a forged future created_at/updated_at on
-- insert is overwritten, so it cannot win last-write-wins.
insert into public.collections
  (user_id, source, external_id, item_id, item_type, bookshelf, title, created_at, updated_at)
values ('22222222-2222-2222-2222-222222222222', 'sanka', 'novel-9', 'novel-9', 'novel',
        'READ', 'Forged Time', now() + interval '10 years',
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
  if (select username from public.profiles) <> '@alice' then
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
    insert into public.collections (user_id, source, external_id, item_id, item_type, bookshelf, title)
    values ('22222222-2222-2222-2222-222222222222', 'sanka', 'novel-2', 'novel-2', 'novel', 'READ', 'Forged');
    raise exception 'alice inserted a row for bob — RLS insert policy broken';
  exception when insufficient_privilege or check_violation then
    null; -- expected: RLS with-check rejection
  end;
end
$$;

-- Trigger functions are not callable by authenticated (execute revoked),
-- yet triggers still fire on her own writes.
do $$
begin
  if has_function_privilege('authenticated', 'public.handle_new_user()', 'execute')
     or has_function_privilege('authenticated', 'public.set_updated_at()', 'execute') then
    raise exception 'authenticated can execute trigger functions';
  end if;
end
$$;

insert into public.collections (user_id, source, external_id, item_id, item_type, bookshelf, title)
values ('11111111-1111-1111-1111-111111111111', 'sanka', 'novel-3', 'novel-3', 'novel', 'READ', 'Alice Own');
delete from public.collections where external_id = 'novel-3';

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
  if has_function_privilege('anon', 'public.handle_new_user()', 'execute')
     or has_function_privilege('anon', 'public.set_updated_at()', 'execute')
     or has_function_privilege('public', 'public.handle_new_user()', 'execute') then
    raise exception 'anon/public can execute trigger functions';
  end if;
  begin
    perform count(*) from public.profiles;
    raise exception 'anon could read profiles — grants broken';
  exception when insufficient_privilege then
    null; -- expected
  end;
  begin
    insert into public.collections (user_id, source, external_id, item_id, item_type, bookshelf, title)
    values ('11111111-1111-1111-1111-111111111111', 'sanka', 'x', 'x', 'novel', 'READ', 'Anon');
    raise exception 'anon could insert collections — grants broken';
  exception when insufficient_privilege then
    null; -- expected
  end;
end
$$;

reset role;

-- --- Provisioning username conflicts fall back, never fail signup. ---
-- Duplicate wanted username: placeholder instead of an error.
insert into auth.users (id, raw_user_meta_data) values
  ('55555555-5555-5555-5555-555555555555', '{"username":"bob"}');

-- Placeholder itself already taken (simulates the unique_violation the
-- exists check cannot see in a concurrent signup): retry must land on
-- the suffixed placeholder.
insert into auth.users (id, raw_user_meta_data) values
  ('33333333-3333-3333-3333-333333333333', '{"username":"charlie"}');
update public.profiles set username = 'user_444444444444'
 where user_id = '33333333-3333-3333-3333-333333333333';
insert into auth.users (id, raw_user_meta_data) values
  ('44444444-4444-4444-4444-444444444444', '{}');

do $$
begin
  if (select username from public.profiles
       where user_id = '55555555-5555-5555-5555-555555555555')
     <> 'user_555555555555' then
    raise exception 'duplicate username signup did not get placeholder';
  end if;
  if (select username from public.profiles
       where user_id = '44444444-4444-4444-4444-444444444444')
     <> 'user_444444444444_1' then
    raise exception 'placeholder collision did not retry with suffix';
  end if;
  if (select count(*) from public.user_settings
       where user_id in ('33333333-3333-3333-3333-333333333333',
                         '44444444-4444-4444-4444-444444444444',
                         '55555555-5555-5555-5555-555555555555')) <> 3 then
    raise exception 'conflict signups missing settings rows';
  end if;
end
$$;

-- --- Same slug as novel and comic coexists; exact duplicate rejected. ---
-- Alice already holds ('sanka', 'novel-1', 'novel-1', 'novel') in both tables.
insert into public.collections (user_id, source, external_id, item_id, item_type, bookshelf, title)
values ('11111111-1111-1111-1111-111111111111', 'sanka', 'novel-1', 'novel-1', 'comic', 'READ', 'Alice Comic Same Slug');
insert into public.reading_progress (user_id, source, external_id, item_id, item_type, current_chapter)
values ('11111111-1111-1111-1111-111111111111', 'sanka', 'novel-1', 'novel-1', 'comic', 3);

do $$
begin
  if (select count(*) from public.collections
       where user_id = '11111111-1111-1111-1111-111111111111'
         and source = 'sanka' and external_id = 'novel-1') <> 2 then
    raise exception 'novel+comic same slug must coexist in collections';
  end if;
  if (select count(*) from public.reading_progress
       where user_id = '11111111-1111-1111-1111-111111111111'
         and source = 'sanka' and external_id = 'novel-1') <> 2 then
    raise exception 'novel+comic same slug must coexist in reading_progress';
  end if;
  begin
    insert into public.collections (user_id, source, external_id, item_id, item_type, bookshelf, title)
    values ('11111111-1111-1111-1111-111111111111', 'sanka', 'novel-1', 'novel-1', 'novel', 'READ', 'Dup');
    raise exception 'duplicate collections item_type accepted';
  exception when unique_violation then
    null; -- expected
  end;
  begin
    insert into public.reading_progress (user_id, source, external_id, item_id, item_type, current_chapter)
    values ('11111111-1111-1111-1111-111111111111', 'sanka', 'novel-1', 'novel-1', 'comic', 4);
    raise exception 'duplicate reading_progress item_type accepted';
  exception when unique_violation then
    null; -- expected
  end;
end
$$;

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

-- --- Birth-date lock: update, delete, and delete+insert all blocked. ---
-- Bob (2222...) sets his birth date; the lock row is created server-side.
set role authenticated;
set request.jwt.claim.sub = '22222222-2222-2222-2222-222222222222';
update public.profiles set birth_date = '2000-01-15'
 where user_id = '22222222-2222-2222-2222-222222222222';

do $$
declare
  expected_verified_at timestamptz;
begin
  select age_verified_at into expected_verified_at
    from public.profiles
   where user_id = '22222222-2222-2222-2222-222222222222';
  if (select age_verified_at from public.profiles
       where user_id = '22222222-2222-2222-2222-222222222222') is null then
    raise exception 'age_verified_at not stamped on first birth_date set';
  end if;
  -- Changing or clearing the locked date is rejected.
  begin
    update public.profiles set birth_date = '1990-01-15'
     where user_id = '22222222-2222-2222-2222-222222222222';
    raise exception 'locked birth_date was changed by update';
  exception when insufficient_privilege then
    null; -- expected: lock trigger
  end;
  begin
    update public.profiles set birth_date = null
     where user_id = '22222222-2222-2222-2222-222222222222';
    raise exception 'locked birth_date was cleared by update';
  exception when insufficient_privilege then
    null;
  end;
  -- Deleting the profile to re-insert a fresh one is rejected.
  begin
    delete from public.profiles
     where user_id = '22222222-2222-2222-2222-222222222222';
    raise exception 'locked profile was deleted';
  exception when insufficient_privilege then
    null;
  end;
  -- The lock table itself is not client-readable or writable.
  begin
    perform count(*) from public.birth_date_locks;
    raise exception 'authenticated could read birth_date_locks';
  exception when insufficient_privilege then
    null;
  end;
  begin
    delete from public.birth_date_locks
     where user_id = '22222222-2222-2222-2222-222222222222';
    raise exception 'authenticated could delete birth_date_locks';
  exception when insufficient_privilege then
    null;
  end;
  -- Forging age_verified_at (past or future) does not stick: the
  -- lock's exact timestamp is restored every time.
  update public.profiles set age_verified_at = now() - interval '10 years'
   where user_id = '22222222-2222-2222-2222-222222222222';
  if (select age_verified_at from public.profiles
       where user_id = '22222222-2222-2222-2222-222222222222')
     is distinct from expected_verified_at then
    raise exception 'forged past age_verified_at survived';
  end if;
  update public.profiles set age_verified_at = now() + interval '10 years'
   where user_id = '22222222-2222-2222-2222-222222222222';
  if (select age_verified_at from public.profiles
       where user_id = '22222222-2222-2222-2222-222222222222')
     is distinct from expected_verified_at then
    raise exception 'forged future age_verified_at survived';
  end if;
  -- Ordinary profile edits still work with the lock in place.
  update public.profiles set bio = 'still editable'
   where user_id = '22222222-2222-2222-2222-222222222222';
  if (select bio from public.profiles
       where user_id = '22222222-2222-2222-2222-222222222222')
     <> 'still editable' then
    raise exception 'ordinary profile update broke under birth-date lock';
  end if;
end
$$;
reset role;

-- Re-insert path: profile row absent but a lock already exists (e.g.
-- support removed the profile row out-of-band). Client re-insert must
-- match the lock or restore it, never replace it.
insert into auth.users (id, raw_user_meta_data) values
  ('66666666-6666-6666-6666-666666666666', '{"username":"dina"}');
delete from public.profiles
 where user_id = '66666666-6666-6666-6666-666666666666';
insert into public.birth_date_locks (user_id, birth_date)
values ('66666666-6666-6666-6666-666666666666', '2001-06-01');

set role authenticated;
set request.jwt.claim.sub = '66666666-6666-6666-6666-666666666666';
do $$
begin
  begin
    insert into public.profiles (user_id, username, birth_date)
    values ('66666666-6666-6666-6666-666666666666', 'dina', '1995-06-01');
    raise exception 're-insert with different birth_date accepted';
  exception when insufficient_privilege then
    null; -- expected: lock trigger
  end;
end
$$;
-- Re-insert without a birth date restores the locked one.
insert into public.profiles (user_id, username)
values ('66666666-6666-6666-6666-666666666666', 'dina');
do $$
begin
  if (select birth_date from public.profiles
       where user_id = '66666666-6666-6666-6666-666666666666')
     <> '2001-06-01'::date then
    raise exception 're-insert did not restore locked birth_date';
  end if;
end
$$;
reset role;

-- A genuinely new account starts unlocked and may set its date on
-- insert (profile deleted before any lock, then inserted with a date).
insert into auth.users (id, raw_user_meta_data) values
  ('77777777-7777-7777-7777-777777777777', '{"username":"eka"}');
set role authenticated;
set request.jwt.claim.sub = '77777777-7777-7777-7777-777777777777';
delete from public.profiles
 where user_id = '77777777-7777-7777-7777-777777777777';
insert into public.profiles (user_id, username, birth_date)
values ('77777777-7777-7777-7777-777777777777', 'eka', '1999-03-03');
do $$
begin
  if (select age_verified_at from public.profiles
       where user_id = '77777777-7777-7777-7777-777777777777') is null then
    raise exception 'insert-time birth_date did not stamp age_verified_at';
  end if;
end
$$;
reset role;

-- Account deletion still cascades through the lock (Bob + Dina).
delete from auth.users
 where id in ('22222222-2222-2222-2222-222222222222',
              '66666666-6666-6666-6666-666666666666');
do $$
begin
  if exists (select 1 from public.profiles
              where user_id in ('22222222-2222-2222-2222-222222222222',
                                '66666666-6666-6666-6666-666666666666'))
     or exists (select 1 from public.birth_date_locks
                 where user_id in ('22222222-2222-2222-2222-222222222222',
                                   '66666666-6666-6666-6666-666666666666')) then
    raise exception 'locked profile/lock survived account deletion';
  end if;
end
$$;

-- --- Catalog cache: no client access at all until a reader ships. ---
-- Fresh and expired rows alike must be invisible to anon and
-- authenticated; only the server-side writer (service_role) uses it.
insert into public.catalog_cache (source, cache_key, item_type, payload, expires_at)
values ('sanka', 'home', 'list', '{"items":[]}', now() + interval '1 hour'),
       ('sanka', 'stale', 'list', '{"items":[]}', now() - interval '1 hour');

set role anon;
do $$
begin
  begin
    perform count(*) from public.catalog_cache;
    raise exception 'anon read catalog_cache';
  exception when insufficient_privilege then
    null; -- expected: no select grant
  end;
  begin
    insert into public.catalog_cache (source, cache_key, item_type, payload, expires_at)
    values ('sanka', 'evil', 'list', '{}', now());
    raise exception 'anon wrote to catalog_cache';
  exception when insufficient_privilege then
    null; -- expected: no insert grant
  end;
end
$$;
reset role;

set role authenticated;
set request.jwt.claim.sub = '77777777-7777-7777-7777-777777777777';
do $$
begin
  begin
    perform count(*) from public.catalog_cache;
    raise exception 'authenticated read catalog_cache';
  exception when insufficient_privilege then
    null; -- expected: no select grant
  end;
end
$$;
reset role;

-- --- Size caps bind new writes (NOT VALID still enforces inserts). ---
do $$
begin
  begin
    insert into public.catalog_cache (source, cache_key, item_type, payload, expires_at)
    values ('sanka', 'huge', 'list',
            jsonb_build_object('blob', repeat('x', 3000000)),
            now() + interval '1 hour');
    raise exception 'oversized catalog payload accepted';
  exception when check_violation then
    null; -- expected: catalog_cache_payload_size
  end;
  begin
    update public.profiles
       set avatar_url = repeat('x', 1048577)
     where user_id = '77777777-7777-7777-7777-777777777777';
    raise exception 'oversized avatar_url accepted';
  exception when check_violation then
    null; -- expected: profiles_avatar_url_size
  end;
  begin
    update public.user_settings
       set app_settings_json = jsonb_build_object('blob', repeat('x', 40000))
     where user_id = '77777777-7777-7777-7777-777777777777';
    raise exception 'oversized app_settings_json accepted';
  exception when check_violation then
    null; -- expected: user_settings_app_settings_json_size
  end;
  begin
    insert into public.collections
      (user_id, item_id, item_type, bookshelf, title, cover_url)
    values ('77777777-7777-7777-7777-777777777777', 'novel-huge', 'novel',
            'READ', 'Huge Cover', repeat('x', 4097));
    raise exception 'oversized cover_url accepted';
  exception when check_violation then
    null; -- expected: collections_cover_url_size
  end;
  -- A normal-sized write still passes every cap.
  update public.profiles
     set avatar_url = 'https://example.test/avatar.jpg'
   where user_id = '77777777-7777-7777-7777-777777777777';
end
$$;

-- Signup with an over-cap full_name truncates instead of failing
-- inside the provisioning trigger.
insert into auth.users (id, raw_user_meta_data)
values ('99999999-9999-9999-9999-999999999999',
        jsonb_build_object('username', 'longname',
                           'full_name', repeat('n', 500)));
do $$
begin
  if (select char_length(display_name) from public.profiles
       where user_id = '99999999-9999-9999-9999-999999999999') <> 200 then
    raise exception 'long full_name was not truncated to the cap';
  end if;
end
$$;

select 'RLS TESTS PASSED' as result;
