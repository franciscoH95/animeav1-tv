package com.animeav1.ui.home

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil.load
import com.animeav1.R
import com.animeav1.data.AnimeImages
import com.animeav1.data.model.Series
import com.animeav1.viewmodel.BannerViewModel

/**
 * HERO de Inicio, fijo arriba (las filas se desplazan por debajo). Tiene dos modos:
 *
 * - **Vista previa** ([showPreview]): con el foco en una tarjeta de una fila, enseña ESA serie —su
 *   backdrop, el título completo, puntuación, estado y sinopsis—. Es el "fondo que sigue al foco" de
 *   Netflix / Apple TV, y resuelve los títulos cortados de las tarjetas sin entrar a la ficha.
 * - **Recomendadas** ([setSlides]): con el foco EN el hero (ARRIBA desde la primera fila), el
 *   carrusel de [BannerViewModel]. IZQUIERDA/DERECHA cambian de diapositiva, CENTRO abre la ficha
 *   ([onOpen]) y sin foco avanza solo cada [AUTO_ADVANCE_MS] mientras no haya vista previa.
 *
 * ⚠️ **DERECHA se consume también en la última diapositiva**: si no, `FocusFinder` buscaría a un
 * lado del hero, que ocupa todo el ancho, y se llevaría el foco a una tarjeta de la fila de abajo.
 * IZQUIERDA en la primera NO se consume: la recoge `MainActivity` y lleva a la barra lateral.
 */
class HomeBannerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var onOpen: ((Series) -> Unit)? = null

    /**
     * ABAJO desde el hero. Devuelve true si ha colocado el foco: así se vuelve a la tarjeta de la que
     * se subió, y no a la que `FocusFinder` encuentre más cerca bajo un hero que ocupa todo el ancho.
     */
    var onExitDown: (() -> Boolean)? = null

    /** Lo que enseña el hero en modo vista previa. `backdropUrl` vacío = sin imagen. */
    data class Preview(
        val title: String,
        val meta: String,
        val synopsis: String,
        val backdropUrl: String
    )

    private val backdrop: ImageView
    private val info: View
    private val title: TextView
    private val meta: TextView
    private val synopsis: TextView
    private val controls: View
    private val dots: LinearLayout

    private var slides: List<Series> = emptyList()
    private var index = 0

    /** La vista previa que se está enseñando, o null si el hero está en modo recomendadas. */
    private var preview: Preview? = null

    val hasSlides: Boolean get() = slides.isNotEmpty()

    private val advance = Runnable {
        if (preview == null && !hasFocus() && isShown && slides.size > 1) show((index + 1) % slides.size)
        schedule()
    }

    init {
        LayoutInflater.from(context).inflate(R.layout.view_home_banner, this, true)
        backdrop = findViewById(R.id.banner_backdrop)
        info = findViewById(R.id.banner_info)
        title = findViewById(R.id.banner_title)
        meta = findViewById(R.id.banner_meta)
        synopsis = findViewById(R.id.banner_synopsis)
        controls = findViewById(R.id.banner_controls)
        dots = findViewById(R.id.banner_dots)
        setBackgroundResource(R.drawable.banner_fallback)
        isFocusable = false
        isClickable = true
        setOnClickListener { slides.getOrNull(index)?.let { onOpen?.invoke(it) } }
    }

    /**
     * Nuevas recomendadas. Si la que se estaba viendo sigue en la lista, se queda en ella: la lista
     * cambia también cuando el perfil añade una serie a sus listas. Sin recomendadas el hero deja de
     * ser enfocable (ARRIBA desde la primera fila no lleva a ninguna parte).
     */
    fun setSlides(list: List<Series>) {
        if (list == slides) return
        val current = slides.getOrNull(index)?.slug
        slides = list
        index = list.indexOfFirst { it.slug == current }.coerceAtLeast(0)
        isFocusable = list.isNotEmpty()
        buildDots()
        if (preview == null && list.isNotEmpty()) show(index, animate = false)
        schedule()
    }

    /**
     * Enseña la serie de la tarjeta enfocada. Se puede llamar dos veces para la misma tarjeta: con lo
     * que trae la tarjeta al momento y otra vez cuando llega su ficha (puntuación, sinopsis).
     */
    fun showPreview(p: Preview) {
        val changedSeries = preview?.title != p.title
        val sameImage = preview?.backdropUrl == p.backdropUrl
        preview = p
        controls.visibility = View.GONE
        fitLines(withControls = false)
        contentDescription = p.title
        render(p.title, p.meta, p.synopsis, p.backdropUrl.takeUnless { sameImage },
            animate = changedSeries, checkSharp = true)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            // En la PRIMERA diapositiva IZQUIERDA no se consume: así llega a MainActivity y lleva a
            // la barra lateral, como desde el borde de cualquier fila.
            KeyEvent.KEYCODE_DPAD_LEFT -> if (index > 0) { show(index - 1); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (index < slides.size - 1) show(index + 1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (onExitDown?.invoke() == true) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        // Con el foco en el hero manda el carrusel: se sale de la vista previa.
        if (gainFocus && preview != null) {
            preview = null
            if (slides.isNotEmpty()) show(index)
        }
        schedule()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // El texto ocupa la mitad izquierda, que es la que oscurece el degradado.
        val width = (w * INFO_FRACTION).toInt()
        if (info.layoutParams.width != width) post {
            info.layoutParams = info.layoutParams.apply { this.width = width }
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        schedule()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(advance)
        super.onDetachedFromWindow()
    }

    private fun schedule() {
        removeCallbacks(advance)
        if (slides.size > 1 && windowVisibility == View.VISIBLE) postDelayed(advance, AUTO_ADVANCE_MS)
    }

    private fun show(i: Int, animate: Boolean = true) {
        val series = slides.getOrNull(i) ?: return
        index = i
        controls.visibility = View.VISIBLE
        fitLines(withControls = true)
        contentDescription = series.title
        // Las recomendadas ya vienen filtradas por backdrop nítido: no hace falta volver a medir.
        render(series.title, metaLine(series.score, series.statusName, series.category),
            series.synopsis, series.backdropUrl, animate, checkSharp = false)
        updateDots()
        // Cambiar a mano también reinicia la cuenta: que no avance justo después de una pulsación.
        schedule()
    }

    /** @param backdropUrl null = dejar la imagen que hay; vacío = quitarla. */
    private fun render(
        titleText: String, metaText: String, synopsisText: String,
        backdropUrl: String?, animate: Boolean, checkSharp: Boolean
    ) {
        title.text = titleText
        meta.text = metaText
        synopsis.text = synopsisText
        when {
            backdropUrl == null -> Unit
            backdropUrl.isBlank() -> backdrop.setImageDrawable(null)
            else -> backdrop.load(backdropUrl) {
                BannerViewModel.bannerRequest(this)
                crossfade(true)
                error(R.drawable.banner_fallback)
                // ⚠️ Un backdrop chico (o la portada estirada) se ve pixelado a lo ancho de la TV:
                // si no es nítido, se queda el degradado de fondo. Mismo criterio que la ficha.
                if (checkSharp) listener(onSuccess = { _, result ->
                    if (!AnimeImages.isSharpBanner(result.drawable.intrinsicWidth)) backdrop.setImageDrawable(null)
                })
            }
        }
        if (animate) {
            info.alpha = 0f
            info.animate().alpha(1f).setDuration(200).start()
        }
    }

    /**
     * Líneas de título y sinopsis según el modo, para que el texto QUEPA en el alto fijo del hero.
     *
     * ⚠️ El carrusel lleva además "Ver ficha" y los puntos: con un título de dos líneas ("Steel Ball
     * Run: JoJo no Kimyou na Bouken") y tres de sinopsis, el bloque medía más que el hero y se
     * cortaba por abajo. Ahí el título va a UNA línea (la ficha, a un CENTRO, lo tiene entero) y la
     * sinopsis a dos. La vista previa no lleva controles y se queda con dos y tres: es justo la que
     * existe para leer el título completo.
     */
    private fun fitLines(withControls: Boolean) {
        val titleLines = if (withControls) 1 else 2
        val synopsisLines = if (withControls) 2 else 3
        if (title.maxLines != titleLines) title.maxLines = titleLines
        if (synopsis.maxLines != synopsisLines) {
            synopsis.minLines = synopsisLines
            synopsis.maxLines = synopsisLines
        }
    }

    private fun buildDots() {
        dots.removeAllViews()
        // Con una sola diapositiva no hay nada que indicar.
        if (slides.size < 2) return
        val d = resources.displayMetrics.density
        repeat(slides.size) {
            dots.addView(View(context).apply {
                setBackgroundResource(R.drawable.banner_dot)
                layoutParams = LinearLayout.LayoutParams((DOT_DP * d).toInt(), (DOT_DP * d).toInt())
                    .apply { marginEnd = (DOT_GAP_DP * d).toInt() }
            })
        }
    }

    private fun updateDots() {
        val d = resources.displayMetrics.density
        for (i in 0 until dots.childCount) {
            val dot = dots.getChildAt(i)
            val active = i == index
            dot.alpha = if (active) 1f else 0.4f
            dot.layoutParams = dot.layoutParams.apply {
                width = ((if (active) DOT_ACTIVE_DP else DOT_DP) * d).toInt()
            }
        }
    }

    companion object {
        private const val AUTO_ADVANCE_MS = 8_000L
        private const val INFO_FRACTION = 0.55f
        private const val DOT_DP = 6
        private const val DOT_ACTIVE_DP = 20
        private const val DOT_GAP_DP = 6

        /** "★ 8.7 · En emisión · TV Anime", saltándose lo que falte. Lo usan los dos modos. */
        fun metaLine(score: Double, status: String, category: String): String = buildList {
            if (score > 0) add("★ %.1f".format(score))
            if (status.isNotBlank()) add(status)
            if (category.isNotBlank()) add(category)
        }.joinToString("  ·  ")
    }
}
