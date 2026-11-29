package fr.bellenguez.lifeos

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

object SleepManager {
    const val ACTION_SLEEP_ALARM = "fr.bellenguez.lifeos.ACTION_SLEEP_ALARM"
    const val ACTION_FINISH_SLEEP = "fr.bellenguez.lifeos.ACTION_FINISH_SLEEP"
    private const val REQUEST_CODE = 5001

    fun scheduleUnlock(ctx: Context, targetMs: Long = Store.sleepUnlockTime()) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = getPendingIntent(ctx)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, targetMs, pi)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, targetMs, pi)
            }
        } catch (_: SecurityException) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, targetMs, pi)
            } catch (_: Exception) {}
        }
    }

    fun cancelUnlock(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(getPendingIntent(ctx))
    }

    fun rescheduleIfNeeded(ctx: Context) {
        if (Store.isDayClosed()) {
            scheduleUnlock(ctx)
        }
    }

    fun unlockNow(ctx: Context) {
        Store.clearDayClosed()
        cancelUnlock(ctx)

        // Rétablissement réseau au cas où le mode avion aurait été touché
        try {
            android.provider.Settings.Global.putInt(
                ctx.contentResolver,
                android.provider.Settings.Global.AIRPLANE_MODE_ON,
                0
            )
            ctx.sendBroadcast(Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED).putExtra("state", false))
        } catch (_: Exception) {}

        // Notifier la fermeture de l'activité Sleep
        ctx.sendBroadcast(Intent(ACTION_FINISH_SLEEP).setPackage(ctx.packageName))

        // Revenir sur le launcher déverrouillé
        val home = Intent(ctx, LauncherActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        ctx.startActivity(home)
        Flash.show("05:00 — Sommeil terminé")
    }

    private fun getPendingIntent(ctx: Context): PendingIntent {
        val intent = Intent(ctx, SleepUnlockReceiver::class.java).apply {
            action = ACTION_SLEEP_ALARM
        }
        return PendingIntent.getBroadcast(
            ctx,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

class SleepUnlockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Store.init(context)
        SleepManager.unlockNow(context)
    }
}
