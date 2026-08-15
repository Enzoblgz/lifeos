-- LifeOS — suppression de compte par l'utilisateur lui-même
-- À exécuter dans le SQL Editor du projet (supabase.com → SQL Editor → coller → Run).
--
-- POURQUOI CETTE FONCTION PLUTÔT QU'UN APPEL DIRECT
-- Supprimer une ligne de `auth.users` demande les droits d'administration (service_role).
-- Cette clé ne doit JAMAIS se trouver dans l'app Android ni dans la page web : elle est
-- lisible par n'importe qui décompile l'APK ou ouvre l'inspecteur, et elle donne accès aux
-- données de TOUS les comptes. On expose donc une fonction `security definer` : elle
-- s'exécute avec les droits de son propriétaire, mais ne peut effacer que `auth.uid()`,
-- c'est-à-dire l'appelant. Impossible de supprimer le compte d'un autre.
--
-- Exigence Google Play (depuis 2023) : toute app permettant de créer un compte doit offrir
-- sa suppression dans l'app ET à une adresse web publique.

create or replace function public.delete_own_account()
returns void
language plpgsql
security definer
set search_path = public, auth, storage
as $$
declare
  uid uuid := auth.uid();
begin
  if uid is null then
    raise exception 'Aucun utilisateur connecté.';
  end if;

  -- 1. l'état applicatif (blocs, notes, streak…)
  delete from public.user_state where user_id = uid;

  -- 2. les pièces jointes : elles vivent sous « <user_id>/… » dans le bucket `media`
  delete from storage.objects
   where bucket_id = 'media'
     and (storage.foldername(name))[1] = uid::text;

  -- 3. le compte lui-même — en dernier, sinon auth.uid() serait déjà perdu
  delete from auth.users where id = uid;
end;
$$;

revoke all on function public.delete_own_account() from public, anon;
grant execute on function public.delete_own_account() to authenticated;
