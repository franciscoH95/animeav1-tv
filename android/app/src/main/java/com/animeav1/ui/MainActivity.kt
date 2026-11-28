package com.animeav1.ui

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.graphics.drawable.Drawable
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import com.animeav1.R
import com.animeav1.data.LocalRepository
import com.animeav1.data.ProfileManager
import com.animeav1.data.UpdateChecker
import com.animeav1.data.local.AppDatabase
import com.animeav1.data.model.CatalogFilter
import com.animeav1.ui.browse.BrowseFragment
import com.animeav1.ui.browse.SearchActivity
import com.animeav1.ui.home.HomeFragment
import com.animeav1.ui.mylist.MyListFragment
import com.animeav1.ui.profile.ProfileAvatars
import com.animeav1.ui.profile.ProfileSettingsActivity
import com.animeav1.ui.profile.ProfilesActivity
import com.animeav1.ui.schedule.ScheduleFragment
import com.animeav1.ui.update.UpdateActivity
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {

    /**
     * Barra lateral (ver activity_main). Las cuatro SECCIONES van en este orden, el mismo que
     * `tabTags`/`lastFocus[]`/`newFragment`: su índice es el de la sección.
     */
    private lateinit var navSections: List<View>
    private lateinit var navRail: ViewGroup
    private lateinit var navScrim: View
    private lateinit var railClosedBg: Drawable
    private lateinit var railOpenBg: Drawable
    private var navOpen = false
    private var activeTab = 0

    private val tabTags = arrayOf("home", "catalog", "schedule", "mylist")

    /** Focus memory per tab. For RecyclerView items the adapter position is what's stable —
     *  the View itself can be re-bound to a different item while the tab is hidden. */
    private data class FocusMemory(val view: View, val recycler: RecyclerView?, val position: Int)

    // Last focused view inside each section, so returning to a tab restores where you were.
    private val lastFocus = arrayOfNulls<FocusMemory>(4)
    private var focusListener: ViewTreeObserver.OnGlobalFocusChangeListener? = null
    private var navFocusListener: ViewTreeObserver.OnGlobalFocusChangeListener? = null

    /** El círculo con la inicial del perfil activo, en la barra lateral. Lo tiñe `ProfileAvatars`. */
    private lateinit var navAvatar: TextView
    private lateinit var navProfileName: TextView

    /** "¿Cerrar la app?" — BACK en esta pantalla cierra, así que se pregunta antes. */
    private lateinit var exitConfirm: ExitConfirm

    /** Perfil con el que está pintado el contenido de las pestañas; ver [onProfileSwitched]. */
    private var shownProfileId = ProfileManager.activeId.value

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        navRail  = findViewById(R.id.nav_rail)
        navScrim = findViewById(R.id.nav_scrim)
        // Plegada, la barra es transparente con un degradado suave desde el borde (como Stremio):
        // deja ver el hero de Inicio, que se extiende por debajo, y los iconos se siguen leyendo.
        // Abierta, va opaca y solo se difumina su borde: si no, los nombres se leían ENCIMA del
        // texto del hero.
        val railColor = ContextCompat.getColor(this, R.color.nav_rail_bg)
        railClosedBg = SoftGradient.drawable(railColor, SoftGradient.From.LEFT, maxAlpha = RAIL_ALPHA)
        railOpenBg = SoftGradient.drawable(railColor, SoftGradient.From.LEFT, maxAlpha = 0.97f, hold = 0.8f)
        navRail.background = railClosedBg
        navSections = listOf(
            setUpNavItem(R.id.nav_home,     R.drawable.ic_home,     R.string.tab_home)     { openSection(0) },
            setUpNavItem(R.id.nav_catalog,  R.drawable.ic_catalog,  R.string.tab_catalog)  { openSection(1) },
            setUpNavItem(R.id.nav_schedule, R.drawable.ic_schedule, R.string.tab_schedule) { openSection(2) },
            setUpNavItem(R.id.nav_mylist,   R.drawable.ic_list,     R.string.tab_mylist)   { openSection(3) }
        )
        // Buscar desde cualquier sección, no solo desde el Catálogo.
        setUpNavItem(R.id.nav_search, R.drawable.ic_search, R.string.search) {
            startActivity(Intent(this, SearchActivity::class.java))
        }
        // Ajustes del perfil (perfiles, copia, actualizaciones). Lo abren el engranaje y el avatar.
        setUpNavItem(R.id.nav_settings, R.drawable.ic_settings, R.string.settings) {
            startActivity(Intent(this, ProfileSettingsActivity::class.java))
        }
        val navProfile = findViewById<View>(R.id.nav_profile)
        navAvatar      = navProfile.findViewById(R.id.nav_avatar)
        navProfileName = navProfile.findViewById(R.id.nav_label)
        navProfile.setOnClickListener {
            startActivity(Intent(this, ProfileSettingsActivity::class.java))
        }
        navProfile.contentDescription = getString(R.string.settings)
        // ⚠️ Los extremos de la barra apuntan a sí mismos: sin eso, ARRIBA desde el perfil o ABAJO
        // desde Ajustes no encontraban nada en la columna y `FocusFinder` se llevaba el foco al
        // contenido por geometría.
        navProfile.nextFocusUpId = R.id.nav_profile
        findViewById<View>(R.id.nav_settings).nextFocusDownId = R.id.nav_settings

        // La barra se abre mientras el foco está dentro y se pliega al salir, mire quien mire.
        // ⚠️ Solo tras la primera pulsación: al arrancar, antes de que Inicio tenga nada enfocable,
        // el sistema da el foco al primer elemento de la barra, y abrirla ahí sería un parpadeo de
        // la barra abierta que nadie ha pedido.
        navFocusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
            setNavOpen(keyTicks > 0 && newFocus != null && isDescendantOf(newFocus, navRail))
        }
        navRail.viewTreeObserver.addOnGlobalFocusChangeListener(navFocusListener)

        // El avatar se pinta con el perfil activo: es lo que dice "estás en Ana", sin gastar una
        // pestaña ni depender de entrar en Mi Lista.
        // ⚠️ Nombre y color se COMBINAN: leer el color aparte dejaba el avatar con el color anterior
        // al editar el perfil activo (y sin repintar nada si solo cambiaba el color, porque el
        // StateFlow del nombre conflata el valor igual).
        lifecycleScope.launch {
            ProfileManager.activeName
                .combine(ProfileManager.activeColorIndex) { name, color -> name to color }
                .collect { (name, color) ->
                    ProfileAvatars.paint(navAvatar, name, color)
                    navProfileName.text = name
                }
        }

        // Cambiar de perfil devuelve a Inicio: las otras pestañas siguen enseñando el contenido de
        // la persona anterior hasta que Room reemite, y Mi Lista es literalmente "la lista de otro".
        // ⚠️ Va con `repeatOnLifecycle(STARTED)` y no con un `collect` pelado: el cambio ocurre
        // mientras esta Activity está PARADA (el usuario está en la pantalla de perfiles), y hacer
        // ahí el `commit()` de la transacción de fragments revienta con IllegalStateException por
        // llegar después de `onSaveInstanceState`. Con esto se aplica al volver, que es cuando se ve.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ProfileManager.activeId.collect { id ->
                    if (id == shownProfileId) return@collect
                    shownProfileId = id
                    onProfileSwitched()
                }
            }
        }

        // Continuously remember the last focused view within the visible section.
        val container = findViewById<View>(R.id.fragment_container)
        focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
            if (newFocus != null && isDescendantOf(newFocus, container)) {
                val item = recyclerItemOf(newFocus, container)
                val rv = item?.parent as? RecyclerView
                lastFocus[activeTab] = FocusMemory(
                    newFocus, rv, if (item != null && rv != null) rv.getChildAdapterPosition(item) else -1
                )
            }
        }
        container.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)

        // Actualizaciones OTA. ⚠️ En RESUMED y no en onCreate: al arrancar, el selector de perfiles
        // está ENCIMA de esta Activity, y lanzar ahí el aviso lo apilaría sobre él (o peor, lo
        // taparía antes de que el usuario haya elegido con quién entra). Resumido = el usuario está
        // de verdad en la app. El intervalo de un día lo pone `UpdateChecker`, así que volver del
        // reproductor no vuelve a preguntar.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                UpdateChecker.pending(this@MainActivity)?.let { info ->
                    startActivity(UpdateActivity.intent(this@MainActivity, info))
                }
            }
        }

        exitConfirm = ExitConfirm(
            overlay = findViewById(R.id.exit_overlay),
            content = findViewById(R.id.main_content),
            onExit  = { finish() }
        )

        activeTab = savedInstanceState?.getInt("activeTab", 0) ?: 0
        selectTab(activeTab)
        // ⚠️ El foco por defecto de la ventana, en la BARRA (plegada: aún no hay pulsaciones). La
        // barra va después del contenido en el layout —para pintarse encima al abrirse—, así que sin
        // esto el sistema daba el foco a lo primero enfocable de Inicio que hubiera cargado (una fila
        // de descubrimiento), e Inicio, al ver el foco ya dentro, entendía que el usuario estaba
        // navegando y no lo llevaba a *Continuar viendo*.
        navSections[activeTab].requestFocus()

        // El selector es la puerta de entrada de la app: se pregunta SIEMPRE al abrirla, también
        // cuando hay un solo perfil.
        //
        // Se lanza aquí, de forma síncrona, y NO dentro de resolveProfile(): esa función tiene que
        // esperar a Room, y con el selector saliendo en cada arranque ese hueco se veía como un
        // parpadeo de Inicio detrás antes de que apareciera. ProfilesActivity se encarga ella misma
        // de que exista al menos un perfil.
        //
        // ⚠️ `savedInstanceState == null` = arranque de verdad. Con estado guardado venimos de una
        // rotación o de que el sistema mató el proceso y restauró la sesión donde estaba; preguntar
        // ahí no es "entrar en la app", es interrumpir. Volver del reproductor o de la ficha tampoco
        // pasa por aquí: MainActivity no se recrea, solo se reanuda.
        if (savedInstanceState == null) {
            startActivity(Intent(this, ProfilesActivity::class.java).apply {
                putExtra(ProfilesActivity.EXTRA_PICKER, true)
            })
        }
        resolveProfile()
    }

    /**
     * Asegura que el perfil activo apunta a uno que existe de verdad y refresca su nombre.
     *
     * Corre siempre, incluso cuando el selector va a preguntar por encima: `ProfileManager` guarda
     * el id en preferencias pero el **nombre** solo lo sabe tras un `setActive`, y sin esto el botón
     * de perfil de Mi Lista aparecía vacío tras una recreación de la Activity.
     */
    private fun resolveProfile() {
        lifecycleScope.launch {
            val local = LocalRepository(AppDatabase.get(applicationContext))
            // Repara el caso de una instalación limpia (nadie creó el perfil por defecto) o un id
            // guardado que apunta a un perfil ya borrado.
            ProfileManager.setActive(local.ensureActiveProfile())
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("activeTab", activeTab)
    }

    override fun onDestroy() {
        focusListener?.let {
            findViewById<View>(R.id.fragment_container)?.viewTreeObserver?.removeOnGlobalFocusChangeListener(it)
        }
        navFocusListener?.let { navRail.viewTreeObserver.removeOnGlobalFocusChangeListener(it) }
        super.onDestroy()
    }

    /**
     * Pulsaciones de tecla atendidas. Solo sirve para una cosa: que la colocación del foco inicial de
     * una sección (ver `HomeFragment.watchForFocusTarget`) sepa que el usuario **ya ha empezado a
     * navegar** y deje de tener derecho a mover el foco. Sin esto, una fila que termina de cargar le
     * arrancaba el foco de la pestaña a la que el usuario acababa de llegar.
     */
    var keyTicks = 0
        private set

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) keyTicks++
        val container = findViewById<View>(R.id.fragment_container)
        if (event.action != KeyEvent.ACTION_DOWN || container == null) return super.dispatchKeyEvent(event)
        val focused = currentFocus
        val inContent = focused != null && isDescendantOf(focused, container)
        val inNav = focused != null && isDescendantOf(focused, navRail)
        when (event.keyCode) {
            // BACK **sube un nivel**: rejilla → menú de la sección → barra lateral, y solo pregunta
            // si cerrar cuando ya no queda nivel. Salta de golpe, sin recorrer el scroll: el scroll
            // se queda donde estaba y `lastFocus[]` devuelve al usuario a la misma tarjeta.
            KeyEvent.KEYCODE_BACK -> {
                if (exitConfirm.isVisible) return exitConfirm.onBack()
                if (inContent) {
                    // ⚠️ Estando ya EN el menú, el siguiente nivel es la barra: la condición es
                    // "no estar dentro de section_menu", no "estar dentro de un RecyclerView" (el
                    // menú del Catálogo es una fila de chips, o sea un RecyclerView).
                    val menu = sectionMenu(container)
                    val inMenu = hasAncestorId(focused!!, R.id.section_menu)
                    if (!inMenu && menu != null && menu.requestFocus()) return true
                    activeNavItem().requestFocus()
                    return true
                }
                // Ya en la barra (o sin foco): el siguiente nivel es salir.
                return exitConfirm.onBack()
            }
            // DERECHA desde la barra entra en la sección. Si el elemento es OTRA sección, primero
            // la abre: llegar a "Catálogo" y pulsar DERECHA no puede meterte en Inicio.
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (inNav) {
                val section = navSections.indexOf(focused)
                if (section >= 0 && section != activeTab) selectTab(section)
                enterContent(container)
                return true
            }
            // IZQUIERDA en el borde izquierdo del contenido va a la barra, a la sección activa.
            // Primero se deja actuar a las vistas (el banner de Inicio cambia de diapositiva con
            // IZQUIERDA): solo lo que nadie consume y no tiene a dónde ir dentro sale a la barra.
            // ⚠️ "No tiene a dónde ir" incluye que la búsqueda de foco devuelva la MISMA vista:
            // es lo que hace `RowLayoutManager` en el extremo de una fila de Inicio para que el foco
            // no salte a otra fila.
            KeyEvent.KEYCODE_DPAD_LEFT -> if (inContent) {
                if (super.dispatchKeyEvent(event)) return true
                val next = focused!!.focusSearch(View.FOCUS_LEFT)
                if (next == null || next === focused || !isDescendantOf(next, container)) {
                    activeNavItem().requestFocus()
                    return true
                }
                return false
            }
            // ARRIBA/ABAJO no salen del contenido hacia la barra por geometría: la barra es una
            // columna a la izquierda y `FocusFinder` la elegía a veces desde la fila de arriba.
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (inContent) {
                if (super.dispatchKeyEvent(event)) return true
                val dir = if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) View.FOCUS_UP else View.FOCUS_DOWN
                val next = focused!!.focusSearch(dir)
                if (next != null && !isDescendantOf(next, container)) return true
                return false
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Entra en la sección activa: donde el usuario la dejó (memoria de foco) o, si no ha entrado
     * todavía, en su primer elemento. Si no hay nada enfocable (Inicio vacío, sección cargando) el
     * foco se queda en la barra en vez de caer en un contenedor invisible.
     */
    private fun enterContent(container: View) {
        // El fragment recién mostrado aún no se ha maquetado: se reintenta tras el layout.
        if (restoreRememberedFocus()) return
        if (entryPoint(container)?.requestFocus() == true) return
        container.post { if (!restoreRememberedFocus()) entryPoint(container)?.requestFocus() }
    }

    /**
     * Dónde se entra en una sección que aún no tiene foco recordado: la opción ACTIVA de su menú
     * (el día seleccionado del Horario, la sub-lista de Mi Lista) y, si no hay menú, el primer
     * elemento. Entrar por la primera opción del menú dejaba al usuario en LUNES con el día de hoy
     * seleccionado tres botones más allá.
     */
    private fun entryPoint(container: View): View? {
        val focusables = ArrayList<View>()
        container.addFocusables(focusables, View.FOCUS_DOWN)
        return focusables.firstOrNull { it.isSelected && canHostFocus(it) && hasAncestorId(it, R.id.section_menu) }
            ?: firstFocusable(container)
    }

    /**
     * Abre o pliega la barra lateral. Abierta, se ensancha POR ENCIMA del contenido (no lo empuja:
     * re-maquetar la rejilla en cada pulsación sería caro y haría saltar las tarjetas), enseña los
     * nombres y oscurece el contenido con `nav_scrim`.
     */
    private fun setNavOpen(open: Boolean) {
        if (open == navOpen) return
        navOpen = open
        TransitionManager.beginDelayedTransition(
            navRail.parent as ViewGroup,
            AutoTransition().setDuration(160).excludeTarget(R.id.fragment_container, true)
        )
        val railWidth = resources.getDimensionPixelSize(if (open) R.dimen.nav_rail_width_open else R.dimen.nav_rail_width)
        navRail.layoutParams = navRail.layoutParams.apply { width = railWidth }
        navRail.background = if (open) railOpenBg else railClosedBg
        for (i in 0 until navRail.childCount) {
            navRail.getChildAt(i).findViewById<View>(R.id.nav_label)?.visibility = if (open) View.VISIBLE else View.GONE
        }
        navScrim.visibility = View.VISIBLE
        navScrim.animate().alpha(if (open) 1f else 0f).setDuration(160)
            .withEndAction { if (!navOpen) navScrim.visibility = View.GONE }.start()
    }

    /** Pone icono, nombre y acción a un elemento de la barra (incluido con `view_nav_item`). */
    private fun setUpNavItem(id: Int, icon: Int, label: Int, onClick: () -> Unit): View {
        val item = findViewById<View>(id)
        item.findViewById<ImageView>(R.id.nav_icon).setImageResource(icon)
        item.findViewById<TextView>(R.id.nav_label).setText(label)
        item.contentDescription = getString(label)
        item.setOnClickListener { onClick() }
        return item
    }

    /** CENTRO sobre una sección: la abre y entra en ella, como DERECHA. */
    private fun openSection(index: Int) {
        selectTab(index)
        enterContent(findViewById(R.id.fragment_container))
    }

    /**
     * "Ver todo" de una fila de Inicio: el Catálogo con el filtro de esa fila. El foco va al primer
     * chip de filtros —la rejilla está vacía hasta que llega la página— y el foco recordado del
     * Catálogo se tira: apuntaría a una tarjeta del listado ANTERIOR.
     */
    fun openCatalogWith(filter: CatalogFilter) {
        lastFocus[1] = null
        selectTab(1)
        (supportFragmentManager.findFragmentByTag(tabTags[1]) as? BrowseFragment)?.showFiltered(filter)
        enterContent(findViewById(R.id.fragment_container))
    }

    /** Salto a Catálogo desde fuera (el estado vacío de Inicio). Pasa por `selectTab` para que la
     *  pestaña quede marcada y el foco recordado siga funcionando. */
    fun openCatalogTab() {
        selectTab(1)
        navSections[1].requestFocus()
    }

    /** Walks up from a focused view to the direct child of the RecyclerView containing it. */
    private fun recyclerItemOf(view: View, root: View): View? {
        var v: View? = view
        while (v != null && v !== root) {
            val parent = v.parent as? View ?: return null
            if (parent is RecyclerView) return v
            v = parent
        }
        return null
    }

    /** Restores the remembered focus, preferring the adapter position over the raw View (the
     *  View may have been re-bound to another item while the tab was hidden). */
    private fun restoreRememberedFocus(): Boolean {
        val mem = lastFocus[activeTab] ?: return false
        val rv = mem.recycler
        if (rv != null && rv.isAttachedToWindow && rv.isShown && mem.position >= 0) {
            val held = rv.findViewHolderForAdapterPosition(mem.position)
            if (held?.itemView?.requestFocus() == true) return true
        }
        return mem.view.isAttachedToWindow && mem.view.isShown && mem.view.requestFocus()
    }

    /** First focusable view (in traversal order) inside the section — i.e. its first menu item.
     *  Bare scroll containers don't count: focusing them shows no visible focus state. */
    /**
     * El "menú" de la sección: la fila de controles de su cabecera (los filtros del Catálogo, los
     * días del Horario, las sub-listas de Mi Lista), marcada en cada layout con `@id/section_menu`.
     * Inicio no la tiene, así que ahí BACK va derecho a las pestañas.
     *
     * ⚠️ Marcado explícito y no heurística. Antes el menú era "el primer focusable que no vive dentro
     * de un RecyclerView", que funcionaba solo porque el Catálogo tenía una barra de búsqueda (un
     * EditText): al quitarla, su primer focusable pasó a ser un chip de filtro —que sí vive dentro de
     * un RecyclerView— y BACK se saltaba el nivel del menú de golpe hasta las pestañas.
     *
     * ⚠️ Se parte de los focusables y NO de `container.findViewById(R.id.section_menu)`: los fragments
     * de los tabs se ocultan con `hide()`, no se destruyen, así que un findViewById encontraría el
     * menú de otra sección. `addFocusables` solo recorre lo VISIBLE.
     */
    private fun sectionMenu(container: View): View? {
        val focusables = ArrayList<View>()
        container.addFocusables(focusables, View.FOCUS_DOWN)
        // ⚠️ Mismo filtro que `firstFocusable`: un `HorizontalScrollView` es focusable por su
        // constructor y un RecyclerView vacío también acepta el foco. En el Horario sin red los
        // botones de día no existen todavía, así que el único focusable del menú era el propio scroll:
        // BACK dejaba el foco ahí, sin ningún indicador en pantalla y sin nada que hacer con CENTRO.
        return focusables.firstOrNull { canHostFocus(it) && hasAncestorId(it, R.id.section_menu) }
    }

    /** Puede recibir el foco y hacer algo con él: ni un contenedor de scroll pelado ni una lista vacía. */
    private fun canHostFocus(v: View): Boolean =
        v !is NestedScrollView && v !is ScrollView && v !is HorizontalScrollView &&
            !(v is RecyclerView && v.childCount == 0)

    private fun hasAncestorId(view: View, id: Int): Boolean {
        var v: View? = view
        while (v != null) {
            if (v.id == id) return true
            v = v.parent as? View
        }
        return false
    }

    private fun firstFocusable(container: View): View? {
        val focusables = ArrayList<View>()
        container.addFocusables(focusables, View.FOCUS_DOWN)
        return focusables.firstOrNull { it !== container && canHostFocus(it) }
    }

    private fun ancestorCanScrollUp(view: View, root: View): Boolean {
        var v: View? = view
        while (v != null && v !== root) {
            if (v.canScrollVertically(-1)) return true
            v = v.parent as? View
        }
        return false
    }

    private fun isDescendantOf(child: View, ancestor: View): Boolean {
        var v: View? = child
        while (v != null) {
            if (v === ancestor) return true
            v = v.parent as? View
        }
        return false
    }

    private fun activeNavItem(): View = navSections[activeTab]

    /**
     * Show the chosen section, keeping the others alive (hidden) so their state — filters,
     * search, selected sub-list, loaded pages and scroll position — survives tab switches.
     */
    private fun selectTab(index: Int) {
        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        tabTags.forEachIndexed { i, tag ->
            fm.findFragmentByTag(tag)?.let { if (i != index) tx.hide(it) }
        }
        val target = fm.findFragmentByTag(tabTags[index])
        if (target == null) {
            tx.add(R.id.fragment_container, newFragment(index), tabTags[index])
        } else {
            tx.show(target)
        }
        // ⚠️ `commitNow` y no `commit`: quien llama (DERECHA/CENTRO en la barra) busca a
        // continuación qué enfocar en la sección nueva. Con `commit`, asíncrono, la transacción aún
        // no se había aplicado: se enfocaba algo de la sección VIEJA, que se escondía un instante
        // después expulsando el foco, y Android se lo daba al primer elemento de la ventana (el
        // perfil, arriba del todo en la barra).
        tx.commitNow()
        activeTab = index
        updateTabStyle()
    }

    /**
     * Vuelve a Inicio tras un cambio de perfil.
     *
     * ⚠️ El foco recordado de cada pestaña (`lastFocus[]`) se tira: apunta a tarjetas del perfil
     * ANTERIOR, que ya no están en la lista.
     *
     * El foco solo se coloca a mano cuando había que cambiar de pestaña —esconder el fragment que
     * lo tenía lo expulsa, y Android lo reasigna al primer focusable de la ventana—. Estando ya en
     * Inicio se deja en paz a propósito: es el caso del arranque (el selector de perfiles activa el
     * perfil justo después de crearse esta Activity) y ahí el foco inicial lo coloca
     * `HomeFragment`, que sabe esperar a que su primera fila tenga tarjetas.
     */
    private fun onProfileSwitched() {
        lastFocus.fill(null)
        if (activeTab != 0) {
            selectTab(0)
            navSections[0].requestFocus()
        }
        // Y que Inicio recoloque el foco como en una entrada nueva: las secciones locales de la otra
        // persona aparecen ARRIBA y empujan fuera de pantalla lo que estuviera enfocado.
        (supportFragmentManager.findFragmentByTag(tabTags[0]) as? HomeFragment)?.rearmInitialFocus()
    }

    private fun newFragment(index: Int): Fragment = when (index) {
        0    -> HomeFragment()
        2    -> ScheduleFragment()
        3    -> MyListFragment()
        else -> BrowseFragment()
    }

    private fun updateTabStyle() {
        navSections.forEachIndexed { i, item -> item.isSelected = (i == activeTab) }
    }

    private companion object {
        /** Opacidad de la barra en su borde izquierdo; se desvanece hacia la derecha. */
        const val RAIL_ALPHA = 0.75f
    }
}
