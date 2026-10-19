---
created: 2026-08-15
updated: 2026-08-15
---

# REPRENDRE LIFEOS — lis ce fichier en premier

> Projet **mis en pause le 15/08/2026** (rentrée PCSI Lakanal le 01/09). Rien n'est cassé,
> rien n'est en cours. Tout ce qui suit est écrit pour quelqu'un qui a **tout oublié**.

---

## 1. Où en est le projet, en trois phrases

LifeOS est un **launcher Android** qui remplace l'écran d'accueil et **verrouille le
téléphone** pendant un bloc de travail. La **v4.5** tourne sur le téléphone d'Enzo et est
stable. Le produit est **fini pour un usage personnel** ; ce qui reste à faire, c'est le
rendre publiable et le doter d'une vraie interface PC.

**La vision, si tu l'as perdue :** tester gratuitement pendant ~2 ans, avec quelques
utilisateurs qui donnent leur retour, PUIS seulement réfléchir à un modèle économique et
publier sur le Play Store. **Rien de payant avant.**

---

## 2. ⛔ À FAIRE AVANT TOUTE AUTRE CHOSE

### a) Sauvegarder le keystore — sinon le projet est mort

Le fichier **`android/lifeos-release.jks`** signe l'application. Son mot de passe est dans
**`ressource mdp.md`** (à la racine du projet, volontairement **hors git**).

> **Si tu perds ce fichier, tu ne pourras plus JAMAIS publier de mise à jour** : Google Play
> refuse toute app signée par une autre clé. Il faudrait republier sous un nouveau nom et
> perdre tous les utilisateurs. Ce n'est pas récupérable, il n'y a pas de support à contacter.

→ Copie `lifeos-release.jks` **et** le mot de passe dans un gestionnaire de mots de passe
(ou un disque externe). Aujourd'hui ils n'existent qu'ici, dans un dossier Google Drive.

⚠️ `ressource mdp.md` contient le mot de passe **en clair** et le dépôt GitHub est **public**.
Il a été ajouté au `.gitignore` le 15/08 (règle `*mdp*.md`). Vérifié : il n'est jamais parti.
**Ne jamais le renommer** sans re-vérifier `git check-ignore "le nouveau nom"`.

### b) ~~Historique git divergent~~ — RÉGLÉ le 15/08

Le local et GitHub avaient des historiques **sans ancêtre commun**. Réconcilié par une
**fusion** (`--allow-unrelated-histories -X ours`) et non par un `--force` : l'arbre local
est conservé à l'identique (diff vérifié vide) et l'historique GitHub reste rattaché comme
second parent. **Rien n'a été écrasé.** Poussé : `39f8594..84bfe39`.

La v4.5 est donc **en ligne**, avec la politique de confidentialité et la PWA.

### c) Le SQL est fait

`supabase/media.sql` **et** `supabase/account-deletion.sql` ont été exécutés dans le SQL
Editor. Rien à refaire de ce côté.

---

## 3. Ce qui marche aujourd'hui (v4.5, vérifié sur le téléphone)

| Domaine | État |
|---|---|
| Launcher, blocs du jour, focus + serment | ✅ solide, utilisé quotidiennement |
| PLAN : calendrier, récurrence perso (tous les N + jours précis) | ✅ |
| Agendas externes (Google/Samsung/Outlook) en lecture seule | ✅ fondus dans la journée |
| Notes : texte, listes, photo, dessin, mémo vocal | ✅ |
| Synchro Supabase (état clé par clé + médias) | ✅ |
| Compression des photos (1600 px / JPEG 80) | ✅ **jamais testée sur une vraie photo** |
| Visite guidée 21 pas, rejouable via STREAK | ✅ |
| Retours d'action (bandeau Flash, ~28 gestes) | ✅ |
| Suppression de compte (app + web) | ✅ code prêt, **jamais testée en vrai** |
| Site + version PC (plan, notes, streak) | ✅ |
| Version PC installable (PWA, marche sur iPhone) | ✅ non testée sur un iPhone |

---

## 4. La suite, dans l'ordre où je la ferais

### Étape 1 — Publier proprement (gratuit, quelques heures)

1. Régler le point 2b (push).
2. **Adresse courte** : ajouter chez le registrar un CNAME `lifeos` → `enzoblgz.github.io`,
   **puis** créer `docs/CNAME` contenant `lifeos.bellenguez.fr`.
   ⚠️ **Dans cet ordre** : créer le fichier avant l'enregistrement DNS coupe le site.
3. **GitHub Releases** au lieu de committer l'APK : aujourd'hui chaque version ajoute ~7 Mo
   à l'historique git, pour toujours. Et surtout, avec **Obtainium**, les testeurs reçoivent
   les mises à jour **automatiquement** — sans ça leurs retours porteront sur une version morte.
4. Un **QR code** vers l'APK sur la page (ordi → téléphone). Pas fait : `pip` était cassé,
   aucune bibliothèque QR disponible.

### Étape 2 — Play Store (25 $ UNE FOIS, pas par an)

Déjà prêts : suppression de compte, politique de confidentialité.
Restent :
- **formulaire Data safety** dans la console (déclarer : e-mail, contenu, médias ; aucune pub) ;
- **`targetSdk`** à monter (34 aujourd'hui) — vérifier le seuil exigé **dans la console**,
  il change chaque année en août ;
- **12 testeurs pendant 14 jours consécutifs** en test fermé avant d'accéder à la production
  (comptes personnels créés après nov. 2023). C'est du temps, pas de l'argent — et ça
  recoupe exactement ton objectif de retours utilisateurs : **lance-le tôt**.
- Déclarations à justifier : `QUERY_ALL_PACKAGES` (un launcher est un cas approuvé),
  `PACKAGE_USAGE_STATS`, `SYSTEM_ALERT_WINDOW`.
- ⚠️ **Le vrai risque de refus** : une app qui éjecte l'utilisateur des autres apps attire
  l'examen. Les apps de bien-être numérique passent, mais ce n'est pas automatique.

### Étape 3 — Interface PC solide

`docs/app/index.html` est un **fichier unique** qui a grossi organiquement. Il fait le job
mais ne tiendra pas un « gros développement ». Deux manques concrets et connus :
- il **ignore `ri`/`rd`** (la récurrence personnalisée) → il affiche ces blocs aux mauvais
  jours. **C'est le bug à corriger en premier** ;
- pas de gestion hors ligne.

### iOS — ne recommence pas à chercher

**Impossible tel quel, et ce n'est pas une question d'effort.** iOS interdit les trois
piliers : remplacer l'écran d'accueil, savoir quelle app est au premier plan, dessiner
par-dessus. Le seul équivalent (FamilyControls/Screen Time) exige une autorisation
spéciale d'Apple **et** les **99 $/an**, y compris pour TestFlight. Il n'existe aucun
chemin gratuit vers l'iPhone de quelqu'un d'autre.
→ La réponse iOS, c'est la **PWA** déjà en place : Safari → Partager → « Sur l'écran d'accueil ».

---

## 5. Commandes pour redémarrer

```bash
cd "/Users/enzobellenguez/My Drive/para/1-PROJETS/_en-pause/LifeOS/android"

gradle :app:assembleRelease      # ⚠️ pas de ./gradlew ici : gradle système
adb install -r app/build/outputs/apk/release/app-release.apk
adb logcat -s LifeOS             # traces de la synchro des médias
```

**Pièges déjà rencontrés, pour ne pas les redécouvrir :**
- `e: Daemon compilation failed: null` à chaque build → **repli du démon Kotlin, pas un
  échec**. Le build passe, les classes sont produites. Ignorer.
- Une capture d'écran **toute noire** ≠ plantage : le téléphone dort
  (`adb shell dumpsys power | grep mWakefulness`) → `adb shell input keyevent KEYCODE_WAKEUP`.
- **Toujours bumper `versionCode`** avant d'installer : sans ça Android ne voit pas de
  mise à jour.
- Vérifier que c'est bien le **téléphone** qui est branché (SM-A176B) : la tablette
  Galaxy Tab E est trop vieille (`INSTALL_FAILED_OLDER_SDK`, minSdk 26).

---

## 6. Où sont les choses

| | |
|---|---|
| Journal détaillé de tout ce qui a été fait | `para/MEMORY.md` §6, entrées du 30/07 au 06/08 |
| Historique produit version par version | `_contexte.md` (ce dossier, **hors git**) |
| Dépôt public | `github.com/Enzoblgz/lifeos` — Pages sert `docs/` |
| Site en ligne | `enzoblgz.github.io/lifeos/` |
| Backend | Supabase, projet `mpivoorbztrqzfbwqlfb` |
