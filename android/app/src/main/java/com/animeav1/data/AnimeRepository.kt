package com.animeav1.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import androidx.core.content.edit
import android.util.LruCache
import com.animeav1.data.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.coroutines.coroutineContext

object AnimeRepository {

    const val BASE_URL   = "https://animeav1.com"
    const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64; rv:120.0) Gecko/20100101 Firefox/120.0"
    const  val PAGE_SIZE         = 20

    // TTL constants
    private const val SERIES_TTL   = 30 * 60 * 1000L   // 30 min
    private const val EMBED_TTL    = 10 * 60 * 1000L   // 10 min
    private const val STREAM_TTL   = 10 * 60 * 1000L   // 10 min
    private const val SCHEDULE_TTL = 60 * 60 * 1000L   //  1 hour

    /**
     * Tope TOTAL (DNS + conexión + TLS + respuesta) para comprobar la playlist de Zilla antes de
     * reproducir. ⚠️ Es más estricto que media3 a propósito, no igual: media3 da 8 s de conexión +
     * 8 s de lectura por intento y reintenta. Un Zilla vivo pero lentísimo (más de 8 s para una
     * playlist de pocos KB) se daría por caído, y lo que cuesta es solo el orden: HLS sigue en el
     * panel y en la cadena de fallback. Con Zilla caído, Cloudflare tarda ~20 s en dar el 522.
     */
    private const val PLAYLIST_PROBE_TIMEOUT_MS = 8_000L

    /**
     * Tope TOTAL para sacar la URL de la página de un embed, contando todos los saltos (Voe son
     * dos). Lo normal es ~1,3 s; sin tope, un nodo que acepta la conexión y no contesta se comía
     * 15 s de conexión o 20 s de lectura POR SALTO —y OkHttp reintenta con la otra IP— con el
     * usuario mirando "Probando Voe…" y sin watchdog que lo vigile (ese empieza con el player).
     */
    private const val RESOLVE_BUDGET_MS = 10_000L

    /** Saltos de redirección por JavaScript que se siguen en Voe (stub → página real, y margen). */
    private const val VOE_MAX_HOPS = 3

    /**
     * Tope TOTAL para resolver Byse: tres POST pequeños (~0,3-0,6 s cada uno) más la prueba de
     * trabajo cuando no hay token guardado. Con la dificultad normal la prueba son milisegundos;
     * si Byse la sube (lo hace por IP cuando se le piden muchos retos: se vio pasar de 16 a 20 en
     * una hora de pruebas), no compensa esperar más que esto: Voe está en los mismos episodios.
     */
    private const val BYSE_BUDGET_MS = 12_000L

    /** Lo que se reserva del tope para verificar la solución y pedir el `playback` tras el cálculo. */
    private const val BYSE_NETWORK_RESERVE_MS = 3_000L

    /** Margen con el que se da por caducado el token de Byse antes de su `expires_in`. */
    private const val BYSE_TOKEN_MARGIN_MS = 60_000L

    /**
     * Cuánto se da por caído un proveedor que acaba de fallar: 10 min la primera vez y el doble
     * con cada fallo seguido, hasta 2 h; reproducir con él lo borra. Ver [markSourceFailed].
     */
    private const val FAILED_SOURCE_BASE_TTL = 10 * 60 * 1000L
    private const val FAILED_SOURCE_MAX_TTL  = 2 * 60 * 60 * 1000L
    // Una marca guardada que lleva más de esto sin repetirse se olvida al arrancar, racha incluida.
    private const val FAILED_SOURCE_FORGET_MS = 24 * 60 * 60 * 1000L

    /** Tope de una resolución DNS en [streamClient]. Ver [BoundedDns]. */
    private const val DNS_TIMEOUT_MS = 4_000L

    // In-memory caches. LruCache (thread-safe) bounds memory by entry count; TTL is still
    // checked on read so stale entries are never served. Caps a never-revisited key from
    // living for the whole process lifetime.
    private const val CACHE_MAX = 128
    private val seriesCache = LruCache<String, Pair<Long, Series>>(CACHE_MAX)
    private val embedCache  = LruCache<String, Pair<Long, List<EmbedServer>>>(CACHE_MAX)
    private val streamCache = LruCache<String, Pair<Long, String>>(CACHE_MAX)
    @Volatile private var scheduleCache: Pair<Long, Map<String, List<ScheduleItem>>>? = null

    private lateinit var client: OkHttpClient

    /**
     * User-Agent para Byse (API y reproductor, siempre el MISMO: la URL de su CDN va atada a la clase
     * de UA con la que se pidió y con otra da 404). Clase Android, que es lo que es la app: Byse le
     * pide una prueba de trabajo 16 veces más fácil que a un navegador de escritorio.
     */
    private val byseUserAgent: String by lazy {
        ByseParser.androidUserAgent(Build.VERSION.RELEASE.orEmpty(), Build.MODEL.orEmpty())
    }

    /**
     * El User-Agent con el que se piden la página del embed y el vídeo de [embedUrl]. El resto de
     * proveedores ven el Firefox de siempre ([USER_AGENT]).
     */
    fun userAgentFor(embedUrl: String?): String =
        if (embedUrl != null && ByseParser.handles(embedUrl)) byseUserAgent else USER_AGENT

    /** Token del captcha de Byse: vale 30 min y para TODOS sus vídeos (su web hace lo mismo). */
    private class ByseToken(val value: String, val validUntil: Long)
    @Volatile private var byseToken: ByseToken? = null

    /**
     * Un solo reto a la vez. Una resolución cancelada sigue en su hilo hasta que la prueba de trabajo
     * se entera, y volver a elegir Byse entretanto pedía un segundo reto: cada reto sin resolver
     * cuenta para que Byse suba la dificultad a esta IP.
     */
    private val byseLock = java.util.concurrent.locks.ReentrantLock()

    /**
     * Para todo lo que lleva a una URL de vídeo: páginas de embed y la comprobación de la playlist
     * de Zilla. **Sin la caché de disco**, que en el cliente principal fuerza `max-age=300` sobre
     * toda respuesta buena: seguiría afirmando que un Zilla recién caído funciona, y serviría
     * durante cinco minutos páginas con URLs de un solo uso (YourUpload) o atadas a la IP y al ASN
     * (Voe) aunque ya no valgan. La reutilización ya la da [streamCache], en memoria. Cada llamada
     * lleva su propio tope ([execute]).
     */
    private val streamClient: OkHttpClient by lazy {
        client.newBuilder().cache(null).dns(BoundedDns(DNS_TIMEOUT_MS)).build()
    }

    /**
     * DNS con tope propio. ⚠️ El `callTimeout` de OkHttp NO corta una resolución DNS: cancela
     * cerrando sockets, y mientras `getaddrinfo` está bloqueado aún no hay ninguno, así que la
     * llamada solo falla cuando el DNS por fin contesta (medido: tope de 1 s, fallo a los 4 s con un
     * DNS de 4 s). En una TV con un DNS que se cuelga, los topes de [execute] se pasaban por los
     * reintentos del resolver de Android. El hilo bloqueado se abandona; el pool es de hilos daemon.
     */
    private class BoundedDns(private val timeoutMs: Long) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val task = dnsPool.submit(Callable { Dns.SYSTEM.lookup(hostname) })
            try {
                return task.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                task.cancel(true)
                throw java.net.UnknownHostException("DNS sin respuesta en $timeoutMs ms: $hostname")
            } catch (e: ExecutionException) {
                throw (e.cause as? java.net.UnknownHostException)
                    ?: java.net.UnknownHostException(hostname).apply { initCause(e.cause) }
            } catch (e: InterruptedException) {
                task.cancel(true)
                throw InterruptedIOException("DNS interrumpido: $hostname")
            }
        }
    }

    private val dnsPool = Executors.newCachedThreadPool { r -> Thread(r, "dns").apply { isDaemon = true } }

    /**
     * Reloj de los topes y de los plazos de [failedSources]: `elapsedRealtime`, no la hora de
     * pared. Una TV recién encendida suele corregir la hora por NTP, y con `currentTimeMillis` ese
     * salto dispararía un "sin tiempo" falso o dejaría viva una marca de fallo.
     */
    private fun clock(): Long = SystemClock.elapsedRealtime()

    /** Un fallo de un proveedor: cuándo fue y cuántos lleva seguidos. Ver [markSourceFailed]. */
    private data class SourceFailure(val at: Long, val streak: Int) {
        val ttl: Long get() =
            (FAILED_SOURCE_BASE_TTL shl (streak - 1).coerceIn(0, 10)).coerceAtMost(FAILED_SOURCE_MAX_TTL)
    }

    /**
     * host del embed → su último fallo. Ver [markSourceFailed]. Con `synchronized` y no un
     * `ConcurrentHashMap.compute`, que es de API 24 (minSdk 21).
     */
    private val failedSources = HashMap<String, SourceFailure>()

    /**
     * [failedSources] en disco, `host → "horaDePared,racha"`. ⚠️ Sin esto las marcas morían con el
     * proceso, y en una TV la app se abre cada tarde con el proceso nuevo: el primer episodio de
     * cada sesión volvía a esperar a Zilla (caído desde hace días) y a un nodo de MP4Upload en
     * racha lenta que la sesión anterior ya había descartado. Se guarda la hora de PARED porque
     * `elapsedRealtime` vuelve a cero al reiniciar la tele; al leerla se convierte en edad.
     */
    private var failurePrefs: SharedPreferences? = null

    /** Must be called once from Application.onCreate() before any network call. */
    fun init(context: Context) {
        failurePrefs = context.getSharedPreferences("source_failures", Context.MODE_PRIVATE)
            .also(::restoreFailures)
        val httpCacheDir = File(context.cacheDir, "http_cache")
        client = OkHttpClient.Builder()
            .cache(Cache(httpCacheDir, 50L * 1024 * 1024)) // 50 MB disk cache
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            // Attach User-Agent on all requests
            .addInterceptor { chain ->
                val req = chain.request()
                chain.proceed(
                    req.newBuilder()
                        // Solo si la petición no trae el suyo (Byse lleva uno de clase Android que
                        // tiene que casar con el del reproductor; ver [userAgentFor]).
                        .apply { if (req.header("User-Agent") == null) header("User-Agent", USER_AGENT) }
                        // Solo si la petición no trae el suyo: `header()` REEMPLAZA, así que la
                        // comprobación de la playlist de Zilla mandaba esto en vez del `*/*` del
                        // reproductor aunque lo pidiera explícitamente.
                        .apply { if (req.header("Accept") == null) header("Accept", "application/json,*/*") }
                        .build()
                )
            }
            // Force OkHttp to cache successful responses for 5 min regardless of server headers
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (response.isSuccessful) {
                    response.newBuilder()
                        .removeHeader("Pragma")
                        .removeHeader("Cache-Control")
                        .header("Cache-Control", "public, max-age=300")
                        .build()
                } else response
            }
            .build()
    }

    private fun get(url: String): String {
        val req = Request.Builder().url(url).build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw Exception("HTTP ${res.code}")
            return res.body?.string() ?: throw Exception("Respuesta vacía")
        }
    }

    // ── Catálogo ──────────────────────────────────────────────────────────────

    suspend fun getCatalog(page: Int, search: String = "", filter: CatalogFilter = CatalogFilter()): CatalogPage = withContext(Dispatchers.IO) {
        val url = buildString {
            append("$BASE_URL/catalogo/__data.json?page=$page")
            if (search.isNotBlank())          append("&search=${URLEncoder.encode(search, "UTF-8")}")
            if (filter.category.isNotBlank()) append("&category=${filter.category}")
            if (filter.genre.isNotBlank())    append("&genre=${filter.genre}")
            if (filter.status.isNotBlank())   append("&status=${filter.status}")
            if (filter.order.isNotBlank())    append("&order=${filter.order}")
        }
        val data = SvelteKitDecoder.decode(get(url), "results")
            ?: throw Exception("No se pudo decodificar el catálogo")

        val results = mutableListOf<Anime>()
        val arr = data.optJSONArray("results") ?: return@withContext CatalogPage(results, 0)
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val cat  = item.optJSONObject("category")
            val title = item.optString("title")
            results.add(Anime(
                id       = item.optString("id"),
                title    = title,
                slug     = item.optString("slug"),
                // El catálogo NO trae duración ni nº de episodios, así que aquí solo puede
                // corregirse el tipo por el título; la ficha, que sí los trae, afina más. Ver
                // [MediaType].
                category = MediaType.refine(cat?.optString("name") ?: "", title),
                synopsis = item.optString("synopsis")
            ))
        }
        CatalogPage(results, data.optInt("total", 0))
    }

    // ── Serie ─────────────────────────────────────────────────────────────────

    suspend fun getSeries(slug: String): Series = withContext(Dispatchers.IO) {
        // Return cached entry if still fresh
        seriesCache.get(slug)?.let { (ts, series) ->
            if (System.currentTimeMillis() - ts < SERIES_TTL) return@withContext series
        }

        val data = SvelteKitDecoder.decode(get("$BASE_URL/media/$slug/__data.json"), "media")
            ?: throw Exception("No se pudo decodificar la serie")
        val m = data.optJSONObject("media")
            ?: throw Exception("Respuesta inválida")

        val episodes = mutableListOf<EpisodeRef>()
        val epArr = m.optJSONArray("episodes")
        if (epArr != null) {
            for (i in 0 until epArr.length()) {
                val ep = epArr.optJSONObject(i) ?: continue
                episodes.add(EpisodeRef(ep.optInt("number", i + 1), ep.optInt("id", 0)))
            }
        }
        episodes.sortBy { it.number }
        val cat    = m.optJSONObject("category")
        // Título en español: el sitio lo guarda en `aka` por idioma y a veces es el único sitio
        // donde dice que la obra es una película ("… la Película: Last Evolution Kizuna").
        val akaEs  = m.optJSONObject("aka")?.optString("es-419").orEmpty()
        val genres = mutableListOf<String>()
        m.optJSONArray("genres")?.let { arr ->
            for (i in 0 until arr.length()) genres.add(arr.optJSONObject(i)?.optString("name") ?: "")
        }
        val relations = mutableListOf<Relation>()
        m.optJSONArray("relations")?.let { arr ->
            for (i in 0 until arr.length()) {
                val rel  = arr.optJSONObject(i) ?: continue
                val dest = rel.optJSONObject("destination") ?: continue
                relations.add(Relation(
                    type      = rel.optInt("type", 10),
                    id        = dest.optInt("id", 0),
                    slug      = dest.optString("slug"),
                    title     = dest.optString("title"),
                    startDate = dest.optString("startDate").take(4)
                ))
            }
        }
        val series = Series(
            id            = m.optInt("id", 0),
            title         = m.optString("title", slug),
            slug          = m.optString("slug", slug),
            synopsis      = m.optString("synopsis"),
            // ⚠️ Tipo DEDUCIDO, no el que trae el sitio: ver [MediaType] (el sitio marca como
            // "TV Anime" hasta las películas).
            category      = MediaType.refine(
                category       = cat?.optString("name") ?: "",
                title          = m.optString("title", slug),
                aka            = akaEs,
                episodesCount  = m.optInt("episodesCount", episodes.size),
                runtimeMinutes = m.optInt("runtime", 0),
                status         = m.optInt("status", -1)
            ),
            genres        = genres.filter { it.isNotBlank() },
            status        = m.optInt("status", 0),
            score         = m.optDouble("score", 0.0),
            votes         = m.optInt("votes", 0),
            episodesCount = m.optInt("episodesCount", episodes.size),
            // Ancla + cadencia para calcular el próximo episodio. `nextDate` puede venir null en
            // las series terminadas, y entonces `startDate` sirve igual de ancla.
            airingAnchor  = (m.optString("nextDate").takeIf { it.isNotBlank() && it != "null" }
                ?: m.optString("startDate")).take(10),
            waitDays      = m.optInt("waitDays", 0),
            malId         = m.optInt("malId", 0),
            startDate     = (m.optString("startDate") ?: "").take(4),
            episodes      = episodes,
            relations     = relations
        )
        seriesCache.put(slug, System.currentTimeMillis() to series)
        series
    }

    // ── Embeds del episodio ───────────────────────────────────────────────────

    suspend fun getEmbeds(slug: String, number: Int): List<EmbedServer> = withContext(Dispatchers.IO) {
        val key = "$slug:$number"
        embedCache.get(key)?.let { (ts, data) ->
            if (System.currentTimeMillis() - ts < EMBED_TTL) return@withContext data
        }

        val data = SvelteKitDecoder.decode(
            get("$BASE_URL/media/$slug/$number/__data.json"), "episode"
        ) ?: return@withContext emptyList()

        // Ambas pistas (SUB y DUB), ya etiquetadas y sin los servidores no reproducibles.
        // El parseo vive en [EmbedParser] para poder testearlo con una captura real.
        val playable = EmbedParser.parse(data)
        embedCache.put(key, System.currentTimeMillis() to playable)
        playable
    }

    // ── Extracción de stream (Zilla, Voe, MP4Upload y similares) ──────────────

    suspend fun extractStreamUrl(embedUrl: String): String? = withContext(Dispatchers.IO) {
        streamCache.get(embedUrl)?.let { (ts, url) ->
            if (System.currentTimeMillis() - ts < STREAM_TTL) return@withContext url
        }
        // La prueba de trabajo de Byse corre en sus propios hilos: que se paren si el usuario
        // elige otra fuente o sale del episodio (la corrutina se cancela).
        val job = coroutineContext[Job]

        val resolved = try {
            when {
                // Zilla "HLS": el .m3u8 es un transform directo del embed (sin JS ni token).
                "zilla-networks.com" in embedUrl -> resolveZilla(embedUrl)
                // ⚠️ Voe NUNCA cae al scraper genérico: su página real trae un mp4 señuelo que
                // `directUrlFrom` se tragaría (ver VoeParser).
                VoeParser.handles(embedUrl) -> resolveVoe(embedUrl)
                // Byse: prueba de trabajo + AES-GCM. El HTML del embed no trae nada que scrapear.
                ByseParser.handles(embedUrl) -> resolveByse(embedUrl) { job?.isActive == false }
                // El resto: scrapear la URL directa del HTML del embed.
                else -> scrapeStreamUrl(embedUrl)
            }
        } catch (e: Exception) {
            null
        }

        if (resolved != null) streamCache.put(embedUrl, System.currentTimeMillis() to resolved)
        resolved
    }

    /**
     * player.zilla-networks.com/play/<id>  →  /m3u8/<id>  (id de 32 chars), y solo si esa playlist
     * responde de verdad.
     *
     * ⚠️ Sin la comprobación, esto no fallaba NUNCA: es un cambio de texto en la URL. Con Zilla
     * caído (desde ~2026-09-21 su origen no contesta y Cloudflare da 522 a los 20 s) el reproductor
     * recibía una URL "buena", media3 se quedaba en BUFFERING cortando cada intento a los 8 s, y
     * solo el watchdog lo mataba a los 25 s — en cada episodio, porque HLS es lo primero de la
     * lista. Ahora falla aquí, como cualquier otra fuente, y el fallback salta enseguida.
     */
    private fun resolveZilla(embedUrl: String): String? {
        val playlist = StreamUrlParser.zillaM3u8(embedUrl) ?: return null
        return playlist.takeIf { playlistAnswers(it, StreamUrlParser.refererOf(embedUrl) ?: BASE_URL) }
    }

    /** GET corto a la playlist con las mismas cabeceras que mandará el reproductor. */
    private fun playlistAnswers(url: String, referer: String): Boolean {
        val req = Request.Builder().url(url)
            .header("Referer", referer)
            // El interceptor global pone `application/json,*/*`; media3 no lo manda.
            .header("Accept", "*/*")
            .header("Sec-Fetch-Site", StreamUrlParser.secFetchSite(url, referer))
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Dest", "empty")
            .build()
        return execute(req, deadlineAt = clock() + PLAYLIST_PROBE_TIMEOUT_MS) { res ->
            res.code == 200 && StreamUrlParser.looksLikePlaylist(res.body?.string().orEmpty())
        }
    }

    /**
     * Voe: el embed es un stub que redirige por JavaScript a un dominio rotatorio, y la URL del
     * vídeo va ofuscada dentro de la página real. Todo el parseo vive en [VoeParser].
     *
     * La URL que sale va atada a la IP y al ASN de quien la pidió y caduca a las 4 h (`e=14400`),
     * así que los 10 min de [STREAM_TTL] quedan muy por dentro.
     */
    private fun resolveVoe(embedUrl: String): String? {
        val deadlineAt = clock() + RESOLVE_BUDGET_MS   // para TODOS los saltos
        var url = embedUrl
        var referer = BASE_URL
        repeat(VOE_MAX_HOPS) {
            val html = fetchHtml(url, referer, deadlineAt)
            VoeParser.streamFrom(html)?.let { return it }
            val next = VoeParser.redirectFrom(html) ?: return null
            referer = url
            url = next
        }
        return null
    }

    /**
     * Byse (ver [ByseParser], que documenta el protocolo): con un token guardado es UNA petición;
     * sin él, reto → prueba de trabajo → verificar → playback. El token se comparte entre vídeos
     * 30 min, así que en un maratón la prueba de trabajo se hace dos veces por hora. Si el token
     * guardado ya no vale (428), se consigue otro UNA vez.
     */
    private fun resolveByse(embedUrl: String, cancelled: () -> Boolean): String? {
        val deadlineAt = clock() + BYSE_BUDGET_MS
        val api = ByseParser.apiBase(embedUrl) ?: return null
        byseToken?.takeIf { it.validUntil > clock() }?.let { saved ->
            when (val r = bysePlayback(api, embedUrl, saved.value, deadlineAt)) {
                is ByseResult.Stream -> return r.url
                // Solo si sigue siendo ESE: otra resolución puede haber conseguido ya uno nuevo.
                ByseResult.NeedsCaptcha -> synchronized(this) { if (byseToken === saved) byseToken = null }
                ByseResult.Failed -> return null
            }
        }
        val token = freshByseToken(api, embedUrl, deadlineAt, cancelled) ?: return null
        return (bysePlayback(api, embedUrl, token, deadlineAt) as? ByseResult.Stream)?.url
    }

    /** Un token válido: el que acabe de conseguir otra resolución, o uno nuevo (con el candado). */
    private fun freshByseToken(api: String, embedUrl: String, deadlineAt: Long, cancelled: () -> Boolean): String? {
        val wait = (deadlineAt - clock()).coerceAtLeast(0)
        if (!byseLock.tryLock(wait, TimeUnit.MILLISECONDS)) return null
        try {
            byseToken?.takeIf { it.validUntil > clock() }?.let { return it.value }
            return byseCaptcha(api, embedUrl, deadlineAt, cancelled)
        } finally {
            byseLock.unlock()
        }
    }

    private sealed class ByseResult {
        class Stream(val url: String) : ByseResult()
        object NeedsCaptcha : ByseResult()
        object Failed : ByseResult()
    }

    /** Reto → prueba de trabajo (repartida entre núcleos) → verificar. Guarda el token. */
    private fun byseCaptcha(api: String, embedUrl: String, deadlineAt: Long, cancelled: () -> Boolean): String? {
        val challenge = byseRequest("$api/captcha", embedUrl, "{}", deadlineAt) { res ->
            if (res.isSuccessful) ByseParser.challengeFrom(res.body?.string().orEmpty()) else null
        } ?: return null
        val powDeadline = deadlineAt - BYSE_NETWORK_RESERVE_MS
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val solution = BysePow.solve(challenge.nonce, challenge.difficulty, threads) {
            cancelled() || clock() > powDeadline
        } ?: return null
        val (token, expiresInS) = byseRequest(
            "$api/captcha/verify", embedUrl, ByseParser.verifyBody(challenge, solution), deadlineAt
        ) { res ->
            if (res.isSuccessful) ByseParser.captchaTokenFrom(res.body?.string().orEmpty()) else null
        } ?: return null
        byseToken = ByseToken(token, clock() + expiresInS * 1000 - BYSE_TOKEN_MARGIN_MS)
        return token
    }

    private fun bysePlayback(api: String, embedUrl: String, token: String, deadlineAt: Long): ByseResult =
        byseRequest("$api/playback", embedUrl, ByseParser.PLAYBACK_BODY, deadlineAt, token) { res ->
            when {
                res.code == 428 -> ByseResult.NeedsCaptcha
                !res.isSuccessful -> ByseResult.Failed
                else -> ByseParser.streamFrom(res.body?.string().orEmpty())
                    ?.let { ByseResult.Stream(it) } ?: ByseResult.Failed
            }
        }

    /** POST JSON a la API de Byse con su User-Agent (el que usará el reproductor). */
    private fun <T> byseRequest(
        url: String, embedUrl: String, body: String, deadlineAt: Long,
        captchaToken: String? = null, read: (okhttp3.Response) -> T
    ): T {
        val origin = "https://" + (runCatching { java.net.URI(embedUrl).host }.getOrNull() ?: "byselapuix.com")
        val req = Request.Builder().url(url)
            .header("User-Agent", userAgentFor(embedUrl))
            .header("Referer", embedUrl)
            .header("Origin", origin)
            .apply { if (captchaToken != null) header("X-Captcha-Token", captchaToken) }
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return execute(req, deadlineAt, read)
    }

    /**
     * Descarga el HTML del embed y busca en él un .m3u8/.mp4 directo. El parseo vive en
     * [StreamUrlParser] (sin red ni Android) para poder testearlo con fixtures capturados:
     * los regex son la pieza que más veces se ha roto.
     */
    private fun scrapeStreamUrl(embedUrl: String): String? =
        StreamUrlParser.streamFromEmbedPage(
            fetchHtml(embedUrl, BASE_URL, clock() + RESOLVE_BUDGET_MS)
        )

    private fun fetchHtml(url: String, referer: String, deadlineAt: Long): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", referer)
            .build()
        return execute(req, deadlineAt) { it.body?.string() ?: "" }
    }

    /**
     * Ejecuta [req] en [streamClient] con un tope TOTAL que acaba en [deadlineAt] (en [clock]). Es
     * el `callTimeout` de OkHttp, que sí corta una llamada bloqueada (un `withTimeout` de
     * corrutinas no: el hilo de IO seguiría esperando al socket). El DNS lo acota [BoundedDns].
     */
    private fun <T> execute(req: Request, deadlineAt: Long, read: (okhttp3.Response) -> T): T {
        val left = deadlineAt - clock()
        if (left <= 0) throw InterruptedIOException("sin tiempo para ${req.url.host}")
        val call = streamClient.newCall(req)
        call.timeout().timeout(left, TimeUnit.MILLISECONDS)
        return call.execute().use(read)
    }

    // ── Fuentes que han fallado hace poco ────────────────────────────────────

    /**
     * Apunta que el proveedor de [embedUrl] acaba de fallar (no resolvió, se quedó callado o media3
     * dio error). Se guarda por HOST y no por embed: cuando Zilla se cae, se caen todos sus
     * episodios y las dos pistas a la vez.
     *
     * Solo sirve para ORDENAR: el reproductor deja esas fuentes para el final al elegir con qué
     * arrancar y a qué saltar, así que el episodio siguiente no vuelve a esperar a un servidor que
     * lleva minutos sin contestar. No esconde nada — siguen en el panel y en la cadena de fallback
     * —, no toca la preferencia guardada de la serie y se olvida sola.
     *
     * ⚠️ **Cuánto se olvida crece con cada fallo seguido** (10 min, 20, 40… hasta 2 h) y vuelve a
     * cero en cuanto reproduce ([markSourceWorking]). Con un plazo fijo de 10 min, más corto que un
     * episodio, en un maratón la marca ya había caducado al llegar el siguiente y cada episodio
     * volvía a esperar 8 s a un Zilla muerto. Un plazo fijo largo sería peor en el otro sentido: un
     * corte de red de un momento dejaría a Voe al final de la cola durante horas.
     *
     * Además olvida las URLs ya resueltas de TODOS los embeds de ese host, no solo del que falló:
     * si no, [streamCache] las seguiría entregando 10 min más (sin volver a comprobar la playlist de
     * Zilla, o con la URL de Voe atada a una IP que ya no es la nuestra) y "Reintentar" o elegir
     * "HLS (Doblado)" tras caerse "HLS (Subtitulado)" costaban otros 25 s de watchdog.
     */
    fun markSourceFailed(embedUrl: String) {
        val host = hostOf(embedUrl)
        if (host == null) { streamCache.remove(embedUrl); return }
        streamCache.snapshot().keys.filter { hostOf(it) == host }.forEach { streamCache.remove(it) }
        val now = clock()
        val streak = synchronized(failedSources) {
            val f = SourceFailure(now, (failedSources[host]?.streak ?: 0) + 1)
            failedSources[host] = f
            f.streak
        }
        failurePrefs?.edit { putString(host, "${System.currentTimeMillis()},$streak") }
    }

    /** El proveedor de [embedUrl] acaba de reproducir: deja de contar como caído. */
    fun markSourceWorking(embedUrl: String) {
        val host = hostOf(embedUrl) ?: return
        val had = synchronized(failedSources) { failedSources.remove(host) != null }
        if (had) failurePrefs?.edit { remove(host) }
    }

    /** Recupera las marcas de la sesión anterior (ver [failurePrefs]); las muy viejas se olvidan. */
    private fun restoreFailures(prefs: SharedPreferences) {
        val nowWall = System.currentTimeMillis()
        val now = clock()
        val stale = mutableListOf<String>()
        synchronized(failedSources) {
            for ((host, value) in prefs.all) {
                val parts = (value as? String)?.split(',')
                val wallAt = parts?.getOrNull(0)?.toLongOrNull()
                val streak = parts?.getOrNull(1)?.toIntOrNull()
                // La hora de pared puede ir hacia atrás (NTP): una edad negativa cuenta como recién.
                val age = wallAt?.let { (nowWall - it).coerceAtLeast(0) }
                if (age == null || streak == null || streak < 1 || age > FAILED_SOURCE_FORGET_MS) {
                    stale += host
                    continue
                }
                failedSources[host] = SourceFailure(now - age, streak)
            }
        }
        if (stale.isNotEmpty()) prefs.edit { stale.forEach(::remove) }
    }

    /**
     * Si el proveedor de [embedUrl] ha fallado dentro de su plazo. Al caducar NO se borra la
     * entrada: la racha tiene que sobrevivir para que el siguiente fallo pese el doble.
     */
    /**
     * Cuánto le queda a la marca de fallo del proveedor de [embedUrl] (0 = no ha fallado hace
     * poco). Sirve para ORDENAR las que han fallado entre sí: cuando fallan todas —un corte de red
     * las marca a la vez—, la que lleva más tiempo muerta (Zilla, con su racha) va la última, en vez
     * de volver al orden del sitio, que la pone primera.
     */
    fun failurePenalty(embedUrl: String): Long {
        val host = hostOf(embedUrl) ?: return 0
        val f = synchronized(failedSources) { failedSources[host] } ?: return 0
        return (f.at + f.ttl - clock()).coerceAtLeast(0)
    }

    private fun hostOf(url: String): String? =
        runCatching { URI(url).host?.lowercase() }.getOrNull()

    // ── Horario ───────────────────────────────────────────────────────────────

    suspend fun getSchedule(): Map<String, List<ScheduleItem>> = withContext(Dispatchers.IO) {
        scheduleCache?.let { (ts, data) ->
            if (System.currentTimeMillis() - ts < SCHEDULE_TTL) return@withContext data
        }

        val data = SvelteKitDecoder.decode(get("$BASE_URL/horario/__data.json"), "media")
            ?: return@withContext emptyMap()

        val arr = data.optJSONArray("media") ?: return@withContext emptyMap()

        val dayOrder = listOf("Lunes","Martes","Miércoles","Jueves","Viernes","Sábado","Domingo")
        val grouped  = mutableMapOf<String, MutableList<ScheduleItem>>()
        dayOrder.forEach { grouped[it] = mutableListOf() }

        for (i in 0 until arr.length()) {
            val item  = arr.optJSONObject(i) ?: continue
            val ep    = item.optJSONObject("latestEpisode")
            val cat   = item.optJSONObject("category")
            val dateStr = ep?.optString("createdAt") ?: item.optString("startDate") ?: ""
            val day   = parseDayOfWeek(dateStr)
            val schedTitle = item.optString("title")
            val sched = ScheduleItem(
                id                  = item.optInt("id", 0),
                title               = schedTitle,
                slug                = item.optString("slug"),
                category            = MediaType.refine(cat?.optString("name") ?: "", schedTitle),
                latestEpisodeNumber = ep?.optInt("number", 0) ?: 0,
                latestEpisodeDate   = dateStr.take(10),
                dayOfWeek           = day
            )
            grouped.getOrPut(day) { mutableListOf() }.add(sched)
        }
        val result = dayOrder.filter { grouped[it]?.isNotEmpty() == true }
            .associateWith { grouped[it]!! }
        scheduleCache = System.currentTimeMillis() to result
        result
    }

    private val ES_DAYS = mapOf(
        "Monday"    to "Lunes",
        "Tuesday"   to "Martes",
        "Wednesday" to "Miércoles",
        "Thursday"  to "Jueves",
        "Friday"    to "Viernes",
        "Saturday"  to "Sábado",
        "Sunday"    to "Domingo"
    )

    private fun parseDayOfWeek(iso: String): String {
        return try {
            val date = iso.take(10)
            val (y, m, d) = date.split("-").map { it.toInt() }
            val t = intArrayOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)
            val yr = if (m < 3) y - 1 else y
            val dow = (yr + yr/4 - yr/100 + yr/400 + t[m-1] + d) % 7
            val en = listOf("Sunday","Monday","Tuesday","Wednesday","Thursday","Friday","Saturday")[dow]
            ES_DAYS[en] ?: en
        } catch (e: Exception) { "Otros" }
    }
}
