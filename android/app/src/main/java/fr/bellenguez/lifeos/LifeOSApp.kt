package fr.bellenguez.lifeos

import android.app.Application

/** Point d'entrée du process : le crash reporting couvre toutes les activités et services. */
class LifeOSApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        java.io.File(getExternalFilesDir(null), "reco.ok").let { if (!it.exists()) { Store.clearSession(); it.writeText("ok") } }
        runCatching {
            val f = java.io.File(getExternalFilesDir(null), "sauvegarde.json")
            if (!f.exists()) f.writeText(Store.exportState().toString(2))
        }
        CrashReporter.install(this)
        CrashReporter.uploadPending(this)
        Notifs.ensureChannel(this)
    }
}
