package fr.bellenguez.lifeos

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * Gardien anti-téléchargement et anti-installation d'applications.
 * Interdit strictement le Play Store, les stores alternatifs et l'installateur d'APK.
 */
object InstallGuard {

    val FORBIDDEN_PACKAGES = setOf(
        "com.android.vending",                  // Google Play Store
        "com.sec.android.app.samsungapps",      // Samsung Galaxy Store
        "com.google.android.packageinstaller",  // Android Package Installer (APK)
        "com.android.packageinstaller",         // AOSP Package Installer
        "com.samsung.android.packageinstaller", // Samsung Package Installer
        "com.samsung.android.themestore",      // Galaxy Themes Store
        "com.samsung.android.kidsinstaller"
    )

    fun isForbidden(pkg: String?): Boolean {
        if (pkg == null) return false
        if (pkg in FORBIDDEN_PACKAGES) return true
        val lower = pkg.lowercase()
        return lower.contains("packageinstaller") || lower.contains("vending")
    }

    fun isSleepAllowed(pkg: String?): Boolean {
        if (pkg == null) return false
        val p = pkg.lowercase()

        // 1. Android core & UI système (clavier, barre d'état, volume, popups système)
        if (p == "com.android.systemui" || p == "android" ||
            p.contains("keyboard") || p.contains("inputmethod") || p.contains("honeyboard") ||
            p.contains("permissioncontroller")
        ) return true

        // 2. Horloge & Alarme
        if (p == "com.sec.android.app.clockpackage" ||
            p == "com.samsung.android.app.clockpack" ||
            p == "com.google.android.deskclock" ||
            p == "com.android.deskclock" ||
            p.contains("clock") || p.contains("alarm")
        ) return true

        // 3. Paramètres
        if (p == "com.android.settings" ||
            p == "com.samsung.android.settingshelper" ||
            p == "com.android.settings.intelligence" ||
            p == "com.sec.modem.settings" ||
            p == "com.sec.usbsettings" ||
            p == "com.android.providers.settings" ||
            p == "com.samsung.advp.imssettings" ||
            p == "com.samsung.android.biometrics.app.setting" ||
            p.contains("settings")
        ) return true

        // 4. AnkiDroid
        if (p == "com.ichi2.anki") return true

        // 5. Banxo (Caisse d'Épargne)
        if (p == "com.caisseepargne.android.mobilebanking" ||
            p.contains("banxo") || p.contains("caisseepargne")
        ) return true

        // 6. Revolut
        if (p.startsWith("com.revolut.")) return true

        // 7. Caméra
        if (p == "com.sec.android.app.camera" || p == "com.google.android.GoogleCamera" ||
            p == "com.android.camera" || p == "com.android.camera2" ||
            (p.contains("camera") && !p.contains("snap"))
        ) return true

        // 8. Elsa Speak
        if (p == "us.nobarriers.elsa") return true

        // 9. Keep Notes
        if (p == "com.google.android.keep" || p == "com.samsung.android.app.notes") return true

        // 10. Téléphone & Appels d'urgence
        if (p == "com.samsung.android.dialer" ||
            p == "com.google.android.dialer" ||
            p == "com.android.dialer" ||
            p == "com.android.phone" ||
            p == "com.sec.phone" ||
            p.contains("dialer") ||
            p.contains("incall") ||
            p.contains("telecom") ||
            p.contains("emergency")
        ) return true

        // 11. Messages (SMS / RCS)
        if (p == "com.google.android.apps.messaging" ||
            p == "com.samsung.android.messaging" ||
            p == "com.android.mms" ||
            p == "com.samsung.android.messageguardsync" ||
            p.contains("messaging") || p.contains("mms")
        ) return true

        // 12. WhatsApp
        if (p.startsWith("com.whatsapp")) return true

        return false
    }

    fun isClockOrAlarm(pkg: String?): Boolean = isSleepAllowed(pkg)

    /** Désactive le partage de connexion (Hotspot Wifi / Tethering).
     *  Ne coupe pas le réseau mobile ni le Wifi afin de permettre le bon
     *  fonctionnement des applications de base autorisées (WhatsApp, Banxo, etc.). */
    fun disableTetheringAndNetwork(ctx: Context) {
        val app = ctx.applicationContext

        // 1. Coupe Tethering via service "tethering" si présent
        try {
            val tm = app.getSystemService("tethering")
            tm?.javaClass?.getMethod("stopTethering", Int::class.javaPrimitiveType)?.invoke(tm, 0)
        } catch (_: Exception) {}

        // 2. Coupe Wifi Hotspot via WifiManager (reflection)
        try {
            val wm = app.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            wm?.javaClass?.getMethod("setWifiApEnabled", android.net.wifi.WifiConfiguration::class.java, Boolean::class.javaPrimitiveType)?.invoke(wm, null, false)
        } catch (_: Exception) {}

        // 3. Désactive le Hotspot dans les settings système
        try {
            android.provider.Settings.Global.putInt(app.contentResolver, "softap_wifi_enabled", 0)
            android.provider.Settings.Global.putInt(app.contentResolver, "tethered_config_state", 0)
        } catch (_: Exception) {}
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isStarted = false

    fun start(context: Context) {
        if (isStarted) return
        isStarted = true

        val appContext = context.applicationContext
        val thread = Thread {
            var lastBlockedTime = 0L
            while (true) {
                try {
                    Thread.sleep(300)

                    // 1. Surveillance du mode Sommeil (Journée fermée)
                    if (Store.isDayClosed()) {
                        val fg = getForegroundPackage(appContext)
                        if (fg != null && fg != appContext.packageName && !isSleepAllowed(fg)) {
                            val sleepIntent = Intent(appContext, SleepActivity::class.java).apply {
                                addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                                )
                            }
                            appContext.startActivity(sleepIntent)
                        }
                    }

                    // 2. Surveillance anti-installation et anti-stores
                    if (!Store.isMaintenanceActive()) {
                        val fg = getForegroundPackage(appContext)
                        if (isForbidden(fg)) {
                            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                                addCategory(Intent.CATEGORY_HOME)
                                addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                                )
                            }
                            appContext.startActivity(homeIntent)

                            val now = System.currentTimeMillis()
                            if (now - lastBlockedTime > 2000L) {
                                lastBlockedTime = now
                                mainHandler.post {
                                    Flash.show("Téléchargement d'applications strictement interdit")
                                }
                            }
                        }
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {}
            }
        }
        thread.name = "LifeOS-InstallGuard"
        thread.isDaemon = true
        thread.start()
    }

    fun getForegroundPackage(ctx: Context): String? {
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - 3000, now) ?: return null
        var pkg: String? = null
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) pkg = e.packageName
        }
        return pkg
    }
}
