package com.animeav1.ui.series

import android.os.Bundle
import android.view.KeyEvent
import androidx.fragment.app.FragmentActivity
import com.animeav1.R
import com.animeav1.ui.NavRail

class SeriesActivity : FragmentActivity() {

    /**
     * La barra lateral también aquí: sin ella, entrar en una ficha se sentía como cambiar de app.
     * Una sección devuelve a MainActivity en esa pestaña; ninguna va marcada (la ficha no es una).
     */
    private lateinit var rail: NavRail

    /** Pulsaciones atendidas; ver `canOpen` de la barra. */
    private var keyTicks = 0

    /**
     * ⚠️ BACK se lo ofrece primero al fragment: si tiene abierto el panel de sinopsis completa, lo
     * cierra en vez de salir de la ficha. Es la regla de esta app —BACK sube UN nivel, no se salta
     * ninguno— y sin esto un modal propio se comería la salida o, peor, BACK cerraría la ficha
     * entera con el panel todavía en pantalla.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) keyTicks++
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN) {
            val f = supportFragmentManager.findFragmentById(R.id.series_container)
            if (f is SeriesFragment && f.consumeBack()) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_series)
        rail = NavRail(
            activity = this,
            lifecycleOwner = this,
            contentId = R.id.series_container,
            // ⚠️ Solo tras la primera pulsación, como en MainActivity: la ficha carga en segundo
            // plano y, mientras no tiene nada enfocable, el sistema da el foco a lo primero que hay
            // —la barra—; sin esto se abría sola con el oscurecido hasta que llegaba "Reproducir".
            canOpen = { keyTicks > 0 },
            entryItem = { it.sections[0] },
            onSection = { NavRail.openMainSection(this, it) }
        )
        rail.markSection(null)
        if (savedInstanceState == null) {
            val slug  = intent.getStringExtra("slug")  ?: return
            val title = intent.getStringExtra("title") ?: slug
            supportFragmentManager.beginTransaction()
                .replace(R.id.series_container, SeriesFragment.newInstance(slug, title))
                .commit()
        }
    }

    override fun onDestroy() {
        rail.release()
        super.onDestroy()
    }
}
