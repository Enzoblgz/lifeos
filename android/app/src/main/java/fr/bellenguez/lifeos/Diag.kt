package fr.bellenguez.lifeos

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Temporaire : sauvegarde le serveur, envoie l'état du téléphone, écrit le résultat. */
object Diag {
    fun run(ctx: Context) {
        val dir = ctx.getExternalFilesDir(null) ?: return
        if (File(dir, "diag.ok").exists()) return
        Thread {
            val log = File(dir, "diag.txt")
            fun say(m: String) = log.appendText(m + "\n")
            try {
                var s = Store.session()
                if (s == null) {
                    say("PAS DE SESSION")
                    return@Thread
                }
                val read = "/rest/v1/user_state?user_id=eq.${s.userId}&select=data,updated_at"
                var r = call(read, s.access, null)
                if (r.first == 401) {
                    say("jeton expiré, rafraîchissement")
                    s = Supa.refresh(s)
                    Store.saveSession(s)
                    r = call(read, s.access, null)
                }
                say("lecture HTTP ${r.first}")
                if (r.first !in 200..299) {
                    say(r.second.take(300))
                    return@Thread
                }
                File(dir, "serveur-avant.json").writeText(r.second)

                // Le téléphone fait foi : toutes ses clés sont datées de maintenant.
                val data = Store.exportState()
                val ts = JSONObject()
                val now = System.currentTimeMillis()
                for (k in data.keys()) if (k != "_ts") ts.put(k, now)
                data.put("_ts", ts)
                val body = JSONArray().put(JSONObject().put("user_id", s.userId).put("data", data))
                val w = call("/rest/v1/user_state", s.access, body.toString())
                say("envoi HTTP ${w.first} ${w.second.take(300)}")
                if (w.first in 200..299) {
                    File(dir, "diag.ok").writeText("ok")
                    say("ENVOI RÉUSSI")
                }
            } catch (e: Exception) {
                say("ERREUR $e")
            }
        }.start()
    }

    private fun call(path: String, token: String, body: String?): Pair<Int, String> {
        val c = URL(Supa.URL + path).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.setRequestProperty("apikey", Supa.ANON)
        c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Prefer", "resolution=merge-duplicates,return=minimal")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val stream = if (code < 400) c.inputStream else c.errorStream
        return code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
    }
}
