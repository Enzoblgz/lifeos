-- LifeOS — pièces jointes des notes (photos, vidéos, dessins, mémos vocaux)
-- À exécuter dans le SQL Editor du projet (supabase.com → SQL Editor → coller → Run).
--
-- Bucket PRIVÉ : rien n'est lisible sans être connecté. Le cloisonnement se fait par le
-- chemin — chaque fichier vit sous `<user_id>/…`, et les règles ci-dessous comparent ce
-- premier dossier à l'utilisateur courant. Un compte ne peut donc ni lire ni écrire chez
-- un autre, même en devinant un nom de fichier.

insert into storage.buckets (id, name, public)
values ('media', 'media', false)
on conflict (id) do nothing;

-- storage.foldername(name) découpe le chemin : [1] = le dossier de tête = l'user_id.

drop policy if exists "media — lecture de ses propres fichiers" on storage.objects;
create policy "media — lecture de ses propres fichiers"
  on storage.objects for select
  to authenticated
  using (
    bucket_id = 'media'
    and (storage.foldername(name))[1] = auth.uid()::text
  );

drop policy if exists "media — dépôt dans son dossier" on storage.objects;
create policy "media — dépôt dans son dossier"
  on storage.objects for insert
  to authenticated
  with check (
    bucket_id = 'media'
    and (storage.foldername(name))[1] = auth.uid()::text
  );

-- L'app téléverse avec `x-upsert: true` (même contenu = même clé) : il faut donc le update.
drop policy if exists "media — remplacement dans son dossier" on storage.objects;
create policy "media — remplacement dans son dossier"
  on storage.objects for update
  to authenticated
  using (
    bucket_id = 'media'
    and (storage.foldername(name))[1] = auth.uid()::text
  )
  with check (
    bucket_id = 'media'
    and (storage.foldername(name))[1] = auth.uid()::text
  );

drop policy if exists "media — suppression dans son dossier" on storage.objects;
create policy "media — suppression dans son dossier"
  on storage.objects for delete
  to authenticated
  using (
    bucket_id = 'media'
    and (storage.foldername(name))[1] = auth.uid()::text
  );
