package fr.bellenguez.lifeos

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * CALENDRIERS DU TÉLÉPHONE — lecture seule.
 *
 * Android expose déjà, via un unique fournisseur local (`CalendarContract`), TOUS les
 * calendriers synchronisés sur l'appareil : Google Agenda, Samsung, Outlook, abonnements
 * ICS… Pas d'API Google, pas d'OAuth, pas de réseau — juste `READ_CALENDAR`.
 *
 * Choix d'architecture : on **reflète**, on n'importe pas.
 * Copier ces événements dans le blob `events` obligerait à aplatir les RRULE de Google
 * (BYDAY, UNTIL, COUNT, occurrences déplacées ou annulées) sur les 4 récurrences de LifeOS
 * (`none/daily/weekly/monthly`) — perte d'information et jours faux. La table `Instances`
 * fait ce travail elle-même : on lui demande une plage de dates, elle renvoie les
 * occurrences concrètes, exceptions comprises. Moins de code ET plus juste.
 *
 * Conséquences assumées :
 * - ces événements ne sont pas modifiables depuis LifeOS (ils vivent dans leur app) ;
 * - ils ne sont pas cochables et ne comptent pas dans le streak — ce sont des
 *   rendez-vous, pas des blocs qu'on s'engage à faire ;
 * - ils ne partent pas dans Supabase, donc la version PC ne les voit pas.
 */
object CalSync {

    /** Un calendrier déclaré sur le téléphone. */
    data class Cal(val id: String, val name: String, val account: String)

    /** Une occurrence concrète, déjà mise au format LifeOS. */
    data class Ext(
        val id: Long,
        val title: String,
        /** "9h00" ou "9h00–10h30" ; vide si journée entière. */
        val time: String,
        /** Minutes depuis minuit — sert au tri. Journée entière = -1 (en tête). */
        val startMin: Int,
        val allDay: Boolean,
        val calendar: String,
        /** Jour de l'occurrence, "yyyy-MM-dd". */
        val day: String
    )

    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun granted(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    /** Tous les calendriers du téléphone, à cocher un par un dans le PLAN. */
    fun calendars(ctx: Context): List<Cal> {
        if (!granted(ctx)) return emptyList()
        val cols = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME
        )
        val out = mutableListOf<Cal>()
        try {
            ctx.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI, cols, null, null,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME + " ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0).toString()
                    val name = c.getString(1) ?: c.getString(2) ?: "?"
                    out += Cal(id, name, c.getString(2) ?: "")
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("LifeOS", "CalSync.calendars", e)
        }
        return out.distinctBy { it.id }
    }

    /** Les occurrences d'un jour ("yyyy-MM-dd"), calendriers cochés uniquement. */
    fun on(ctx: Context, dateKey: String): List<Ext> {
        val start = dayStart(dateKey) ?: return emptyList()
        return between(ctx, start, start + DAY_MS)
    }

    /**
     * Les jours occupés d'une plage, pour la pastille de la grille du mois.
     * Une seule requête pour tout le mois — pas une par case.
     */
    fun busyDays(ctx: Context, fromKey: String, toKeyExclusive: String): Set<String> {
        val from = dayStart(fromKey) ?: return emptySet()
        val to = dayStart(toKeyExclusive) ?: return emptySet()
        return between(ctx, from, to).map { it.day }.toSet()
    }

    private fun between(ctx: Context, from: Long, to: Long): List<Ext> {
        val ids = Store.syncedCalendars()
        if (!granted(ctx) || ids.isEmpty()) return emptyList()

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(from.toString())
            .appendPath(to.toString())
            .build()
        val cols = arrayOf(
            CalendarContract.Instances._ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Instances.CALENDAR_ID
        )
        // CALENDAR_ID est un entier : on valide les ids en Long avant de les écrire dans la
        // clause (aucune chaîne libre n'atteint le SQL) plutôt que de lier des `?` en texte,
        // qui dépendrait de l'affinité de type de SQLite.
        val list = ids.mapNotNull { it.toLongOrNull() }
        if (list.isEmpty()) return emptyList()
        val where = CalendarContract.Instances.CALENDAR_ID +
            " IN (" + list.joinToString(",") + ")"

        val out = mutableListOf<Ext>()
        try {
            ctx.contentResolver.query(uri, cols, where, null, null)?.use { c ->
                val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val begin = c.getLong(2)
                    val end = c.getLong(3)
                    val allDay = c.getInt(4) == 1
                    out += Ext(
                        id = id,
                        title = (c.getString(1) ?: "(sans titre)").trim(),
                        time = if (allDay) "" else range(begin, end),
                        startMin = if (allDay) -1 else minutesOf(begin),
                        allDay = allDay,
                        calendar = c.getString(5) ?: "",
                        day = fmt.format(java.util.Date(begin))
                    )
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("LifeOS", "CalSync.between", e)
        }
        return out.sortedBy { it.startMin }
    }

    /* ----- Formatage à la mode LifeOS : "9h00", "9h00–10h30" ----- */

    private fun range(begin: Long, end: Long): String {
        val a = hm(begin)
        return if (end > begin && end - begin < DAY_MS) "$a–${hm(end)}" else a
    }

    private fun hm(ms: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        return "${c.get(Calendar.HOUR_OF_DAY)}h" +
            String.format(Locale.FRANCE, "%02d", c.get(Calendar.MINUTE))
    }

    private fun minutesOf(ms: Long): Int {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
    }

    private fun dayStart(key: String): Long? = try {
        val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(key)!!
        Calendar.getInstance().apply {
            time = d
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    } catch (e: Exception) { null }
}
