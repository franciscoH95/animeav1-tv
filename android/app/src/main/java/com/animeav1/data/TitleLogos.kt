package com.animeav1.data

import android.content.Context
import android.content.SharedPreferences
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Resuelve el logo de título de una serie (ver [TitleLogo]): malId → IMDb (ARM) → URL de metahub.
 *
 * Una petición a ARM por serie y no más: el resultado se guarda en SharedPreferences —también el
 * "no tiene", para no volver a preguntar en cada pantalla— y en memoria. Que una serie no tenga
 * logo no es un error: se enseña el título en texto, como antes.
 *
 * ⚠️ Son servicios de terceros no oficiales (ARM, comunitario; metahub, de Stremio). Cualquier fallo
 * —sin red, timeout, respuesta rara— acaba en "sin logo" y NO se guarda, para reintentar otro día.
 */
object TitleLogos {

    private const val PREFS = "title_logos"
    /** Un IMDb encontrado no cambia: se guarda un mes. */
    private const val FOUND_TTL_MS = 30L * 24 * 60 * 60 * 1000
    /** "No tiene" sí puede cambiar (la tabla se completa con las series nuevas): tres días. */
    private const val MISSING_TTL_MS = 3L * 24 * 60 * 60 * 1000

    private lateinit var prefs: SharedPreferences
    /** malId → URL del logo, o "" si no tiene. */
    private val memory = LruCache<Int, String>(256)

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** Lo que ya se sabe sin pedir nada: la URL, "" si se sabe que no tiene, o null si no se sabe. */
    fun cached(malId: Int): String? {
        if (malId <= 0) return ""
        memory.get(malId)?.let { return it }
        if (!::prefs.isInitialized) return null
        val stored = prefs.getString(malId.toString(), null) ?: return null
        val (ts, imdb) = stored.split('|', limit = 2).let { (it[0].toLongOrNull() ?: 0L) to it.getOrElse(1) { "" } }
        val ttl = if (imdb.isEmpty()) MISSING_TTL_MS else FOUND_TTL_MS
        if (System.currentTimeMillis() - ts > ttl) return null
        val url = if (imdb.isEmpty()) "" else TitleLogo.logoUrl(imdb)
        memory.put(malId, url)
        return url
    }

    /** La URL del logo de la serie, o null si no tiene (o no se ha podido saber). */
    suspend fun resolve(malId: Int): String? {
        cached(malId)?.let { return it.ifEmpty { null } }
        return withContext(Dispatchers.IO) {
            val body = try {
                client.newCall(Request.Builder().url(TitleLogo.armUrl(malId)).build()).execute().use { res ->
                    when {
                        res.isSuccessful -> res.body?.string().orEmpty()
                        res.code == 404 -> ""          // ARM no conoce la serie: "no tiene"
                        else -> return@withContext null // fallo del servicio: no se guarda
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext null
            }
            val imdb = TitleLogo.imdbFromArm(body).orEmpty()
            if (::prefs.isInitialized) {
                prefs.edit().putString(malId.toString(), "${System.currentTimeMillis()}|$imdb").apply()
            }
            val url = if (imdb.isEmpty()) "" else TitleLogo.logoUrl(imdb)
            memory.put(malId, url)
            url.ifEmpty { null }
        }
    }
}
