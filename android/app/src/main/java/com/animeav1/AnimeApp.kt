package com.animeav1

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.animeav1.ui.player.Av1Support
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.animeav1.data.AnimeRepository
import com.animeav1.data.TitleLogos
import com.animeav1.data.ProfileManager
import com.animeav1.data.local.AppDatabase
import com.animeav1.data.LocalRepository
import com.animeav1.data.WatchNextPlan
import com.animeav1.data.WatchNextPublisher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

class AnimeApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        AnimeRepository.init(this)
        TitleLogos.init(this)
        // Antes de AppDatabase: en cuanto alguien consulte, LocalRepository preguntará por el
        // perfil activo, y sin init() el `lateinit` de las preferencias reventaría.
        ProfileManager.init(this)
        AppDatabase.get(this)
        // En segundo plano y una sola vez: si este aparato hace AV1 Main10 por hardware, MP4Upload
        // (1080p AV1) va primero; si no, Voe (720p H.264). Ver Av1Support / PlaybackPolicy.rank.
        probeAv1()
        startWatchNextSync()
    }

    /**
     * Mantiene la fila "Seguir viendo" del launcher al día con el *Continuar viendo* del perfil
     * activo (ver WatchNextPublisher). ⚠️ El progreso se guarda cada 5 s mientras se ve algo: se
     * publica solo cuando cambia lo que el launcher ENSEÑA (serie, episodio, minuto) y con un
     * retraso, no en cada guardado. En su propio scope de IO, no en `appScope`: ese es de un hilo
     * y serializa las escrituras de progreso, que no tienen que esperar al proveedor del launcher.
     */
    @kotlin.OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    private fun startWatchNextSync() {
        if (!WatchNextPublisher.isSupported()) return
        val local = LocalRepository(AppDatabase.get(this))
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            ProfileManager.activeId
                .flatMapLatest { id -> local.getContinueWatching().map { id to it.take(WatchNextPlan.MAX) } }
                .distinctUntilChanged { a, b ->
                    a.first == b.first && a.second.map { Triple(it.slug, it.episodeNumber, it.positionMs / 60_000) } ==
                        b.second.map { Triple(it.slug, it.episodeNumber, it.positionMs / 60_000) }
                }
                .debounce(3_000)
                .collect { (profileId, items) -> WatchNextPublisher.sync(this@AnimeApp, profileId, items) }
        }
    }

    @OptIn(UnstableApi::class)
    private fun probeAv1() = Av1Support.probeAsync(this)

    /**
     * App-wide Coil loader. RGB_565 halves bitmap memory for the opaque posters/backdrops
     * (no alpha needed) — meaningful on low-RAM TV boxes. Rounded-corner loads keep ARGB_8888
     * automatically since the transformation needs transparency.
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .allowRgb565(true)
            .crossfade(true)
            .build()

    companion object {
        /**
         * App-lifetime scope for fire-and-forget DB writes that must outlive an Activity.
         * Single-threaded so writes to the same row run in submission order (no reorder races
         * between e.g. a periodic save and a clear-on-finish for the same episode).
         */
        val appScope = CoroutineScope(
            SupervisorJob() + Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        )
    }
}
