package com.animeav1.ui

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.Drawable
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.animeav1.R
import com.animeav1.data.ProfileManager
import com.animeav1.ui.browse.SearchActivity
import com.animeav1.ui.profile.ProfileAvatars
import com.animeav1.ui.profile.ProfileSettingsActivity
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * La barra lateral (`view_nav_rail` + `nav_scrim`), compartida por [MainActivity] y por las pantallas
 * que son Activities aparte —la ficha, la búsqueda y los ajustes—, que antes la perdían y se sentían
 * otra app. Aquí vive lo que es de la BARRA: montar sus elementos, abrirse y plegarse según el foco y
 * pintar el perfil activo. Lo que es de la pantalla (qué hace cada sección, BACK, cuándo puede
 * abrirse) lo decide quien la usa.
 *
 * ⚠️ La ficha sigue siendo `SeriesActivity` y no un fragment en `fragment_container` (ver
 * docs/navigation.md): por eso la barra va a las Activities, y no las Activities a la barra.
 *
 * @param contentId el contenido de la pantalla: se excluye de la transición de abrir/plegar (re-maquetarlo
 *   en cada pulsación sería caro y haría saltar las tarjetas).
 * @param canOpen si la barra puede abrirse ahora (en Inicio, solo tras la primera pulsación).
 * @param entryItem por dónde se ENTRA en la barra desde el contenido, o null = donde lo deje la
 *   geometría (MainActivity, que ya lo decide ella: la sección activa). Sin esto, en la ficha
 *   IZQUIERDA caía en el elemento que estuviera a la misma altura —Ajustes, bajando por los
 *   episodios—, y cada vez en uno distinto.
 */
class NavRail(
    private val activity: Activity,
    lifecycleOwner: LifecycleOwner,
    private val contentId: Int,
    private val canOpen: () -> Boolean = { true },
    private val entryItem: (NavRail) -> View? = { null },
    onSection: (Int) -> Unit,
    onSearch: () -> Unit = { activity.startActivity(Intent(activity, SearchActivity::class.java)) },
    onSettings: () -> Unit = { activity.startActivity(Intent(activity, ProfileSettingsActivity::class.java)) }
) {
    val rail: ViewGroup = activity.findViewById(R.id.nav_rail)
    private val scrim: View = activity.findViewById(R.id.nav_scrim)

    /** Inicio, Catálogo, Horario y Mi Lista, en el orden de las pestañas de MainActivity. */
    val sections: List<View>
    val search: View
    val settings: View

    private val closedBg: Drawable
    private val openBg: Drawable
    private var open = false

    private val focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { oldFocus, newFocus ->
        val inside = newFocus != null && contains(newFocus)
        setOpen(canOpen() && inside)
        // Entrando desde fuera: al elemento de entrada. En un post: mover el foco dentro del propio
        // aviso de cambio de foco reentra en el listener.
        // ⚠️ Solo si puede abrirse: el foco que el SISTEMA deja en la barra mientras la pantalla carga
        // (ver canOpen) no es "entrar en la barra".
        if (inside && canOpen() && (oldFocus == null || !contains(oldFocus))) {
            entryItem(this)?.takeIf { it !== newFocus }?.let { entry -> rail.post { entry.requestFocus() } }
        }
    }

    init {
        // Plegada, la barra es transparente con un degradado suave desde el borde (como Stremio):
        // deja ver lo que pase por debajo (el hero de Inicio, el backdrop de la ficha) y los iconos
        // se siguen leyendo. Abierta, va opaca y solo se difumina su borde: si no, los nombres se
        // leían ENCIMA del texto de debajo.
        val railColor = ContextCompat.getColor(activity, R.color.nav_rail_bg)
        closedBg = SoftGradient.drawable(railColor, SoftGradient.From.LEFT, maxAlpha = RAIL_ALPHA)
        openBg = SoftGradient.drawable(railColor, SoftGradient.From.LEFT, maxAlpha = 0.97f, hold = 0.8f)
        rail.background = closedBg

        sections = listOf(
            item(R.id.nav_home,     R.drawable.ic_home,     R.string.tab_home)     { onSection(0) },
            item(R.id.nav_catalog,  R.drawable.ic_catalog,  R.string.tab_catalog)  { onSection(1) },
            item(R.id.nav_schedule, R.drawable.ic_schedule, R.string.tab_schedule) { onSection(2) },
            item(R.id.nav_mylist,   R.drawable.ic_list,     R.string.tab_mylist)   { onSection(3) }
        )
        search = item(R.id.nav_search, R.drawable.ic_search, R.string.search, onSearch)
        settings = item(R.id.nav_settings, R.drawable.ic_settings, R.string.settings, onSettings)

        // El avatar del perfil activo abre los ajustes, como el engranaje.
        val profile = activity.findViewById<View>(R.id.nav_profile)
        val avatar = profile.findViewById<TextView>(R.id.nav_avatar)
        val profileName = profile.findViewById<TextView>(R.id.nav_label)
        profile.setOnClickListener { onSettings() }
        profile.contentDescription = activity.getString(R.string.settings)
        // ⚠️ ARRIBA/ABAJO encadenados a mano, elemento a elemento, y los extremos apuntando a sí
        // mismos. Por geometría, con la barra ABIERTA (232dp) las tarjetas del contenido quedan
        // dentro de su "columna", y el hueco entre Buscar e Inicio las hacía más cercanas: ABAJO
        // desde Buscar caía en los resultados de la búsqueda (comprobado en el emulador). Y sin los
        // extremos, ARRIBA desde el perfil o ABAJO desde Ajustes se iban al contenido.
        val chain = listOf(profile, search) + sections + settings
        chain.forEachIndexed { i, v ->
            v.nextFocusUpId = chain.getOrElse(i - 1) { v }.id
            v.nextFocusDownId = chain.getOrElse(i + 1) { v }.id
        }

        // ⚠️ Nombre y color se COMBINAN: leer el color aparte dejaba el avatar con el color anterior
        // al editar el perfil activo (y sin repintar nada si solo cambiaba el color, porque el
        // StateFlow del nombre conflata el valor igual).
        lifecycleOwner.lifecycleScope.launch {
            ProfileManager.activeName
                .combine(ProfileManager.activeColorIndex) { name, color -> name to color }
                .collect { (name, color) ->
                    ProfileAvatars.paint(avatar, name, color)
                    profileName.text = name
                }
        }

        // Se abre mientras el foco está dentro y se pliega al salir, mire quien mire.
        rail.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
    }

    fun contains(view: View): Boolean {
        var v: View? = view
        while (v != null) {
            if (v === rail) return true
            v = v.parent as? View
        }
        return false
    }

    /** Marca la sección [index] (0..3) como la actual; null = ninguna (la ficha no es una sección). */
    fun markSection(index: Int?) {
        sections.forEachIndexed { i, item -> item.isSelected = i == index }
    }

    /** Para llamar en `onDestroy`: el listener es de la ventana y sobreviviría a la Activity. */
    fun release() {
        rail.viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
    }

    /**
     * Abre o pliega la barra. Abierta, se ensancha POR ENCIMA del contenido (no lo empuja), enseña
     * los nombres y oscurece el contenido con `nav_scrim`.
     */
    private fun setOpen(value: Boolean) {
        if (value == open) return
        open = value
        TransitionManager.beginDelayedTransition(
            rail.parent as ViewGroup,
            AutoTransition().setDuration(160).excludeTarget(contentId, true)
        )
        val width = activity.resources.getDimensionPixelSize(
            if (value) R.dimen.nav_rail_width_open else R.dimen.nav_rail_width)
        rail.layoutParams = rail.layoutParams.apply { this.width = width }
        rail.background = if (value) openBg else closedBg
        for (i in 0 until rail.childCount) {
            rail.getChildAt(i).findViewById<View>(R.id.nav_label)?.visibility = if (value) View.VISIBLE else View.GONE
        }
        scrim.visibility = View.VISIBLE
        scrim.animate().alpha(if (value) 1f else 0f).setDuration(160)
            .withEndAction { if (!open) scrim.visibility = View.GONE }.start()
    }

    /** Pone icono, nombre y acción a un elemento de la barra (incluido con `view_nav_item`). */
    private fun item(id: Int, icon: Int, label: Int, onClick: () -> Unit): View {
        val item = activity.findViewById<View>(id)
        item.findViewById<ImageView>(R.id.nav_icon).setImageResource(icon)
        item.findViewById<TextView>(R.id.nav_label).setText(label)
        item.contentDescription = activity.getString(label)
        item.setOnClickListener { onClick() }
        return item
    }

    companion object {
        /** Opacidad de la barra plegada en su borde izquierdo; se desvanece hacia la derecha. */
        private const val RAIL_ALPHA = 0.75f

        /** Extra del intent de [MainActivity]: la sección a la que volver desde otra pantalla. */
        const val EXTRA_SECTION = "nav_section"

        /**
         * Desde una pantalla aparte, ir a la sección [index] de MainActivity. `CLEAR_TOP|SINGLE_TOP`
         * reutiliza la MainActivity que ya hay debajo (con sus pestañas, filtros y scroll) y cierra lo
         * que tenga encima, en vez de apilar otra.
         */
        fun openMainSection(activity: Activity, index: Int) {
            activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                putExtra(EXTRA_SECTION, index)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }
    }
}
