-- Execute in a dedicated SkyLens Supabase project using SQL Editor.
-- Re-runnable; does not erase data or expose service-only rows to browser clients.
create table if not exists public.skylens_documents (
  id text primary key,
  payload jsonb not null,
  version bigint not null default 0 check (version >= 0)
);
alter table public.skylens_documents enable row level security;
revoke all on public.skylens_documents from anon, authenticated;
grant select, insert, update, delete on public.skylens_documents to service_role;

-- Private buckets. Server proxies authenticated reads; public URLs are never enabled.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values
 ('skylens-staging-media', 'skylens-staging-media', false, 20971520, array['image/jpeg','audio/webm','audio/mp4','audio/ogg']),
 ('skylens-production-media', 'skylens-production-media', false, 20971520, array['image/jpeg','audio/webm','audio/mp4','audio/ogg'])
on conflict (id) do nothing;
