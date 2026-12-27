package fr.bellenguez.lifeos

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Client Supabase minimal (auth + user_state) en REST pur.
 * Remplir URL et ANON avec les clés du projet (Settings → API).
 */
object Supa {

    const val URL = "https://mpivoorbztrqzfbwqlfb.supabase.co"
    const val ANON = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6Im1waXZvb3JienRycXpmYndxbGZiIiwicm9sZSI6ImFub24iLCJpYXQiOjE3ODM5MzM0NzYsImV4cCI6MjA5OTUwOTQ3Nn0.xV8mzwHgXV6VleCL16lWmw7fissyCZsSu9bLrTUA6hk"

    fun configured(): Boolean = URL.startsWith("https://")

    data class Session(val access: String, val refresh: String, val userId: String)

    internal val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json".toMediaType()

    /* Realtime Supabase : le polling reste le filet de sécurité (réseau coupé,
       serveur en veille…), mais un changement poussé par un autre appareil est
       désormais importé dès que Supabase le publie. */
    private val defaultOwner = Any()
    private val realtimeLock = Any()
    private val realtimeExecutor = Executors.newSingleThreadScheduledExecutor()
    private val syncExecutor = Executors.newSingleThreadExecutor()
    private val pushInFlight = AtomicBoolean(false)
    private val pushPending = AtomicBoolean(false)
    private val pullInFlight = AtomicBoolean(false)
    private var realtimeSocket: WebSocket? = null
    private var realtimeUserId: String? = null
    private var realtimeOwner: Any? = null
    private var realtimeOnChange: (() -> Unit)? = null
    private var realtimeWanted = false

    class AuthError(message: String) : Exception(message)

    // ---------- AUTH ----------

    private fun authCall(path: String, body: JSONObject): JSONObject {
        val req = Request.Builder()
            .url("$URL/auth/v1/$path")
            .header("apikey", ANON)
            .post(body.toString().toRequestBody(jsonType))
            .build()
        http.newCall(req).execute().use { r ->
            val txt = r.body?.string() ?: "{}"
            val obj = try { JSONObject(txt) } catch (e: Exception) { JSONObject() }
            if (!r.isSuccessful) {
                throw AuthError(
                    obj.optString("msg", obj.optString("error_description", "Erreur ${r.code}"))
                )
            }
            return obj
        }
    }

    private fun toSession(obj: JSONObject): Session? {
        val access = obj.optString("access_token")
        if (access.isEmpty()) return null
        return Session(
            access = access,
            refresh = obj.optString("refresh_token"),
            userId = obj.getJSONObject("user").getString("id")
        )
    }

    /** null = compte créé mais email à confirmer */
    fun signUp(email: String, pass: String): Session? =
        toSession(authCall("signup", JSONObject().put("email", email).put("password", pass)))

    fun signIn(email: String, pass: String): Session =
        toSession(
            authCall("token?grant_type=password", JSONObject().put("email", email).put("password", pass))
        ) ?: throw AuthError("Connexion impossible")

    fun refresh(session: Session): Session =
        toSession(
            authCall("token?grant_type=refresh_token", JSONObject().put("refresh_token", session.refresh))
        ) ?: throw AuthError("Session expirée — reconnecte-toi")

    /** Où le lien de réinitialisation renvoie : l'interface web, qui finit le changement. */
    private const val RESET_REDIRECT = "https://enzoblgz.github.io/lifeos/app/"

    /** Envoie l'email de réinitialisation. Supabase répond 200 même si l'email est inconnu. */
    fun recover(email: String) {
        val rt = java.net.URLEncoder.encode(RESET_REDIRECT, "UTF-8")
        authCall("recover?redirect_to=$rt", JSONObject().put("email", email))
    }

    // ---------- STATE ----------

    private fun stateReq(session: Session, builder: (Request.Builder) -> Request.Builder): Request =
        builder(
            Request.Builder()
                .header("apikey", ANON)
                .header("Authorization", "Bearer ${session.access}")
        ).build()

    fun pullState(session: Session, retried: Boolean = false): JSONObject? {
        val req = stateReq(session) {
            it.url("$URL/rest/v1/user_state?user_id=eq.${session.userId}&select=data")
        }
        http.newCall(req).execute().use { r ->
            if (r.code == 401 && !retried) return pullState(refreshAndSave(session), true)
            if (!r.isSuccessful) return null
            val arr = JSONArray(r.body?.string() ?: "[]")
            return if (arr.length() > 0) arr.getJSONObject(0).getJSONObject("data") else null
        }
    }

    /** Horodatage distant de la dernière version connue (poussée ou tirée par cet appareil). */
    @Volatile var lastRemoteStamp: String? = null

    fun pushState(session: Session, data: JSONObject, retried: Boolean = false): Boolean {
        val body = JSONArray().put(
            JSONObject().put("user_id", session.userId).put("data", data)
        )
        val req = stateReq(session) {
            it.url("$URL/rest/v1/user_state")
                .header("Prefer", "resolution=merge-duplicates,return=representation")
                .post(body.toString().toRequestBody(jsonType))
        }
        http.newCall(req).execute().use { r ->
            if (r.code == 401 && !retried) return pushState(refreshAndSave(session), data, true)
            if (r.isSuccessful) {
                try {
                    val arr = JSONArray(r.body?.string() ?: "[]")
                    if (arr.length() > 0) lastRemoteStamp = arr.getJSONObject(0).optString("updated_at")
                } catch (_: Exception) {}
            }
            return r.isSuccessful
        }
    }

    /** Poll léger : compare updated_at distant, importe si quelqu'un d'autre a modifié.
     *  true = du nouveau a été importé. */
    fun pollAndPull(): Boolean {
        if (!configured()) return false
        val s = Store.session() ?: return false
        if (!pullInFlight.compareAndSet(false, true)) return false
        return try {
            val req = stateReq(s) {
                it.url("$URL/rest/v1/user_state?user_id=eq.${s.userId}&select=updated_at")
            }
            val stamp = http.newCall(req).execute().use { r ->
                if (r.code == 401) { refreshAndSave(s); return false }
                if (!r.isSuccessful) return false
                val arr = JSONArray(r.body?.string() ?: "[]")
                if (arr.length() == 0) return false
                arr.getJSONObject(0).optString("updated_at")
            }
            if (stamp == lastRemoteStamp) return false
            pullState(Store.session() ?: return false)?.let { remote ->
                val needsHeal = Store.hasNewerLocalThan(remote)
                val changed = Store.importState(remote)
                lastRemoteStamp = stamp
                // La fusion a gardé des clés locales plus récentes que le distant :
                // on repousse le résultat pour que l'autre appareil converge lui aussi.
                if (needsHeal) tryPushAsync()
                changed
            } ?: false
        } catch (_: Exception) {
            false
        } finally {
            pullInFlight.set(false)
        }
    }

    /**
     * Écoute les changements de `user_state` du compte connecté. La callback est
     * appelée seulement si la fusion a réellement importé une donnée distante.
     * Le paramètre `owner` évite qu'un `onDispose` d'une ancienne activité (rotation)
     * ne ferme le socket déjà repris par la nouvelle instance.
     */
    fun startRealtime(owner: Any = defaultOwner, onChange: () -> Unit) {
        val s = Store.session() ?: return
        synchronized(realtimeLock) {
            realtimeOwner = owner
            realtimeOnChange = onChange
            realtimeWanted = true
            if (realtimeSocket != null && realtimeUserId == s.userId) return
            realtimeSocket?.cancel()
            realtimeSocket = null
            connectRealtime(s)
        }
    }

    fun stopRealtime(owner: Any = defaultOwner) {
        synchronized(realtimeLock) {
            if (realtimeOwner != null && realtimeOwner !== owner) return
            realtimeWanted = false
            realtimeOnChange = null
            realtimeUserId = null
            realtimeOwner = null
            realtimeSocket?.close(1000, "interface fermée")
            realtimeSocket = null
        }
    }

    private fun connectRealtime(s: Session) {
        realtimeUserId = s.userId
        val url = URL.replaceFirst("https://", "wss://") +
            "/realtime/v1/websocket?apikey=$ANON&vsn=1.0.0"
        val req = Request.Builder().url(url).build()
        realtimeSocket = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val topic = "realtime:public:user_state:${s.userId}"
                // Le jeton est envoyé avant le join : Realtime applique alors les
                // mêmes règles RLS que les appels REST de l'application.
                webSocket.send(JSONObject()
                    .put("topic", topic).put("event", "access_token")
                    .put("payload", JSONObject().put("access_token", s.access)).put("ref", "0").toString())
                val changes = JSONArray().put(JSONObject()
                    .put("event", "*").put("schema", "public").put("table", "user_state")
                    .put("filter", "user_id=eq.${s.userId}"))
                val config = JSONObject()
                    .put("broadcast", JSONObject().put("self", false))
                    .put("presence", JSONObject())
                    .put("postgres_changes", changes)
                    .put("private", false)
                    .put("access_token", s.access)
                webSocket.send(JSONObject()
                    .put("topic", topic).put("event", "phx_join")
                    .put("payload", JSONObject().put("config", config)).put("ref", "1").toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    if (JSONObject(text).optString("event") != "postgres_changes") return
                    syncExecutor.execute {
                        if (pollAndPull()) {
                            synchronized(realtimeLock) { realtimeOnChange }?.invoke()
                        }
                    }
                } catch (_: Exception) { }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = reconnectRealtime(s)
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = reconnectRealtime(s)
        })
    }

    private fun reconnectRealtime(s: Session) {
        synchronized(realtimeLock) {
            if (!realtimeWanted || realtimeUserId != s.userId) return
            realtimeSocket = null
            realtimeExecutor.schedule({
                synchronized(realtimeLock) {
                    if (realtimeWanted && realtimeSocket == null && realtimeUserId == s.userId) connectRealtime(s)
                }
            }, 3, TimeUnit.SECONDS)
        }
    }

    private fun refreshAndSave(old: Session): Session {
        val s = refresh(old)
        Store.saveSession(s)
        return s
    }

    // ---------- HELPERS SYNC ----------

    /** Pousse l'état local en sérialisant les envois concurrents (coalesce si plusieurs appels). */
    fun tryPush() {
        if (!configured()) return
        if (!pushInFlight.compareAndSet(false, true)) {
            pushPending.set(true)
            return
        }
        try {
            do {
                pushPending.set(false)
                val s = Store.session() ?: return
                try { pushState(s, Store.exportState()) } catch (_: Exception) {}
            } while (pushPending.get())
        } finally {
            pushInFlight.set(false)
        }
    }

    /** Déclenche un push asynchrone sans empiler de threads. */
    fun tryPushAsync() {
        if (!configured() || Store.session() == null) return
        if (pushInFlight.get()) {
            pushPending.set(true)
            return
        }
        syncExecutor.execute { tryPush() }
    }

    /** Tire l'état distant et le FUSIONNE (clé par clé). true si quelque chose a changé. */
    fun tryPull(): Boolean {
        if (!configured()) return false
        val s = Store.session() ?: return false
        return try {
            pullState(s)?.let { Store.importState(it) } ?: false
        } catch (_: Exception) { false }
    }

    /**
     * À la CONNEXION uniquement : l'état du compte remplace ce qu'il y avait sur
     * l'appareil (restes d'un autre compte, etc.). Ailleurs, utiliser `tryPull`.
     */
    fun adoptRemote(): Boolean {
        if (!configured()) return false
        val s = Store.session() ?: return false
        return try {
            pullState(s)?.let { Store.adoptState(it); true } ?: false
        } catch (_: Exception) { false }
    }
}

/* ===== Suppression de compte (exigence Google Play) =====
   Appelle la fonction `delete_own_account` (security definer, cf. supabase/account-deletion.sql).
   La clé d'administration n'est donc JAMAIS embarquée dans l'APK : la fonction s'exécute
   côté serveur et ne peut effacer que le compte de l'appelant. */
fun deleteOwnAccount(): Boolean {
    val s = Store.session() ?: return false
    return try {
        val req = okhttp3.Request.Builder()
            .url("${Supa.URL}/rest/v1/rpc/delete_own_account")
            .header("apikey", Supa.ANON)
            .header("Authorization", "Bearer ${s.access}")
            .header("Content-Type", "application/json")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        Supa.http.newCall(req).execute().use { it.isSuccessful }
    } catch (e: Exception) {
        android.util.Log.w("LifeOS", "deleteOwnAccount", e); false
    }
}
