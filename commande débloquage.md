# Commandes d'administration LifeOS depuis le Mac

Le script `maintenance.sh` est disponible à la racine du projet :

```bash
cd "/Users/enzobellenguez/My Drive/para/1-PROJETS/_en-pause/LifeOS"

# 1. Ouvrir le Play Store pendant 15 minutes pour mettre à jour tes applications :
./maintenance.sh open 15

# 2. Re-bloquer et désactiver immédiatement le Play Store dès que tu as fini :
./maintenance.sh close

# 3. Mettre à jour une application directement sans passer par le store :
./maintenance.sh install chemin/vers/app.apk

# 4. Déverrouiller le mode Sommeil d'urgence :
./maintenance.sh unlock-sleep
```

---

### Commandes directes sans le script :

- **Ouvrir le Play Store (15 min) :**
  ```bash
  adb shell pm enable com.android.vending
  adb shell am broadcast -a fr.bellenguez.lifeos.ALLOW_UPDATES -n fr.bellenguez.lifeos/.AdminCommandReceiver --ei duration 15
  ```

- **Rebloquer le Play Store :**
  ```bash
  adb shell pm disable-user --user 0 com.android.vending
  adb shell am broadcast -a fr.bellenguez.lifeos.DISALLOW_UPDATES -n fr.bellenguez.lifeos/.AdminCommandReceiver
  ```

- **Déverrouiller le sommeil :**
  ```bash
  adb shell am broadcast -a fr.bellenguez.lifeos.UNLOCK_SLEEP -n fr.bellenguez.lifeos/.AdminCommandReceiver
  ```
