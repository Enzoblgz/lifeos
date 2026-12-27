package fr.bellenguez.lifeos

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * État persistant — SharedPreferences local + export/import JSON pour la sync Supabase.
 * Clés locales (jamais synchronisées) : focus_*, sess_*, wl_*.
 */
object Store {

    private lateinit var sp: SharedPreferences
    private val lock = Any()

    fun init(ctx: Context) {
        synchronized(lock) {
            if (!::sp.isInitialized) {
                sp = ctx.applicationContext.getSharedPreferences("lifeos", Context.MODE_PRIVATE)
                sp.registerOnSharedPreferenceChangeListener(stampListener)
            }
        }
    }

    // ----- Sync : horodatage par clé -----
    // Avant, chaque appareil poussait TOUT son état d'un bloc. Le téléphone ne relisait
    // le distant que toutes les 5 s : une modif faite sur le PC pendant cette fenêtre
    // était écrasée par la copie périmée du téléphone (d'où « le téléphone gagne
    // toujours »). Désormais chaque clé porte sa date de dernière écriture et la fusion
    // garde la plus récente CLÉ PAR CLÉ — cocher un bloc sur le tel et éditer un
    // événement sur le PC en même temps ne se marchent plus dessus.
    private const val TS = "_ts"

    /** Faux pendant une fusion : les clés importées gardent la date de leur auteur. */
    @Volatile private var stamping = true

    private fun bumpStampLocked(key: String, now: Long = System.currentTimeMillis()) {
        if (!stamping || key == TS || isLocalKey(key)) return
        val s = try { JSONObject(sp.getString(TS, "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        val next = maxOf(now, s.optLong(key, 0L) + 1L)
        s.put(key, next)
        sp.edit().putString(TS, s.toString()).apply()
    }

    private val stampListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (!stamping || key == null || key == TS || isLocalKey(key)) {
                return@OnSharedPreferenceChangeListener
            }
            synchronized(lock) {
                bumpStampLocked(key)
            }
        }

    /** Clé de date locale, décalable : dateKey(1) = demain. */
    fun dateKey(offsetDays: Int = 0): String {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, offsetDays)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    }

    private fun dayKey(): String = dateKey(0)

    private fun weekKey(): String {
        val cal = Calendar.getInstance()
        val shift = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 // lundi = début de semaine
        cal.add(Calendar.DAY_OF_YEAR, -shift)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    }

    fun rawString(key: String): String? = synchronized(lock) { sp.getString(key, null) }
    fun putRaw(key: String, value: String) = synchronized(lock) {
        sp.edit().putString(key, value).apply()
        bumpStampLocked(key)
    }

    // ----- Grille unifiée de l'accueil (local à l'appareil) -----
    // Blocs : [{"type":"app","pkg":"...","c":0,"r":0,"w":2,"h":1},
    //          {"type":"folder","name":"...","apps":["..."],"c":2,"r":0,"w":2,"h":1},
    //          {"type":"widget","id":123,"c":0,"r":1,"w":4,"h":2}]
    fun grid(): List<JSONObject> {
        val raw = sp.getString("wl_grid", null)
        if (raw != null) {
            return try {
                val arr = JSONArray(raw)
                (0 until arr.length()).map { arr.getJSONObject(it) }
            } catch (e: Exception) { emptyList() }
        }
        // Migration automatique depuis widgets_grid et wl_launcher
        val list = mutableListOf<JSONObject>()
        val oldWidgets = try {
            val arr = JSONArray(sp.getString("widgets_grid", "[]"))
            (0 until arr.length()).map { arr.getJSONObject(it) }
        } catch (e: Exception) { emptyList() }

        oldWidgets.forEach { w ->
            list.add(
                JSONObject()
                    .put("type", "widget")
                    .put("id", w.optInt("id"))
                    .put("c", w.optInt("c", 0))
                    .put("r", w.optInt("r", 0))
                    .put("w", w.optInt("w", 4))
                    .put("h", w.optInt("h", 2))
            )
        }
        var nextR = (list.maxOfOrNull { it.optInt("r") + it.optInt("h", 1) } ?: 0)
        var nextC = 0
        val oldLayout = try {
            val arr = JSONArray(sp.getString("wl_launcher", "[]"))
            (0 until arr.length()).map { arr.getJSONObject(it) }
        } catch (e: Exception) { emptyList() }

        oldLayout.forEach { item ->
            val type = item.optString("type")
            if (type == "app") {
                list.add(
                    JSONObject()
                        .put("type", "app")
                        .put("pkg", item.optString("pkg"))
                        .put("c", nextC)
                        .put("r", nextR)
                        .put("w", 2)
                        .put("h", 1)
                )
                nextC += 2
                if (nextC >= 4) { nextC = 0; nextR++ }
            } else if (type == "folder") {
                if (nextC != 0) { nextC = 0; nextR++ }
                list.add(
                    JSONObject()
                        .put("type", "folder")
                        .put("name", item.optString("name"))
                        .put("apps", item.optJSONArray("apps") ?: JSONArray())
                        .put("c", 0)
                        .put("r", nextR)
                        .put("w", 2)
                        .put("h", 1)
                )
                nextC = 2
            }
        }
        saveGrid(list)
        return list
    }

    fun saveGrid(list: List<JSONObject>) = synchronized(lock) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        sp.edit().putString("wl_grid", arr.toString()).apply()
    }

    fun widgets(): List<JSONObject> =
        grid().filter { it.optString("type") == "widget" }

    fun saveWidgets(list: List<JSONObject>) {
        val nonWidgets = grid().filter { it.optString("type") != "widget" }
        saveGrid(nonWidgets + list)
    }

    fun launcherLayout(): String {
        val arr = JSONArray()
        grid().filter { it.optString("type") != "widget" }.forEach { arr.put(it) }
        return arr.toString()
    }

    fun saveLauncherLayout(json: String) {
        val arr = try { JSONArray(json) } catch (e: Exception) { JSONArray() }
        val widgets = grid().filter { it.optString("type") == "widget" }
        val newItems = (0 until arr.length()).map { arr.getJSONObject(it) }
        saveGrid(widgets + newItems)
    }

    // ----- Calendrier (synchronisé) : [{id, d:"YYYY-MM-DD", t:"14h00", n:"Meeting"}] -----
    fun events(): List<JSONObject> = try {
        val arr = JSONArray(sp.getString("events", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }
    } catch (e: Exception) { emptyList() }

    fun addEvent(
        date: String, time: String, name: String, nn: Boolean = false, rec: String = "none",
        ri: Int = 1, rd: String = ""
    ) = synchronized(lock) {
        val arr = try { JSONArray(sp.getString("events", "[]") ?: "[]") } catch (e: Exception) { JSONArray() }
        arr.put(
            JSONObject()
                .put("id", System.currentTimeMillis())
                .put("d", date).put("t", time).put("n", name).put("nn", nn).put("rec", rec)
                .put("ri", ri).put("rd", rd)
        )
        putRaw("events", arr.toString())
    }

    /** Retire une app épinglée de l'accueil (les dossiers sont nettoyés aussi). */
    fun removePinnedApp(pkg: String) {
        val list = grid().toMutableList()
        val filtered = list.filterNot { it.optString("type") == "app" && it.optString("pkg") == pkg }
        filtered.forEach { o ->
            if (o.optString("type") == "folder") {
                val apps = o.optJSONArray("apps") ?: JSONArray()
                val kept = JSONArray()
                for (j in 0 until apps.length()) {
                    if (apps.getString(j) != pkg) kept.put(apps.getString(j))
                }
                o.put("apps", kept)
            }
        }
        saveGrid(filtered)
    }

    fun updateEvent(
        id: Long, date: String, time: String, name: String, nn: Boolean, rec: String,
        ri: Int = 1, rd: String = ""
    ) = synchronized(lock) {
        val out = JSONArray()
        events().forEach {
            if (it.optLong("id") == id) {
                // mutation en place : les champs annexes (exd = occurrences exclues…)
                // survivent à l'édition
                it.put("d", date).put("t", time).put("n", name).put("nn", nn).put("rec", rec)
                    .put("ri", ri).put("rd", rd)
            }
            out.put(it)
        }
        putRaw("events", out.toString())
    }

    /**
     * Exclut UNE occurrence d'une série récurrente (édition ou suppression
     * « cet événement uniquement », façon Google Calendar). La série continue,
     * ce jour-là il ne se passe rien. Champ `exd` : liste de dates "yyyy-MM-dd".
     */
    fun excludeOccurrence(id: Long, date: String) = synchronized(lock) {
        val out = JSONArray()
        events().forEach {
            if (it.optLong("id") == id) {
                val exd = it.optJSONArray("exd") ?: JSONArray()
                val already = (0 until exd.length()).any { i -> exd.getString(i) == date }
                if (!already) exd.put(date)
                it.put("exd", exd)
            }
            out.put(it)
        }
        putRaw("events", out.toString())
        setCheck(id, false) // l'occurrence du jour disparaît : sa coche aussi
    }

    /**
     * Détache UNE occurrence d'une série : la série est trouée ce jour-là et un
     * événement unique (nouvel id) prend sa place avec les valeurs modifiées.
     * C'est le « Modifier cet événement uniquement » de Google Calendar.
     */
    fun detachOccurrence(id: Long, date: String, time: String, name: String, nn: Boolean) = synchronized(lock) {
        excludeOccurrence(id, date)
        addEvent(date, time, name, nn, "none")
    }

    fun removeEvent(id: Long) = synchronized(lock) {
        val out = JSONArray()
        events().forEach { if (it.optLong("id") != id) out.put(it) }
        putRaw("events", out.toString())
    }

    // ----- Blocs du jour -----
    // Les coches sont stockées par ID D'ÉVÉNEMENT (pas par position : ajouter un
    // événement en cours de journée décalait les coches sur les mauvais blocs).
    // Les ids sont des timestamps (> LEGACY_MAX) ; en dessous, c'est un ancien index.
    private const val LEGACY_CHECK_MAX = 100_000L

    fun checks(): Set<Long> {
        val raw = sp.getStringSet("checks-${dayKey()}", emptySet())!!
            .mapNotNull { it.toLongOrNull() }
        val legacy = raw.filter { it < LEGACY_CHECK_MAX }
        if (legacy.isEmpty()) return raw.toSet()
        // migration : les anciens index sont traduits via la liste triée du jour
        val blocks = Schedule.today()
        val migrated = raw.map { v ->
            if (v >= LEGACY_CHECK_MAX) v
            else blocks.getOrNull(v.toInt())?.id ?: v
        }.toSet()
        sp.edit().putStringSet("checks-${dayKey()}", migrated.map { it.toString() }.toSet()).apply()
        return migrated
    }

    fun setCheck(id: Long, done: Boolean) = synchronized(lock) {
        val key = "checks-${dayKey()}"
        val s = checks().toMutableSet()
        if (done) s.add(id) else s.remove(id)
        sp.edit().putStringSet(key, s.map { it.toString() }.toSet()).apply()
        bumpStampLocked(key)
    }

    fun isValidated(): Boolean = sp.getBoolean("valid-${dayKey()}", false)

    /** Heure limite de coucher pour valider la streak (ex. "23:00", modifiable entre 22h et 23h). */
    fun sleepCutoff(): String = sp.getString("sleep_cutoff_time", "23:00") ?: "23:00"
    fun setSleepCutoff(time: String) {
        sp.edit().putString("sleep_cutoff_time", time).apply()
    }

    fun isMaintenanceActive(): Boolean {
        val until = sp.getLong("maintenance_until", 0L)
        if (until <= 0L) return false
        if (System.currentTimeMillis() >= until) {
            clearMaintenance()
            return false
        }
        return true
    }

    fun setMaintenance(minutes: Int = 15) {
        val until = System.currentTimeMillis() + minutes * 60 * 1000L
        sp.edit().putLong("maintenance_until", until).apply()
    }

    fun clearMaintenance() {
        sp.edit().remove("maintenance_until").apply()
    }

    fun nextUnlockTimestamp(): Long {
        val cal = Calendar.getInstance()
        if (cal.get(Calendar.HOUR_OF_DAY) >= 5) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        cal.set(Calendar.HOUR_OF_DAY, 5)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun sleepUnlockTime(): Long {
        val t = sp.getLong("sleep_unlock_time", 0L)
        return if (t > 0L) t else nextUnlockTimestamp()
    }

    /** Indique si la journée a été clôturée (mode sommeil actif jusqu'au lendemain à 05:00). */
    fun isDayClosed(): Boolean {
        val unlockTime = sp.getLong("sleep_unlock_time", 0L)
        if (unlockTime > 0L) {
            if (System.currentTimeMillis() >= unlockTime) {
                clearDayClosed()
                return false
            }
            return true
        }

        val closedDate = sp.getString("closed_day_date", null) ?: return false
        val cal = Calendar.getInstance()
        val curHour = cal.get(Calendar.HOUR_OF_DAY)
        val today = dayKey()
        val yesterday = dateKey(-1)

        // Verrouillé le jour même après fermeture
        if (closedDate == today) {
            val closedTime = sp.getLong("closed_day_time", 0L)
            if (closedTime > 0) {
                val cCal = Calendar.getInstance().apply { timeInMillis = closedTime }
                if (cCal.get(Calendar.HOUR_OF_DAY) < 5 && curHour >= 5) {
                    clearDayClosed()
                    return false
                }
            }
            return true
        }
        // Et le lendemain matin tant qu'il n'est pas 05:00
        if (closedDate == yesterday && curHour < 5) return true

        clearDayClosed()
        return false
    }

    fun clearDayClosed() {
        sp.edit()
            .remove("closed_day_date")
            .remove("closed_day_time")
            .remove("sleep_unlock_time")
            .apply()
    }

    /**
     * Clôture de la journée ("CLOSE THE DAY") :
     * - Accessible à tout moment si tous les NN sont cochés.
     * - Compare l'heure de clôture avec l'heure limite (ex. 23h00).
     * - Si clôturée <= heure limite : streak + 1, validée !
     * - Si clôturée > heure limite : streak non validée (remise à 0).
     * - Enregistre la fermeture pour verrouiller le téléphone jusqu'à demain 05:00.
     * Renvoie true si la journée a été fermée à l'heure (streak validée), false sinon.
     */
    fun closeDay(nowMs: Long = System.currentTimeMillis()): Boolean {
        val blocks = Schedule.today()
        val hasNn = blocks.any { it.nn }
        val done = checks()
        if (!hasNn || blocks.filter { it.nn }.any { it.id !in done }) return false

        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val curH = cal.get(Calendar.HOUR_OF_DAY)
        val curM = cal.get(Calendar.MINUTE)

        val cutoff = sleepCutoff()
        val parts = cutoff.split(":")
        val cutH = parts.getOrNull(0)?.toIntOrNull() ?: 23
        val cutM = parts.getOrNull(1)?.toIntOrNull() ?: 0

        val onTime = (curH < cutH) || (curH == cutH && curM <= cutM)
        val unlockTime = nextUnlockTimestamp()
        val today = dayKey()
        synchronized(lock) {
            clearMaintenance()
            val nextStreak = if (onTime) streak + 1 else 0
            sp.edit()
                .putString("closed_day_date", today)
                .putLong("closed_day_time", nowMs)
                .putLong("sleep_unlock_time", unlockTime)
                .putBoolean("valid-$today", onTime)
                .putString("streak_audit", today)
                .putInt("streak", nextStreak)
                .apply()
            bumpStampLocked("closed_day_date", nowMs)
            bumpStampLocked("closed_day_time", nowMs)
            bumpStampLocked("sleep_unlock_time", nowMs)
            bumpStampLocked("valid-$today", nowMs)
            bumpStampLocked("streak_audit", nowMs)
            bumpStampLocked("streak", nowMs)
        }
        return onTime
    }

    fun validateDay() {
        closeDay()
    }

    var streak: Int
        get() = sp.getInt("streak", 0)
        set(v) = sp.edit().putInt("streak", v).apply()

    /**
     * Audit du streak : chaque jour écoulé depuis le dernier audit est jugé.
     * - jour fermé à l'heure (valid-$key = true) → streak conservé
     * - jour non fermé ou fermé après l'heure limite → jour raté, streak remis à zéro
     * Appelé au démarrage et au changement de jour. Renvoie true si le streak a bougé.
     */
    fun auditStreak(): Boolean {
        val today = dateKey(0)
        val last = rawString("streak_audit")
        if (last == today) return false
        var changed = false
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cal = Calendar.getInstance()
        try {
            cal.time = fmt.parse(last ?: dateKey(-1))!!
        } catch (e: Exception) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        if (last == null && streak == 0) {
            putRaw("streak_audit", today)
            return false
        }
        while (true) {
            val key = fmt.format(cal.time)
            if (key >= today) break
            if (!sp.getBoolean("valid-$key", false)) {
                if (streak > 0) {
                    streak = 0
                    changed = true
                }
            }
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        putRaw("streak_audit", today)
        return changed
    }

    /**
     * Reconduit un événement d'aujourd'hui à demain.
     * - unique : l'événement est simplement déplacé
     * - récurrent : l'occurrence du jour est exclue de la série (exd) et une copie
     *   unique est créée demain — la série, elle, ne bouge pas
     * (Reconduire un NN remet le streak à zéro — géré par l'appelant, avec confirmation.)
     */
    fun postponeEventToTomorrow(id: Long) {
        val e = events().find { it.optLong("id") == id } ?: return
        if (e.optString("rec", "none") == "none") {
            updateEvent(
                id, dateKey(1), e.optString("t"), e.optString("n"),
                e.optBoolean("nn"), "none"
            )
            setCheck(id, false) // sa coche éventuelle ne doit pas rester sur aujourd'hui
        } else {
            excludeOccurrence(id, dateKey(0))
            addEvent(dateKey(1), e.optString("t"), e.optString("n"), e.optBoolean("nn"), "none")
        }
    }

    // ----- Focus (local à l'appareil) -----
    fun focusActive(): Boolean = sp.getBoolean("focus_active", false)
    /** Id de l'événement verrouillé (le bloc est retrouvé par id, pas par position). */
    fun focusId(): Long = sp.getLong("focus_id", -1L)
    fun focusStart(): Long = sp.getLong("focus_start", 0L)
    fun focusEscapes(): Int = sp.getInt("focus_escapes", 0)

    fun startFocus(id: Long) {
        sp.edit()
            .putBoolean("focus_active", true)
            .putLong("focus_id", id)
            .putLong("focus_start", System.currentTimeMillis())
            .putInt("focus_escapes", 0)
            .apply()
    }

    fun incEscapes() {
        sp.edit().putInt("focus_escapes", focusEscapes() + 1).apply()
    }

    fun clearFocus() {
        sp.edit().putBoolean("focus_active", false).apply()
    }

    // ----- Liste blanche du focus (local à l'appareil) -----
    fun whitelist(): Set<String> = sp.getStringSet("wl_apps", emptySet())!!

    fun toggleWhitelist(pkg: String) {
        val s = whitelist().toMutableSet()
        if (!s.remove(pkg)) s.add(pkg)
        sp.edit().putStringSet("wl_apps", s).apply()
    }

    // ----- Calendriers du téléphone repris dans le PLAN -----
    // On stocke les ids de calendrier choisis. Rien n'est copié : les événements sont
    // relus à chaque affichage depuis le fournisseur Android (cf. CalSync).
    // ⚠️ Clé en `wl_` (liste blanche) donc NON synchronisée : un id de calendrier ne vaut
    // que sur CE téléphone — l'envoyer à Supabase cocherait des calendriers au hasard
    // sur un autre appareil.
    fun syncedCalendars(): Set<String> = sp.getStringSet("wl_calendars", emptySet())!!

    fun toggleCalendar(id: String) {
        val s = syncedCalendars().toMutableSet()
        if (!s.remove(id)) s.add(id)
        sp.edit().putStringSet("wl_calendars", s).apply()
    }

    /** Reprend les cases cochées sous l'ancienne clé synchronisée, puis l'efface. */
    fun migrateCalendarKey() {
        val old = sp.getStringSet("cal_sync", null) ?: return
        if (sp.getStringSet("wl_calendars", null) == null) {
            sp.edit().putStringSet("wl_calendars", old.toSet()).apply()
        }
        sp.edit().remove("cal_sync").apply()
    }

    /** App désinstallée : on efface toute trace (épingle, dossier, focus, horloge). */
    fun forgetApp(pkg: String) {
        removePinnedApp(pkg)
        val s = whitelist().toMutableSet()
        if (s.remove(pkg)) sp.edit().putStringSet("wl_apps", s).apply()
        if (rawString("clock_shortcut") == pkg) sp.edit().remove("clock_shortcut").apply()
    }

    // ----- Objectifs hebdo -----
    fun goalsDone(): IntArray {
        val raw = sp.getString("goals-${weekKey()}", null)
            ?: return IntArray(Schedule.goals.size)
        return raw.split(",").mapNotNull { it.trim().toIntOrNull() }.toIntArray()
    }

    fun bumpGoal(i: Int, delta: Int) {
        val g = goalsDone().copyOf(Schedule.goals.size)
        g[i] = maxOf(0, g[i] + delta)
        sp.edit().putString("goals-${weekKey()}", g.joinToString(",")).apply()
    }

    // ----- Pourquoi -----
    fun whyItems(): List<JSONObject> = try {
        val arr = JSONArray(sp.getString("why", "[]") ?: "[]")
        (0 until arr.length()).map { arr.getJSONObject(it) }
    } catch (e: Exception) { emptyList() }

    fun addWhy(obj: JSONObject) = synchronized(lock) {
        val arr = try { JSONArray(sp.getString("why", "[]") ?: "[]") } catch (e: Exception) { JSONArray() }
        arr.put(obj)
        sp.edit().putString("why", arr.toString()).apply()
        bumpStampLocked("why")
    }

    fun removeWhy(index: Int) = synchronized(lock) {
        val arr = try { JSONArray(sp.getString("why", "[]") ?: "[]") } catch (e: Exception) { JSONArray() }
        val out = JSONArray()
        for (i in 0 until arr.length()) if (i != index) out.put(arr.getJSONObject(i))
        sp.edit().putString("why", out.toString()).apply()
        bumpStampLocked("why")
    }

    // ----- Session Supabase (locale à l'appareil) -----
    fun session(): Supa.Session? {
        val a = sp.getString("sess_access", null) ?: return null
        return Supa.Session(
            access = a,
            refresh = sp.getString("sess_refresh", "")!!,
            userId = sp.getString("sess_uid", "")!!
        )
    }

    fun saveSession(s: Supa.Session) {
        sp.edit()
            .putString("sess_access", s.access)
            .putString("sess_refresh", s.refresh)
            .putString("sess_uid", s.userId)
            .apply()
    }

    fun clearSession() {
        sp.edit().remove("sess_access").remove("sess_refresh").remove("sess_uid").apply()
    }

    // ----- Onboarding (device-local : chaque appareil fait son propre réglage) -----
    fun onboarded(): Boolean = sp.getBoolean("dev_onboarded", false)
    fun setOnboarded() = sp.edit().putBoolean("dev_onboarded", true).apply()

    /** Rejouer la visite : utile pour la revoir, et indispensable pour la tester. */
    fun clearOnboarded() = sp.edit().putBoolean("dev_onboarded", false).apply()

    // ----- Export / import pour la sync -----
    // dev_ = réglages propres à l'appareil (onboarding, permissions), jamais synchronisés.
    private fun isLocalKey(k: String) =
        k.startsWith("focus_") || k.startsWith("sess_") || k.startsWith("wl_") || k.startsWith("dev_")

    fun exportState(): JSONObject = synchronized(lock) {
        val out = JSONObject()
        for ((k, v) in sp.all) {
            if (isLocalKey(k) || k == TS) continue
            when (v) {
                is Int -> out.put(k, v)
                is Long -> out.put(k, v)
                is Boolean -> out.put(k, v)
                is String -> out.put(k, v)
                is Set<*> -> out.put(k, JSONArray(v.map { it.toString() }))
            }
        }
        val ts = try { JSONObject(sp.getString(TS, "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        out.put(TS, ts) // les dates voyagent avec l'état
    }

    /** Vrai si au moins une clé locale synchronisable est plus récente que le distant. */
    fun hasNewerLocalThan(remote: JSONObject): Boolean = synchronized(lock) {
        val remoteTs = remote.optJSONObject(TS) ?: return false
        val localTs = try { JSONObject(sp.getString(TS, "{}") ?: "{}") } catch (e: Exception) { return false }
        val keys = localTs.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == TS || isLocalKey(k)) continue
            if (localTs.optLong(k, 0L) > remoteTs.optLong(k, 0L)) return true
        }
        false
    }

    /**
     * Adopte l'état distant tel quel, en effaçant l'état synchronisable local.
     * Réservé à la CONNEXION : sur un appareil qui a servi à un autre compte, les
     * restes locaux ne doivent pas concurrencer (ni battre) les données du compte
     * auquel on vient de se connecter.
     */
    fun adoptState(data: JSONObject) = synchronized(lock) {
        stamping = false
        try {
            val ed = sp.edit()
            sp.all.keys.filter { !isLocalKey(it) }.forEach { ed.remove(it) }
            ed.commit()
        } finally {
            stamping = true
        }
        importState(data)
    }

    private fun isLongKey(k: String) =
        k == "closed_day_time" || k == "sleep_unlock_time" || k == "maintenance_until"

    private fun isIntKey(k: String) = k == "streak"

    /**
     * Fusionne l'état distant dans l'état local, CLÉ PAR CLÉ : une clé distante n'est
     * reprise que si elle est strictement plus récente que la locale. Rien n'est écrasé
     * en bloc, donc l'ordre des pushs n'a plus d'importance.
     * Renvoie true si quelque chose a changé localement.
     */
    fun importState(data: JSONObject): Boolean = synchronized(lock) {
        val remoteTs = data.optJSONObject(TS)
        val localTs = try { JSONObject(sp.getString(TS, "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        // Blob écrit par un client d'avant l'horodatage : ses clés sont réputées fraîches
        // (il vient de les écrire), sinon elles ne pourraient jamais gagner.
        val legacy = remoteTs == null
        val now = System.currentTimeMillis()
        val ed = sp.edit()
        var changed = false
        for (k in data.keys()) {
            if (k == TS || isLocalKey(k)) continue
            val rt = if (legacy) now else remoteTs!!.optLong(k, 0L)
            val lt = localTs.optLong(k, 0L)
            if (rt <= lt && !legacy) continue // à égalité on garde le local
            when (val v = data.get(k)) {
                is JSONArray -> ed.putStringSet(k, (0 until v.length()).mapNotNull { v.optString(it).takeIf { s -> s.isNotEmpty() } }.toSet())
                is Boolean -> ed.putBoolean(k, v)
                is Number -> when {
                    isIntKey(k) -> ed.putInt(k, v.toInt())
                    isLongKey(k) -> ed.putLong(k, v.toLong())
                    v is Int -> ed.putInt(k, v)
                    v is Long -> ed.putLong(k, v)
                    else -> ed.putLong(k, v.toLong())
                }
                else -> ed.putString(k, v.toString())
            }
            localTs.put(k, maxOf(rt, lt))
            changed = true
        }
        if (!changed) return false
        stamping = false // les clés importées gardent la date de leur auteur
        try {
            ed.putString(TS, localTs.toString()).commit()
        } finally {
            stamping = true
        }
        true
    }
}
