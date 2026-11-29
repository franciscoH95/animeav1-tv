package com.animeav1.ui.home

import android.animation.ObjectAnimator
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.animeav1.R
import com.animeav1.data.local.ContinueItem
import com.animeav1.data.local.FavoriteSeries
import androidx.annotation.StringRes
import com.animeav1.data.local.ListType
import com.animeav1.data.ProfileManager
import com.animeav1.data.Recommendations
import com.animeav1.data.model.Anime
import com.animeav1.data.model.Series
import com.animeav1.viewmodel.BannerViewModel
import com.animeav1.viewmodel.HomeViewModel
import com.animeav1.ui.MainActivity
import com.animeav1.ui.RowLayoutManager
import com.animeav1.ui.SectionScrollView
import com.animeav1.ui.rescuingFocus
import com.animeav1.ui.browse.SkeletonAdapter
import com.animeav1.ui.player.continueIntent
import com.animeav1.ui.series.SeriesActivity
import com.animeav1.viewmodel.LocalViewModel
import kotlinx.coroutines.flow.collectLatest
import com.animeav1.data.AnimeImages
import com.animeav1.data.AnimeRepository
import com.animeav1.data.TitleLogos
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {

    private lateinit var localVm: LocalViewModel
    private lateinit var homeVm: HomeViewModel
    private lateinit var bannerVm: BannerViewModel
    private lateinit var banner: HomeBannerView

    /** Vistas de cada fila de descubrimiento, para poder actualizarlas sin volver a inflar. */
    private val discoveryRows = mutableMapOf<HomeViewModel.Kind, DiscoveryRow>()

    /** Fila cuyo "Reintentar" tenía el foco cuando se escondió, para devolvérselo al reaparecer. */
    private var retryAwaitingFocus: HomeViewModel.Kind? = null

    /** Las vistas que componen una fila de descubrimiento, más el pulso de su skeleton. */
    private class DiscoveryRow(
        val recycler: RecyclerView,
        val skeleton: RecyclerView,
        val retry: View,
        val adapter: CatalogRowAdapter
    ) {
        var pulse: ObjectAnimator? = null
    }
    private lateinit var scroll: SectionScrollView
    private lateinit var continueSection: View
    private lateinit var viendoSection: View
    private lateinit var emptyView: View
    private lateinit var continueRecycler: RecyclerView
    private lateinit var viendoRecycler: RecyclerView
    private lateinit var porverRecycler: RecyclerView
    private lateinit var porverSection: View

    /** El foco inicial se pide UNA vez, cuando llega el primer contenido. Después no se toca: los
     *  Flow de Room re-emiten al volver del reproductor y robar el foco ahí sería peor que no darlo. */
    private var focusPlaced = false

    /** Coloca el foco aunque ya esté dentro del fragment; ver [rearmInitialFocus]. */
    private var forceFocusPlacement = false

    /**
     * `keyTicks` del momento en que se colocó el foco inicial en una FILA porque el banner aún no
     * tenía recomendadas (tardan unos segundos: hay que pedir fichas y backdrops). Si llegan y el
     * usuario no ha pulsado nada desde entonces, el foco sube al banner ([bindBanner]). null = no
     * hay nada pendiente.
     */
    private var bannerFocusPendingAt: Int? = null
    private lateinit var continueAdapter: ContinueAdapter
    private lateinit var viendoAdapter: HomePosterAdapter
    private lateinit var porverAdapter: HomePosterAdapter

    /** Listener único de layout mientras se busca dónde poner el foco inicial. */
    private var focusListener: ViewTreeObserver.OnGlobalLayoutListener? = null

    /** Pulsaciones de tecla que llevaba MainActivity cuando se armó el listener. Ver [watchForFocusTarget]. */
    private var armedAtKeyTicks = 0

    private var continueEmpty = true

    /** Alimenta la vista previa del hero con la tarjeta enfocada; ver [onFocusMoved]. */
    private var heroFocusListener: ViewTreeObserver.OnGlobalFocusChangeListener? = null
    private var previewJob: Job? = null

    /** Última tarjeta enfocada en una fila: a donde vuelve ABAJO desde el hero. */
    private var lastCard: View? = null

    /**
     * Para qué perfil ha llegado ya cada fila local (continuar, viendo, por ver); -1 = ninguna.
     *
     * ⚠️ El foco inicial NO se coloca hasta que las tres han llegado para el perfil ACTIVO. Si no,
     * ganaba la carrera una fila de descubrimiento —la red ya había respondido, Room todavía no— y
     * un momento después *Continuar viendo* aparecía ENCIMA y empujaba la tarjeta enfocada fuera de
     * la pantalla: Inicio sin ningún aro visible. Pasaba siempre al elegir en el selector un perfil
     * con algo que reanudar viniendo de otro vacío (reproducido igual en la 1.5.13).
     */
    private val localLoadedFor = LongArray(3) { -1L }
    private var viendoEmpty = true
    private var porverEmpty = true

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        localVm = ViewModelProvider(requireActivity())[LocalViewModel::class.java]
        homeVm = ViewModelProvider(requireActivity())[HomeViewModel::class.java]
        bannerVm = ViewModelProvider(requireActivity())[BannerViewModel::class.java]

        scroll          = view.findViewById(R.id.home_scroll)
        continueSection = view.findViewById(R.id.continue_section)
        viendoSection   = view.findViewById(R.id.viendo_section)
        porverSection   = view.findViewById(R.id.porver_section)
        emptyView       = view.findViewById(R.id.home_empty)
        banner          = view.findViewById(R.id.home_banner)
        banner.onOpen   = { series -> openBannerSeries(series) }
        banner.onExitDown = { lastCard?.takeIf { it.isShown }?.requestFocus() == true }

        // El scroll ancla arriba la fila que reciba el foco, y para eso necesita saber cuáles son:
        // las locales cuelgan del contenido y las de descubrimiento de otro contenedor, así que no
        // hay una regla estructural que valga para las dos (ver HomeRowsScrollView).
        listOf(continueSection, viendoSection, porverSection).forEach { scroll.registerRow(it) }

        view.findViewById<View>(R.id.btn_home_explore).setOnClickListener {
            // Lo único que puede hacer un usuario sin nada visto: llevarlo al catálogo.
            (activity as? MainActivity)?.openCatalogTab()
        }

        continueRecycler = view.findViewById(R.id.continue_recycler)
        continueAdapter = ContinueAdapter(
            onClick     = { item -> playContinue(item) },
            onLongClick = { item -> confirmRemoveContinue(item) }
        )
        continueRecycler.layoutManager = RowLayoutManager(requireContext())
        continueRecycler.adapter = continueAdapter
        // Más hueco que en las filas de pósters: la tarjeta es horizontal y ancha, y al crecer un 10 %
        // con el foco (≈13dp por lado) pisaba a la vecina con el hueco de 10dp.
        continueRecycler.addItemDecoration(RowSpacing(20))

        viendoRecycler = view.findViewById(R.id.viendo_recycler)
        viendoAdapter = HomePosterAdapter { fav -> openSeries(fav) }
        viendoRecycler.layoutManager = RowLayoutManager(requireContext())
        viendoRecycler.adapter = viendoAdapter
        viendoRecycler.addItemDecoration(RowSpacing(10))

        porverRecycler = view.findViewById(R.id.porver_recycler)
        porverAdapter = HomePosterAdapter { fav -> openSeries(fav) }
        porverRecycler.layoutManager = RowLayoutManager(requireContext())
        porverRecycler.adapter = porverAdapter
        porverRecycler.addItemDecoration(RowSpacing(10))

        buildDiscoveryRows(view)
        heroFocusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
            if (newFocus != null && isVisible) onFocusMoved(newFocus)
        }
        view.viewTreeObserver.addOnGlobalFocusChangeListener(heroFocusListener)
        homeVm.load()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                homeVm.rows.collectLatest { rows ->
                    rows.forEach { (kind, row) -> bindDiscoveryRow(kind, row) }
                    updateEmpty()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                bannerVm.slides.collectLatest { slides -> bindBanner(slides) }
            }
        }

        // STARTED-scoped: don't keep diffing Room updates (progress saves every 5s) while the
        // whole MainActivity is in background during playback; Room flows re-emit on restart.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    localVm.repo.getContinueWatching().collectLatest { list ->
                        localLoadedFor[0] = ProfileManager.requireActiveId()
                        val hadFocus = view.findFocus() != null
                        continueAdapter.submitList(list) { rescueAfterDiff(hadFocus) }
                        continueEmpty = list.isEmpty()
                        val rescued = rescuingFocus(view, { bestFocusTarget(homeIsEmpty()) }) {
                            continueSection.visibility = if (continueEmpty) View.GONE else View.VISIBLE
                        }
                        updateEmpty()
                        if (!rescued) { focusPlaced = false; watchForFocusTarget() }
                    }
                }
                launch {
                    localVm.repo.getByList(ListType.VIENDO).collectLatest { list ->
                        localLoadedFor[1] = ProfileManager.requireActiveId()
                        val hadFocus = view.findFocus() != null
                        viendoAdapter.submitList(list) { rescueAfterDiff(hadFocus) }
                        viendoEmpty = list.isEmpty()
                        val rescued = rescuingFocus(view, { bestFocusTarget(homeIsEmpty()) }) {
                            viendoSection.visibility = if (viendoEmpty) View.GONE else View.VISIBLE
                        }
                        updateEmpty()
                        if (!rescued) { focusPlaced = false; watchForFocusTarget() }
                    }
                }
                launch {
                    localVm.repo.getByList(ListType.POR_VER).collectLatest { list ->
                        localLoadedFor[2] = ProfileManager.requireActiveId()
                        val hadFocus = view.findFocus() != null
                        porverAdapter.submitList(list) { rescueAfterDiff(hadFocus) }
                        porverEmpty = list.isEmpty()
                        val rescued = rescuingFocus(view, { bestFocusTarget(homeIsEmpty()) }) {
                            porverSection.visibility = if (porverEmpty) View.GONE else View.VISIBLE
                        }
                        updateEmpty()
                        if (!rescued) { focusPlaced = false; watchForFocusTarget() }
                    }
                }
            }
        }
    }

    /** Los pulsos son infinitos: una fila que se quede cargando para siempre dejaría un animador
     *  corriendo contra una vista ya destruida. */
    override fun onDestroyView() {
        heroFocusListener?.let { view?.viewTreeObserver?.removeOnGlobalFocusChangeListener(it) }
        heroFocusListener = null
        lastCard = null
        stopWatching()
        discoveryRows.values.forEach { it.pulse?.cancel(); it.pulse = null }
        discoveryRows.clear()
        super.onDestroyView()
    }

    /** Infla una fila por cada [HomeViewModel.Kind], en el orden del enum. */
    private fun buildDiscoveryRows(view: View) {
        val container = view.findViewById<ViewGroup>(R.id.discovery_rows)
        val inflater = LayoutInflater.from(requireContext())
        HomeViewModel.Kind.values().forEach { kind ->
            val rowView = inflater.inflate(R.layout.view_home_row, container, false)
            rowView.findViewById<TextView>(R.id.row_title).setText(titleOf(kind))
            val recycler = rowView.findViewById<RecyclerView>(R.id.row_recycler)
            val adapter = CatalogRowAdapter(
                onClick  = { anime -> openCatalogSeries(anime) },
                // "Ver todo": el Catálogo con el mismo filtro que llena esta fila.
                onSeeAll = { (activity as? MainActivity)?.openCatalogWith(kind.filter) }
            )
            recycler.layoutManager = RowLayoutManager(requireContext())
            recycler.adapter = adapter
            recycler.addItemDecoration(RowSpacing(10))
            val skeleton = rowView.findViewById<RecyclerView>(R.id.row_skeleton)
            skeleton.layoutManager =
                LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            // El ancho es el de item_home_poster: los huecos tienen que caer donde caerán las tarjetas.
            skeleton.adapter = SkeletonAdapter(count = 7, widthRes = R.dimen.home_card_width)
            skeleton.addItemDecoration(RowSpacing(10))
            val retry = rowView.findViewById<View>(R.id.row_retry)
            retry.setOnClickListener { homeVm.retry(kind) }
            container.addView(rowView)
            scroll.registerRow(rowView)
            discoveryRows[kind] = DiscoveryRow(recycler, skeleton, retry, adapter)
        }
    }

    private fun bindDiscoveryRow(kind: HomeViewModel.Kind, row: HomeViewModel.Row) {
        val views = discoveryRows[kind] ?: return
        views.adapter.submitAnime(row.items)
        // Pulsar "Reintentar" esconde el propio botón enfocado. Se recuerda cuál era para devolverle
        // el foco cuando vuelva a estar visible: sin esto el usuario tenía que volver a bajar toda la
        // página en CADA intento, porque el rescate lo mandaba a la primera fila con contenido.
        if (views.retry.isFocused && !row.failed) retryAwaitingFocus = kind
        val rescued = rescuingFocus(view, { bestFocusTarget(homeIsEmpty()) }) {
            views.retry.visibility = if (row.failed) View.VISIBLE else View.GONE
            setSkeleton(views, row.loading)
            // ⚠️ Sin tarjetas, la fila NO debe ser focusable: con `afterDescendants` y ningún hijo
            // focusable el foco se para en el RecyclerView vacío y el D-pad se queda ahí sin nada que
            // hacer. (Las filas locales resuelven lo mismo escondiendo la sección entera.)
            views.recycler.isFocusable = row.items.isNotEmpty()
            // La fila entera se esconde si no hay nada que mostrar y no hay nada que reintentar: un
            // título solo, sin tarjetas debajo, parece un fallo de la app.
            val parent = views.recycler.parent as? View
            parent?.visibility =
                if (row.items.isEmpty() && !row.failed && !row.loading) View.GONE else View.VISIBLE
        }
        if (!rescued) { focusPlaced = false; watchForFocusTarget() }
        // El botón ha vuelto (el reintento también falló): el foco vuelve con él.
        if (row.failed && retryAwaitingFocus == kind && view?.findFocus() == null) {
            if (views.retry.requestFocus()) retryAwaitingFocus = null
        }
    }

    /**
     * Con menos de [Recommendations.MIN_SLIDES] el banner se esconde entero: mientras calcula, si
     * falla, o si el perfil ha ido añadiendo a sus listas las que se le recomendaban.
     */
    private fun bindBanner(slides: List<Series>) {
        // El hero siempre está (enseña la tarjeta enfocada); lo que depende de las recomendadas es
        // si se puede SUBIR a él (setSlides lo hace enfocable o no).
        val show = slides.size >= Recommendations.MIN_SLIDES
        val hadFocus = banner.hasFocus()
        banner.setSlides(if (show) slides else emptyList())
        // Se quedó sin recomendadas teniendo el foco: el foco vuelve a las filas.
        // Si vuelven sin que se haya pulsado nada (al cambiar de perfil se recalculan), el foco sube.
        if (hadFocus && !show && bestFocusTarget(homeIsEmpty())?.requestFocus() == true) {
            bannerFocusPendingAt = keyTicks()
        }
        // Llegaron con el foco inicial puesto en una fila a falta de banner y sin que el usuario haya
        // tocado nada: sube al banner, que es donde se arranca.
        val pendingAt = bannerFocusPendingAt
        if (show && pendingAt != null) {
            bannerFocusPendingAt = null
            if (pendingAt == keyTicks() && isVisible && !hadFocus) banner.requestFocus()
        }
    }

    /**
     * El HERO enseña la serie de la tarjeta que tiene el foco: primero con lo que trae la tarjeta, al
     * instante, y luego completada con su ficha (puntuación, estado, sinopsis), que va cacheada.
     *
     * ⚠️ La ficha se pide con un pequeño retraso y cancelando la anterior: recorrer una fila con el
     * mando no puede lanzar una petición por tarjeta. Y solo se aplica si el foco SIGUE en la misma
     * tarjeta: si no, una respuesta lenta pintaría en el hero otra serie que la enfocada.
     */
    private fun onFocusMoved(focused: View) {
        val rv = focused.parent as? RecyclerView ?: return
        val pos = rv.getChildAdapterPosition(focused)
        if (pos == RecyclerView.NO_POSITION) return
        val seed = when (val a = rv.adapter) {
            is ContinueAdapter -> a.currentList.getOrNull(pos)?.let {
                PreviewSeed(it.slug, it.title, getString(R.string.hero_episode, it.episodeNumber), "",
                    AnimeImages.backdropFromCover(it.coverUrl))
            }
            is HomePosterAdapter -> a.currentList.getOrNull(pos)?.let {
                PreviewSeed(it.slug, it.title, listOf(it.year, it.statusName).filter(String::isNotBlank)
                    .joinToString("  ·  "), "", AnimeImages.backdropFromCover(it.coverUrl))
            }
            // "Ver todo" no es una serie: animeAt da null y el hero se queda con la que tenía.
            is CatalogRowAdapter -> a.animeAt(pos)?.let {
                PreviewSeed(it.slug, it.title, it.category, it.synopsis,
                    it.id.toIntOrNull()?.let(AnimeImages::backdrop).orEmpty())
            }
            else -> null
        } ?: return
        lastCard = focused
        banner.showPreview(HomeBannerView.Preview(seed.title, seed.meta, seed.synopsis, seed.backdrop))
        previewJob?.cancel()
        previewJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(PREVIEW_DELAY_MS)
            val series = runCatching { AnimeRepository.getSeries(seed.slug) }
                .onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return@launch
            if (view?.findFocus() !== focused) return@launch
            // El logo de título: una petición a ARM la primera vez por serie; luego, caché. Se vuelve
            // a mirar el foco después: mientras contestaba, el usuario pudo moverse a otra tarjeta.
            val logoUrl = TitleLogos.resolve(series.malId)
            if (view?.findFocus() !== focused) return@launch
            val meta = HomeBannerView.metaLine(series.score, series.statusName, series.category)
            banner.showPreview(HomeBannerView.Preview(
                series.title,
                if (rv.adapter is ContinueAdapter) "${seed.meta}  ·  $meta" else meta,
                series.synopsis,
                series.backdropUrl,
                logoUrl
            ))
        }
    }

    /** Lo que se sabe de una tarjeta sin pedir su ficha. */
    private data class PreviewSeed(
        val slug: String, val title: String, val meta: String, val synopsis: String, val backdrop: String
    )

    /** Pulso de alpha idéntico al del catálogo, para que cargar se vea igual en toda la app. */
    private fun setSkeleton(views: DiscoveryRow, loading: Boolean) {
        views.skeleton.visibility = if (loading) View.VISIBLE else View.GONE
        views.pulse?.cancel()
        views.pulse = null
        views.skeleton.alpha = 1f
        if (!loading) return
        views.pulse = ObjectAnimator.ofFloat(views.skeleton, View.ALPHA, 0.4f, 0.9f).apply {
            duration = 700
            repeatMode = ObjectAnimator.REVERSE
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
    }

    @StringRes
    private fun titleOf(kind: HomeViewModel.Kind) = when (kind) {
        HomeViewModel.Kind.EN_EMISION      -> R.string.home_row_airing
        HomeViewModel.Kind.MEJOR_VALORADOS -> R.string.home_row_top
        HomeViewModel.Kind.PELICULAS       -> R.string.home_row_movies
    }

    /**
     * Mantener pulsado sobre una tarjeta de *Continuar viendo*: quitar la serie de la fila.
     *
     * Se pregunta antes porque la acción **borra el punto de reanudación** —el episodio vuelve a
     * empezar desde el principio— y el gesto que la dispara es el mismo que abre la ficha con una
     * pulsación normal: un mantenido accidental no puede tirar por la borda media hora de
     * episodio sin avisar. El diálogo dice qué se borra y qué no.
     */
    private fun confirmRemoveContinue(item: ContinueItem) {
        val dialog = AlertDialog.Builder(requireContext(), android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(R.string.continue_remove_title)
            .setMessage(getString(R.string.continue_remove_msg, item.title, item.episodeNumber))
            .setPositiveButton(R.string.continue_remove) { _, _ ->
                localVm.removeFromContinue(item.slug)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        // ⚠️ El foco se pide a mano. Un AlertDialog con botones aterriza el foco en el `buttonPanel`
        // que los CONTIENE, no en un botón: en pantalla no se ve ningún indicador y CENTRO no hace
        // nada, así que con un mando el diálogo parece colgado (comprobado en el emulador). Va a
        // "Quitar" y no a "Cancelar" por el mismo criterio que la confirmación de salida: quien ha
        // mantenido pulsado quiere quitarla, y así la acción son dos pulsaciones deliberadas.
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
        }
        dialog.show()
    }

    private fun openCatalogSeries(anime: Anime) {
        startActivity(Intent(requireContext(), SeriesActivity::class.java).apply {
            putExtra("slug", anime.slug)
            putExtra("title", anime.title)
        })
    }

    private fun updateEmpty() {
        val empty = homeIsEmpty()
        emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        placeInitialFocus(empty)
    }

    /** Con filas de descubrimiento, Inicio solo está de verdad vacío si tampoco cargó el catálogo
     *  (típicamente por falta de red en una instalación nueva). Mientras una fila carga NO se da por
     *  vacío: el estado vacío es accionable y aparecer y desaparecer sería peor que esperar. */
    private fun homeIsEmpty(): Boolean {
        val discoveryEmpty = homeVm.rows.value.values.all { it.items.isEmpty() && !it.loading }
        return continueEmpty && viendoEmpty && porverEmpty && discoveryEmpty
    }

    /**
     * Aterriza el foco en lo primero útil de Inicio la primera vez que hay algo que enfocar.
     *
     * Sin esto el foco se queda en la pestaña INICIO y reanudar cuesta ABAJO + CENTRO en cada
     * arranque, cuando reanudar es justo la razón de que Inicio sea la pantalla de aterrizaje.
     *
     * Solo actúa si el foco no está ya dentro de este fragment: si el usuario ya ha navegado, o si
     * `MainActivity` restauró su foco recordado, no se le mueve nada.
     */
    private fun placeInitialFocus(empty: Boolean) {
        if (focusPlaced || !isVisible) return
        // Si el usuario ya está navegando dentro de Inicio, no se le mueve nada. ⚠️ Salvo que se
        // haya pedido recolocarlo (rearmInitialFocus): ahí el foco de dentro es justo el que sobra,
        // y darlo por bueno aquí dejaba la recolocación sin efecto.
        if (!forceFocusPlacement && view?.findFocus() != null) { focusPlaced = true; return }
        if (localsLoaded() && tryFocus(initialFocusTarget(empty))) return
        watchForFocusTarget()
    }

    /** Las tres filas locales ya han llegado para el perfil activo. Ver [localLoadedFor]. */
    private fun localsLoaded(): Boolean {
        val active = ProfileManager.requireActiveId()
        return localLoadedFor.all { it == active }
    }

    /**
     * Dónde debería estar el foco AHORA MISMO, por prioridad: reanudar antes que las listas, y las
     * listas antes que descubrir.
     *
     * ⚠️ Se recalcula en cada intento en vez de fijar un destino la primera vez. Las filas se llenan
     * en el orden en que responden Room y la red, no en el orden en que se ven: apuntando a la
     * primera fila que resultara no estar vacía, el foco aterrizaba en *Mi lista · Viendo* cuando su
     * consulta ganaba la carrera a la de *Continuar viendo* (medido en el emulador).
     *
     * `childCount > 0` es la comprobación buena y no "la lista no está vacía": una fila recién
     * poblada tarda un layout en tener hijos, y un `requestFocus()` sobre un RecyclerView sin hijos
     * falla en silencio.
     */
    private fun bestFocusTarget(empty: Boolean): View? {
        if (empty) return view?.findViewById<View>(R.id.btn_home_explore)?.takeIf { it.isShown }
        return listOf(continueRecycler, viendoRecycler, porverRecycler).firstOrNull { it.canHostFocus() }
            ?: discoveryRows.values.firstOrNull { it.recycler.canHostFocus() }?.recycler
            // Último recurso: un "Reintentar" visible. Cuando las filas de descubrimiento fallan es
            // lo ÚNICO focusable de Inicio, y sin esto el rescate devolvía null y dejaba el foco en la
            // barra de pestañas con botones sin usar en pantalla.
            ?: discoveryRows.values.firstOrNull { it.retry.isShown }?.retry
    }

    /**
     * Como [bestFocusTarget], pero para COLOCAR el foco inicial: una fila local que ya tiene datos y
     * todavía no ha dibujado sus tarjetas hace ESPERAR (null) en vez de ceder el sitio a la
     * siguiente.
     *
     * ⚠️ Sin esto, justo después de llegar los datos de Room —`childCount` aún a 0 hasta el layout—
     * el foco caía en *En emisión*, y *Continuar viendo* se dibujaba encima un instante después:
     * Inicio arrancaba con el foco lejos de lo que hay que reanudar, que es justo lo que viene a
     * hacer. El rescate de foco sigue con [bestFocusTarget]: ahí lo urgente es no perderlo.
     */
    private fun initialFocusTarget(empty: Boolean): View? {
        if (empty) return bestFocusTarget(true)
        // Inicio arranca en el banner de recomendadas (como Stremio / Netflix). Si aún no las hay,
        // va a las filas y tryFocus deja apuntado que suba cuando lleguen (bannerFocusPendingAt).
        if (banner.hasSlides && banner.isFocusable) return banner
        if (!continueEmpty) return continueRecycler.takeIf { it.canHostFocus() }
        if (!viendoEmpty) return viendoRecycler.takeIf { it.canHostFocus() }
        if (!porverEmpty) return porverRecycler.takeIf { it.canHostFocus() }
        return bestFocusTarget(false)
    }

    /**
     * Puede recibir el foco de verdad: está mostrada **y** tiene algún hijo.
     *
     * ⚠️ `isShown` es la mitad que faltaba. Una sección que acaba de pasar a GONE conserva sus hijos
     * (el diff de `submitList` es asíncrono y un contenedor GONE ya no se dispone, así que el
     * RecyclerView no recicla nada), y `requestFocus()` NO mira la visibilidad de los ancestros: el
     * rescate metía el foco justo en la fila que lo había provocado, dejándolo invisible sobre una
     * tarjeta que ya no existe —y, al cambiar de perfil, sobre los pósters del perfil anterior—.
     */
    private fun View.canHostFocus(): Boolean =
        isShown && this is RecyclerView && childCount > 0

    /**
     * Reintenta en cada layout hasta que haya algo que enfocar.
     *
     * ⚠️ Un `post {}` NO basta con filas que se llenan desde un Flow: en ese momento todavía no
     * tienen hijos, así que `requestFocus()` falla en silencio y el foco se queda en la pestaña.
     * El listener va en la raíz del fragment (no en una fila concreta) y se registra UNA vez.
     */
    private fun watchForFocusTarget() {
        if (focusListener != null) return
        val root = view ?: return
        armedAtKeyTicks = keyTicks()
        focusListener = object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (focusPlaced) return
                // ⚠️ En cuanto el usuario pulsa una tecla, este listener deja de tener derecho a mover
                // el foco: la colocación inicial es para cuando NADIE lo ha puesto todavía. Sin esto,
                // el usuario que subía a la barra y caminaba hasta otra pestaña se encontraba con que
                // la fila que acababa de cargar le arrancaba el foco de la pestaña — y el CENTRO que
                // ya tenía en el dedo abría una ficha en vez de cambiar de sección.
                if (keyTicks() != armedAtKeyTicks) { stopWatching(); return }
                // ⚠️ Desregistrar, no solo salir: el ViewTreeObserver es el de la VENTANA, así que
                // este listener sigue disparando mientras el usuario está en Catálogo, y al volver a
                // Inicio se llevaba el foco de la pestaña a una fila sin que nadie lo pidiera.
                if (!isVisible) { stopWatching(); return }
                // Alguien se adelantó y cogió el foco: se deja donde está. (Salvo tras un cambio
                // de perfil, donde recolocarlo es justo lo que se ha pedido; ver rearmInitialFocus.)
                if (!forceFocusPlacement && root.findFocus() != null) { focusPlaced = true; stopWatching(); return }
                if (localsLoaded() && tryFocus(initialFocusTarget(homeIsEmpty()))) stopWatching()
            }
        }
        root.viewTreeObserver.addOnGlobalLayoutListener(focusListener)
    }

    /**
     * Rescate para lo que `rescuingFocus` **no puede ver**: el diff de `submitList` es asíncrono.
     *
     * ⚠️ `rescuingFocus` mira el foco justo alrededor del cambio de visibilidad, pero la tarjeta
     * enfocada no se retira ahí: se va cuando el diff se aplica, un momento después. Así que da el
     * rescate por innecesario —el foco seguía dentro cuando miró— y ya no vuelve nadie a mirar.
     * El caso que se escapa: la sección sigue VISIBLE y solo desaparece la tarjeta enfocada —tres
     * series en *Continuar viendo* y se termina una—. Escondiendo la sección entera sí lo caza
     * `rescuingFocus`, porque ese cambio de visibilidad sí es síncrono.
     *
     * Solo actúa si el foco estaba DENTRO de Inicio antes del cambio: si el usuario lo había subido
     * a la barra de pestañas, una reemisión de Room no tiene por qué bajárselo otra vez.
     */
    /**
     * Vuelve a colocar el foco **como si se acabara de entrar en Inicio**. Lo llama `MainActivity`
     * al cambiar de perfil.
     *
     * ⚠️ Fuerza la colocación aunque el foco esté ya dentro, que es justo lo que la colocación
     * normal se prohíbe. Al cambiar de perfil aparecen secciones nuevas ARRIBA (*Continuar viendo*,
     * *Mi lista*) y empujan hacia abajo la tarjeta que tenía el foco: sigue enfocada, pero **fuera
     * de la pantalla** —medido en el emulador: el volcado de `uiautomator` no traía ni una vista con
     * `focused="true"`, porque no lista lo que no se ve—. Para el usuario, Inicio aparecía sin
     * ningún aro y sin saber dónde estaba el mando.
     *
     * Sigue respetando `keyTicks`: si el usuario pulsa cualquier tecla antes de que las filas estén
     * listas, la colocación se cancela y manda él.
     */
    fun rearmInitialFocus() {
        forceFocusPlacement = true
        focusPlaced = false
        // stopWatching() primero: watchForFocusTarget() no re-arma si ya hay un listener puesto, y
        // hace falta volver a fotografiar `keyTicks` desde este momento.
        stopWatching()
        watchForFocusTarget()
    }

    private fun rescueAfterDiff(hadFocus: Boolean) {
        if (!hadFocus || !isVisible) return
        val root = view ?: return
        if (root.findFocus() != null) return   // el foco sigue dentro: nada que hacer
        focusPlaced = false
        watchForFocusTarget()
    }

    private fun keyTicks() = (activity as? MainActivity)?.keyTicks ?: 0

    private fun stopWatching() {
        val l = focusListener ?: return
        view?.viewTreeObserver?.removeOnGlobalLayoutListener(l)
        focusListener = null
    }

    private fun tryFocus(target: View?): Boolean {
        if (target == null || !target.isShown) return false
        if (!target.requestFocus()) return false
        focusPlaced = true
        forceFocusPlacement = false
        bannerFocusPendingAt = if (target !== banner && !homeIsEmpty()) keyTicks() else null
        return true
    }

    private fun openBannerSeries(series: Series) {
        startActivity(Intent(requireContext(), SeriesActivity::class.java).apply {
            putExtra("slug", series.slug)
            putExtra("title", series.title)
        })
    }

    private fun openSeries(fav: FavoriteSeries) {
        startActivity(Intent(requireContext(), SeriesActivity::class.java).apply {
            putExtra("slug", fav.slug)
            putExtra("title", fav.title)
        })
    }

    /** Reanuda el episodio directamente (el reproductor lee el punto de `episode_progress`). */
    private fun playContinue(item: ContinueItem) {
        startActivity(continueIntent(requireContext(), item))
    }

    private class RowSpacing(private val dp: Int) : RecyclerView.ItemDecoration() {
        override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
            outRect.right = (dp * view.resources.displayMetrics.density).toInt()
        }
    }

    private companion object {
        /** Espera antes de pedir la ficha de la tarjeta enfocada: recorrer una fila no pide nada. */
        const val PREVIEW_DELAY_MS = 350L
    }
}
