package com.animeav1.ui.player

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.core.content.ContextCompat
import coil.load
import com.animeav1.AnimeApp
import com.animeav1.R
import com.animeav1.viewmodel.BannerViewModel
import com.animeav1.data.AnimeImages
import com.animeav1.data.AnimeRepository
import com.animeav1.data.PlaybackSettings
import com.animeav1.data.TitleLogos
import com.animeav1.data.ByseParser
import com.animeav1.data.LocalRepository
import com.animeav1.data.StreamUrlParser
import com.animeav1.data.local.AppDatabase
import com.animeav1.data.model.AudioTrack
import com.animeav1.data.model.EmbedServer
import com.animeav1.ui.series.SeriesActivity
import com.animeav1.viewmodel.PlayerViewModel
import com.animeav1.viewmodel.PlayerViewModel.StreamState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@UnstableApi
class PlayerActivity : FragmentActivity() {

    private lateinit var vm: PlayerViewModel
    private lateinit var loadingOverlay: View
    private lateinit var epInfoBlock: View
    private lateinit var loadingBar: ProgressBar
    private lateinit var bufferingSpinner: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var errorActions: View
    private lateinit var btnErrorRetry: Button
    private lateinit var btnErrorServers: Button
    private lateinit var btnErrorExit: Button
    private lateinit var serverPanel: View
    private lateinit var serverList: androidx.recyclerview.widget.RecyclerView
    private lateinit var serverAdapter: ServerAdapter
    private lateinit var serverLayout: androidx.recyclerview.widget.LinearLayoutManager
    private lateinit var playerView: PlayerView

    // Custom controls overlay
    private lateinit var controlsOverlay: View
    private lateinit var ctrlTitle: TextView
    private lateinit var ctrlSubtitle: TextView
    private lateinit var ctrlPosition: TextView
    private lateinit var ctrlDuration: TextView
    private lateinit var ctrlTimebar: DefaultTimeBar
    private lateinit var btnPrevEp: ImageButton
    private lateinit var btnRew: ImageButton
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnFfwd: ImageButton
    private lateinit var ctrlFocusLabel: TextView
    private lateinit var btnNextEp: ImageButton
    private lateinit var btnServers: ImageButton
    private lateinit var btnWatched: ImageButton

    // Resume prompt
    private lateinit var resumeOverlay: View
    private lateinit var resumeSubtitle: TextView
    private lateinit var btnResume: Button
    private lateinit var btnRestart: Button

    // Next-episode auto-play card
    private lateinit var nextEpisodeCard: View
    private lateinit var nextEpThumb: ImageView
    private lateinit var nextEpTitle: TextView
    private lateinit var nextEpCountdown: TextView
    private lateinit var nextEpProgress: ProgressBar
    private lateinit var btnPlayNext: Button
    private lateinit var btnCancelNext: Button

    /** All local state goes through the repository — the promotion and resume-point rules live
     *  there, and this Activity used to carry a second, drifting copy of them. */
    private val local by lazy { LocalRepository(AppDatabase.get(applicationContext)) }

    private var player: ExoPlayer? = null
    private var progressSaver: Job? = null
    private var controlsHideJob: Job? = null
    private var controlsUpdateJob: Job? = null
    private var endMonitorJob: Job? = null
    private var nextCountdownJob: Job? = null
    private var stallWatchdogJob: Job? = null
    private var nextCardHandled = false
    /** Ya se ha lanzado la vuelta a la ficha (STATE_ENDED puede reemitirse). */
    private var returningToSeries = false

    /**
     * Modo scrub: posición objetivo mientras el usuario mantiene IZQ/DER, y cuántas repeticiones
     * lleva (el paso crece para poder cruzar un episodio entero sin soltar).
     *
     * ⚠️ Antes cada repetición de tecla era un `seekForward()` REAL: mantener DERECHA lanzaba un salto
     * de 10 s por repetición y cada uno rebufferizaba, así que atravesar 24 min llevaba ~7 s de
     * tirones. Ahora solo se mueve un número y la barra; el `seekTo` de verdad se hace UNA vez al
     * soltar la tecla.
     */
    private var scrubTargetMs = -1L
    private var scrubRepeats = 0

    private var awaitingResumeChoice = false
    private var resumePromptPositionMs = 0L

    /** Qué fuente toca, quién la eligió y qué viaja al episodio siguiente. */
    private val playbackSettings by lazy { PlaybackSettings(applicationContext) }
    private val sources = SourceSelector(
        penaltyOf = AnimeRepository::failurePenalty,
        av1Hardware = { Av1Support.hardwareMain10 },
        defaultAudio = { playbackSettings.defaultAudio }
    )
    private val embedList get() = sources.embeds
    private val selectedEmbed get() = sources.selected

    private var currentStreamUrl: String? = null

    /**
     * El embed al que pertenece [currentStreamUrl]. Es lo que dice qué está sonando: `selectedEmbed`
     * puede ir por delante (un cambio del panel que aún resuelve), y un player recreado sobre la URL
     * vieja no puede heredar ese nombre. Se fija y se olvida SIEMPRE junto con la URL
     * ([forgetStream]).
     */
    private var currentStreamEmbed: EmbedServer? = null

    /** El stream de [currentStreamUrl] ya ha llegado a READY alguna vez (paciencia del watchdog). */
    private var currentStreamPlayed = false

    /**
     * Última vez que llegaron bytes de la red (lo escribe el hilo de carga de media3). Con esto el
     * watchdog distingue un handshake lento de un CDN muerto: un nodo de MP4Upload en racha lenta
     * tarda hasta ~42 s en contestar al TLS sin mandar nada, y no está muerto.
     */
    @Volatile private var lastNetActivityAt = 0L

    /** Caudal del stream actual y tamaño de su fichero. Ver [judgeThroughput]. */
    private var meter = ThroughputMeter()

    /** El nodo del MP4Upload actual ya tiene veredicto de caudal / ya se ha apuntado como lento. */
    private var nodeJudged = false
    private var nodeMarkedSlow = false

    /** Uno por player: el cargador de un player ya liberado no puede ensuciar el medidor del nuevo. */
    private fun netActivity(meter: ThroughputMeter) = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            if (!isNetwork) return
            val now = SystemClock.elapsedRealtime()
            lastNetActivityAt = now
            meter.start(now)
            if (meter.fileBytes == 0L) {
                meter.fileBytes = PlaybackPolicy.totalSizeFrom(source.responseHeaders, dataSpec.position)
            }
        }
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (!isNetwork) return
            lastNetActivityAt = SystemClock.elapsedRealtime()
            meter.add(bytesTransferred)
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            if (isNetwork) meter.end(SystemClock.elapsedRealtime())
        }
    }

    /**
     * El player actual tiene pista de vídeo pero ningún decodificador la ha aceptado: sonaría SOLO
     * AUDIO sobre negro. Lo pone `onTracksChanged` antes del READY de la misma actualización, para
     * que ese READY no la dé por buena (ni la guarde como preferencia).
     */
    private var videoUnplayable = false

    /** Cuándo se creó el player del stream actual (para medir cuánto tarda en empezar a sonar). */
    private var playerStartedAt = 0L

    /** Cuándo empezó a sonar el player actual y cuántos fotogramas AV1 ha perdido desde entonces. */
    private var playingSinceAt = 0L
    private var av1DroppedFrames = 0
    private var currentReferer: String = AnimeRepository.BASE_URL
    private var resumePositionMs: Long = 0L
    private var resumePlayWhenReady: Boolean = true

    /** Server actually playing right now (selectedEmbed may point to a switch attempt). */
    private var playingEmbed: EmbedServer? = null

    /** Set by the "Continuar viendo" row of Inicio: resume at the saved point without prompting. */
    private var autoResume = false

    private var slug            = ""
    private var number          = 1
    private var title           = ""
    private var coverUrl        = ""
    private var backdropUrl     = ""
    private var isWatched       = false
    private var totalEpisodes   = 0
    private var minEpisode      = 1
    private var maxEpisode      = 0
    private var seriesStatus     = -1
    private var seriesStartDate  = ""
    private var seriesCategory   = ""

    /**
     * Si ahora puede existir un player: entre onStart y onStop (API > 23) o entre onResume y onPause
     * (API ≤ 23), justo los tramos en que el ciclo de vida lo crea y lo libera. ⚠️ No basta mirar el
     * estado del Lifecycle: en API ≤ 23 tras onPause sigue en STARTED, así que una URL que llegaba
     * con la Activity pausada (tras un overlay translúcido, o entre onPause y onStop) creaba un
     * player que onStop no libera en esas versiones — y seguía sonando tras HOME.
     */
    private var playbackAllowed = false

    /** True cuando el episodio ofrece SUB y DUB: solo entonces se nombra la pista en los avisos. */
    private var hasBothTracks = false

    /** Se completa cuando ya se ha leído `series_prefs`; el pick por defecto la espera. */
    private val prefsReady = CompletableDeferred<Unit>()

    /** True while re-resolving a server for the episode that is already playing: resume in place
     *  on the new server, skipping the "¿Continuar viendo?" prompt. */
    private var pendingServerSwitch = false

    /** Ya se ha pedido cambiar de episodio: `goToEpisode` no debe lanzar otro. */
    private var leavingEpisode = false

    /**
     * Rótulo del overlay mientras se resuelve, cuando no es el genérico ("HLS no responde.
     * Probando Voe…"). Hace falta guardarlo porque `StreamState.Resolving` vuelve a pintar el
     * overlay justo después de `onServerSelected`: escrito solo en `statusText`, el aviso duraba
     * un frame y el usuario solo veía cambiar el nombre del servidor.
     */
    private var loadingNote: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)

        slug            = intent.getStringExtra("slug")          ?: ""
        number          = intent.getIntExtra("number", 1)
        title           = intent.getStringExtra("title")         ?: ""
        coverUrl        = intent.getStringExtra("coverUrl")      ?: ""
        backdropUrl     = intent.getStringExtra("backdropUrl")   ?: ""
        isWatched       = intent.getBooleanExtra("isWatched", false)
        totalEpisodes   = intent.getIntExtra("totalEpisodes", 0)
        minEpisode      = intent.getIntExtra("minEpisode", 1)
        maxEpisode      = intent.getIntExtra("maxEpisode", minEpisode + totalEpisodes - 1)
        seriesStatus    = intent.getIntExtra("seriesStatus", -1)
        seriesStartDate = intent.getStringExtra("startDate") ?: ""
        seriesCategory  = intent.getStringExtra("category") ?: ""
        sources.startFromIntent(
            intent.getStringExtra("preferredServer"),
            intent.getStringExtra("preferredAudio"),
            fromUser = intent.getBooleanExtra("preferredFromUser", false)
        )
        if (savedInstanceState != null) sources.restoreCarried(
            savedInstanceState.getString(STATE_CARRIED_SERVER), savedInstanceState.getString(STATE_CARRIED_AUDIO)
        )
        autoResume      = intent.getBooleanExtra("autoResume", false)

        vm = ViewModelProvider(this)[PlayerViewModel::class.java]

        loadingOverlay = findViewById(R.id.loading_overlay)
        epInfoBlock    = findViewById(R.id.ep_info_block)
        loadingBar     = findViewById(R.id.loading)
        bufferingSpinner = findViewById(R.id.buffering_spinner)
        statusText     = findViewById(R.id.status_text)
        errorActions   = findViewById(R.id.error_actions)
        btnErrorRetry  = findViewById(R.id.btn_error_retry)
        btnErrorServers = findViewById(R.id.btn_error_servers)
        btnErrorExit   = findViewById(R.id.btn_error_exit)
        serverPanel    = findViewById(R.id.server_panel)
        serverList     = findViewById(R.id.server_list)
        playerView     = findViewById(R.id.player_view)

        controlsOverlay = findViewById(R.id.controls_overlay)
        ctrlTitle       = findViewById(R.id.ctrl_title)
        ctrlSubtitle    = findViewById(R.id.ctrl_subtitle)
        ctrlPosition    = findViewById(R.id.ctrl_position)
        ctrlDuration    = findViewById(R.id.ctrl_duration)
        ctrlTimebar     = findViewById(R.id.ctrl_timebar)
        btnPrevEp       = findViewById(R.id.btn_prev_ep)
        btnRew          = findViewById(R.id.btn_rew)
        btnPlayPause    = findViewById(R.id.btn_play_pause)
        btnFfwd         = findViewById(R.id.btn_ffwd)
        btnNextEp       = findViewById(R.id.btn_next_ep)
        btnServers      = findViewById(R.id.btn_servers)
        btnWatched      = findViewById(R.id.btn_watched)
        ctrlFocusLabel  = findViewById(R.id.ctrl_focus_label)
        setUpFocusLabels()

        resumeOverlay  = findViewById(R.id.resume_overlay)
        resumeSubtitle = findViewById(R.id.resume_subtitle)
        btnResume      = findViewById(R.id.btn_resume)
        btnRestart     = findViewById(R.id.btn_restart)

        nextEpisodeCard = findViewById(R.id.next_episode_card)
        nextEpThumb     = findViewById(R.id.next_ep_thumb)
        nextEpTitle     = findViewById(R.id.next_ep_title)
        nextEpCountdown = findViewById(R.id.next_ep_countdown)
        nextEpProgress  = findViewById(R.id.next_ep_progress)
        btnPlayNext     = findViewById(R.id.btn_play_next)
        btnCancelNext   = findViewById(R.id.btn_cancel_next)

        btnErrorRetry.setOnClickListener { retryCurrentSource() }
        btnErrorServers.setOnClickListener { openServerPanel() }
        btnErrorExit.setOnClickListener { finish() }

        setupEpisodeInfo()
        setupServerList()
        setupControlButtons()
        setupResumeButtons()
        setupNextEpisodeCard()
        observeViewModel()
        showLoading("Cargando…")
        // La preferencia de la serie manda sobre los extras del intent: los extras solo saben del
        // episodio anterior, y esto sabe de todas las veces que el usuario ha visto esta serie.
        lifecycleScope.launch {
            val saved = runCatching { local.prefsFor(slug) }.getOrNull()
            sources.applySaved(saved?.audio, saved?.server)
            prefsReady.complete(Unit)
            vm.loadEmbeds(slug, number)
            refreshMaxEpisode()
        }
    }

    private fun setupEpisodeInfo() {
        // Fondo: el backdrop de la serie, y SOLO si es nítido (como la ficha). ⚠️ No la portada:
        // desde *Continuar viendo* `backdropUrl` llega con la portada vertical, que estirada a
        // pantalla completa se veía borrosa. Si el extra no es un backdrop se deduce de la portada.
        val backdrop = findViewById<ImageView>(R.id.ep_backdrop)
        val backdropSrc = backdropUrl.takeIf { "/backdrops/" in it } ?: AnimeImages.backdropFromCover(coverUrl)
        if (backdropSrc.isNotBlank()) {
            backdrop.load(backdropSrc) {
                BannerViewModel.bannerRequest(this)
                crossfade(true)
                listener(onSuccess = { _, result ->
                    if (!AnimeImages.isSharpBanner(result.drawable.intrinsicWidth)) backdrop.setImageDrawable(null)
                })
            }
        }
        findViewById<TextView>(R.id.ep_badge).text = "EP $number"
        findViewById<TextView>(R.id.ep_series_title).text = title
        // El logo de título de la serie, si tiene (ver TitleLogos). La ficha suele estar ya en la
        // caché del repositorio (se viene de ella o la pide refreshMaxEpisode), y el logo en la de
        // TitleLogos: casi siempre llega antes de que acabe la carga. Si no, no pasa nada: se queda
        // el título en texto, que ya está.
        val logo = findViewById<ImageView>(R.id.ep_logo)
        lifecycleScope.launch {
            val malId = runCatching { AnimeRepository.getSeries(slug).malId }
                .onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return@launch
            val url = TitleLogos.resolve(malId) ?: return@launch
            logo.load(url) {
                crossfade(true)
                listener(onSuccess = { _, _ -> logo.visibility = View.VISIBLE })
            }
        }
    }

    private fun setupServerList() {
        // ⚠️ `pendingServerSwitch` también cuenta: durante un fallback automático el player ya se
        // liberó (player == null) pero hay un cambio en marcha con la posición guardada. Sin eso,
        // elegir otra fuente justo entonces salía con "¿Continuar viendo?" a mitad de episodio.
        serverAdapter = ServerAdapter(describe = { embed ->
            ServerLabel.of(
                embed.server, embed.url,
                hardwareAv1 = Av1Support.hardwareMain10,
                failedRecently = AnimeRepository.failurePenalty(embed.url) > 0
            )
        }) { embed ->
            onServerSelected(embed, fromUser = true, switchInPlace = player != null || pendingServerSwitch)
        }
        serverLayout = androidx.recyclerview.widget.LinearLayoutManager(this)
        serverList.layoutManager = serverLayout
        serverList.adapter = serverAdapter
    }

    private fun setupControlButtons() {
        ctrlTitle.text = title
        ctrlSubtitle.text =
            if (maxEpisode > 0) getString(R.string.episode_of, number, maxEpisode)
            else getString(R.string.episode_n, number)

        btnPlayPause.setOnClickListener { togglePlay(); resetHideTimer() }
        btnRew.setOnClickListener { player?.seekBack(); cancelNextIfAwayFromEnd(); resetHideTimer() }
        btnFfwd.setOnClickListener { player?.seekForward(); cancelNextIfAwayFromEnd(); resetHideTimer() }
        btnServers.setOnClickListener { openServerPanel() }
        btnWatched.setOnClickListener { toggleWatched(); resetHideTimer() }

        btnPrevEp.apply {
            // Keep focusable so the D-pad chain stays intact at the boundary; dim to signal unavailable.
            // goToEpisode() range-guards, so a click on the first episode is a harmless no-op.
            alpha = if (number > minEpisode) 1f else 0.4f
            setOnClickListener { goToEpisode(number - 1) }
        }
        btnNextEp.apply {
            alpha = if (number < maxEpisode) 1f else 0.4f
            setOnClickListener { goToNextEpisode() }
        }
        updateWatchedButton()
    }

    private fun setupResumeButtons() {
        btnResume.setOnClickListener {
            hideResumePrompt()
            resumePositionMs = resumePromptPositionMs
            initPlayer()
        }
        btnRestart.setOnClickListener {
            hideResumePrompt()
            resumePositionMs = 0L
            clearProgress()
            initPlayer()
        }
    }

    private fun goToNextEpisode() = goToEpisode(number + 1)

    private fun goToEpisode(ep: Int) {
        if (ep < minEpisode) return
        // Only bound going FORWARD. For an airing series maxEpisode can be a stale cached count
        // that is lower than the episode being watched (Inicio derives it from favorite_series),
        // and that must not turn "previous episode" into a silent no-op.
        if (ep > number && ep > maxEpisode) return
        // Una sola vez: un ⏭ mantenido (o dos seguidos antes de que el siguiente tome el foco)
        // lanzaba dos reproductores del mismo episodio, uno encima de otro.
        if (leavingEpisode) return
        leavingEpisode = true
        lifecycleScope.launch {
            // The target episode may already be watched (e.g. stepping back one episode).
            val watched = local.isWatched(slug, ep)
            val nextIntent = Intent(this@PlayerActivity, PlayerActivity::class.java).apply {
                putExtra("slug", slug)
                putExtra("number", ep)
                putExtra("title", title)
                putExtra("coverUrl", coverUrl)
                putExtra("backdropUrl", backdropUrl)
                putExtra("totalEpisodes", totalEpisodes)
                putExtra("minEpisode",     minEpisode)
                putExtra("maxEpisode",     maxEpisode)
                putExtra("seriesStatus",   seriesStatus)
                putExtra("startDate",      seriesStartDate)
                putExtra("category",       seriesCategory)
                putExtra("isWatched", watched)
                // Arrastra la pista (si venías viendo el doblaje, el episodio siguiente también
                // empieza doblado) y, si es elección del usuario, también el servidor.
                val carry = sources.unsavedChoice()
                if (carry != null) {
                    // Una elección del usuario que la tabla aún no tiene: el siguiente episodio la
                    // trata como guardada (ver `SourceSelector.carried`).
                    carry.server?.let { putExtra("preferredServer", it) }
                    putExtra("preferredAudio", carry.audio.name)
                    putExtra("preferredFromUser", true)
                } else selectedEmbed?.let {
                    // Lo que está sonando sin ser elección del usuario (el pick por defecto, un
                    // fallback): solo viaja la PISTA. ⚠️ El servidor no: tras UN fallback (Byse sin
                    // caudal un momento) el resto del maratón se quedaba en Voe aunque Byse volviera.
                    // Esquivar lo que ha fallado es cosa de las marcas de fallo, que caducan y crecen.
                    putExtra("preferredAudio", it.audio.name)
                }
            }
            startActivity(nextIntent)
            finish()
        }
    }

    /**
     * Refresca el número del último episodio con el conteo VIVO del sitio.
     *
     * Los extras pueden traerlo de una fila cacheada de `favorite_series` —la fila *Continuar viendo*
     * de Inicio no refresca los totales, eso solo pasa al abrir la ficha—, y en una serie en emisión
     * ese conteo va por detrás. Cuando coincide con el episodio que se está viendo, el reproductor
     * cree que es el último: ni ofrece el siguiente, ni deja avanzar con ⏭, y al marcar visto lo
     * trata como final de serie (moviéndola a Completadas). `getSeries` está cacheada, así que casi
     * siempre no cuesta red.
     */
    private fun refreshMaxEpisode() {
        lifecycleScope.launch {
            val real = runCatching { AnimeRepository.getSeries(slug) }.getOrNull()
                ?.episodes?.maxOfOrNull { it.number } ?: return@launch
            if (real <= maxEpisode) return@launch
            maxEpisode = real
            ctrlSubtitle.text = getString(R.string.episode_of, number, maxEpisode)
            btnNextEp.alpha = if (number < maxEpisode) 1f else 0.4f
        }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            vm.embeds.collectLatest { embeds ->
                embeds ?: return@collectLatest
                if (embeds.isEmpty()) { showError("No hay servidores disponibles"); return@collectLatest }
                sources.embeds = embeds
                hasBothTracks = embeds.any { it.audio == AudioTrack.SUB } &&
                                embeds.any { it.audio == AudioTrack.DUB }
                serverAdapter.setServers(embeds)
                // ⚠️ Esperar la preferencia de la serie. En un arranque limpio el orden se cumple
                // solo (loadEmbeds se lanza dentro de esa misma corrutina), pero al recrearse la
                // Activity el StateFlow retenido reemite la lista al instante y `pickDefault`
                // corría con la preferencia todavía sin aplicar: la serie que se veía
                // doblada arrancaba en subtitulado.
                prefsReady.await()
                onServerSelected(sources.pickDefault(embeds))
            }
        }
        lifecycleScope.launch {
            vm.error.collectLatest { err ->
                err ?: return@collectLatest
                showError(err)
            }
        }
        lifecycleScope.launch {
            vm.stream.collectLatest { state ->
                when (state) {
                    is StreamState.Resolving ->
                        showLoading(loadingNote ?: loadingText(state.embed))
                    is StreamState.Ready ->
                        if (!skipKnownSlowNode(state)) playStream(state.url, state.referer, state.embed)
                    is StreamState.Failed -> {
                        if (player != null && state.embed == playingEmbed) {
                            // Volver a pedir la fuente que ESTÁ sonando y que falle (un corte de un
                            // momento) no demuestra que esté caída: el stream que suena dice lo
                            // contrario. No se marca ni deja de ser a la que volver.
                            sources.abandonPick(state.embed)
                        } else {
                            noteSourceFailed(state.embed)
                        }
                        if (player != null) {
                            // Mid-playback switch failed: the old server keeps playing — don't
                            // cover it with the fullscreen error, just restore the selection.
                            pendingServerSwitch = false
                            sources.restoreSelection(playingEmbed)
                            serverAdapter.setSelected(playingEmbed)
                            hideLoading()
                            val previous = playingEmbed?.let { labelOf(it) } ?: "el servidor anterior"
                            Toast.makeText(
                                this@PlayerActivity,
                                "No se pudo cargar ${labelOf(state.embed)}. Sigues en $previous.",
                                Toast.LENGTH_LONG
                            ).show()
                            openServerPanel()
                        } else if (sources.nextUntried(state.embed) != null) {
                            // ⚠️ Antes esto era 25 s de spinner y luego un panel de "servidores": una
                            // decisión técnica que un usuario final no puede tomar. Se prueba sola la
                            // siguiente fuente de la MISMA pista de audio, que es lo que haría
                            // cualquier app de streaming, y solo si se agotan se pregunta.
                            // ⚠️ Leer ANTES de resetear: si venimos de un fallback en cadena, esto
                            // es lo único que recuerda que había un stream reproduciéndose y que su
                            // posición hay que conservarla.
                            val keepPosition = pendingServerSwitch
                            pendingServerSwitch = false
                            forgetStream()
                            playingEmbed = null
                            fallBackFrom(state.embed, switchInPlace = keepPosition)
                        } else {
                            // Sin player, pero `currentStreamUrl` puede seguir apuntando al stream
                            // ANTERIOR: los colectores no son lifecycle-aware, así que un cambio de
                            // servidor iniciado y luego mandado a background (HOME) libera el player
                            // en onStop y aun así entrega aquí el Failed. Si no se invalida, al
                            // volver `onStart → initPlayer()` reproduce el stream viejo pero fija
                            // `playingEmbed = selectedEmbed` = el embed que acaba de fallar, y esa
                            // identidad falsa se propaga a `preferredServer`/`preferredAudio` — el
                            // episodio siguiente arrancaría doblado con el usuario oyendo subtitulado.
                            pendingServerSwitch = false
                            forgetStream()
                            playingEmbed = null
                            showError("No se pudo cargar ${labelOf(state.embed)}. Elige otro servidor.")
                            openServerPanel()
                            vm.clearStream()
                        }
                    }
                    StreamState.Idle -> Unit
                }
            }
        }
    }

    /** "HLS", o "HLS (Doblado)" cuando el episodio ofrece las dos pistas y hay que distinguir. */
    private fun labelOf(embed: EmbedServer): String {
        if (!hasBothTracks) return embed.server
        val track = getString(
            if (embed.audio == AudioTrack.DUB) R.string.audio_dub else R.string.audio_sub
        )
        return getString(R.string.server_with_track, embed.server, track)
    }

    /**
     * @param fromUser true SOLO si esta fuente la ha elegido el usuario en el panel. ⚠️ Es lo único
     *   que se guarda en `series_prefs`: por aquí pasan también el pick automático del arranque y el
     *   fallback por fallo de CDN, y persistir esos convertía un accidente en la preferencia
     *   permanente de la serie. Un episodio recién emitido que el sitio publica solo en SUB haría que
     *   la serie que el usuario veía DOBLADA se abriera en subtitulado a partir de entonces, y un
     *   stall de 25 s en YourUpload (el único H.264) la dejaría fijada en HLS.
     *   Y ni siquiera eso se guarda al pulsar: se guarda cuando llega a READY ([SourceSelector.onSourceWorking]).
     * @param switchInPlace si el stream nuevo debe reanudar donde iba el anterior en vez de volver a
     *   preguntar "¿Continuar viendo?". ⚠️ Lo decide **quien llama**: el fallback libera el player
     *   ANTES de llegar aquí, así que `player != null` ya vale false y calcularlo aquí perdía la
     *   posición (el usuario veía el episodio empezar de cero, o un modal a mitad de reproducción).
     * @param note rótulo del overlay en lugar del genérico "Cargando vídeo desde X…".
     */
    private fun onServerSelected(
        embed: EmbedServer,
        fromUser: Boolean = false,
        switchInPlace: Boolean = player != null,
        note: String? = null
    ) {
        sources.onSelected(embed, fromUser)
        serverAdapter.setSelected(embed)
        closeServerPanel()
        pendingServerSwitch = switchInPlace
        loadingNote = note
        showLoading(note ?: "Cargando vídeo desde ${labelOf(embed)}…")
        vm.resolveStream(embed)
    }

    /**
     * La fuente que se está reproduciendo acaba de llegar a READY: deja de contar como caída, pasa
     * a ser a la que volver si la siguiente no arranca y, si es la que el usuario eligió en el
     * panel, se guarda como preferencia de la serie.
     */
    private fun onSourceWorking() {
        val embed = playingEmbed ?: return
        val isUserPick = sources.onSourceWorking(embed)
        // ⚠️ Byse NO: su veredicto de caudal marca este mismo host (byselapuix.com), y un READY
        // —el primero llega antes que el veredicto, y hay otro tras cada rebuffer o salto— le
        // borraba la marca y la racha. En una conexión lenta cada episodio volvía a empezar en Byse
        // para cambiar a Voe a los 5 s. A Byse le quita la marca solo [judgeThroughput].
        // (MP4Upload no tiene el problema: su veredicto marca el NODO, aN.mp4upload.com.)
        if (!ByseParser.handles(embed.url)) AnimeRepository.markSourceWorking(embed.url)
        if (!isUserPick) return
        // Fire-and-forget en appScope: debe sobrevivir a que el usuario salga del reproductor
        // justo después.
        val s = slug
        val audio = embed.audio.name
        val server = embed.server
        val repo = local
        AnimeApp.appScope.launch { repo.rememberPrefs(s, audio, server) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        sources.carried?.let {
            outState.putString(STATE_CARRIED_SERVER, it.server)
            outState.putString(STATE_CARRIED_AUDIO, it.audio.name)
        }
    }

    /** Una fuente no ha resuelto, se ha quedado callada o media3 ha dado error. */
    private fun noteSourceFailed(embed: EmbedServer, streamUrl: String? = null) {
        // De MP4Upload se marca el NODO que ha fallado (aN.mp4upload.com), no el proveedor entero:
        // cada fichero vive en un nodo y solo `a3` tiene rachas lentas. Marcando www.mp4upload.com, un
        // tropiezo de `a3` mandaba al final también los ficheros de `a4`, que van bien.
        if (streamUrl != null && StreamUrlParser.isMp4Upload(streamUrl)) AnimeRepository.markSourceFailed(streamUrl)
        else AnimeRepository.markSourceFailed(embed.url)
        sources.onFailed(embed)
    }

    /**
     * Pasa sola a la siguiente fuente de la misma pista, diciendo cuál ha fallado.
     * @return false si no queda ninguna; quien llama enseña entonces el error.
     */
    private fun fallBackFrom(
        failed: EmbedServer,
        switchInPlace: Boolean,
        @StringRes note: Int = R.string.source_falling_back
    ): Boolean {
        val next = sources.takeNext(failed) ?: return false
        onServerSelected(
            next,
            switchInPlace = switchInPlace,
            note = getString(note)
        )
        return true
    }

    /**
     * Rótulo de carga. Nombra el servidor solo si lo ha pedido el usuario (panel o "Reintentar"); si no, el
     * episodio: el nombre del proveedor ("Byse", "Voe") es un detalle técnico que no le dice nada.
     */
    private fun loadingText(embed: EmbedServer): String =
        if (sources.insisted(embed)) getString(R.string.player_loading_choice, labelOf(embed))
        else getString(R.string.player_loading_episode, number)

    // ── ExoPlayer ─────────────────────────────────────────────────────────────

    private fun playStream(url: String, referer: String, embed: EmbedServer) {
        val switching = pendingServerSwitch
        pendingServerSwitch = false
        releasePlayer()                 // saves progress and sets resumePositionMs = last position
        currentStreamUrl = url
        currentStreamEmbed = embed
        sources.onStreamResolved(embed)
        currentStreamPlayed = false
        currentReferer = referer
        resumePlayWhenReady = true

        if (switching) {
            // Mid-playback server switch: keep the position releasePlayer() just captured and
            // resume on the new server without re-prompting "¿Continuar viendo?".
            awaitingResumeChoice = false
            initPlayer()
            return
        }

        resumePositionMs = 0L
        awaitingResumeChoice = true
        lifecycleScope.launch {
            val saved = local.progressFor(slug, number)
            if (currentStreamUrl != url) return@launch
            if (saved != null &&
                saved.positionMs > LocalRepository.RESUME_MIN_MS &&
                !LocalRepository.isFinished(saved.positionMs, saved.durationMs)
            ) {
                if (autoResume) {
                    // Launched from Inicio's "Continuar viendo": the user already chose to resume.
                    autoResume = false
                    awaitingResumeChoice = false
                    resumePositionMs = saved.positionMs
                    initPlayer()
                } else {
                    showResumePrompt(saved.positionMs)
                }
            } else {
                awaitingResumeChoice = false
                resumePositionMs = 0L
                initPlayer()
            }
        }
    }

    private fun initPlayer() {
        val url = currentStreamUrl ?: return
        if (player != null) return
        if (awaitingResumeChoice) return
        // Stream resolution can finish with the Activity stopped (HOME mid-load): don't create
        // a player that would play audio in background — onStart()/onResume() re-call initPlayer().
        if (!playbackAllowed) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return

        val mp4upload = StreamUrlParser.isMp4Upload(url)
        lastNetActivityAt = SystemClock.elapsedRealtime()
        playerStartedAt = lastNetActivityAt
        videoUnplayable = false
        playingSinceAt = 0L
        av1DroppedFrames = 0
        meter = ThroughputMeter()
        nodeJudged = false
        nodeMarkedSlow = false

        val httpFactory = DefaultHttpDataSource.Factory()
            // ⚠️ El MISMO que usó la resolución: la URL del CDN de Byse va atada a la clase de UA
            // (escritorio / Android) con la que se pidió, y con otra da 404.
            .setUserAgent(AnimeRepository.userAgentFor(currentStreamEmbed?.url))
            .setAllowCrossProtocolRedirects(true)
            // ⚠️ En Android el handshake TLS lo limita el tiempo de LECTURA, y los nodos de
            // MP4Upload tienen rachas de 8-42 s antes de contestar: con los 8 s de media3 cada
            // intento moría y MP4Upload no llegaba a sonar. Ver PlaybackPolicy.
            .setReadTimeoutMs(PlaybackPolicy.readTimeoutMs(url))
            .setTransferListener(netActivity(meter))
            .setDefaultRequestProperties(
                mapOf(
                    "Referer" to currentReferer,
                    // ⚠️ Sin esto NO se reproduce nada por HLS: el Cloudflare que hay delante del
                    // CDN de Zilla devuelve 403 a cada segmento cuyo request no traiga
                    // Sec-Fetch-Site: same-origin. La playlist .m3u8 sí pasa, así que media3 no
                    // recibe ningún error — se queda en STATE_BUFFERING hasta que el watchdog de
                    // stream lo mata con "HLS no responde". Ver StreamUrlParser.secFetchSite.
                    "Sec-Fetch-Site" to StreamUrlParser.secFetchSite(url, currentReferer),
                    "Sec-Fetch-Mode" to "cors",
                    "Sec-Fetch-Dest" to "empty"
                )
            )

        val audioAttrs = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .setUsage(C.USAGE_MEDIA)
            .build()

        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .apply { if (mp4upload) setLoadControl(mp4UploadLoadControl()) }
            // Request audio focus (pause/duck for calls, assistant, other media) and
            // pause when audio becomes "noisy" (headphones/BT disconnect).
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()

        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                onPlaybackError()
            }
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING ->
                        // Only show the small spinner if the big loading overlay isn't already up,
                        // so the initial load never shows two spinners at once.
                        if (loadingOverlay.visibility != View.VISIBLE) {
                            bufferingSpinner.visibility = View.VISIBLE
                        }
                    Player.STATE_READY -> {
                        hideLoading(); bufferingSpinner.visibility = View.GONE
                        if (!videoUnplayable) {
                            if (!currentStreamPlayed) judgeMp4UploadNode()
                            currentStreamPlayed = true
                            if (playingSinceAt == 0L) playingSinceAt = SystemClock.elapsedRealtime()
                            onSourceWorking()
                        }
                    }
                    Player.STATE_ENDED -> {
                        bufferingSpinner.visibility = View.GONE
                        clearProgress(); autoMarkWatched()
                        returnToSeriesIfLastEpisode()
                    }
                }
                updatePlayPauseLabel()
                updateKeepScreenOn()
            }
            override fun onTracksChanged(tracks: Tracks) {
                // Hay vídeo y NINGUNA pista de vídeo seleccionada: ningún decodificador la acepta
                // (lo típico, AV1 de MP4Upload en una tele sin decodificador AV1). media3 no da
                // error: reproduce solo el audio sobre negro y llega a READY, y la app lo daba por
                // bueno. Es una fuente que en este aparato no funciona: a la siguiente.
                if (tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                    videoUnplayable = true
                    val embed = currentStreamEmbed
                    if (embed != null && sources.chosenByUser(embed)) {
                        // La eligió el usuario: se respeta —el audio sigue— y se dice por qué no hay
                        // imagen, en vez de un "error de reproducción" que apunta a la red.
                        playerView.post {
                            if (player === exo) Toast.makeText(
                                this@PlayerActivity, getString(R.string.video_unsupported, labelOf(embed)),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    } else {
                        playerView.post { if (player === exo) onPlaybackError() }
                    }
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                updatePlayPauseLabel()
                updateKeepScreenOn()
            }
        })

        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long
            ) = onDroppedFrames(exo, droppedFrames)
        })

        // The HLS URL (Zilla) has no .m3u8 extension, so set the MIME type explicitly.
        val mediaItem = MediaItem.Builder()
            .setUri(url)
            .apply { if ("m3u8" in url) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        exo.setMediaItem(mediaItem)
        exo.seekTo(resumePositionMs)
        exo.playWhenReady = resumePlayWhenReady
        exo.prepare()

        player = exo
        // ⚠️ El embed de la URL, no `selectedEmbed`: en API 21-23 el player se libera en onPause y
        // se recrea en onResume, y si entre medias el usuario había elegido otra fuente en el panel
        // (aún resolviendo), el stream VIEJO quedaba etiquetado con el nombre de la nueva — y al
        // llegar a READY se guardaba como preferencia una fuente que no había sonado.
        playingEmbed = currentStreamEmbed ?: selectedEmbed
        playerView.player = exo
        startProgressSaver()
        startEndMonitor()
        startStallWatchdog()
    }

    /** Olvida el stream actual: la URL y el embed al que pertenece van siempre juntos. */
    private fun forgetStream() {
        currentStreamUrl = null
        currentStreamEmbed = null
        sources.onStreamForgotten()
        currentStreamPlayed = false
    }

    private fun releasePlayer() {
        scrubTargetMs = -1L
        scrubRepeats = 0
        stopProgressSaver()
        stopEndMonitor()
        cancelNextEpisode()   // stop any countdown / hide the card so it can't fire while stopped
        stallWatchdogJob?.cancel(); stallWatchdogJob = null
        hideControls()        // also cancels the 500ms refresh loop and the auto-hide timer
        bufferingSpinner.visibility = View.GONE
        player?.let {
            resumePositionMs = it.currentPosition
            resumePlayWhenReady = it.playWhenReady
            saveProgress(it.currentPosition, it.duration)
            it.release()
        }
        player = null
        playerView.player = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /**
     * Un `PlaybackException` de media3 es tan poco accionable para el usuario como un CDN callado:
     * también prueba sola la siguiente fuente de la misma pista. `SourceSelector` lo acota, así que como
     * mucho se recorre la pista una vez antes de preguntar.
     */
    private fun onPlaybackError(@StringRes note: Int = R.string.source_falling_back) {
        val failed = playingEmbed ?: selectedEmbed
        val failedUrl = currentStreamUrl
        val wasPlaying = player != null
        releasePlayer()
        forgetStream()
        if (deferToUserPick(failed, failedUrl)) return
        vm.clearStream()
        failed?.let { noteSourceFailed(it, failedUrl) }
        if (failed != null && fallBackFrom(failed, switchInPlace = wasPlaying, note = note)) return
        showError("Error de reproducción. Prueba otro servidor.")
        openServerPanel()
    }

    /**
     * Si el que acaba de fallar es el stream VIEJO mientras una elección del panel todavía resuelve
     * ([SourceSelector.pickToDeferTo]), no se salta a otra fuente: pisaría la que el usuario acaba de pedir (y
     * `vm.clearStream()` cancelaría su resolución). Se deja que la suya termine, y reanudará en el
     * sitio (`releasePlayer` ya guardó la posición). Pasaba con cualquier fallo automático del viejo:
     * el watchdog, un error de media3, el vídeo sin decodificador o los fotogramas perdidos de AV1.
     * @return true si se ha dejado paso a la elección.
     */
    private fun deferToUserPick(failed: EmbedServer?, failedUrl: String?): Boolean {
        val pick = sources.pickToDeferTo(failed) ?: return false
        failed?.let { noteSourceFailed(it, failedUrl) }
        pendingServerSwitch = true
        showLoading(loadingNote ?: getString(R.string.player_loading_choice, labelOf(pick)))
        return true
    }

    /** Watchdog: buffering that doesn't download anything for a while counts as a dead stream
     *  (some CDNs accept the connection and then never send segments — no error is ever raised). */
    private fun startStallWatchdog() {
        stallWatchdogJob?.cancel()
        stallWatchdogJob = lifecycleScope.launch {
            var lastBuffered = -1L
            var stalledMs = 0L
            while (isActive) {
                delay(STALL_CHECK_INTERVAL_MS)
                val p = player ?: continue
                if (judgeThroughput(p)) return@launch
                // Only count a stall while we're actually trying to play: media3 can sit in
                // BUFFERING with a full buffer while paused, and killing a healthy paused
                // stream after 25s ("X no responde") is worse than the bug this guards against.
                if (p.playbackState == Player.STATE_BUFFERING && p.playWhenReady) {
                    val buffered = p.bufferedPosition
                    if (buffered != lastBuffered) {
                        lastBuffered = buffered
                        stalledMs = 0L
                    } else {
                        stalledMs += STALL_CHECK_INTERVAL_MS
                        if (isStalled(stalledMs)) {
                            onStallTimeout()
                            return@launch
                        }
                    }
                } else {
                    stalledMs = 0L
                    lastBuffered = p.bufferedPosition
                }
            }
        }
    }

    /**
     * MP4Upload que acaba de resolverse a un nodo marcado como lento hace poco: se pasa ya a la
     * siguiente fuente, sin esperar sus 8 s de silencio, un arranque de 20-40 s o los cortes de un
     * nodo sin caudal. El nodo solo se sabe al resolver (la URL del vídeo), ~0,5 s. No se salta si el
     * usuario lo ha pedido en ESTE episodio ([SourceSelector.insisted]) ni si es el último recurso; sí aunque sea su
     * preferencia guardada, que es "MP4Upload cuando funcione", no "este fichero a cualquier precio".
     */
    private fun skipKnownSlowNode(state: StreamState.Ready): Boolean {
        if (!StreamUrlParser.isMp4Upload(state.url)) return false
        if (AnimeRepository.failurePenalty(state.url) == 0L) return false
        if (sources.insisted(state.embed)) return false
        if (sources.nextUntried(state.embed) == null) return false
        val keepPosition = pendingServerSwitch
        pendingServerSwitch = false
        return fallBackFrom(state.embed, switchInPlace = keepPosition, note = R.string.source_too_slow)
    }

    /**
     * Primer READY de un MP4Upload: si ha tardado demasiado ([PlaybackPolicy.isSlowStart]), su nodo
     * se apunta como lento aunque no haya fallado —`a3` puede tardar ~17 s en dar el `moov` sin
     * callarse nunca—, y los episodios siguientes que caigan en él lo saltan si hay otra fuente.
     * Quitarle la marca no se decide aquí sino en [judgeThroughput]: arrancar rápido no basta (`a4`
     * llegó a contestar en 0,8 s y servir menos de lo que pedía el vídeo).
     */
    private fun judgeMp4UploadNode() {
        val url = currentStreamUrl ?: return
        if (!StreamUrlParser.isMp4Upload(url) || playerStartedAt == 0L) return
        if (PlaybackPolicy.isSlowStart(SystemClock.elapsedRealtime() - playerStartedAt)) markNodeSlow(url)
    }

    private fun markNodeSlow(url: String) {
        if (nodeMarkedSlow) return
        nodeMarkedSlow = true
        AnimeRepository.markSourceFailed(url)
    }

    /**
     * Veredicto del CAUDAL, una vez por stream, tras [PlaybackPolicy.THROUGHPUT_WINDOW_MS] de
     * transferencia abierta, para las dos fuentes que pueden pedir más de lo que llega:
     * - **MP4Upload**: un nodo que contesta rápido pero sirve menos de lo que el vídeo necesita no se
     *   calla nunca —el watchdog no lo ve— y corta a mitad de episodio. Lo que pide el fichero sale
     *   de su tamaño y su duración, y lo que se marca es el NODO.
     * - **Byse**: 1080p a 3,4-4,9 Mbit/s de media (4 veces Voe) y picos de ~11. En una conexión que
     *   no da para eso, Voe a 720p se ve mejor que un 1080p que se para. Lo que pide sale del
     *   `BANDWIDTH` de su playlist (que en Byse es la media real), y se marca el proveedor.
     * Si no llega: se apunta y, salvo que el usuario lo haya pedido en este episodio o sea el último
     * recurso, a la siguiente fuente en el mismo punto. Si llega (y no tardó en arrancar), se le quita
     * la marca: así se nota cuando un nodo se recupera.
     * @return true si se ha cambiado de fuente (el player ya no es este).
     */
    private fun judgeThroughput(exo: ExoPlayer): Boolean {
        if (nodeJudged || player !== exo) return false
        val url = currentStreamUrl ?: return false
        val embed = currentStreamEmbed
        val mp4upload = StreamUrlParser.isMp4Upload(url)
        if (!mp4upload && (embed == null || !ByseParser.handles(embed.url))) return false
        val now = SystemClock.elapsedRealtime()
        val m = meter
        if (m.activeMs(now) < PlaybackPolicy.THROUGHPUT_WINDOW_MS) return false
        val needed = if (mp4upload) {
            PlaybackPolicy.neededBytesPerSecond(m.fileBytes, exo.duration.takeIf { it != C.TIME_UNSET } ?: 0L)
        } else {
            // Sin la pista de vídeo aún no se sabe el BANDWIDTH: a la siguiente vuelta.
            val format = exo.videoFormat ?: return false
            PlaybackPolicy.neededForBitrate(format.bitrate) ?: run {
                // No se puede juzgar, pero suena: aquí es donde se le quita la marca (ver onSourceWorking).
                nodeJudged = true
                if (!nodeMarkedSlow && embed != null) AnimeRepository.markSourceWorking(embed.url)
                return false
            }
        }
        nodeJudged = true
        // Lo que se apunta: el NODO de MP4Upload (cada fichero vive en uno) o el proveedor entero.
        val markUrl = if (mp4upload || embed == null) url else embed.url
        if (m.bytesPerSecond(now) >= needed) {
            if (!nodeMarkedSlow) AnimeRepository.markSourceWorking(markUrl)
            return false
        }
        if (embed == null || sources.insisted(embed) || sources.nextUntried(embed) == null) {
            markNodeSlow(markUrl)   // se respeta y sigue sonando; los episodios siguientes ya lo saben
            // Lo ha pedido él: que sepa por qué "Cargando…" no se va (en `a3` llegó a ser casi un
            // minuto), y que puede elegir otra.
            if (embed != null && sources.insisted(embed)) {
                Toast.makeText(this, getString(R.string.source_slow_kept, labelOf(embed)), Toast.LENGTH_LONG).show()
            }
            return false
        }
        onPlaybackError(note = R.string.source_too_slow)   // marca el nodo (noteSourceFailed)
        return true
    }

    /**
     * Si un búfer parado [stalledMs] es un stream muerto. Para casi todo, la regla de siempre: 25 s
     * sin avanzar. Para MP4Upload además tiene que haber SILENCIO DE RED todo ese tiempo, y la
     * paciencia depende de quién lo puso ([PlaybackPolicy.quietBudgetMs]): un handshake de 40 s en un
     * nodo en racha lenta no manda ni un byte y no está muerto, y al reanudar a mitad de episodio
     * son DOS conexiones seguidas (la del `moov` y la del salto), cada una con su handshake.
     */
    private fun isStalled(stalledMs: Long): Boolean {
        val url = currentStreamUrl
        if (url == null || !StreamUrlParser.isMp4Upload(url)) return stalledMs >= PlaybackPolicy.DEFAULT_STALL_MS
        val embed = currentStreamEmbed
        val patient = currentStreamPlayed || embed == null || sources.insisted(embed) || sources.nextUntried(embed) == null
        val budget = PlaybackPolicy.quietBudgetMs(isMp4Upload = true, patient = patient)
        val quietMs = SystemClock.elapsedRealtime() - lastNetActivityAt
        return stalledMs >= budget && quietMs >= budget
    }

    /**
     * Un decodificador AV1 que dice ir por hardware y no da abasto (hay un caso público en el
     * Chromecast with Google TV HD) no da ningún error: pierde fotogramas. Si en el primer minuto
     * pierde demasiados ([PlaybackPolicy.av1Misbehaving]), se apunta que en este aparato AV1 no es
     * de fiar —MP4Upload deja de ir primero— y, si lo puso la app y queda otra fuente, se cambia a
     * ella sin perder la posición. Si lo eligió el usuario, se respeta y sigue sonando.
     */
    private fun onDroppedFrames(exo: ExoPlayer, dropped: Int) {
        if (player !== exo || playingSinceAt == 0L) return
        if (exo.videoFormat?.sampleMimeType != MimeTypes.VIDEO_AV1) return
        val playingFor = SystemClock.elapsedRealtime() - playingSinceAt
        if (playingFor > PlaybackPolicy.AV1_JUDGE_WINDOW_MS) return
        av1DroppedFrames += dropped
        if (!PlaybackPolicy.av1Misbehaving(av1DroppedFrames, playingFor)) return
        val embed = playingEmbed ?: return
        val putByApp = Av1Support.hardwareMain10 && !sources.chosenByUser(embed)
        Av1Support.markUnreliable(this)
        if (putByApp && !sources.hasPendingPick && sources.nextUntried(embed) != null) {
            playerView.post { if (player === exo) onPlaybackError() }
        }
    }

    /**
     * Búfer para MP4Upload (ver [PlaybackPolicy]): 120 s porque cada reconexión cuesta otro
     * handshake lento (el servidor cierra la conexión tras cada respuesta), con tope en bytes para
     * las teles con poca memoria y 30 s hacia atrás para que ⏪10 s no abra otra conexión.
     */
    private fun mp4UploadLoadControl(): DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            PlaybackPolicy.MP4UPLOAD_BUFFER_MS,
            PlaybackPolicy.MP4UPLOAD_BUFFER_MS,
            DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
            DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
        )
        .setTargetBufferBytes(PlaybackPolicy.MP4UPLOAD_BUFFER_BYTES)
        .setPrioritizeTimeOverSizeThresholds(false)
        .setBackBuffer(PlaybackPolicy.MP4UPLOAD_BACK_BUFFER_MS, /* retainBackBufferFromKeyframe = */ true)
        .build()

    private fun onStallTimeout() {
        val stalled = playingEmbed ?: selectedEmbed
        val label = stalled?.let { labelOf(it) }
        // ⚠️ Antes de releasePlayer(): después ya no se puede saber que había algo reproduciéndose.
        val stalledUrl = currentStreamUrl
        val wasPlaying = player != null
        releasePlayer()
        forgetStream()
        if (deferToUserPick(stalled, stalledUrl)) return
        vm.clearStream()
        stalled?.let { noteSourceFailed(it, stalledUrl) }
        // Un CDN que acepta la conexión y no manda un byte es EL caso típico de "prueba otra fuente":
        // el usuario no puede hacer nada con esa información, así que se intenta solo.
        if (stalled != null && fallBackFrom(stalled, switchInPlace = wasPlaying)) return
        showError(
            if (label != null) getString(R.string.source_all_failed, label)
            else getString(R.string.source_none_works)
        )
        openServerPanel()
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) {
            p.seekTo(0)
            p.playWhenReady = true
        } else {
            p.playWhenReady = !p.playWhenReady
        }
        updatePlayPauseLabel()
    }

    private fun updatePlayPauseLabel() {
        val p = player
        val playing = p != null && p.playWhenReady && p.playbackState != Player.STATE_ENDED
        btnPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        btnPlayPause.contentDescription = if (playing) "Pausar" else "Reproducir"
        if (btnPlayPause.isFocused) showFocusLabel(btnPlayPause)
    }

    /**
     * Cada botón de la fila enseña su nombre debajo mientras tiene el foco: son solo iconos, y el
     * de servidores o el ✓ no se entienden sin texto. La barra de progreso, al enfocarse, cambia el
     * color de su punto: antes no había forma de saber que el foco estaba ahí.
     */
    private fun setUpFocusLabels() {
        listOf(btnPrevEp, btnRew, btnPlayPause, btnFfwd, btnNextEp, btnServers, btnWatched).forEach { btn ->
            btn.setOnFocusChangeListener { v, focused ->
                if (focused) showFocusLabel(v) else if (!anyButtonFocused()) hideFocusLabel()
            }
        }
        ctrlTimebar.setOnFocusChangeListener { _, focused ->
            ctrlTimebar.setScrubberColor(
                ContextCompat.getColor(this, if (focused) R.color.accent else R.color.text_primary)
            )
        }
    }

    private fun anyButtonFocused(): Boolean =
        listOf(btnPrevEp, btnRew, btnPlayPause, btnFfwd, btnNextEp, btnServers, btnWatched).any { it.isFocused }

    private fun showFocusLabel(button: View) {
        ctrlFocusLabel.text = button.contentDescription
        // Se mide después de poner el texto: la etiqueta se centra con SU ancho nuevo. La fila de
        // botones y el contenedor de la etiqueta tienen el mismo origen horizontal.
        ctrlFocusLabel.post {
            val center = button.left + button.width / 2f
            ctrlFocusLabel.translationX = center - ctrlFocusLabel.width / 2f
            ctrlFocusLabel.visibility = View.VISIBLE
        }
    }

    private fun hideFocusLabel() {
        ctrlFocusLabel.visibility = View.INVISIBLE
    }

    /** Keep the screen awake only while actually playing (TVs sleep on input-idle otherwise). */
    private fun updateKeepScreenOn() {
        val p = player
        val keepOn = p != null && p.playWhenReady && p.playbackState != Player.STATE_ENDED
        if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ── Custom controls overlay ────────────────────────────────────────────────

    private val isControlsVisible: Boolean get() = controlsOverlay.visibility == View.VISIBLE

    private fun showControls() {
        if (player == null) return
        controlsOverlay.visibility = View.VISIBLE
        // The loading overlay's big "EP N" label shares the bottom strip with the timebar.
        epInfoBlock.visibility = View.INVISIBLE
        updatePlayPauseLabel()
        // Land on the scrubber so LEFT/RIGHT seek immediately; DOWN reaches the button row.
        ctrlTimebar.post { ctrlTimebar.requestFocus() }
        startControlsUpdater()
        resetHideTimer()
    }

    private fun hideControls() {
        controlsOverlay.visibility = View.GONE
        epInfoBlock.visibility = View.VISIBLE
        hideFocusLabel()
        controlsUpdateJob?.cancel(); controlsUpdateJob = null
        controlsHideJob?.cancel(); controlsHideJob = null
    }

    /** Re-arm the auto-hide timer; paused playback keeps the controls on screen. */
    private fun resetHideTimer() {
        controlsHideJob?.cancel()
        if (player?.playWhenReady == true) {
            controlsHideJob = lifecycleScope.launch {
                delay(CONTROLS_TIMEOUT_MS)
                hideControls()
            }
        }
    }

    private fun startControlsUpdater() {
        controlsUpdateJob?.cancel()
        controlsUpdateJob = lifecycleScope.launch {
            while (isActive) {
                val p = player
                // Mientras hay un scrub en curso la barra muestra el OBJETIVO, no la posición real:
                // sobrescribirla aquí haría que el indicador volviera atrás en cada tick.
                if (p != null && scrubTargetMs < 0L) {
                    val dur = p.duration.coerceAtLeast(0)
                    val pos = p.currentPosition.coerceAtLeast(0)
                    ctrlTimebar.setDuration(dur)
                    ctrlTimebar.setPosition(pos)
                    ctrlTimebar.setBufferedPosition(p.bufferedPosition.coerceAtLeast(0))
                    ctrlPosition.text = formatTime(pos)
                    // Lo que QUEDA, no la duración: es lo que se quiere saber a mitad de episodio
                    // ("¿me da tiempo a otro?"). La duración total ya se deduce de la barra.
                    ctrlDuration.text =
                        if (dur > 0L) getString(R.string.time_remaining, formatTime(dur - pos))
                        else formatTime(dur)
                    updatePlayPauseLabel()
                }
                delay(CONTROLS_UPDATE_MS)
            }
        }
    }

    /**
     * Mueve la posición OBJETIVO y refleja el cambio en la barra, sin tocar el player todavía.
     *
     * El paso crece con las repeticiones (10s → 30s → 60s) para que mantener la tecla cruce un
     * episodio largo en un par de segundos, que es lo que hace el scrub de cualquier app de TV.
     */
    private fun scrub(forward: Boolean) {
        val p = player ?: return
        val duration = p.duration
        if (scrubTargetMs < 0L) scrubTargetMs = p.currentPosition.coerceAtLeast(0L)
        scrubRepeats++
        val step = when {
            scrubRepeats <= 3  -> 10_000L
            scrubRepeats <= 10 -> 30_000L
            else               -> 60_000L
        }
        val max = if (duration > 0L) duration else Long.MAX_VALUE
        scrubTargetMs = (scrubTargetMs + if (forward) step else -step).coerceIn(0L, max)
        // Solo la UI: el seek real espera a que se suelte la tecla.
        ctrlTimebar.setPosition(scrubTargetMs)
        ctrlPosition.text = formatTime(scrubTargetMs)
        if (duration > 0L) ctrlDuration.text = getString(R.string.time_remaining, formatTime(duration - scrubTargetMs))
        resetHideTimer()
    }

    /**
     * Aplica el scrub acumulado. UN solo `seekTo`, así que solo se rebufferiza una vez.
     *
     * @return true si había un scrub pendiente (y por tanto se consume la tecla).
     */
    private fun commitScrub(): Boolean {
        val target = scrubTargetMs
        scrubTargetMs = -1L
        scrubRepeats = 0
        if (target < 0L) return false
        val p = player ?: return true
        p.seekTo(target)
        // El card de "siguiente episodio" lo dispara `endMonitorJob` mirando la posición REAL, que
        // durante el mantenido todavía no se ha movido: podía salir —y seguir su cuenta atrás— justo
        // mientras el usuario rebobinaba lejos del final. Al alejarse se cancela y se permite que
        // vuelva a aparecer cuando de verdad toque.
        cancelNextIfAwayFromEnd()
        resetHideTimer()
        return true
    }

    /**
     * Si la posición ha quedado lejos del final, mata la cuenta atrás del siguiente episodio y deja
     * que la tarjeta pueda volver a salir cuando de verdad toque.
     *
     * El card lo dispara `endMonitorJob` mirando la posición REAL, así que puede aparecer mientras el
     * usuario se está alejando del final. ⚠️ Lo llaman **todos** los caminos de seek, no solo el
     * scrub del D-pad: con la tarjeta en pantalla `hideControls()` ya se ha llevado los botones de
     * ±10 s y IZQ/DER navegan entre "Ver ahora"/"Cancelar", así que las teclas físicas ⏪/⏩ son el
     * único seek que queda — y eran justo las que se habían quedado sin esta protección, de modo que
     * rebobinar el final acababa saltando al episodio siguiente igualmente.
     */
    private fun cancelNextIfAwayFromEnd() {
        val p = player ?: return
        val duration = p.duration
        if (duration <= 0L) return
        if (duration - p.currentPosition <= NEXT_CARD_REMAINING_MS) return
        cancelNextEpisode()
        nextCardHandled = false
    }

    // ── Resume-point persistence ───────────────────────────────────────────────

    private fun startProgressSaver() {
        progressSaver?.cancel()
        progressSaver = lifecycleScope.launch {
            while (isActive) {
                delay(PROGRESS_SAVE_INTERVAL_MS)
                val p = player ?: continue
                if (p.isPlaying) saveProgress(p.currentPosition, p.duration)
            }
        }
    }

    private fun stopProgressSaver() {
        progressSaver?.cancel()
        progressSaver = null
    }

    // ── End-of-episode: auto-mark watched + next-episode auto-play ───────────────

    private fun startEndMonitor() {
        endMonitorJob?.cancel()
        endMonitorJob = lifecycleScope.launch {
            while (isActive) {
                delay(END_MONITOR_INTERVAL_MS)
                val p = player ?: continue
                if (p.isPlaying) checkEndOfEpisode(p)
            }
        }
    }

    private fun stopEndMonitor() {
        endMonitorJob?.cancel()
        endMonitorJob = null
    }

    /** Near the end: auto-mark watched (~2 min left) and offer the next episode (~30 s left). */
    private fun checkEndOfEpisode(p: ExoPlayer) {
        val duration = p.duration
        if (duration <= 0L) return
        val position = p.currentPosition
        if (position < duration / 2) return   // only in the latter half (guards short clips / seeks)
        val remaining = duration - position

        if (remaining <= WATCHED_REMAINING_MS) autoMarkWatched()

        // Don't fight the server panel for the screen/focus; retry on the next tick once closed.
        if (!nextCardHandled && !isServerPanelOpen &&
            number < maxEpisode && remaining <= NEXT_CARD_REMAINING_MS
        ) {
            showNextEpisodeCard()
        }
    }

    /**
     * Al terminar el **último episodio disponible** se vuelve a la ficha de la serie.
     *
     * Sin esto el reproductor se quedaba en negro sobre el frame final, con el ✓ ya marcado y sin
     * nada más que hacer: la única salida era BACK. Cuando hay siguiente episodio no aplica — de eso
     * se encarga el card de auto-reproducción, que aparece 30 s antes de llegar aquí.
     *
     * ⚠️ Se navega a `SeriesActivity` en vez de un `finish()` pelado porque el reproductor no siempre
     * se abre desde la ficha: la fila *Continuar viendo* de Inicio lanza el player directamente, y
     * ahí un finish devolvería al Inicio. `CLEAR_TOP | SINGLE_TOP` cubre los dos casos con el mismo
     * intent: si la ficha ya está en la pila (se vino de ella) se trae al frente **sin recrearla**,
     * conservando su scroll y su bloque de episodios; si no está, se crea encima del Inicio.
     *
     * ⚠️ La guarda es `maxEpisode > 0`: cuando no llega en los extras se deriva de `totalEpisodes`,
     * que puede ser 0 (fila cacheada de `favorite_series`), y `maxEpisode` cae a 0 — con `number >= 0`
     * cerraría el reproductor al acabar CUALQUIER episodio. Sin dato fiable, no se cierra.
     */
    private fun returnToSeriesIfLastEpisode() {
        if (maxEpisode <= 0 || number < maxEpisode) return
        if (isFinishing || returningToSeries) return
        returningToSeries = true
        startActivity(Intent(this, SeriesActivity::class.java).apply {
            putExtra("slug", slug)
            putExtra("title", title)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
        finish()
    }

    private fun setupNextEpisodeCard() {
        btnPlayNext.setOnClickListener { playNextNow() }
        btnCancelNext.setOnClickListener { cancelNextEpisode() }
        // Las esquinas redondeadas del fondo recortan también la imagen de arriba (el atributo XML
        // `clipToOutline` es de API 31; el setter, de 21).
        nextEpisodeCard.clipToOutline = true
    }

    private fun showNextEpisodeCard() {
        nextCardHandled = true     // show only once per episode (don't re-trigger after Cancelar)
        hideControls()
        nextEpTitle.text = getString(R.string.episode_n, number + 1)
        // El fotograma del episodio que viene, no la imagen de la serie: la tarjeta enseñaba el
        // mismo backdrop para los 1172 episodios de One Piece. Si el CDN no lo tiene responde 403,
        // y entonces se cae a la imagen de la serie, que es lo que había antes.
        val fallback = backdropUrl.ifBlank { coverUrl }
        val thumb = AnimeImages.episodeThumbFromCover(coverUrl, number + 1)
        when {
            thumb.isNotBlank() -> nextEpThumb.load(thumb) {
                crossfade(true)
                listener(onError = { _, _ ->
                    if (fallback.isNotBlank()) nextEpThumb.load(fallback) { crossfade(true) }
                })
            }
            fallback.isNotBlank() -> nextEpThumb.load(fallback) { crossfade(true) }
        }
        nextEpProgress.progress = 0
        nextEpCountdown.text = getString(R.string.next_in, NEXT_COUNTDOWN_SECS)
        // Ajustes → Reproducción: sin "siguiente automático", la tarjeta sale igual (Ver ahora /
        // Cancelar) pero sin cuenta atrás ni barra: el siguiente solo empieza si se pide.
        val autoplay = playbackSettings.autoplayNext
        nextEpCountdown.isVisible = autoplay
        nextEpProgress.isVisible = autoplay
        // Entra con un fundido y subiendo un poco, en vez de aparecer de golpe sobre el vídeo.
        nextEpisodeCard.alpha = 0f
        nextEpisodeCard.translationY = NEXT_CARD_RISE_DP * resources.displayMetrics.density
        nextEpisodeCard.visibility = View.VISIBLE
        nextEpisodeCard.animate().alpha(1f).translationY(0f)
            .setDuration(NEXT_CARD_ENTER_MS).withLayer().start()
        btnPlayNext.post { btnPlayNext.requestFocus() }
        if (autoplay) startNextCountdown()
    }

    /**
     * La cuenta atrás cuenta TIEMPO REPRODUCIENDO, no tiempo de reloj: con el vídeo en pausa se para
     * (las teclas multimedia siguen vivas con la tarjeta puesta, y saltar de episodio sobre un vídeo
     * pausado a propósito es lo contrario de lo que se pidió). Avanza a pasos cortos para que la
     * barra se llene suave; el texto solo se reescribe cuando cambia el segundo.
     */
    private fun startNextCountdown() {
        nextCountdownJob?.cancel()
        nextCountdownJob = lifecycleScope.launch {
            val totalMs = NEXT_COUNTDOWN_SECS * 1000L
            var elapsedMs = 0L
            var shownSecs = -1
            while (elapsedMs < totalMs) {
                val secs = ((totalMs - elapsedMs + 999) / 1000).toInt()
                if (secs != shownSecs) {
                    nextEpCountdown.text = getString(R.string.next_in, secs)
                    shownSecs = secs
                }
                nextEpProgress.progress = (elapsedMs * nextEpProgress.max / totalMs).toInt()
                delay(NEXT_TICK_MS)
                if (player?.playWhenReady == true) elapsedMs += NEXT_TICK_MS
            }
            nextEpProgress.progress = nextEpProgress.max
            goToNextEpisode()
        }
    }

    /** User dismissed auto-play (or the player was released): stop the countdown, hide the card. */
    private fun cancelNextEpisode() {
        nextCountdownJob?.cancel()
        nextCountdownJob = null
        nextEpisodeCard.animate().cancel()
        nextEpisodeCard.alpha = 1f
        nextEpisodeCard.translationY = 0f
        nextEpisodeCard.visibility = View.GONE
    }

    private fun playNextNow() {
        nextCountdownJob?.cancel()
        nextCountdownJob = null
        goToNextEpisode()
    }

    private fun saveProgress(positionMs: Long, durationMs: Long) {
        // Snapshot everything the write needs so the coroutine doesn't outlive this Activity
        // holding a reference to it.
        val repo = local
        val s = slug
        val ep = number
        val t = title
        val cover = coverUrl
        val totalEps = totalEpisodes
        val year = seriesStartDate.take(4)
        val status = seriesStatus
        val category = seriesCategory
        AnimeApp.appScope.launch {
            repo.saveProgress(s, ep, positionMs, durationMs, t, cover, totalEps, year, status, category)
        }
    }

    private fun clearProgress() {
        val repo = local
        val s = slug
        val ep = number
        AnimeApp.appScope.launch { repo.clearProgress(s, ep) }
    }

    private fun showResumePrompt(savedMs: Long) {
        resumePromptPositionMs = savedMs
        resumeSubtitle.text = "Te quedaste en ${formatTime(savedMs)}"
        hideLoading()
        hideControls()
        resumeOverlay.visibility = View.VISIBLE
        btnResume.post { btnResume.requestFocus() }
    }

    private fun hideResumePrompt() {
        awaitingResumeChoice = false
        resumeOverlay.visibility = View.GONE
    }

    // ── Watched ────────────────────────────────────────────────────────────────

    /**
     * El ✓ manual marca este episodio **y los anteriores que sigan sin marcar** (rango
     * `minEpisode..N`), igual que el auto-marcado del final y que la ficha de la serie: quedarse en
     * el 7 con el 1..6 sin marcar deja la serie mintiendo en "vistos/total", en el badge NUEVO de Mi
     * Lista y en el "Continuar" de la ficha, que apuntaría al 1.
     *
     * ⚠️ **Desmarcar sigue quitando solo este episodio**, y eso es a propósito: marcar afirma algo
     * que ya ha pasado ("he llegado hasta aquí"), pero desmarcar en bloque BORRARÍA historial que el
     * usuario no ha pedido borrar. La consecuencia es que ✓ y ✓ otra vez no deja las cosas
     * exactamente como estaban si había huecos detrás.
     */
    private fun toggleWatched() {
        val newState = !isWatched
        isWatched = newState
        updateWatchedButton()
        if (newState) {
            markWatchedInDb()
        } else {
            val repo = local
            val s = slug
            val ep = number
            AnimeApp.appScope.launch { repo.unmarkWatched(s, ep) }
        }
    }

    /** Mark watched automatically when the episode finishes (only if not already watched). */
    private fun autoMarkWatched() {
        if (isWatched) return
        isWatched = true
        updateWatchedButton()
        markWatchedInDb()
    }

    /** Delegates to the repository, which marks the range, drops its resume points and moves
     *  the series to Viendo/Completadas in one transaction. Lo usan el auto-marcado del final y
     *  el ✓ manual. */
    private fun markWatchedInDb() {
        val repo = local
        val s = slug
        val ep = number
        val minEp = minEpisode
        val isLast = number == maxEpisode
        val t = title
        val cover = coverUrl
        val totalEps = totalEpisodes
        val year = seriesStartDate.take(4)
        val status = seriesStatus
        val category = seriesCategory
        AnimeApp.appScope.launch {
            repo.markWatchedThrough(s, ep, minEp, t, cover, totalEps, isLast, year, status, category)
        }
    }

    private fun updateWatchedButton() {
        btnWatched.setImageResource(
            if (isWatched) R.drawable.ic_check_circle else R.drawable.ic_check_circle_outline
        )
        btnWatched.contentDescription = if (isWatched) "Visto" else "Marcar como visto"
    }

    // ── Server panel ───────────────────────────────────────────────────────────

    private val isServerPanelOpen: Boolean get() = serverPanel.visibility == View.VISIBLE

    private fun openServerPanel() {
        if (embedList.isEmpty()) return
        hideControls()
        serverPanel.visibility = View.VISIBLE
        // Con las dos pistas en la lista el servidor en uso puede quedar fuera de pantalla
        // (los de DUB van debajo de todos los de SUB): déjalo a la vista antes de pedir foco.
        // Se hace scroll a la CABECERA de su grupo, no al servidor, para que el rótulo de la
        // pista quede visible encima en vez de justo por encima del borde.
        serverAdapter.groupStartOf(selectedEmbed).takeIf { it >= 0 }
            ?.let { serverLayout.scrollToPositionWithOffset(it, 0) }
        serverList.post {
            // ⚠️ Enfocar la fila EN USO explícitamente. Un `serverList.requestFocus()` pelado cae
            // en el primer hijo focusable adjunto, que ya no es el servidor seleccionado: el
            // scroll apunta a la cabecera (no focusable) y, para el último grupo (DOBLADO), el
            // LinearLayoutManager ni siquiera puede subirla del todo, así que el foco aterrizaba
            // en una tarjeta de SUBTITULADO. En un mando eso es grave: ARRIBA + CENTRO por
            // reflejo cambiaba de servidor Y de idioma sin pedirlo.
            val pos = serverAdapter.positionOf(selectedEmbed)
            val row = if (pos >= 0) serverList.findViewHolderForAdapterPosition(pos) else null
            // Si la fila aún no está adjunta, el fallback deja el foco en la lista igualmente.
            if (row?.itemView?.requestFocus() != true) serverList.requestFocus()
        }
    }

    private fun closeServerPanel() {
        if (!isServerPanelOpen) return
        serverPanel.visibility = View.GONE
    }

    // ── Loading / status overlay ────────────────────────────────────────────────

    private fun showLoading(msg: String) {
        errorActions.visibility = View.GONE
        bufferingSpinner.visibility = View.GONE   // the big overlay is the single loader now
        statusText.text = msg
        statusText.visibility = View.VISIBLE
        loadingBar.visibility = View.VISIBLE
        loadingOverlay.visibility = View.VISIBLE
    }

    private fun hideLoading() {
        loadingOverlay.visibility = View.GONE
    }

    /**
     * Estado de error CON salida. El overlay no tenía ningún focusable, así que con un mando la
     * única tecla que hacía algo era ATRÁS y en ninguna parte se decía: parecía que la app se había
     * quedado colgada. Ahora hay tres salidas y el foco aterriza en "Reintentar".
     */
    private fun showError(msg: String) {
        bufferingSpinner.visibility = View.GONE
        statusText.text = "⚠ $msg"
        statusText.visibility = View.VISIBLE
        loadingBar.visibility = View.GONE
        loadingOverlay.visibility = View.VISIBLE
        // "Elegir fuente" solo tiene sentido si hay fuentes que elegir.
        btnErrorServers.visibility = if (embedList.isEmpty()) View.GONE else View.VISIBLE
        errorActions.visibility = View.VISIBLE
        btnErrorRetry.post { btnErrorRetry.requestFocus() }
    }

    /** Reintenta la misma fuente: el fallo más común es un CDN que no responde en ese momento. */
    private fun retryCurrentSource() {
        errorActions.visibility = View.GONE
        forgetStream()
        vm.clearStream()
        val embed = selectedEmbed ?: playingEmbed ?: embedList.firstOrNull()
        if (embed == null) {
            // El fallo fue al pedir la LISTA de servidores (falló la petición, o llegó vacía): no hay
            // ninguna fuente que reintentar, hay que volver a pedirla. Sin esto el botón salía por un
            // `return` y era un no-op: la única salida de la pantalla de error era BACK.
            // ⚠️ `clearEmbeds()` no es opcional: si la lista llegó VACÍA, repedirla vuelve a poner
            // `emptyList()` y el StateFlow conflata el valor igual, así que el colector no reemitiría
            // y `showLoading` habría borrado el mensaje y los botones para siempre.
            vm.clearEmbeds()
            vm.clearError()
            showLoading("Cargando…")
            vm.loadEmbeds(slug, number)
            return
        }
        // ⚠️ Reintentar a mano es "vuelve a intentarlo todo": se olvida lo ya probado para que el
        // fallback pueda recorrer la pista otra vez. Sin esto, tras agotar la cadena por un corte de
        // red pasajero, cada pulsación reintentaba SOLO la última fuente que falló —25 s de watchdog
        // por pulsación— y `nextUntried` devolvía siempre null.
        sources.onRetry(embed)
        onServerSelected(embed)
    }

    private fun formatTime(ms: Long): String {
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
    }

    // ── Lifecycle ──────────────────────────────────────────────────────────────

    override fun onStart() {
        super.onStart()
        if (Build.VERSION.SDK_INT > 23) { playbackAllowed = true; initPlayer() }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT <= 23) { playbackAllowed = true; initPlayer() }
    }

    override fun onPause() {
        super.onPause()
        if (Build.VERSION.SDK_INT <= 23) { playbackAllowed = false; releasePlayer() }
    }

    override fun onStop() {
        super.onStop()
        if (Build.VERSION.SDK_INT > 23) { playbackAllowed = false; releasePlayer() }
    }

    // ── D-pad / remote: drive everything ourselves ─────────────────────────────

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // El scrub necesita saber cuándo se SUELTA la tecla: es cuando se aplica el seek de verdad.
        if (event.action == KeyEvent.ACTION_UP &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        ) {
            if (commitScrub()) return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        val code = event.keyCode

        // Media transport keys work in EVERY state (modals included) — a physical play/pause
        // button must never go dead depending on what overlay happens to be on screen.
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlay(); afterMediaKey(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                player?.let { if (it.playbackState == Player.STATE_ENDED) it.seekTo(0); it.playWhenReady = true }
                updatePlayPauseLabel(); afterMediaKey(); return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                player?.playWhenReady = false
                updatePlayPauseLabel(); afterMediaKey(); return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                player?.seekBack(); cancelNextIfAwayFromEnd(); afterMediaKey(); return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                player?.seekForward(); cancelNextIfAwayFromEnd(); afterMediaKey(); return true
            }
        }

        // Modals: let their views navigate; only intercept BACK.
        if (nextEpisodeCard.visibility == View.VISIBLE) {
            if (code == KeyEvent.KEYCODE_BACK) { cancelNextEpisode(); return true }
            return super.dispatchKeyEvent(event)   // navigate Ver ahora / Cancelar
        }
        if (isServerPanelOpen) {
            if (code == KeyEvent.KEYCODE_BACK) {
                closeServerPanel()
                // A failed/aborted server switch can leave the loading overlay up while the old
                // stream keeps playing underneath — never leave it stuck on screen.
                if (player != null) hideLoading()
                showControls()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (resumeOverlay.visibility == View.VISIBLE) {
            if (code == KeyEvent.KEYCODE_BACK) { finish(); return true }
            return super.dispatchKeyEvent(event)
        }

        // ⏭ / ⏮ del mando: lo mismo que los botones de episodio, que ya existían en pantalla. Estaban
        // muertas mientras ⏪/⏩ sí funcionaban, así que media botonera multimedia del mando no hacía
        // nada.
        //
        // ⚠️ Van AQUÍ y no en el bloque común de arriba: `goToEpisode` hace `finish()`, y con un modal
        // abierto (cuenta atrás del siguiente, panel de fuentes, "¿continuar viendo?") eso mataría la
        // Activity por debajo de la pregunta que el usuario está respondiendo. Los guards de rango de
        // `goToEpisode` hacen que en el primer/último episodio sea un no-op.
        when (code) {
            KeyEvent.KEYCODE_MEDIA_NEXT -> { goToNextEpisode(); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { goToEpisode(number - 1); return true }
        }

        // Pantalla de error: es un modal con botones focusables ("Reintentar" / "Elegir fuente" /
        // "Salir"). ⚠️ Sin esta rama las teclas del D-pad las consumía la rama de "controles
        // ocultos" de más abajo devolviendo true, y sus dos acciones (showControls / scrub) hacen
        // return inmediato con `player == null` — que es exactamente el estado del error: el mando
        // quedaba muerto y no se podía pulsar ni "Reintentar" ni "Salir". Va DESPUÉS de ⏭/⏮ a
        // propósito: cambiar de episodio es una salida legítima de un error.
        if (errorActions.visibility == View.VISIBLE) {
            if (code == KeyEvent.KEYCODE_BACK) { finish(); return true }
            if (code == KeyEvent.KEYCODE_DPAD_UP && embedList.isNotEmpty()) {
                openServerPanel(); return true
            }
            return super.dispatchKeyEvent(event)
        }

        if (isControlsVisible) {
            if (code == KeyEvent.KEYCODE_BACK) { hideControls(); return true }
            // On the scrubber, LEFT/RIGHT seek ±10s and CENTER toggles play; other keys (UP/DOWN)
            // navigate normally to/among the buttons.
            if (controlsOverlay.findFocus() === ctrlTimebar) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT  -> { scrub(false); return true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { scrub(true);  return true }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        togglePlay(); resetHideTimer(); return true
                    }
                }
            }
            resetHideTimer()
            return super.dispatchKeyEvent(event)   // navigate the buttons
        }

        // Controls hidden — any remote key reveals them.
        return when (code) {
            KeyEvent.KEYCODE_BACK -> { finish(); true }
            KeyEvent.KEYCODE_DPAD_LEFT  -> { showControls(); scrub(false); true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { showControls(); scrub(true);  true }
            // UP opens the server panel directly (documented gesture); falls back to the
            // controls if the server list isn't available yet.
            // No player check here: after a stream failure the controls can't be shown
            // (showControls() bails on a null player), so UP is the only way back to the
            // server list — requiring a player would leave the remote dead on the error screen.
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (embedList.isNotEmpty()) openServerPanel() else showControls()
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MENU -> { showControls(); true }
            else -> super.dispatchKeyEvent(event)
        }
    }

    /** After a media key: keep the visible controls alive, or reveal them if nothing modal is up. */
    private fun afterMediaKey() {
        when {
            isControlsVisible -> resetHideTimer()
            isServerPanelOpen || resumeOverlay.visibility == View.VISIBLE ||
                nextEpisodeCard.visibility == View.VISIBLE -> Unit
            else -> showControls()
        }
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }

    companion object {
        private const val PROGRESS_SAVE_INTERVAL_MS = 5_000L
        /** 3 s y no 5: mientras se ven, los controles tapan los subtítulos (incrustados en el vídeo). */
        private const val CONTROLS_TIMEOUT_MS = 3_000L
        private const val CONTROLS_UPDATE_MS = 500L
        private const val END_MONITOR_INTERVAL_MS = 1_000L
        private const val STALL_CHECK_INTERVAL_MS = 1_000L
        private const val WATCHED_REMAINING_MS = 2 * 60 * 1000L   // mark watched when ≤ 2 min remain
        private const val NEXT_CARD_REMAINING_MS = 30 * 1000L     // offer next episode when ≤ 30 s remain
        private const val NEXT_COUNTDOWN_SECS = 10                // auto-advance countdown (seconds)
        private const val NEXT_TICK_MS = 40L                      // paso de la barra (~25 fps)
        private const val NEXT_CARD_ENTER_MS = 260L
        private const val NEXT_CARD_RISE_DP = 16f
        private const val STATE_CARRIED_SERVER = "carriedServer"
        private const val STATE_CARRIED_AUDIO  = "carriedAudio"
    }
}
