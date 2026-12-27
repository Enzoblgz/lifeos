package fr.bellenguez.lifeos

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Publie les agendas cochés dans le PLAN vers la clé synchronisée `ext_events`,
 * pour que la version Mac les affiche (lecture seule, -7 à +60 jours).
 * Le téléphone est la seule source : le Mac n'écrit jamais cette clé.
 */
object CalPublish {
    private const val KEY = "ext_events"
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val EPOCH_JULIAN = 2440588

    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        Thread {
            try {
                if (!CalSync.granted(app)) return@Thread
                // Toujours lire le serveur avant de pousser, pour ne pas écraser le Mac.
                Supa.pollAndPull()
                val next = read(app) ?: return@Thread
                val prev = Store.rawString(KEY)
                if (next == prev || (prev == null && next == "[]")) return@Thread
                Store.putRaw(KEY, next)
                // L'horodatage de la clé est posé sur le thread principal : pousser après lui.
                Handler(Looper.getMainLooper()).post { Thread { Supa.tryPush() }.start() }
            } catch (e: Exception) {
                Log.w("LifeOS", "CalPublish", e)
            }
        }.start()
    }

    /** null = lecture impossible (on garde alors ce qui est déjà publié). */
    private fun read(ctx: Context): String? {
        val ids = Store.syncedCalendars().mapNotNull { it.toLongOrNull() }
        if (ids.isEmpty()) return "[]"
        val now = System.currentTimeMillis()
        val from = now - 7 * DAY_MS
        val to = now + 60 * DAY_MS
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(from.toString()).appendPath(to.toString()).build()
        val cols = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.START_DAY,
            CalendarContract.Instances.END_DAY,
            CalendarContract.Instances.START_MINUTE,
            CalendarContract.Instances.END_MINUTE,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME
        )
        val where = CalendarContract.Instances.CALENDAR_ID + " IN (" + ids.joinToString(",") + ")"
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val hour = SimpleDateFormat("H'h'mm", Locale.FRANCE)
        val out = mutableListOf<Triple<String, Int, JSONObject>>()
        val cursor = ctx.contentResolver.query(uri, cols, where, null, null) ?: return null
        cursor.use { c ->
            while (c.moveToNext()) {
                val title = (c.getString(0) ?: "(sans titre)").trim()
                val begin = c.getLong(1)
                val end = c.getLong(2)
                val allDay = c.getInt(3) == 1
                val first = c.getInt(4)
                var last = c.getInt(5)
                if (!allDay && last > first && c.getInt(7) == 0) last-- // finit à minuit pile
                val minute = if (allDay) -1 else c.getInt(6)
                val time = when {
                    allDay -> ""
                    end > begin && end - begin < DAY_MS ->
                        hour.format(Date(begin)) + "–" + hour.format(Date(end))
                    else -> hour.format(Date(begin))
                }
                for (j in first..last) {
                    val d = day.format(Date((j - EPOCH_JULIAN) * DAY_MS))
                    val m = if (j == first) minute else -1
                    out += Triple(d, m, JSONObject()
                        .put("day", d)
                        .put("t", if (j == first) time else "")
                        .put("n", title)
                        .put("cal", c.getString(8) ?: ""))
                }
            }
        }
        val json = JSONArray()
        out.sortedWith(compareBy({ it.first }, { it.second }, { it.third.optString("n") }))
            .forEach { json.put(it.third) }
        return json.toString()
    }
}
