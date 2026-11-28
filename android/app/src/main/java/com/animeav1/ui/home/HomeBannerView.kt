package com.animeav1.ui.home

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil.load
import com.animeav1.R
import com.animeav1.data.model.Series
import com.animeav1.viewmodel.BannerViewModel

/**
 * Banner de recomendadas de Inicio: una diapositiva cada vez, con su backdrop, título, puntuación,
 * estado, tipo y dos líneas de sinopsis.
 *
 * Es UNA sola parada de foco. Con el foco puesto, IZQUIERDA/DERECHA cambian de diapositiva y CENTRO
 * abre la ficha ([onOpen]); sin él, avanza solo cada [AUTO_ADVANCE_MS].
 *
 * ⚠️ **DERECHA se consume también en la última diapositiva**: si no, `FocusFinder` buscaría a un
 * lado del banner, que ocupa todo el ancho, y se llevaría el foco a una tarjeta de la fila de abajo.
 * IZQUIERDA en la primera NO se consume: la recoge `MainActivity` y lleva a la barra lateral.
 *
 * ⚠️ **No avanza mientras tiene el foco**: quien está leyendo una sinopsis no quiere que se la
 * cambien. Al salir el foco, la cuenta vuelve a empezar desde cero. Tampoco avanza con la ventana
 * oculta (el reproductor encima) ni con la pestaña escondida.
 */
class HomeBannerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var onOpen: ((Series) -> Unit)? = null

    private val backdrop: ImageView
    private val info: View
    private val title: TextView
    private val meta: TextView
    private val synopsis: TextView
    private val dots: LinearLayout

    private var slides: List<Series> = emptyList()
    private var index = 0

    val hasSlides: Boolean get() = slides.isNotEmpty()

    private val advance = Runnable {
        if (!hasFocus() && isShown && slides.size > 1) show((index + 1) % slides.size)
        schedule()
    }

    init {
        LayoutInflater.from(context).inflate(R.layout.view_home_banner, this, true)
        backdrop = findViewById(R.id.banner_backdrop)
        info = findViewById(R.id.banner_info)
        title = findViewById(R.id.banner_title)
        meta = findViewById(R.id.banner_meta)
        synopsis = findViewById(R.id.banner_synopsis)
        dots = findViewById(R.id.banner_dots)
        setBackgroundResource(R.drawable.banner_bg)
        foreground = context.getDrawable(R.drawable.banner_focus_ring)
        // Las esquinas redondeadas del fondo recortan también el backdrop. En código porque el
        // atributo XML `clipToOutline` es de API 31.
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        isFocusable = true
        isClickable = true
        setOnClickListener { slides.getOrNull(index)?.let { onOpen?.invoke(it) } }
    }

    /**
     * Nuevas diapositivas. Si la que se estaba viendo sigue en la lista, se queda en ella: la lista
     * cambia también cuando el perfil añade una serie a sus listas, y saltar al principio en ese
     * momento parecería que el banner se ha reiniciado.
     */
    fun setSlides(list: List<Series>) {
        if (list == slides) return
        val current = slides.getOrNull(index)?.slug
        slides = list
        index = list.indexOfFirst { it.slug == current }.coerceAtLeast(0)
        buildDots()
        if (list.isNotEmpty()) show(index, animate = false)
        schedule()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            // En la PRIMERA diapositiva IZQUIERDA no se consume: así llega a MainActivity y lleva a
            // la barra lateral, como desde el borde de cualquier fila.
            KeyEvent.KEYCODE_DPAD_LEFT -> if (index > 0) { show(index - 1); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (index < slides.size - 1) show(index + 1); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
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
        backdrop.load(series.backdropUrl) {
            BannerViewModel.bannerRequest(this)
            crossfade(true)
            error(R.drawable.banner_fallback)
        }
        title.text = series.title
        meta.text = metaOf(series)
        synopsis.text = series.synopsis
        contentDescription = series.title
        updateDots()
        if (animate) {
            info.alpha = 0f
            info.animate().alpha(1f).setDuration(250).start()
        }
        // Cambiar a mano también reinicia la cuenta: que no avance justo después de una pulsación.
        schedule()
    }

    private fun metaOf(series: Series): String = buildList {
        if (series.score > 0) add("★ %.1f".format(series.score))
        add(series.statusName)
        if (series.category.isNotBlank()) add(series.category)
    }.joinToString("  ·  ")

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

    private companion object {
        const val AUTO_ADVANCE_MS = 8_000L
        const val INFO_FRACTION = 0.55f
        const val DOT_DP = 6
        const val DOT_ACTIVE_DP = 20
        const val DOT_GAP_DP = 6
    }
}
