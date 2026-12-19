-- Catalog cache for upstream content APIs (Sanka first).
-- The app reads cached catalog payloads from here instead of hammering the
-- upstream API (assumed limit 30 req/min, no SLA). Writes happen only from
-- server-side jobs using service_role; clients get read-only access to
-- fresh-enough rows. Payloads are untrusted upstream input: stored as-is in
-- jsonb, validated by the writer before insert, never executed.

create table public.catalog_cache (
  source text not null,
  cache_key text not null,
  item_type text not null check (item_type in ('novel', 'comic', 'list')),
  payload jsonb not null,
  fetched_at timestamptz not null default now(),
  expires_at timestamptz not null,
  primary key (source, cache_key)
);

create index catalog_cache_expires_idx
  on public.catalog_cache (expires_at);

alter table public.catalog_cache enable row level security;

revoke all on public.catalog_cache from public, anon, authenticated;
grant select on public.catalog_cache to anon, authenticated;

-- Public catalog data: anyone may read, nobody writes from the client.
create policy catalog_cache_select_public
  on public.catalog_cache
  for select
  to anon, authenticated
  using (true);
