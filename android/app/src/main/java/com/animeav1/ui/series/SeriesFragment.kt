package com.animeav1.ui.series

import android.graphics.Typeface
import android.util.TypedValue
import androidx.core.content.ContextCompat
import com.animeav1.data.TitleLogos
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.content.Context
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.size.Dimension
import coil.size.Precision
import coil.size.Size
import com.animeav1.R
import com.animeav1.data.AiringSchedule
import com.animeav1.data.AnimeImages
import com.animeav1.data.local.ListType
import androidx.core.widget.doAfterTextChanged
import com.animeav1.data.model.EpisodeRef
import com.animeav1.data.model.Series
import com.animeav1.ui.player.PlayerActivity
import com.animeav1.viewmodel.LocalViewModel
import com.animeav1.viewmodel.SeriesViewModel
import com.animeav1.ui.RowLayoutManager
import com.animeav1.ui.SectionScrollView
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class SeriesFragment : Fragment() {

    private val vm: SeriesViewModel by viewModels()
    private val localVm: LocalViewModel by activityViewModels()
    private lateinit var slug: String
    private lateinit var seriesTitle: String
    private var seriesCoverUrl: String = ""
    private var seriesYear: String = ""
    private var seriesStatus: Int = -1
    private var seriesCategory: String = ""
    private var episodeAdapter: EpisodeGridAdapter? = null

    /**
     * Último progreso conocido de esta serie, y total de episodios.
     *
     * ⚠️ Viven en el FRAGMENT y no solo dentro del adapter: cambiar de bloque crea un adapter nuevo,
     * y el Flow de Room no vuelve a emitir mientras nadie escriba en `episode_progress`, así que las
     * barras de progreso desaparecían para el resto de la sesión en cuanto se tocaba un chip.
     */
    private var progressMap: Map<Int, Float> = emptyMap()

    /** Punto de reanudación por episodio (posición, duración) en ms: lo usa el botón principal. */
    private var progressMs: Map<Int, Pair<Long, Long>> = emptyMap()
    private var episodesTotal = 0

    /** Alto máximo del panel de sinopsis. Por encima, el texto se recorre con el D-pad. */
    private val SYNOPSIS_MAX_HEIGHT_DP = 420

    /** `status` de "En emisión" tal y como lo publica el sitio. */
    private val STATUS_AIRING = 2

    /**
     * "viernes 28". Locale español fijo y no el del aparato: el resto de la UI de la app está en
     * español a pelo (no hay más `strings.xml`), así que un "Friday 28" dentro de "Nuevo episodio
     * el…" quedaría a medias. UTC porque la fecha viene ya normalizada a medianoche UTC.
     */
    private val DAY_FORMAT = SimpleDateFormat("EEEE d", Locale("es", "ES"))
        .apply { timeZone = TimeZone.getTimeZone("UTC") }

    /**
     * Columnas de la rejilla de episodios. **Fijas**, no calculadas del ancho.
     *
     * 5 columnas × 10 filas = los 50 episodios de un bloque exactos, así que un bloque es una
     * cuadrícula completa y no una última fila coja. Antes se derivaban de un ancho objetivo por
     * tile (~104dp) y en una TV 4K salían 8: con el fotograma del capítulo dentro, tiles de ese
     * tamaño se quedaban pequeños para reconocer la escena de un vistazo.
     *
     * ⚠️ El precio, que es real: a 5 columnas el tile mide ~690 px en una TV 4K y la miniatura del
     * CDN tiene 220, así que se estira unas 3 veces. Se ve suave. No hay versión mayor de esas
     * imágenes (ver [com.animeav1.data.AnimeImages]).
     */
    private val EPISODE_COLUMNS = 5

    /**
     * Tamaño de bloque de la rejilla de episodios.
     *
     * 50 y no 100: con los tiles enseñando el fotograma del capítulo, 100 son el doble de filas y
     * bajar un bloque entero con el mando se hacía largo. A cambio hay más chips, que se recorren en
     * horizontal y son mucho más baratos de cruzar.
     */
    private val EPISODES_PER_BLOCK = 50
    private var currentSeries: Series? = null

    // ── Estado de la rejilla de episodios ────────────────────────────────────────
    /** Orden de la rejilla. Manda sobre TODO: los bloques son trozos de la lista ya ordenada. */
    private var episodesDescending = false

    /** Filtro por número de episodio. Vacío = se enseña el bloque elegido. */
    private var episodeQuery = ""

    /** Bloque visible. Índice sobre la lista ya ordenada, no un rango de números. */
    private var episodeBlockIndex = 0

    /** Last Series instance fully bound: the sticky StateFlow re-emits it on every return to
     *  STARTED (e.g. coming back from the player) and a full re-bind would steal focus to
     *  "Continuar" and reset the episode grid's scroll. */
    private var lastBound: Series? = null

    companion object {
        /** Tamaño al que se decodifica la portada para el fondo desenfocado (2:3, como la portada). */
        private const val BLUR_DECODE_W = 18
        private const val BLUR_DECODE_H = 27
        private const val BLUR_ALPHA = 0.9f
        /** Tamaño del título del sitio cuando va bajo el logo. */
        private const val LOGO_TITLE_SP = 17f

        fun newInstance(slug: String, title: String) = SeriesFragment().apply {
            arguments = Bundle().also {
                it.putString("slug", slug)
                it.putString("title", title)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        slug        = arguments?.getString("slug")  ?: ""
        seriesTitle = arguments?.getString("title") ?: ""
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_series, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        localVm.checkListType(slug)
        localVm.observeWatched(slug)
        observeViewModel(view)
        vm.loadSeries(slug)
    }

    /** The Fragment outlives its view in the back stack (opening a related series pushes another
     *  SeriesFragment). Clearing lastBound is what lets bindSeries run again on the way back —
     *  otherwise the sticky StateFlow re-emits the same instance, the identity guard skips the
     *  bind and the recreated view stays blank. Dropping the view-derived refs also releases the
     *  destroyed view tree while related series stack up. */
    override fun onDestroyView() {
        lastBound = null
        episodeAdapter = null
        progressMap = emptyMap()
        currentSeries = null
        super.onDestroyView()
    }

    private fun observeViewModel(view: View) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    vm.series.collectLatest { series ->
                        series ?: return@collectLatest
                        view.findViewById<View>(R.id.loading_overlay).visibility = View.GONE
                        if (series === lastBound) return@collectLatest
                        lastBound = series
                        bindSeries(view, series)
                    }
                }
                launch {
                    vm.error.collectLatest { err ->
                        err ?: return@collectLatest
                        view.findViewById<View>(R.id.loading_overlay).visibility = View.GONE
                        view.findViewById<TextView>(R.id.episodes_header).text = "Error: $err"
                        // Sin datos no hay tiles: que la rejilla no se coma el foco (ver showEpisodeBlock).
                        view.findViewById<RecyclerView>(R.id.episodes_recycler).isFocusable = false
                    }
                }
                launch {
                    localVm.watchedEpisodes.collectLatest { watched ->
                        episodeAdapter?.updateWatched(watched)
                        updateWatchedCounter(view, watched)
                        currentSeries?.let { updateContinueButton(view, it, watched) }
                    }
                }
                launch {
                    // Progreso parcial de esta serie: pinta "a medias" en los tiles que el usuario
                    // dejó empezados, para no tener que abrirlos para saberlo.
                    localVm.repo.progressForSeries(slug).collectLatest { rows ->
                        progressMap = rows.filter { it.durationMs > 0L }
                            .associate { it.episodeNumber to (it.positionMs.toFloat() / it.durationMs) }
                        progressMs = rows.associate { it.episodeNumber to (it.positionMs to it.durationMs) }
                        episodeAdapter?.updateProgress(progressMap)
                        // El botón principal dice "quedan X min": se recalcula al cambiar el progreso.
                        currentSeries?.let { updateContinueButton(view, it, localVm.watchedEpisodes.value) }
                    }
                }
                launch {
                    localVm.currentListType.collectLatest { listType ->
                        val btn = view.findViewById<Button>(R.id.btn_favorite) ?: return@collectLatest
                        if (listType != null) {
                            btn.text = "☰  ${listType.displayName}  ▾"
                            btn.alpha = 1f
                        } else {
                            btn.text = "☰  Agregar a lista  ▾"
                            btn.alpha = 0.7f
                        }
                    }
                }
                launch {
                    localVm.currentIsFavorite.collectLatest { isFav ->
                        val btn = view.findViewById<ImageButton>(R.id.btn_heart) ?: return@collectLatest
                        btn.setImageResource(if (isFav) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
                        btn.alpha = if (isFav) 1f else 0.7f
                    }
                }
            }
        }
    }

    private fun bindSeries(view: View, series: Series) {
        seriesCoverUrl = series.coverUrl
        seriesYear = series.startDate.take(4)
        seriesStatus = series.status
        seriesCategory = series.category
        // Backfill meta + refresh the available-episode count so the list's "vistos/total" badge
        // tracks airing series (e.g. 8 -> 9) the same way this detail view does.
        localVm.updateSeriesMeta(slug, seriesYear, series.status, series.category, series.episodes.size)
        // ⚠️ Sin un backdrop de buena resolución, el banner se queda en el degradado neutro. Antes
        // caía a la PORTADA recortada, que es estrecha y a lo ancho de una TV salía pixelada; y el
        // placeholder con su "play" gigante se leía como un fallo de carga. Muchas series recientes
        // no tienen backdrop (el CDN da 403).
        val backdrop = view.findViewById<ImageView>(R.id.series_backdrop)
        backdrop.alpha = 1f  // la pudo atenuar showBlurredCover en un pintado anterior
        backdrop.load(series.backdropUrl) {
            crossfade(true)
            // Con tope de ANCHO y sin ampliar nunca (INEXACT): por debajo del tope `intrinsicWidth`
            // es el ancho real del fichero, y uno más ancho se reduce hasta el tope, que sigue por
            // encima del mínimo. Ajustada a la vista, Coil podría reducir un backdrop bueno por
            // debajo del filtro; a tamaño original, un backdrop 4K ocuparía ~33 MB por ficha.
            size(Size(Dimension(AnimeImages.BANNER_DECODE_WIDTH_PX), Dimension.Undefined))
            precision(Precision.INEXACT)
            error(R.drawable.banner_fallback)
            listener(
                onSuccess = { _, result ->
                    val sharp = AnimeImages.isSharpBanner(result.drawable.intrinsicWidth)
                    if (!sharp) showBlurredCover(backdrop, series.coverUrl)
                    showPoster(view, !sharp)
                },
                onError = { _, _ ->
                    showBlurredCover(backdrop, series.coverUrl)
                    showPoster(view, true)
                }
            )
        }
        view.findViewById<ImageView>(R.id.series_poster).load(series.coverUrl) {
            crossfade(true)
            placeholder(R.drawable.placeholder_poster)
            error(R.drawable.placeholder_poster)
        }

        // Anclar la sección enfocada arriba, como en Inicio: con tres bloques altos, el
        // desplazamiento mínimo de un scroll normal deja la sección recién enfocada pegada al borde
        // inferior y sin pista de que haya algo más.
        view.findViewById<SectionScrollView>(R.id.series_scroll)?.let { scroll ->
            listOf(R.id.hero_section, R.id.episodes_section, R.id.relations_section)
                .mapNotNull { view.findViewById<View>(it) }
                .forEach { scroll.registerRow(it) }
        }

        view.findViewById<TextView>(R.id.series_title).text    = series.title
        bindTitleLogo(view, series)
        view.findViewById<TextView>(R.id.series_synopsis).text = series.synopsis
        bindSynopsisMore(view, series)

        // Sin puntuación no se dice nada (como en Inicio): "Sin calificación" en color destacaba
        // justo el dato que falta.
        view.findViewById<TextView>(R.id.series_score).apply {
            isVisible = series.score > 0
            text = if (series.score > 0)
                "★ %.1f  (${formatVotes(series.votes)} votos)".format(series.score) else ""
        }
        // Estado · año · tipo con el MISMO estilo que los géneros: una sola línea de metadatos. Antes
        // el estado iba en una caja morada y los géneros en gris, dos lenguajes en la misma fila.
        view.findViewById<TextView>(R.id.series_status).text =
            listOf(series.statusName, seriesYear, series.category)
                .filter { it.isNotBlank() }
                .joinToString("  ·  ")
        view.findViewById<TextView>(R.id.series_genres).text =
            series.genres.take(5).joinToString(" · ")
        bindNextEpisode(view, series)

        view.findViewById<Button>(R.id.btn_favorite).setOnClickListener {
            showListPicker(series)
        }
        view.findViewById<ImageButton>(R.id.btn_heart).setOnClickListener {
            localVm.toggleFavorite(slug, series.title, series.coverUrl, series.episodes.size, seriesYear, series.status, series.category)
        }

        // Una película (o un especial de un episodio) no tiene "episodios" que contar ni ordenar.
        val header = if (series.episodes.size == 1 && series.episodesCount <= 1) "Episodio"
            else "Episodios  ${series.episodes.size}" +
                if (series.episodesCount > series.episodes.size) " / ${series.episodesCount}" else ""
        view.findViewById<TextView>(R.id.episodes_header).text = header

        episodesTotal = series.episodes.size

        val recycler = view.findViewById<RecyclerView>(R.id.episodes_recycler)
        // ⚠️ SIN `setHasFixedSize(true)`, al contrario que antes: ahora el alto de la rejilla SÍ
        // depende de cuántos episodios haya (`fitGridHeight`), que es justo lo que esa bandera
        // promete que no pasa. El lint `InvalidSetHasFixedSize` lo caza y rompe la build
        // (`abortOnError=true`), y hace bien.
        recycler.addItemDecorationOnce(GridSpacingDecoration(8))

        setupEpisodeControls(view, series)
        // Arrancar en el bloque del episodio que toca ver, no en el primero: en una serie de 1000
        // episodios el usuario está por el 700 y no quiere empezar por el 1.
        episodeBlockIndex = initialBlockIndex(series)
        renderEpisodes(view, series, bringChipIntoView = true)

        // Counter: update now that the adapter (and its itemCount) is ready
        updateWatchedCounter(view, localVm.watchedEpisodes.value)

        // Continue button (default focus) + jump the grid to where you left off.
        currentSeries = series
        val watchedNow = localVm.watchedEpisodes.value
        updateContinueButton(view, series, watchedNow)
        view.findViewById<Button>(R.id.btn_continue).post {
            view.findViewById<Button>(R.id.btn_continue)?.requestFocus()
        }
        if (series.relations.isNotEmpty()) {
            // La sección entera, no sus piezas: con tres bloques apilados, dejar el rótulo o el
            // divisor sueltos cuando no hay relacionadas deja un hueco al final de la página.
            view.findViewById<View>(R.id.relations_section).visibility = View.VISIBLE

            val relRecycler = view.findViewById<RecyclerView>(R.id.relations_recycler)
            // ⚠️ `blockStartEdge = false`: DERECHA en la última tarjeta se queda en la fila —si no,
            // saltaba hacia ARRIBA, a un tile de la rejilla de episodios— pero IZQUIERDA sí sale,
            // porque a la izquierda está el panel de la serie y ese paso es legítimo.
            relRecycler.layoutManager = RowLayoutManager(requireContext(), blockStartEdge = false)
            relRecycler.addItemDecorationOnce(HorizontalSpacingDecoration(8))
            relRecycler.adapter = RelationAdapter(series.relations) { rel ->
                requireActivity().supportFragmentManager.beginTransaction()
                    .replace(R.id.series_container, newInstance(rel.slug, rel.title))
                    .addToBackStack(null)
                    .commit()
            }
        }
    }

    // PlayerActivity is @UnstableApi (it uses unstable media3 APIs); opt in at the call site so
    // the marker stops here instead of propagating out of the player package.
    @OptIn(UnstableApi::class)
    private fun launchPlayer(series: Series, epNumber: Int) {
        startActivity(Intent(requireContext(), PlayerActivity::class.java).apply {
            putExtra("slug",           slug)
            putExtra("number",         epNumber)
            putExtra("title",          series.title)
            putExtra("coverUrl",       series.coverUrl)
            putExtra("backdropUrl",    series.backdropUrl)
            putExtra("isWatched",      epNumber in localVm.watchedEpisodes.value)
            putExtra("totalEpisodes",  series.episodes.size)
            putExtra("minEpisode",     series.episodes.minOfOrNull { it.number } ?: 1)
            putExtra("maxEpisode",     series.episodes.maxOfOrNull { it.number } ?: series.episodes.size)
            putExtra("seriesStatus",   series.status)
            putExtra("startDate",      series.startDate)
            putExtra("category",       series.category)
        })
    }

    /**
     * Deja leer la sinopsis entera cuando no cabe.
     *
     * La sinopsis del panel está limitada a 7 líneas: sin límite, una sinopsis larga empujaría el
     * botón "Continuar" fuera de la pantalla, y como el texto no es enfocable tampoco se puede
     * recorrer con el mando. Así que se recorta y se ofrece abrirla en un panel aparte.
     *
     * ⚠️ El botón aparece **solo si el texto se ha cortado de verdad**, y eso se pregunta al
     * `Layout` del propio TextView (`getEllipsisCount` en la última línea), no contando caracteres:
     * lo que cabe depende del ancho, del tamaño de letra y de dónde parte cada palabra. Se hace en
     * `post` porque antes de medir no hay `layout` ninguno.
     *
     * ⚠️ La cadena de foco se recablea aquí. `btn_back` bajaba siempre a "Continuar" y "Continuar"
     * subía siempre a `btn_back`; ahora, cuando el botón está, se intercala. Tiene que ser en
     * código: dejarlo fijo en el XML apuntando a una vista `gone` deja la tecla muerta
     * (`requestFocus` falla en lo invisible), que es el mismo error que ya costó caro en la rejilla.
     */
    private fun bindSynopsisMore(view: View, series: Series) {
        val synopsis = view.findViewById<TextView>(R.id.series_synopsis) ?: return
        val more     = view.findViewById<View>(R.id.btn_synopsis_more) ?: return
        val cont     = view.findViewById<View>(R.id.btn_continue)

        more.setOnClickListener { showFullSynopsis(view, series) }

        synopsis.post {
            val layout = synopsis.layout
            val truncated = layout != null && layout.lineCount > 0 &&
                layout.getEllipsisCount(layout.lineCount - 1) > 0
            more.visibility = if (truncated) View.VISIBLE else View.GONE
            // Orden en pantalla: acciones → sinopsis → "Leer más" → rejilla. Así que lo que cambia
            // según haya botón o no es ABAJO desde la fila de acciones. (Ya no hay "Volver" encima:
            // en una TV para eso está BACK, y era la primera parada del foco.)
            // ⚠️ Lo primero que hay debajo de la portada es la CABECERA de episodios (buscador y
            // orden), no la rejilla. Apuntando directo a los tiles, ni el buscador ni el botón de
            // orden ni los chips de bloque serían alcanzables bajando — que es exactamente lo que
            // pasó con los chips en su día: no había forma de llegar al episodio 101 en adelante
            // (reproducido con One Piece). Desde el buscador se sigue bajando a chips o rejilla,
            // que se recablea en `renderEpisodes` según haya filtro.
            val firstBelow = firstEpisodeControl(view, fallback = R.id.episodes_recycler)
            val below = if (truncated) R.id.btn_synopsis_more else firstBelow
            cont?.nextFocusDownId = below
            view.findViewById<View>(R.id.btn_favorite)?.nextFocusDownId = below
            view.findViewById<View>(R.id.btn_heart)?.nextFocusDownId = below
            more.nextFocusDownId = firstBelow
        }
    }

    /** Panel con la sinopsis completa. BACK y "Cerrar" lo cierran; el foco vuelve de donde vino. */
    private fun showFullSynopsis(view: View, series: Series) {
        val overlay = view.findViewById<View>(R.id.synopsis_overlay) ?: return
        view.findViewById<TextView>(R.id.synopsis_full_title).text = series.title
        view.findViewById<TextView>(R.id.synopsis_full_text).text  = series.synopsis
        val scroll = view.findViewById<NestedScrollView>(R.id.synopsis_scroll)
        val close  = view.findViewById<View>(R.id.btn_synopsis_close)
        overlay.visibility = View.VISIBLE
        // ⚠️ Sacar la ficha de la búsqueda de foco mientras el panel está abierto. Un overlay
        // VISIBLE no aísla nada —`FocusFinder` no sabe de oclusión—, así que ABAJO desde el texto se
        // iba a "Reproducir", **detrás del panel** (comprobado en el emulador). Mismo remedio que
        // `ExitConfirm` y que el editor de perfil.
        view.findViewById<ViewGroup>(R.id.series_content)?.descendantFocusability =
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        close?.setOnClickListener { hideFullSynopsis(view) }
        scroll?.post {
            val contentH = scroll.getChildAt(0)?.height ?: 0
            val maxH = (SYNOPSIS_MAX_HEIGHT_DP * resources.displayMetrics.density).toInt()
            val fits = contentH <= maxH
            if (!fits) {
                // Tope de altura en código porque el XML no puede (ver el comentario del layout):
                // sin él, una sinopsis muy larga estiraba el panel fuera de la pantalla y el final
                // quedaba igual de inalcanzable que en la ficha.
                scroll.layoutParams = scroll.layoutParams.apply { height = maxH }
            }
            // Si el texto cabe entero no hay nada que recorrer, y un ScrollView enfocado no dibuja
            // ningún indicador: el panel se vería sin foco en ninguna parte. En ese caso manda el
            // botón de cerrar, que sí se ve. Si no cabe, manda el texto, que es lo que hay que
            // poder recorrer con ARRIBA/ABAJO.
            if (fits) close?.requestFocus() else scroll.post { scroll.requestFocus() }
        }
    }

    private fun hideFullSynopsis(view: View) {
        val overlay = view.findViewById<View>(R.id.synopsis_overlay) ?: return
        if (overlay.visibility != View.VISIBLE) return
        overlay.visibility = View.GONE
        view.findViewById<ViewGroup>(R.id.series_content)?.descendantFocusability =
            ViewGroup.FOCUS_BEFORE_DESCENDANTS
        view.findViewById<View>(R.id.btn_synopsis_more)?.requestFocus()
    }

    /** true si el panel de sinopsis estaba abierto (y se ha cerrado). Lo usa BACK. */
    fun consumeBack(): Boolean {
        val v = view ?: return false
        val overlay = v.findViewById<View>(R.id.synopsis_overlay) ?: return false
        if (overlay.visibility != View.VISIBLE) return false
        hideFullSynopsis(v)
        return true
    }

    /**
     * "Nuevo episodio el viernes 28" en las series **en emisión**.
     *
     * Antes la ficha de una serie en emisión no decía nada de cuándo llega el siguiente: acababas el
     * último disponible y te quedabas sin saber si tocaba mañana o dentro de una semana.
     *
     * ⚠️ La fecha se **calcula** con [AiringSchedule], no se lee de un campo: el `nextDate` del
     * sitio no es lo que su nombre dice (ver esa clase). Y si no se puede prometer una fecha —serie
     * parada, sin cadencia conocida— la línea **se esconde**, que es mejor que mentir.
     *
     * ⚠️ Solo para `status == 2` (en emisión). En una serie terminada la cadencia seguiría dando
     * fechas futuras alegremente.
     */
    private fun bindNextEpisode(view: View, series: Series) {
        val label = view.findViewById<TextView>(R.id.series_next_ep) ?: return
        val next = if (series.status == STATUS_AIRING) {
            AiringSchedule.nextAirDate(
                anchorDate       = series.airingAnchor,
                waitDays         = series.waitDays,
                publishedEpisodes = series.episodes.size,
                todayMillis      = System.currentTimeMillis()
            )
        } else null
        if (next == null) {
            label.visibility = View.GONE
            return
        }
        label.visibility = View.VISIBLE
        label.text = when (AiringSchedule.daysBetween(System.currentTimeMillis(), next)) {
            0    -> getString(R.string.next_ep_today)
            1    -> getString(R.string.next_ep_tomorrow)
            // Con cadencia semanal la fecha cae siempre dentro de los próximos 7 días, así que el
            // día de la semana orienta mejor que un "28/08" y ocupa menos.
            else -> getString(R.string.next_ep_on, DAY_FORMAT.format(Date(next)))
        }
    }

    /**
     * El logo de título de la serie (como Stremio; ver TitleLogos), si tiene. Mientras se resuelve
     * —o si no tiene, o no hay red— se queda el título grande de siempre: solo al CARGAR el logo pasa
     * el título a una línea pequeña debajo, así nunca hay un hueco vacío.
     */
    private fun bindTitleLogo(view: View, series: Series) {
        val logo = view.findViewById<ImageView>(R.id.series_logo) ?: return
        val title = view.findViewById<TextView>(R.id.series_title) ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val url = TitleLogos.resolve(series.malId) ?: return@launch
            if (logo.tag == url) return@launch   // bindSeries corre dos veces (caché + red)
            logo.tag = url
            logo.load(url) {
                crossfade(true)
                listener(onSuccess = { _, _ ->
                    logo.isVisible = true
                    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, LOGO_TITLE_SP)
                    title.setTypeface(null, Typeface.NORMAL)
                    title.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
                    title.maxLines = 1
                })
            }
        }
    }

    /**
     * Sin backdrop nítido, el fondo del banner es la PORTADA desenfocada (como Apple TV), no un
     * degradado plano: así la ficha se parece a la de una serie con backdrop en vez de ser otra
     * pantalla. El desenfoque es decodificarla a [BLUR_DECODE_W]×[BLUR_DECODE_H] px y dejar que el
     * `ImageView` la amplíe con filtrado bilineal: `RenderEffect` es API 31 (aquí minSdk 21) y Coil 2
     * no trae transformación de blur. Va atenuada: es fondo, no imagen.
     */
    private fun showBlurredCover(backdrop: ImageView, coverUrl: String) {
        if (coverUrl.isBlank()) { backdrop.setImageResource(R.drawable.banner_fallback); return }
        backdrop.load(coverUrl) {
            size(BLUR_DECODE_W, BLUR_DECODE_H)
            precision(Precision.EXACT)
            crossfade(true)
            error(R.drawable.banner_fallback)
            listener(onSuccess = { _, _ -> backdrop.alpha = BLUR_ALPHA })
        }
    }

    /** Points the "Continuar" button at the first unwatched episode (or rewatch from the start). */
    /**
     * Con un backdrop nítido manda la imagen, como en Netflix: sin portada, y el texto ocupa su sitio
     * encima del banner. Sin backdrop (muchas series recientes no lo tienen) la portada sigue: es lo
     * único que identifica la serie sobre el degradado.
     */
    private fun showPoster(view: View, show: Boolean) {
        view.findViewById<View>(R.id.series_poster)?.isVisible = show
        val info = view.findViewById<View>(R.id.series_info) ?: return
        val lp = info.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        lp.marginStart = if (show) resources.getDimensionPixelSize(R.dimen.series_info_start) else 0
        lp.topMargin = if (show) resources.getDimensionPixelSize(R.dimen.series_info_top) else 0
        info.layoutParams = lp
    }

    private fun updateContinueButton(view: View, series: Series, watched: Set<Int>) {
        val btn = view.findViewById<Button>(R.id.btn_continue) ?: return
        val cta = SeriesCta.of(series.episodes.map { it.number }.sorted(), watched, progressMs)
        if (cta == null) { btn.visibility = View.GONE; return }
        btn.visibility = View.VISIBLE
        btn.text = when (cta) {
            is SeriesCta.Play     -> getString(R.string.cta_play)
            is SeriesCta.Continue -> getString(R.string.cta_continue, cta.episode)
            is SeriesCta.Resume   -> getString(R.string.cta_resume, cta.episode, cta.minutesLeft)
            is SeriesCta.Rewatch  -> getString(R.string.cta_rewatch)
        }
        btn.setOnClickListener { launchPlayer(series, cta.episode) }
    }

    private fun showWatchedDialog(ep: EpisodeRef) {
        val isWatched = ep.number in localVm.watchedEpisodes.value
        val episodes = currentSeries?.episodes.orEmpty()
        // The repository needs both to apply the same promotion the player does: the real
        // episode count (for Mi Lista's "vistos/total") and whether this is the final episode.
        val isLast = episodes.isNotEmpty() && ep.number == episodes.maxOf { it.number }
        // Marcar visto arrastra los anteriores que sigan sin marcar (misma regla que el reproductor,
        // `LocalRepository.markWatchedThrough`, así que no hay una segunda copia): es lo que hace
        // usable ponerse al día —marcar de uno en uno una serie de 100 episodios son 100 diálogos— y
        // evita que la serie quede diciendo "1 visto de 100" cuando en realidad se va por el 40.
        // La segunda opción es el escape para quien SÍ quiere dejar huecos (un especial suelto).
        val options = if (isWatched) {
            arrayOf(getString(R.string.ep_unwatch))
        } else {
            arrayOf(getString(R.string.ep_watch), getString(R.string.ep_watch_only))
        }
        AlertDialog.Builder(requireContext(), android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(getString(R.string.ep_dialog_title, ep.number))
            .setItems(options) { _, which ->
                if (!isWatched && which == 0) {
                    localVm.markWatchedThrough(
                        slug, ep.number, episodes.minOf { it.number },
                        seriesTitle, seriesCoverUrl, episodes.size, isLast,
                        seriesYear, seriesStatus, seriesCategory
                    )
                } else {
                    localVm.toggleWatched(
                        slug, ep.number, seriesTitle, seriesCoverUrl, episodes.size, isLast,
                        seriesYear, seriesStatus, seriesCategory
                    )
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    /** Los episodios en el orden en que se enseñan ahora mismo. */
    private fun orderedEpisodes(series: Series): List<EpisodeRef> =
        if (episodesDescending) series.episodes.sortedByDescending { it.number }
        else series.episodes.sortedBy { it.number }

    /**
     * Parte la lista **ya ordenada** en bloques de [EPISODES_PER_BLOCK].
     *
     * ⚠️ Los bloques son trozos del orden actual y no rangos fijos de números: en descendente, el
     * primer chip tiene que ser el de los episodios NUEVOS (1172-1123), que es justo a lo que va
     * quien pide ese orden. Con rangos fijos, pedir "descendente" en One Piece te dejaba igualmente
     * en el 1-50, solo que del revés.
     */
    private fun blocksOf(ordered: List<EpisodeRef>): List<List<EpisodeRef>> =
        if (ordered.size <= EPISODES_PER_BLOCK) listOf(ordered) else ordered.chunked(EPISODES_PER_BLOCK)

    /** Bloque donde cae el primer episodio sin ver, con el orden actual. */
    private fun initialBlockIndex(series: Series): Int {
        val next = series.episodes.sortedBy { it.number }
            .firstOrNull { it.number !in localVm.watchedEpisodes.value }?.number ?: return 0
        return blocksOf(orderedEpisodes(series)).indexOfFirst { blk -> blk.any { it.number == next } }
            .coerceAtLeast(0)
    }

    /** Cablea el buscador y el botón de orden. Una vez por serie; el estado vive en el fragment. */
    private fun setupEpisodeControls(view: View, series: Series) {
        val search = view.findViewById<EditText>(R.id.ep_search)
        val sort   = view.findViewById<Button>(R.id.btn_ep_sort)

        // El buscador solo en series largas: con 12 episodios a la vista, escribir un número es más
        // trabajo que bajar a él, y el campo era una parada de foco más para nada.
        search.isVisible = series.episodes.size > EPISODES_PER_BLOCK
        // Con un solo episodio (películas) ordenar no hace nada: era una parada de foco inútil.
        sort.isVisible = series.episodes.size > 1

        updateSortLabel(sort)
        sort.setOnClickListener {
            episodesDescending = !episodesDescending
            // El bloque de antes ya no significa lo mismo: al invertir, el índice 3 son otros
            // episodios. Se vuelve al principio del nuevo orden, que es lo que se acaba de pedir.
            episodeBlockIndex = 0
            updateSortLabel(sort)
            renderEpisodes(view, series, bringChipIntoView = true)
        }

        search.setText(episodeQuery)
        search.doAfterTextChanged { text ->
            val q = text?.toString()?.filter(Char::isDigit).orEmpty()
            if (q == episodeQuery) return@doAfterTextChanged
            episodeQuery = q
            renderEpisodes(view, series)
        }
        // ⚠️ El OK del teclado lo cierra. En una TV ocupa media pantalla y se come el D-pad: con él
        // puesto, ABAJO recorre sus teclas y no se llega ni a los chips ni a la rejilla.
        search.setOnEditorActionListener { _, actionId, event ->
            val done = actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_NEXT ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (done) {
                (requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                    ?.hideSoftInputFromWindow(search.windowToken, 0)
            }
            done
        }
    }

    /**
     * Primer control de la cabecera de episodios que existe ahora mismo (destino de ARRIBA/ABAJO), o
     * [fallback] si no hay ninguno (un solo episodio: ni rango, ni buscador, ni orden). ⚠️ Nunca el
     * id de una vista GONE: la tecla se quedaría muerta.
     */
    private fun firstEpisodeControl(view: View, fallback: Int): Int = when {
        view.findViewById<View>(R.id.btn_ep_block)?.isVisible == true -> R.id.btn_ep_block
        view.findViewById<View>(R.id.ep_search)?.isVisible == true    -> R.id.ep_search
        view.findViewById<View>(R.id.btn_ep_sort)?.isVisible == true  -> R.id.btn_ep_sort
        else                                                           -> fallback
    }

    private fun updateSortLabel(sort: Button) {
        sort.setText(if (episodesDescending) R.string.episodes_sort_desc else R.string.episodes_sort_asc)
    }

    /**
     * Pinta la rejilla con el estado actual: orden, búsqueda y bloque.
     *
     * Un único sitio que decide qué se ve, en vez de tres caminos que se pisan. Buscar manda sobre
     * los bloques —se busca en TODA la serie, no dentro del bloque visible, que es lo que espera
     * quien escribe "847"— y por eso los chips se esconden mientras hay filtro: seguirían marcando
     * un bloque que no es lo que hay debajo.
     */
    private fun renderEpisodes(view: View, series: Series, bringChipIntoView: Boolean = false) {
        val ordered  = orderedEpisodes(series)
        val blocks   = blocksOf(ordered)
        episodeBlockIndex = episodeBlockIndex.coerceIn(0, blocks.lastIndex)
        val searching = episodeQuery.isNotEmpty()
        val shown = if (searching) ordered.filter { it.number.toString().startsWith(episodeQuery) }
                    else blocks[episodeBlockIndex]

        // Selector de rango: una parada de foco en vez de una fila de N chips. Se esconde si la
        // serie cabe en un bloque, y también mientras hay filtro (ver arriba).
        val blockBtn = view.findViewById<Button>(R.id.btn_ep_block)
        val showBlocks = !searching && blocks.size > 1
        blockBtn.visibility = if (showBlocks) View.VISIBLE else View.GONE
        if (showBlocks) {
            val (from, to) = blocks[episodeBlockIndex].let { it.first().number to it.last().number }
            blockBtn.text = getString(R.string.episodes_block_label, "$from-$to")
            blockBtn.setOnClickListener { showBlockPicker(view, series, blocks) }
        }

        val empty = view.findViewById<TextView>(R.id.ep_search_empty)
        empty.visibility = if (searching && shown.isEmpty()) View.VISIBLE else View.GONE
        if (empty.isVisible) empty.text = getString(R.string.episodes_search_empty, episodeQuery)

        // Izquierda/derecha por la cabecera saltándose lo que no esté (el buscador solo existe en
        // series largas, el selector de rango solo con más de un bloque): apuntando a una vista GONE
        // la tecla se quedaría muerta.
        val search = view.findViewById<EditText>(R.id.ep_search)
        val sortBtn = view.findViewById<Button>(R.id.btn_ep_sort)
        blockBtn.nextFocusRightId = if (search.isVisible) R.id.ep_search else R.id.btn_ep_sort
        sortBtn.nextFocusLeftId = when {
            search.isVisible -> R.id.ep_search
            showBlocks       -> R.id.btn_ep_block
            else             -> R.id.btn_ep_sort
        }

        // Toda la cabecera baja a la rejilla: ya no hay fila de chips en medio.
        search.nextFocusDownId = R.id.episodes_recycler
        view.findViewById<Button>(R.id.btn_ep_sort).nextFocusDownId = R.id.episodes_recycler
        blockBtn.nextFocusDownId = R.id.episodes_recycler

        fillEpisodeGrid(view, series, shown)
    }

    /**
     * Lista de rangos, con el actual marcado. Mismo diálogo de una sola elección que los filtros del
     * catálogo: en una TV la lista sí aterriza el foco sola (al contrario que un diálogo de solo
     * botones, que lo deja en el `buttonPanel` y parece colgado).
     */
    private fun showBlockPicker(view: View, series: Series, blocks: List<List<EpisodeRef>>) {
        val labels = blocks.map { "${it.first().number}-${it.last().number}" }.toTypedArray()
        AlertDialog.Builder(requireContext(), android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(R.string.episodes_block_title)
            .setSingleChoiceItems(labels, episodeBlockIndex) { dialog, which ->
                dialog.dismiss()
                if (which == episodeBlockIndex) return@setSingleChoiceItems
                episodeBlockIndex = which
                renderEpisodes(view, series)
                // El foco vuelve al selector, que es de donde salió: sin esto se queda en la ventana
                // del diálogo que acaba de morir y Android lo reasigna a lo primero que encuentre.
                view.findViewById<Button>(R.id.btn_ep_block)?.post {
                    view.findViewById<Button>(R.id.btn_ep_block)?.requestFocus()
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    /** Rellena la rejilla con los episodios que toque. */
    private fun fillEpisodeGrid(view: View, series: Series, shown: List<EpisodeRef>) {
        val watched = localVm.watchedEpisodes.value
        val columns = EPISODE_COLUMNS
        episodeAdapter = EpisodeGridAdapter(
            episodes         = shown,
            seriesId         = series.id,
            watchedSet       = watched,
            // ⚠️ SIEMPRE ascendente, aunque la rejilla se enseñe del revés: de aquí sale "el
            // siguiente a ver", que es el primer episodio SIN VER de la serie. Pasándolo en el
            // orden de pantalla, en descendente la marca caía en el último episodio.
            allNumbers       = series.episodes.map { it.number }.sorted(),
            onClick          = { ep -> launchPlayer(series, ep.number) },
            onWatchedToggle  = { ep -> showWatchedDialog(ep) },
            spanCount        = columns,
            // ⚠️ Si hay relacionadas, ABAJO baja a esa fila. Si NO las hay, el tile se apunta a sí
            // mismo y la tecla se queda en nada: sin eso, `FocusFinder` se llevaba el foco al panel
            // IZQUIERDO —cruzando la pantalla hasta "Agregar a lista"— porque ahí abajo no hay nada
            // en esta columna y decide por distancia (comprobado en una serie sin relacionadas).
            // Nunca `View.NO_ID` apuntando a un RecyclerView escondido: `requestFocus` falla en una
            // vista GONE y la tecla se quedaría muerta de otra manera.
            downFocusId      = if (series.relations.isNotEmpty()) R.id.relations_recycler
                               else R.id.episode_tile,
            // Subir desde la primera fila de tiles lleva a los chips si los hay; si no, a la
            // portada. Sin esto, los chips también eran inalcanzables desde abajo.
            // Subir desde la primera fila lleva al selector de rango si lo hay y, si no, al
            // buscador. Sin decirlo, la cabecera entera era inalcanzable desde abajo.
            upFocusId        = firstEpisodeControl(view, fallback = R.id.btn_continue)
        )
        val recycler = view.findViewById<RecyclerView>(R.id.episodes_recycler)
        recycler.layoutManager = GridLayoutManager(requireContext(), columns)
        recycler.adapter = episodeAdapter
        // El adapter es NUEVO: hay que reponerle todo lo que ya se sabe. El progreso NO puede
        // esperar al colector — Room no reemite si nadie escribe, así que sin esto las barras
        // desaparecían al cambiar de bloque y no volvían en toda la sesión.
        episodeAdapter?.updateWatched(watched)
        episodeAdapter?.updateProgress(progressMap)
        updateWatchedCounter(view, watched)
        // El índice es del BLOQUE mostrado, no de la serie: con el índice global el scroll caía
        // fuera de rango en los bloques 2..N y `LinearLayoutManager` lo descartaba en silencio.
        // ⚠️ Sin tiles la rejilla NO debe poder recibir el foco: con `afterDescendants` y ningún hijo
        // focusable el propio RecyclerView lo acepta y no dibuja nada, y todos los botones del panel
        // izquierdo apuntan aquí con `nextFocusRight`/`nextFocusDown` — una serie anunciada sin
        // episodios se comía el foco en la primera pulsación. Mismo criterio que las filas de Inicio.
        recycler.isFocusable = shown.isNotEmpty()
        setupEpisodeGridScrolling(recycler)
        // ⚠️ Ya NO se hace `scrollToPosition` al primer episodio sin ver: la rejilla no scrollea por
        // su cuenta (lo hace la página) y la ficha debe abrirse por arriba, en la portada. El
        // episodio que toca sigue señalado con su marca, y "Continuar" lleva a él directamente.
    }

    /**
     * ⚠️ La rejilla **no tiene tope de filas**: se ven TODOS los episodios y quien hace scroll es la
     * página, no la rejilla.
     *
     * Hubo una versión con tope de 4 filas para que *Series relacionadas* quedara cerca, pero con
     * columnas responsivas eso son 32 episodios y una serie de 64 parecía cortada. El coste real
     * está acotado por los **bloques**: por encima de `EPISODES_PER_BLOCK` (100) la rejilla enseña un
     * bloque cada vez, así que el máximo son ~13 filas aunque la serie tenga 1172 episodios.
     *
     * `wrap_content` basta —dentro de un scroll, un `RecyclerView` se mide con su contenido entero—,
     * así que aquí solo queda apagar el scroll anidado: si no, la rejilla se pelea con la página por
     * quién consume el desplazamiento.
     */
    private fun setupEpisodeGridScrolling(recycler: RecyclerView) {
        recycler.isNestedScrollingEnabled = false
    }

    private fun updateWatchedCounter(view: View, watched: Set<Int>) {
        val counter = view.findViewById<TextView>(R.id.watched_counter) ?: return
        // ⚠️ El total es el de la SERIE, no `episodeAdapter.itemCount`: con bloques ese es el del
        // bloque visible, así que One Piece con 700 vistos mostraba "✓ 700 / 100".
        val total   = episodesTotal
        // Con un solo episodio "✓ 0 / 1" no informa de nada: el tile ya dice si está visto.
        if (total > 1) {
            counter.text = "✓ ${watched.size} / $total"
            counter.visibility = View.VISIBLE
        } else {
            counter.visibility = View.GONE
        }
    }

    private fun showListPicker(series: Series) {
        val watchLists = listOf(ListType.POR_VER, ListType.VIENDO, ListType.COMPLETADAS)
        val listNames  = watchLists.map { it.displayName }.toTypedArray()
        val currentIdx = localVm.currentListType.value?.let { watchLists.indexOf(it) } ?: -1

        AlertDialog.Builder(requireContext(), android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Agregar a lista")
            .setSingleChoiceItems(listNames, currentIdx) { dialog, which ->
                val chosen = watchLists[which]
                localVm.addToList(slug, series.title, series.coverUrl, chosen, series.episodes.size, seriesYear, series.status, series.category)
                dialog.dismiss()
            }
            .setNeutralButton("Quitar de listas") { _, _ ->
                localVm.removeFromList(slug)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun formatVotes(v: Int) = when {
        v >= 1_000_000 -> "%.1fM".format(v / 1_000_000f)
        v >= 1_000     -> "%.1fK".format(v / 1_000f)
        else           -> v.toString()
    }

    private fun RecyclerView.addItemDecorationOnce(decoration: RecyclerView.ItemDecoration) {
        if (itemDecorationCount == 0) addItemDecoration(decoration)
    }
}

class GridSpacingDecoration(private val spacingDp: Int) : RecyclerView.ItemDecoration() {
    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val px = (spacingDp * view.resources.displayMetrics.density).toInt()
        outRect.set(px, px, px, px)
    }
}

class HorizontalSpacingDecoration(private val spacingDp: Int) : RecyclerView.ItemDecoration() {
    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val px = (spacingDp * view.resources.displayMetrics.density).toInt()
        outRect.right = px * 2
    }
}
