package com.animeav1.ui.player

import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.animeav1.data.local.ContinueItem

/**
 * Intent del reproductor para reanudar un elemento de *Continuar viendo*. UNA sola implementación:
 * la usan la fila de Inicio y la tarjeta "Seguir viendo" del launcher (`WatchNextActivity`).
 */
// PlayerActivity es @UnstableApi (usa APIs inestables de media3): se acepta aquí para que la marca
// no se propague fuera del paquete del reproductor.
@OptIn(UnstableApi::class)
fun continueIntent(context: Context, item: ContinueItem): Intent =
    Intent(context, PlayerActivity::class.java).apply {
        putExtra("slug",          item.slug)
        putExtra("number",        item.episodeNumber)
        putExtra("title",         item.title)
        putExtra("coverUrl",      item.coverUrl)
        putExtra("backdropUrl",   item.coverUrl)
        putExtra("isWatched",     false)
        putExtra("totalEpisodes", item.totalEpisodes)
        putExtra("minEpisode",    1)
        // En una serie en emisión el totalEpisodes cacheado va por detrás del episodio que se
        // reanuda (total=10, viendo el 12): nunca se manda un máximo por debajo del actual.
        putExtra("maxEpisode",    maxOf(item.totalEpisodes, item.episodeNumber))
        putExtra("seriesStatus",  item.status)
        putExtra("startDate",     item.year)
        putExtra("category",      item.category)
        // Pulsar la tarjeta YA es la elección de reanudar: sin el "¿Continuar viendo?".
        putExtra("autoResume",    true)
    }
