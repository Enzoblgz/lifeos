# Comment push sur tel

Procédure pour compiler et installer les mises à jour de **LifeOS** depuis le MacBook Air vers le téléphone Android connecté (`SM-A176B`) en mode **Release**.

## 1. Se placer au bon endroit
Depuis le Terminal, assure-toi d'être à la racine du projet `LifeOS` :

```bash
cd ~/My\ Drive/para/1-PROJETS/_en-pause/LifeOS
```

Vérifie que le téléphone est bien connecté en `device` :

```bash
adb devices
```

## 2. Compiler et installer en Release
Depuis la racine `LifeOS`, lance la restauration des fichiers nécessaires (`Store.kt` et `Supa.kt`), le nettoyage des dossiers de build et l'installation Release :

```bash
git checkout HEAD -- android/app/src/main/java/fr/bellenguez/lifeos/Store.kt android/app/src/main/java/fr/bellenguez/lifeos/Supa.kt && rm -rf android/app/build android/build && gradle -p android installRelease --rerun-tasks
```

## 3. Résoudre `INSTALL_FAILED_VERSION_DOWNGRADE`
Si l'installation échoue parce que le téléphone a déjà un `versionCode` supérieur (par exemple `25` alors que le build est à `20`), incrémente `versionCode` dans `android/app/build.gradle.kts` puis relance `installRelease` :

```bash
python3 - << 'EOF' && gradle -p android installRelease
from pathlib import Path
import re

p = Path("android/app/build.gradle.kts")
text = p.read_text(encoding="utf-8")
new_text, n = re.subn(r'\bversionCode\s*=\s*\d+', 'versionCode = 26', text, count=1)
if n == 0:
    raise SystemExit("versionCode introuvable dans android/app/build.gradle.kts")
p.write_text(new_text, encoding="utf-8")
print("versionCode mis à jour vers 26")
EOF
```

*(Pense à augmenter `26` à chaque nouvelle installation si le téléphone a déjà ce `versionCode`.)*

## 4. Points à garder en tête
- **Chemin Git** : lance toujours les commandes `git checkout HEAD -- android/...` depuis la racine `LifeOS` avec le préfixe `android/`, sinon Git renvoie `pathspec ... did not match`.
- **Java 26.0.1** : le compilateur Kotlin peut signaler des problèmes de cache ou basculer sans daemon Kotlin (`Using fallback strategy: Compile without Kotlin daemon`) ; vider `android/app/build` et `android/build` permet en général de poursuivre jusqu'à l'installation.
- **Ne pas confondre avec `lifeos-update.sh`** : ce script concerne la gestion du Play Store (`com.android.vending`), pas la compilation et l'installation de **LifeOS** sur le téléphone.