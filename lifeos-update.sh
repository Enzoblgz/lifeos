#!/usr/bin/env bash
set -e

echo "=========================================="
echo "      🚀 LifeOS — Mise à jour globale     "
echo "=========================================="

# 1. Vérification du téléphone
echo "📱 Vérification de la connexion du téléphone..."
if ! adb get-state >/dev/null 2>&1; then
    echo "⏳ En attente de connexion du téléphone via USB..."
    echo "👉 Branche le téléphone et assure-toi que l'écran est déverrouillé."
    adb wait-for-device
fi

echo "🔓 Réveil du téléphone et activation temporaire du Play Store..."
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
adb shell pm enable com.android.vending >/dev/null 2>&1
adb shell am broadcast -a fr.bellenguez.lifeos.ALLOW_UPDATES -n fr.bellenguez.lifeos/.AdminCommandReceiver --ei duration 15 >/dev/null 2>&1

echo "🌐 Ouverture du Play Store sur la page des mises à jour..."
adb shell am start -a android.intent.action.VIEW -d "https://play.google.com/apps" >/dev/null 2>&1 || \
adb shell monkey -p com.android.vending 1 >/dev/null 2>&1

# Attendre le chargement de l'interface
sleep 2

# Recherche automatique du bouton "Tout mettre à jour"
echo "🔍 Recherche du bouton 'Tout mettre à jour'..."
TMP_XML="/tmp/lifeos_playstore_ui.xml"
adb shell uiautomator dump /data/local/tmp/uidump.xml >/dev/null 2>&1 || true
adb pull /data/local/tmp/uidump.xml "$TMP_XML" >/dev/null 2>&1 || true

COORDS=$(python3 - "$TMP_XML" << 'EOF'
import sys, re, xml.etree.ElementTree as ET

xml_file = sys.argv[1] if len(sys.argv) > 1 else ""
try:
    tree = ET.parse(xml_file)
    root = tree.getroot()
except Exception:
    sys.exit(0)

# 1. Chercher un bouton ou texte "Tout mettre à jour" / "Update all"
target_regex = re.compile(r'tout mettre à jour|mettre à jour tout|update all|tout màj', re.IGNORECASE)

found_bounds = None
for node in root.iter('node'):
    text = node.attrib.get('text', '')
    desc = node.attrib.get('content-desc', '')
    combined = f"{text} {desc}".strip()
    if target_regex.search(combined):
        found_bounds = node.attrib.get('bounds')
        break

if not found_bounds:
    # Chercher "Mettre à jour" seul si pas de "tout"
    single_regex = re.compile(r'^mettre à jour$|^update$', re.IGNORECASE)
    for node in root.iter('node'):
        text = node.attrib.get('text', '')
        desc = node.attrib.get('content-desc', '')
        combined = f"{text} {desc}".strip()
        if single_regex.search(combined):
            found_bounds = node.attrib.get('bounds')
            break

if found_bounds:
    # format: [x1,y1][x2,y2]
    m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', found_bounds)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        cx = (x1 + x2) // 2
        cy = (y1 + y2) // 2
        print(f"{cx} {cy}")
EOF
)

if [ -n "$COORDS" ]; then
    CX=$(echo "$COORDS" | awk '{print $1}')
    CY=$(echo "$COORDS" | awk '{print $2}')
    echo "🎯 Clic automatique sur 'Tout mettre à jour' (position: $CX, $CY)..."
    adb shell input tap "$CX" "$CY"
    echo "✅ Téléchargement des mises à jour lancé !"
else
    echo "ℹ️  Bouton automatique non détecté directement (ou applications déjà à jour)."
    echo "👉 Si des mises à jour sont disponibles sur l'écran, clique sur 'Tout mettre à jour'."
fi

echo ""
echo "--------------------------------------------------------"
echo "Les mises à jour se téléchargent en arrière-plan."
echo "Appuie sur [ENTRÉE] dès que tu veux reverrouiller le Play Store"
echo "(ou laisse faire : le gardien se réactivera seul dans 15 min)."
echo "--------------------------------------------------------"

if [ "$1" != "--auto" ]; then
    read -r -p "Appuie sur Entrée pour re-verrouiller : "
else
    sleep 5
fi

echo "🔒 Verrouillage et désactivation du Play Store..."
adb shell pm disable-user --user 0 com.android.vending >/dev/null 2>&1
adb shell am broadcast -a fr.bellenguez.lifeos.DISALLOW_UPDATES -n fr.bellenguez.lifeos/.AdminCommandReceiver >/dev/null 2>&1
adb shell input keyevent KEYCODE_HOME >/dev/null 2>&1

echo "✨ Téléphone 100% sécurisé et protégé. Terminé !"
