package fr.bellenguez.lifeos

import android.content.Context
import android.net.Uri
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MÉDIAS DES NOTES — le chaînon qui manquait entre le téléphone et le PC.
 *
 * Jusqu'ici une pièce jointe n'existait que par son URI **locale** (`content://…` du
 * FileProvider ou de la galerie) : le texte de la note remontait dans Supabase, mais la
 * photo, la vidéo, le dessin et le mémo vocal restaient prisonniers du téléphone. Sur le
 * web on voyait donc des notes amputées.
 *
 * Principe : chaque pièce jointe gagne une **clé distante** `k` dans son JSON, en plus de
 * son URI locale `u`.
 * - `u` = l'original sur CE téléphone (affichage instantané, hors-ligne, aucun coût réseau)
 * - `k` = `<userId>/<empreinte>.<ext>` dans le bucket privé `media` (source partagée)
 *
 * Les deux coexistent : on lit toujours le local en priorité, et on ne tombe sur le réseau
 * que si le fichier n'est pas là (autre appareil, réinstallation, ou note venue du web).
 * L'empreinte est le SHA-256 du contenu : un même fichier n'est jamais téléversé deux fois,
 * et deux appareils qui ajoutent la même image convergent sur la même clé.
 */
object MediaSync {

    private const val BUCKET = "media"

    /** Au-delà, on n'envoie pas : le média reste lisible sur le téléphone, pas sur le web.
     *  Sans ce garde-fou, une seule vidéo non compressée peut vider le quota de stockage. */
    private const val MAX_UPLOAD = 25 * 1024 * 1024
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
    private val octet = "application/octet-stream".toMediaType()
    private val pushing = AtomicBoolean(false)

    /** Dossier des médias rapatriés depuis le bucket (distinct des originaux locaux). */
    private fun cacheDir(ctx: Context) = File(ctx.filesDir, "media-cache").apply { mkdirs() }

    fun cachedFile(ctx: Context, key: String): File =
        File(cacheDir(ctx), key.substringAfterLast('/'))

    /* ---------------- Lecture ---------------- */

    /**
     * L'URI à afficher pour une pièce jointe : le local s'il est encore lisible, sinon la
     * copie rapatriée du bucket. Renvoie null si on n'a ni l'un ni l'autre (hors-ligne et
     * jamais téléchargé) — l'appelant affiche alors un cadre « média indisponible ».
     */
    fun displayUri(ctx: Context, att: JSONObject): String? {
        val local = att.optString("u")
        if (local.isNotBlank() && readable(ctx, local)) return local
        val key = att.optString("k")
        if (key.isBlank()) return local.ifBlank { null }
        val f = cachedFile(ctx, key)
        if (f.exists() && f.length() > 0) return Uri.fromFile(f).toString()
        return if (download(ctx, key)) Uri.fromFile(f).toString() else null
    }

    private fun readable(ctx: Context, uri: String): Boolean = try {
        ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { true } ?: false
    } catch (e: Exception) { false }

    /* ---------------- Écriture ---------------- */

    /**
     * Téléverse une pièce jointe si elle ne l'est pas déjà et renvoie sa clé distante.
     * Idempotent : la clé dérive du contenu, et un fichier déjà présent n'est pas réécrit.
     */
    fun push(ctx: Context, uri: String): String? {
        val s = Store.session() ?: return null
        // Une image part toujours compressée : une photo de galerie n'a pas été réduite
        // à la prise de vue, et c'est le bucket qui paierait la pleine résolution.
        val bytes = compressedImage(ctx, Uri.parse(uri)) ?: try {
            ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() }
        } catch (e: Exception) { null } ?: return null
        if (bytes.isEmpty()) return null
        // Garde-fou vidéo : une capture non compressée peut faire des centaines de Mo et
        // vider à elle seule le quota de stockage. Au-delà, on garde le fichier en local.
        if (bytes.size > MAX_UPLOAD) {
            android.util.Log.w("LifeOS", "MediaSync: média de ${bytes.size / 1_000_000} Mo ignoré (trop lourd)")
            return null
        }

        val key = "${s.userId}/${sha(bytes)}${extOf(ctx, uri)}"
        return try {
            val req = Request.Builder()
                .url("${Supa.URL}/storage/v1/object/$BUCKET/$key")
                .header("apikey", Supa.ANON)
                .header("Authorization", "Bearer ${s.access}")
                // upsert : réécrire un contenu identique n'est pas une erreur
                .header("x-upsert", "true")
                .post(bytes.toRequestBody(octet))
                .build()
            http.newCall(req).execute().use { r ->
                if (r.isSuccessful || r.code == 409) key else null
            }
        } catch (e: Exception) { null }
    }

    private fun download(ctx: Context, key: String): Boolean {
        val s = Store.session() ?: return false
        return try {
            val req = Request.Builder()
                .url("${Supa.URL}/storage/v1/object/$BUCKET/$key")
                .header("apikey", Supa.ANON)
                .header("Authorization", "Bearer ${s.access}")
                .build()
            http.newCall(req).execute().use { r ->
                val body = r.body ?: return false
                if (!r.isSuccessful) return false
                val f = cachedFile(ctx, key)
                f.outputStream().use { out -> body.byteStream().copyTo(out) }
                f.length() > 0
            }
        } catch (e: Exception) { false }
    }

    /* ---------------- Rattrapage ---------------- */

    /**
     * Téléverse tout ce qui n'a pas encore de clé et réécrit les notes avec.
     * Appelé au démarrage et après une sauvegarde : les médias déjà pris en photo avant
     * cette version remontent donc tout seuls, sans rien demander à l'utilisateur.
     * À lancer hors du fil principal.
     */
    fun pushPending(ctx: Context) {
        if (Store.session() == null) return
        if (!pushing.compareAndSet(false, true)) return
        try {
            var anyChanged = false
            var sent = 0
            var failed = 0
            listOf("notes", "notes_arch").forEach { bucketKey ->
                var bucketChanged = false
                val list = NoteStore.read(bucketKey)
                list.forEach { note ->
                    val att = note.optJSONArray("att")
                    if (att != null) {
                        for (i in 0 until att.length()) {
                            val a = att.optJSONObject(i) ?: continue
                            if (a.optString("k").isNotBlank()) continue
                            val u = a.optString("u")
                            if (u.isBlank()) continue
                            val k = push(ctx, u)
                            if (k != null) { a.put("k", k); bucketChanged = true; sent++ } else failed++
                        }
                    }
                }
                if (bucketChanged) {
                    NoteStore.write(bucketKey, list)
                    anyChanged = true
                }
            }
            if (anyChanged) Supa.tryPush()
            // Trace volontairement gardée : sans elle, un bucket mal configuré échoue en
            // silence et on croit la synchro faite. `adb logcat -s LifeOS` suffit à trancher.
            if (sent > 0 || failed > 0) {
                android.util.Log.i("LifeOS", "MediaSync: $sent média(s) téléversé(s), $failed échec(s)")
            }
        } finally {
            pushing.set(false)
        }
    }

    /* ---------------- Utilitaires ---------------- */

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
            .take(40)

    /** Extension devinée depuis le type MIME, pour que le web sache quoi rendre. */
    private fun extOf(ctx: Context, uri: String): String {
        val mime = try { ctx.contentResolver.getType(Uri.parse(uri)) } catch (e: Exception) { null }
        return when {
            mime == null -> ".bin"
            mime.startsWith("image/png") -> ".png"
            mime.startsWith("image/") -> ".jpg"
            mime.startsWith("video/") -> ".mp4"
            mime.startsWith("audio/") -> ".m4a"
            else -> ".bin"
        }
    }
}
