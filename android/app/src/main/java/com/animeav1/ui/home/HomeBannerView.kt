package com.animeav1.ui.home

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import coil.load
import com.animeav1.R
import com.animeav1.data.AnimeImages
import com.animeav1.data.TitleLogos
import com.animeav1.data.model.Series
import com.animeav1.ui.SoftGradient
import com.animeav1.viewmodel.BannerViewModel

/**
 * HERO de Inicio, fijo arriba (las filas se desplazan por debajo). Tiene dos modos:
 *
 * - **Vista previa** ([showPreview]): con el foco en una tarjeta de una fila, enseña ESA serie —su
 *   backdrop, el título completo, puntuación, estado y sinopsis—. Es el "fondo que sigue al foco" de
 *   Netflix / Apple TV, y resuelve los títulos cortados de las tarjetas sin entrar a la ficha.
 * - **Recomendadas** ([setSlides]): con el foco EN el hero (ARRIBA desde la primera fila), el
 *   carrusel de [BannerViewModel]. IZQUIERDA/DERECHA cambian de diapositiva, CENTRO abre la ficha
 *   ([onOpen]) y avanza solo cada [AUTO_ADVANCE_MS] mientras no haya vista previa, también con el
 *   foco en él; cambiar a mano reinicia la cuenta.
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
        val backdropUrl: String,
        /** Logo de título (ver TitleLogos); null = sin logo, título en texto. */
        val logoUrl: String? = null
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

    /** Texto que debe quedar puesto. Durante el fundido de salida aún no se ha aplicado: si llega
     *  otra llamada a [render] mientras tanto (la ficha de la misma tarjeta), gana la última. */
    private var pendingTitle = ""
    private var pendingMeta = ""
    private var pendingSynopsis = ""
    private var pendingLogo: String? = null

    private val logo: ImageView
    /** El logo de la serie que se enseña ya ha cargado: el título va en pequeño debajo. */
    private var logoShown = false
    private var lastWithControls = true
    private val titleSizePx: Float
    private var swapping = false

    /** La vista previa que se está enseñando, o null si el hero está en modo recomendadas. */
    private var preview: Preview? = null

    val hasSlides: Boolean get() = slides.isNotEmpty()

    private val advance = Runnable {
        // También con el foco en el banner (como Stremio): IZQ/DER reinician la cuenta (show → schedule).
        if (preview == null && isShown && slides.size > 1) show((index + 1) % slides.size)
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
        logo = findViewById(R.id.banner_logo)
        titleSizePx = title.textSize
        val bg = ContextCompat.getColor(context, R.color.bg_dark)
        findViewById<View>(R.id.banner_scrim).background =
            SoftGradient.drawable(bg, SoftGradient.From.LEFT, maxAlpha = SCRIM_ALPHA, reach = SCRIM_REACH, hold = SCRIM_HOLD)
        findViewById<View>(R.id.banner_bottom_fade).background =
            SoftGradient.drawable(bg, SoftGradient.From.BOTTOM, maxAlpha = 1f)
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
            animate = changedSeries, checkSharp = true, logoUrl = p.logoUrl)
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
        // El logo ya lo resolvió BannerViewModel al montar las diapositivas: aquí sale de la caché.
        render(series.title, metaLine(series.score, series.statusName, series.category),
            series.synopsis, series.backdropUrl, animate, checkSharp = false,
            logoUrl = TitleLogos.cached(series.malId)?.ifEmpty { null })
        updateDots()
        // Cambiar a mano también reinicia la cuenta: que no avance justo después de una pulsación.
        schedule()
    }

    /** @param backdropUrl null = dejar la imagen que hay; vacío = quitarla. */
    private fun render(
        titleText: String, metaText: String, synopsisText: String,
        backdropUrl: String?, animate: Boolean, checkSharp: Boolean, logoUrl: String?
    ) {
        pendingLogo = logoUrl
        pendingTitle = titleText
        pendingMeta = metaText
        pendingSynopsis = synopsisText
        when {
            backdropUrl == null -> Unit
            backdropUrl.isBlank() -> backdrop.setImageDrawable(null)
            else -> backdrop.load(backdropUrl) {
                BannerViewModel.bannerRequest(this)
                crossfade(CROSSFADE_MS)
                error(R.drawable.banner_fallback)
                // ⚠️ Un backdrop chico (o la portada estirada) se ve pixelado a lo ancho de la TV:
                // si no es nítido, se queda el degradado de fondo. Mismo criterio que la ficha.
                if (checkSharp) listener(onSuccess = { _, result ->
                    if (!AnimeImages.isSharpBanner(result.drawable.intrinsicWidth)) backdrop.setImageDrawable(null)
                })
            }
        }
        when {
            animate -> swapText()
            // Se está fundiendo: el texto nuevo lo pone el final del fundido (ver pendingTitle).
            swapping -> Unit
            else -> applyText()
        }
    }

    private fun applyText() {
        title.text = pendingTitle
        meta.text = pendingMeta
        synopsis.text = pendingSynopsis
        applyLogo(pendingLogo)
    }

    /**
     * El logo va con el texto (dentro de `info`, así se funde con él al cambiar de serie). Mientras
     * carga se queda el título grande: pasar al modo logo solo cuando HAY logo evita un hueco vacío,
     * y si no carga (no tiene, sin red) no ha cambiado nada.
     */
    private fun applyLogo(url: String?) {
        if (url == null) {
            logo.tag = null
            logo.setImageDrawable(null)
            setLogoMode(false)
            return
        }
        if (logo.tag == url && logoShown) return
        logo.tag = url
        setLogoMode(false)
        logo.load(url) {
            crossfade(true)
            listener(
                onSuccess = { _, _ -> if (logo.tag == url) setLogoMode(true) },
                onError = { _, _ -> if (logo.tag == url) setLogoMode(false) }
            )
        }
    }

    private fun setLogoMode(on: Boolean) {
        logoShown = on
        logo.visibility = if (on) View.VISIBLE else View.GONE
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (on) LOGO_TITLE_SP * resources.displayMetrics.scaledDensity else titleSizePx)
        title.setTextColor(ContextCompat.getColor(context, if (on) R.color.text_secondary else R.color.text_primary))
        title.setTypeface(null, if (on) Typeface.NORMAL else Typeface.BOLD)
        fitLines(lastWithControls)
    }

    /**
     * Cambio de serie: el texto se va desvaneciendo y deslizando un poco a la izquierda, y el nuevo
     * entra desde la derecha. Antes saltaba a transparente de golpe y volvía en 200 ms: era un
     * parpadeo. Si llega otro cambio a mitad, `cancel()` corta este (sus endAction no corren) y se
     * parte de donde esté, sin saltos.
     */
    private fun swapText() {
        val d = resources.displayMetrics.density
        swapping = true
        info.animate().cancel()
        info.animate()
            .alpha(0f).translationX(-TEXT_SHIFT_DP * d)
            .setDuration(TEXT_OUT_MS).setInterpolator(AccelerateInterpolator())
            .withEndAction {
                applyText()
                swapping = false
                info.translationX = TEXT_SHIFT_DP * d
                info.animate()
                    .alpha(1f).translationX(0f)
                    .setDuration(TEXT_IN_MS).setInterpolator(DecelerateInterpolator(2f))
                    .start()
            }
            .start()
    }

    /**
     * Líneas de título y sinopsis según el modo, para que el texto QUEPA en el alto fijo del hero.
     *
     * ⚠️ El carrusel lleva además "Ver ficha" y los puntos: con un título de dos líneas ("Steel Ball
     * Run: JoJo no Kimyou na Bouken") y tres de sinopsis, el bloque medía más que el hero y se
     * cortaba por abajo. Ahí el título va a UNA línea (la ficha, a un CENTRO, lo tiene entero). La
     * vista previa no lleva controles y se queda con dos: es justo la que existe para leer el título
     * completo. Sinopsis a tres en los dos (el hero creció a `home_hero_height` 360dp). El bloque va
     * pegado ABAJO (`gravity="bottom"`), así que lo que varía entre modos es dónde empieza, no dónde
     * acaba.
     */
    private fun fitLines(withControls: Boolean) {
        lastWithControls = withControls
        // Con logo, el título es una línea pequeña bajo él. En el carrusel, además, la sinopsis baja a
        // UNA línea y los controles se acercan: el logo (56dp) más el título pequeño ocupan ~37dp más
        // que el título de una línea, y "Ver ficha" se salía del hero (medido; ver home_hero_logo_height).
        // "Ver ficha" lleva a la sinopsis entera. La vista previa conserva sus tres líneas: cabe.
        val titleLines = if (logoShown || withControls) 1 else 2
        val synopsisLines = if (logoShown && withControls) 1 else 3
        val controlsTop = ((if (logoShown) CONTROLS_TOP_LOGO_DP else CONTROLS_TOP_DP) * resources.displayMetrics.density).toInt()
        (controls.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            if (lp.topMargin != controlsTop) controls.layoutParams = lp.apply { topMargin = controlsTop }
        }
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

    /** El punto activo se estira y el anterior se encoge, animados (antes cambiaban de golpe). */
    private fun updateDots() {
        val d = resources.displayMetrics.density
        for (i in 0 until dots.childCount) {
            val dot = dots.getChildAt(i)
            val active = i == index
            val target = ((if (active) DOT_ACTIVE_DP else DOT_DP) * d).toInt()
            dot.animate().alpha(if (active) 1f else 0.4f).setDuration(DOT_MS).start()
            (dot.getTag(R.id.banner_dots) as? ValueAnimator)?.cancel()
            val from = dot.layoutParams.width
            if (from == target) continue
            dot.setTag(R.id.banner_dots, ValueAnimator.ofInt(from, target).apply {
                duration = DOT_MS
                interpolator = DecelerateInterpolator()
                addUpdateListener { a ->
                    dot.layoutParams = dot.layoutParams.apply { width = a.animatedValue as Int }
                }
                start()
            })
        }
    }

    companion object {
        private const val AUTO_ADVANCE_MS = 8_000L
        private const val INFO_FRACTION = 0.6f
        private const val CONTROLS_TOP_DP = 14
        private const val CONTROLS_TOP_LOGO_DP = 10
        /** Tamaño del título del sitio cuando va bajo el logo. */
        private const val LOGO_TITLE_SP = 16f
        private const val DOT_DP = 6
        private const val DOT_ACTIVE_DP = 20
        private const val DOT_GAP_DP = 6
        private const val DOT_MS = 320L

        /** Fundido del backdrop entre diapositivas (Coil; su valor por defecto, 100 ms, es un corte). */
        private const val CROSSFADE_MS = 650
        private const val TEXT_OUT_MS = 160L
        private const val TEXT_IN_MS = 420L
        private const val TEXT_SHIFT_DP = 14f

        /** Degradado de la izquierda: más suave que el `banner_scrim` de la ficha, pero con una meseta
         *  opaca bajo el texto (empieza en ~12 % del ancho y llega al 60 %): sobre un backdrop claro
         *  la sinopsis gris dejaba de leerse. */
        private const val SCRIM_ALPHA = 0.92f
        private const val SCRIM_HOLD = 0.2f
        private const val SCRIM_REACH = 0.95f

        /** "★ 8.7 · En emisión · TV Anime", saltándose lo que falte. Lo usan los dos modos. */
        fun metaLine(score: Double, status: String, category: String): String = buildList {
            if (score > 0) add("★ %.1f".format(score))
            if (status.isNotBlank()) add(status)
            if (category.isNotBlank()) add(category)
        }.joinToString("  ·  ")
    }
}
