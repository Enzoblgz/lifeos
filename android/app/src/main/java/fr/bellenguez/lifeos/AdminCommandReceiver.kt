package fr.bellenguez.lifeos

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AdminCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Store.init(context)
        when (intent.action) {
            "fr.bellenguez.lifeos.RESET_STREAK" -> {
                Store.streak = 0
                Flash.show("Streak remis à 0")
            }
            "fr.bellenguez.lifeos.UNLOCK_SLEEP" -> {
                SleepManager.unlockNow(context)
            }
            "fr.bellenguez.lifeos.LOCK_SLEEP" -> {
                val unlockTime = Store.nextUnlockTimestamp()
                val sp = context.getSharedPreferences("lifeos", Context.MODE_PRIVATE)
                sp.edit()
                    .putString("closed_day_date", Store.dateKey(0))
                    .putLong("closed_day_time", System.currentTimeMillis())
                    .putLong("sleep_unlock_time", unlockTime)
                    .putBoolean("valid-${Store.dateKey(0)}", true)
                    .apply()
                SleepManager.scheduleUnlock(context)
                val sleepIntent = Intent(context, SleepActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                context.startActivity(sleepIntent)
                Flash.show("Sommeil activé")
            }
            "fr.bellenguez.lifeos.ALLOW_UPDATES" -> {
                val mins = intent.getIntExtra("duration", 15).coerceIn(1, 120)
                Store.setMaintenance(mins)
                Flash.show("Maintenance active : Play Store débloqué ($mins min)")
            }
            "fr.bellenguez.lifeos.DISALLOW_UPDATES" -> {
                Store.clearMaintenance()
                Flash.show("Maintenance terminée : Play Store rebloqué")
            }
        }
    }
}
