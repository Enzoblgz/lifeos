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

    fun init(ctx: Context) {
        if (!::sp.isInitialized) {
            sp = ctx.applicationContext.getSharedPreferences("lifeos", Context.MODE_PRIVATE)
            sp.registerOnSharedPreferenceChangeListener(stampListener)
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

    private fun stamps(): JSONObject =
        try { JSONObject(sp.getString(TS, "{}")!!) } catch (e: Exception) { JSONObject() }

    private val stampListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (!stamping || key == null || key == TS || isLocalKey(key)) {
                return@OnSharedPreferenceChangeListener
            }
            sp.edit()
                .putString(TS, stamps().put(key, System.currentTimeMillis()).toString())
                .apply()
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

    fun rawString(key: String): String? = sp.getString(key, null)
    fun putRaw(key: String, value: String) = sp.edit().putString(key, value).apply()

    // ----- Launcher (local à l'appareil) -----
    fun launcherLayout(): String = sp.getString("wl_launcher", "[]")!!
    fun saveLauncherLayout(json: String) = sp.edit().putString("wl_launcher", json).apply()

    // ----- Widgets (local) : [{id, c, r, w, h}] sur une grille 4×3 -----
    fun widgets(): List<JSONObject> = try {
        val arr = JSONArray(sp.getString("widgets_grid", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }
    } catch (e: Exception) { emptyList() }

    fun saveWidgets(list: List<JSONObject>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        sp.edit().putString("widgets_grid", arr.toString()).apply()
    }

    // ----- Calendrier (synchronisé) : [{id, d:"YYYY-MM-DD", t:"14h00", n:"Meeting"}] -----
    fun events(): List<JSONObject> = try {
        val arr = JSONArray(sp.getString("events", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }
    } catch (e: Exception) { emptyList() }

    fun addEvent(
        date: String, time: String, name: String, nn: Boolean = false, rec: String = "none",
        ri: Int = 1, rd: String = ""
    ) {
        val arr = JSONArray(sp.getString("events", "[]"))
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
        val arr = try { JSONArray(launcherLayout()) } catch (e: Exception) { JSONArray() }
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("type") == "app" && o.optString("pkg") == pkg) continue
            if (o.optString("type") == "folder") {
                val apps = o.getJSONArray("apps"); val kept = JSONArray()
                for (j in 0 until apps.length()) if (apps.getString(j) != pkg) kept.put(apps.getString(j))
                o.put("apps", kept)
            }
            out.put(o)
        }
        saveLauncherLayout(out.toString())
    }

    fun updateEvent(
        id: Long, date: String, time: String, name: String, nn: Boolean, rec: String,
        ri: Int = 1, rd: String = ""
    ) {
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
    fun excludeOccurrence(id: Long, date: String) {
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
    fun detachOccurrence(id: Long, date: String, time: String, name: String, nn: Boolean) {
        excludeOccurrence(id, date)
        addEvent(date, time, name, nn, "none")
    }

    fun removeEvent(id: Long) {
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

    fun setCheck(id: Long, done: Boolean) {
        val s = checks().toMutableSet()
        if (done) s.add(id) else s.remove(id)
        sp.edit().putStringSet("checks-${dayKey()}", s.map { it.toString() }.toSet()).apply()
    }

    fun isValidated(): Boolean = sp.getBoolean("valid-${dayKey()}", false)
    fun validateDay() {
        sp.edit().putBoolean("valid-${dayKey()}", true).apply()
        streak = streak + 1
    }

    var streak: Int
        get() = sp.getInt("streak", 0)
        set(v) = sp.edit().putInt("streak", v).apply()

    /**
     * Audit du streak : chaque jour écoulé depuis le dernier audit est jugé.
     * - jour validé → rien (le +1 a été fait à la validation)
     * - jour sans aucun bloc planifié → neutre
     * - tous les NN cochés mais journée non validée (oubli du bouton) → +1, rattrapé
     * - sinon → jour raté, streak remis à zéro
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
            // premier audit : on ne juge que la veille
            cal.time = fmt.parse(last ?: dateKey(-1))!!
        } catch (e: Exception) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        while (true) {
            val key = fmt.format(cal.time)
            if (key >= today) break
            if ((last == null || key > last) && !sp.getBoolean("valid-$key", false)) {
                val blocks = Schedule.blocksOn(key)
                if (blocks.isNotEmpty()) {
                    // un jour passé peut contenir des ids ou d'anciens index : on accepte les deux
                    val done = sp.getStringSet("checks-$key", emptySet())!!
                        .mapNotNull { it.toLongOrNull() }.toSet()
                    fun checked(i: Int, b: Block) = b.id in done || i.toLong() in done
                    // Une journée SANS aucun bloc non négociable passait toute seule :
                    // `all { !b.nn || … }` est vrai par défaut quand aucun bloc n'est NN.
                    // Résultat, une journée où rien n'était coché faisait quand même +1 et
                    // le streak ne retombait jamais. Faute de NN, on exige la journée entière.
                    val hasNn = blocks.any { it.nn }
                    val ok = blocks.withIndex().all { (i, b) ->
                        if (hasNn) !b.nn || checked(i, b) else checked(i, b)
                    }
                    if (ok) {
                        sp.edit().putBoolean("valid-$key", true).apply()
                        streak = streak + 1
                    } else {
                        streak = 0
                    }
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
        return raw.split(",").map { it.toInt() }.toIntArray()
    }

    fun bumpGoal(i: Int, delta: Int) {
        val g = goalsDone().copyOf(Schedule.goals.size)
        g[i] = maxOf(0, g[i] + delta)
        sp.edit().putString("goals-${weekKey()}", g.joinToString(",")).apply()
    }

    // ----- Pourquoi -----
    fun whyItems(): List<JSONObject> {
        val arr = JSONArray(sp.getString("why", "[]"))
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    fun addWhy(obj: JSONObject) {
        val arr = JSONArray(sp.getString("why", "[]"))
        arr.put(obj)
        sp.edit().putString("why", arr.toString()).apply()
    }

    fun removeWhy(index: Int) {
        val arr = JSONArray(sp.getString("why", "[]"))
        val out = JSONArray()
        for (i in 0 until arr.length()) if (i != index) out.put(arr.getJSONObject(i))
        sp.edit().putString("why", out.toString()).apply()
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

    fun exportState(): JSONObject {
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
        return out.put(TS, stamps()) // les dates voyagent avec l'état
    }

    /**
     * Adopte l'état distant tel quel, en effaçant l'état synchronisable local.
     * Réservé à la CONNEXION : sur un appareil qui a servi à un autre compte, les
     * restes locaux ne doivent pas concurrencer (ni battre) les données du compte
     * auquel on vient de se connecter.
     */
    fun adoptState(data: JSONObject) {
        stamping = false
        val ed = sp.edit()
        sp.all.keys.filter { !isLocalKey(it) }.forEach { ed.remove(it) }
        ed.commit()
        stamping = true
        importState(data)
    }

    /**
     * Fusionne l'état distant dans l'état local, CLÉ PAR CLÉ : une clé distante n'est
     * reprise que si elle est strictement plus récente que la locale. Rien n'est écrasé
     * en bloc, donc l'ordre des pushs n'a plus d'importance.
     * Renvoie true si quelque chose a changé localement.
     */
    fun importState(data: JSONObject): Boolean {
        val remoteTs = data.optJSONObject(TS)
        val localTs = stamps()
        // Blob écrit par un client d'avant l'horodatage : ses clés sont réputées fraîches
        // (il vient de les écrire), sinon elles ne pourraient jamais gagner.
        val legacy = remoteTs == null
        val now = System.currentTimeMillis()
        val merged = localTs
        val ed = sp.edit()
        var changed = false
        for (k in data.keys()) {
            if (k == TS || isLocalKey(k)) continue
            val rt = if (legacy) now else remoteTs!!.optLong(k, 0L)
            val lt = localTs.optLong(k, 0L)
            if (rt <= lt && !legacy) continue // à égalité on garde le local
            when (val v = data.get(k)) {
                is JSONArray -> ed.putStringSet(k, (0 until v.length()).map { v.getString(it) }.toSet())
                is Boolean -> ed.putBoolean(k, v)
                is Int -> ed.putInt(k, v)
                is Long -> ed.putLong(k, v)
                else -> ed.putString(k, v.toString())
            }
            merged.put(k, maxOf(rt, lt))
            changed = true
        }
        if (!changed) return false
        stamping = false // les clés importées gardent la date de leur auteur
        ed.putString(TS, merged.toString()).commit()
        stamping = true
        return true
    }
}
