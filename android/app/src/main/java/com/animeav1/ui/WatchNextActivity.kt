package com.animeav1.ui

import android.net.Uri
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.animeav1.data.LocalRepository
import com.animeav1.data.ProfileManager
import com.animeav1.data.WatchNextPlan
import com.animeav1.data.local.AppDatabase
import com.animeav1.ui.player.continueIntent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Lo que abre una tarjeta de "Seguir viendo" del launcher de Android TV: pone el perfil de esa
 * tarjeta, lanza el reproductor en el episodio y se cierra. Sin interfaz.
 *
 * ⚠️ Es la única actividad EXPORTADA además de la de entrada (el launcher es otra app), así que no
 * se fía de lo que trae: el intent solo lleva `perfil/serie` ([uriFor]) y lo que se reproduce sale de
 * la BASE DE DATOS — el *Continuar viendo* de ese perfil—. Si el perfil o la serie no están (se
 * terminó el episodio, se borró el perfil, o alguien inventó la URI), abre la app normal.
 */
class WatchNextActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = intent?.data?.let(::parse)
        lifecycleScope.launch {
            val local = LocalRepository(AppDatabase.get(applicationContext))
            val item = target?.let { (profileId, slug) ->
                val profile = local.getProfile(profileId) ?: return@let null
                ProfileManager.setActive(profile)
                local.getContinueWatching().first().firstOrNull { it.slug == slug }
            }
            startActivity(
                if (item != null) continueIntent(this@WatchNextActivity, item)
                else packageManager.getLeanbackLaunchIntentForPackage(packageName)
                    ?: android.content.Intent(this@WatchNextActivity, IntroActivity::class.java)
            )
            finish()
        }
    }

    companion object {
        private const val SCHEME = "animeav1"
        private const val HOST = "watchnext"

        /** `animeav1://watchnext/<perfil>/<serie>`: lo único que viaja en la tarjeta del launcher. */
        fun uriFor(profileId: Long, slug: String): Uri =
            Uri.Builder().scheme(SCHEME).authority(HOST)
                .appendPath(profileId.toString()).appendPath(slug).build()

        fun parse(uri: Uri): Pair<Long, String>? {
            if (uri.scheme != SCHEME || uri.host != HOST) return null
            val segs = uri.pathSegments
            if (segs.size != 2) return null
            return WatchNextPlan.parse("${segs[0]}/${segs[1]}")
        }
    }
}
