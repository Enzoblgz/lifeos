---
created: 2026-12-28
updated: 2026-12-28
---
# Comment push sur tel

Procédure complète pour compiler, patcher si nécessaire, installer et vérifier les mises à jour de **LifeOS** depuis le MacBook Air vers le téléphone Android connecté (**SM-A176B**, Android 17, serial `RZGL22MQ41B`) en mode **Release**[span_1](start_span)[span_1](end_span).

## 1. Prérequis, emplacement et garde-fous
Depuis le Terminal, place-toi à la racine du projet `LifeOS`[span_2](start_span)[span_2](end_span) :

```bash
cd ~/My\ Drive/para/1-PROJETS/_en-pause/LifeOS
```

Vérifie la connexion ADB (`device`, pas `unauthorized` ni `offline`)[span_3](start_span)[span_3](end_span) :

```bash
adb devices
```

Avant toute restauration ou patch massif, vérifie l'état Git et la présence d'un backup local (ex. `~/Desktop/LifeOS-android-backup-YYYYMMDD-HHMM`) :

```bash
git status -s
ls -ld ~/Desktop/LifeOS-android-backup-* 2>/dev/null || true
```

## 2. Restaurer les fichiers de référence si besoin
Si `Store.kt` ou `Supa.kt` ont été altérés ou écrasés, restaure-les depuis `HEAD` avant de compiler[span_4](start_span)[span_4](end_span) :

```bash
git checkout HEAD -- android/app/src/main/java/fr/bellenguez/lifeos/Store.kt android/app/src/main/java/fr/bellenguez/lifeos/Supa.kt
```

## 3. Patcher `LauncherActivity.kt` (exemple : menu d'ajout rapide `+`)
Avant de modifier `LauncherActivity.kt`, inspecte la zone exacte (ex. bouton `+` et `showQuickAddSheet` autour de la ligne 956) :

```bash
nl -ba android/app/src/main/java/fr/bellenguez/lifeos/LauncherActivity.kt | sed -n '948,975p'
grep -n -E "showQuickAddMenu|showQuickAddSheet" android/app/src/main/java/fr/bellenguez/lifeos/LauncherActivity.kt
```

Règles de patch appliquées dans ce chat :
- Déclarer `var showQuickAddMenu by remember { mutableStateOf(false) }` à côté de `showQuickAddSheet`.
- Réinitialiser `showQuickAddMenu = false` sur `homeSignal` en même temps que `showQuickAddSheet = false`.
- Sur le clic du bouton `+` (avec `HapticFeedbackType.LongPress`), ouvrir `showQuickAddMenu = true`.
- Afficher un `LifeBottomSheet` de choix (`Note rapide`, `Bloc` -> `showQuickAddSheet = true`) juste avant `if (showQuickAddSheet)`.
- Éviter les `split` rigides sur le fichier : cibler des ancres précises et vérifier l'absence de doublons.

## 4. Compiler et installer en Release
Nettoyage complet + compilation/installation Release (`--console=plain` pour des logs lisibles)[span_5](start_span)[span_5](end_span) :

```bash
rm -rf android/app/build android/build && gradle -p android installRelease --rerun-tasks --console=plain
```

Rebuild incrémental après un bump de `versionCode` :

```bash
gradle -p android installRelease --console=plain
```

## 5. Résoudre `INSTALL_FAILED_VERSION_DOWNGRADE` (méthode générale)
Android refuse l'APK si son `versionCode` est inférieur ou égal à celui déjà installé[span_6](start_span)[span_6](end_span). Comme la valeur exacte dépend du téléphone et du dernier build, la règle générale est :

1. Lire le `versionCode` installé sur l'appareil (`dumpsys package`) et celui dans `android/app/build.gradle.kts`[span_7](start_span)[span_7](end_span).
2. Calculer `next_code = max(installed_code, gradle_code) + 1`.
3. Mettre à jour `versionCode = <next_code>` dans `android/app/build.gradle.kts` puis relancer `installRelease`[span_8](start_span)[span_8](end_span).

```bash
SERIAL="RZGL22MQ41B"
INSTALLED_VC=$(adb -s "$SERIAL" shell dumpsys package fr.bellenguez.lifeos 2>/dev/null | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -n 1)
INSTALLED_VC=${INSTALLED_VC:-0}

python3 - "$INSTALLED_VC" << 'EOF'
import re, sys
from pathlib import Path

installed = int(sys.argv[1])
p = Path("android/app/build.gradle.kts")
text = p.read_text(encoding="utf-8")
m = re.search(r'\bversionCode\s*=\s*(\d+)', text)
if not m:
    raise SystemExit("versionCode introuvable dans android/app/build.gradle.kts")
current = int(m.group(1))
next_vc = max(installed, current) + 1
new_text = re.sub(r'\bversionCode\s*=\s*\d+', f'versionCode = {next_vc}', text, count=1)
p.write_text(new_text, encoding="utf-8")
print(f"installed={installed}, gradle={current} -> versionCode = {next_vc}")
EOF

gradle -p android installRelease --console=plain
```

*(Si aucun appareil n'est branché, `INSTALLED_VC` vaut `0` et le script fait simplement `current + 1`.)*

## 6. Lancer et vérifier l'installation
`monkey -c android.intent.category.LAUNCHER` peut renvoyer `No activities found to run` si l'activité n'expose pas ce filtre. Vérifie le paquet et les logs :

```bash
adb -s RZGL22MQ41B shell dumpsys package fr.bellenguez.lifeos | grep -E "versionCode|versionName|firstInstallTime|lastUpdateTime"
adb -s RZGL22MQ41B logcat -d -t 50 | grep -iE "fatal|androidruntime|lifeos" || true
```

Lancement explicite de `LauncherActivity` :

```bash
adb -s RZGL22MQ41B shell am start -n fr.bellenguez.lifeos/.LauncherActivity
```

## 7. Erreurs Kotlin, UI Compose et checklist design
- **JSON nullable** : ne pas appeler `.put(...)` / `.getJSONArray(...)` directement sur un `JSONObject?` ; utiliser un garde-fou (`val targetFolder = folder ?: return` et `?.put(...)`).
- **Coroutines Compose** : utiliser `rememberCoroutineScope()` + `scope.launch { withContext(Dispatchers.IO) { ... } }` (`import kotlinx.coroutines.launch`), jamais un `launch` nu hors scope.
- **Gradle & Manifest** : vérifier BOM Material 3, `icons-extended`, `compileSdk`, thème de démarrage sans flash blanc dans `AndroidManifest.xml`.
- **Thème & gestes** : `LifeOSTheme` (imports dédupliqués), `enableEdgeToEdge()`, `LifeCard`, haptique, `LifeBottomSheet` dans `HomeGrid` / `HomeEditor` ; tester status bar, gestes, clavier IME et haptique.

## 8. Points à garder en tête
- **Chemin Git** : toujours lancer `git checkout HEAD -- android/...` depuis la racine `LifeOS` avec `android/` (`pathspec ... did not match` sinon)[span_9](start_span)[span_9](end_span).
- **Java 26.0.1 / Daemon Kotlin** : `IllegalArgumentException: 26.0.1` peut déclencher `Using fallback strategy: Compile without Kotlin daemon`[span_10](start_span)[span_10](end_span). Vider `android/app/build` et `android/build` suffit souvent ; sinon vérifier `java -version`, `org.gradle.java.home` dans `gradle.properties` ou arrêter les daemons[span_11](start_span)[span_11](end_span).
- **Warnings non bloquants** : compatibilité Gradle 10 et dépréciations (`MOVE_TO_FOREGROUND`, `WifiConfiguration`, `updateAppWidgetSize`).
- **Ne pas confondre avec `lifeos-update.sh`** : concerne la gestion du Play Store (`com.android.vending`), pas le push de **LifeOS**[span_12](start_span)[span_12](end_span) ; respecter les règles `InstallGuard` / `lifeos-update.sh`.
