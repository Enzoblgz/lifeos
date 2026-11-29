#!/usr/bin/env bash
set -e

ACTION="${1:-help}"
DURATION="${2:-15}"

case "$ACTION" in
    open)
        echo "🔓 Activation du mode maintenance (durée : ${DURATION} min)..."
        adb shell pm enable com.android.vending
        adb shell am broadcast -a fr.bellenguez.lifeos.ALLOW_UPDATES -n fr.bellenguez.lifeos/.AdminCommandReceiver --ei duration "${DURATION}" > /dev/null
        # Ouvre le Play Store sur la page de gestion des applications
        adb shell am start -a android.intent.action.VIEW -d "market://details?id=com.android.vending" > /dev/null 2>&1 || adb shell monkey -p com.android.vending 1 > /dev/null 2>&1
        echo "✅ Play Store activé et débloqué sur ton téléphone pour ${DURATION} minutes."
        echo "👉 Mets tes applications à jour, puis lance : ./maintenance.sh close"
        ;;
    close)
        echo "🔒 Fermeture de la maintenance..."
        adb shell pm disable-user --user 0 com.android.vending
        adb shell am broadcast -a fr.bellenguez.lifeos.DISALLOW_UPDATES -n fr.bellenguez.lifeos/.AdminCommandReceiver > /dev/null
        adb shell input keyevent KEYCODE_HOME
        echo "✅ Play Store re-bloqué et désactivé. Téléphone protégé."
        ;;
    install)
        APK="$2"
        if [ -z "$APK" ] || [ ! -f "$APK" ]; then
            echo "❌ Erreur : fichier APK introuvable : $APK"
            echo "Usage: ./maintenance.sh install chemin/vers/fichier.apk"
            exit 1
        fi
        echo "📦 Installation / mise à jour directe de : $APK"
        adb install -r "$APK"
        echo "✅ Application installée avec succès."
        ;;
    unlock-sleep)
        echo "☀️ Déverrouillage forcé du mode Sommeil..."
        adb shell am broadcast -a fr.bellenguez.lifeos.UNLOCK_SLEEP -n fr.bellenguez.lifeos/.AdminCommandReceiver > /dev/null
        echo "✅ Sommeil déverrouillé."
        ;;
    *)
        echo "Commandes de gestion LifeOS depuis ton Mac :"
        echo "  ./maintenance.sh open [minutes]   -> Débloque le Play Store temporairement (défaut : 15 min)"
        echo "  ./maintenance.sh close            -> Re-bloque et désactive immédiatement le Play Store"
        echo "  ./maintenance.sh install <apk>    -> Met à jour directement une app via son APK sans Play Store"
        echo "  ./maintenance.sh unlock-sleep     -> Déverrouille le mode Sommeil si besoin"
        ;;
esac
