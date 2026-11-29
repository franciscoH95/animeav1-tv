package com.animeav1.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Dimension
import coil.size.Precision
import coil.size.Size
import com.animeav1.data.AnimeImages
import com.animeav1.data.AnimeRepository
import com.animeav1.data.LocalRepository
import com.animeav1.data.ProfileManager
import com.animeav1.data.Recommendations
import com.animeav1.data.TitleLogos
import com.animeav1.data.local.AppDatabase
import com.animeav1.data.local.ListType
import com.animeav1.data.model.CatalogFilter
import com.animeav1.data.model.Series
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Las diapositivas del banner de recomendadas de Inicio.
 *
 * Mezcla tres fuentes ([Recommendations.interleave]): las *Series relacionadas* de lo que el perfil
 * tiene en Viendo o en Favoritos, lo que está en emisión y lo mejor valorado. Deja fuera lo que el
 * perfil ya tiene, y **solo entran las series con un backdrop nítido**: el catálogo no trae ni el
 * backdrop ni la puntuación, así que por cada candidata se pide su ficha (cacheada) y se descarga su
 * backdrop para medirlo, como hace la ficha.
 *
 * ⚠️ ViewModel propio y no una fila más de [HomeViewModel]: esas son una página del catálogo cada
 * una, y esto depende del PERFIL (sus listas), así que se recalcula al cambiar de perfil.
 */
class BannerViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = LocalRepository(AppDatabase.get(app))

    /** Las que pasaron el filtro al calcularlas, antes de quitar lo que el perfil añada después. */
    private val computed = MutableStateFlow<List<Series>>(emptyList())

    /**
     * Lo que se enseña. ⚠️ Lo que el perfil ya tiene se quita también EN VIVO: si el usuario añade
     * una serie del banner a su lista y vuelve a Inicio, no tiene sentido seguir recomendándosela.
     */
    val slides: StateFlow<List<Series>> =
        combine(computed, repo.getFavorites().map { rows -> rows.map { it.slug }.toSet() }) { list, owned ->
            list.filterNot { it.slug in owned }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch {
            // Una vez por perfil y sesión: al cambiar de perfil cambian sus listas, y con ellas qué
            // se recomienda y qué se excluye.
            ProfileManager.activeId.collectLatest {
                computed.value = emptyList()
                computed.value = runCatching { build() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(emptyList())
            }
        }
    }

    private suspend fun build(): List<Series> = coroutineScope {
        // `getFavorites` trae TODAS las filas del perfil: las cuatro listas y también las
        // `listType="none"` que crea guardar progreso, o sea *Continuar viendo*.
        val owned = repo.getFavorites().first().map { it.slug }.toSet()
        val seeds = (repo.getByList(ListType.VIENDO).first() + repo.getFavoritesList().first())
            .map { it.slug }.distinct().take(MAX_SEEDS)

        val related = seeds.map { slug ->
            async { slugsOrEmpty { Recommendations.relatedSlugs(AnimeRepository.getSeries(slug).relations) } }
        }
        val airing = async { catalogSlugs(CatalogFilter(status = "emision")) }
        val top = async { catalogSlugs(CatalogFilter(order = "score")) }

        // Las relacionadas de cada semilla también se intercalan entre sí: si no, una franquicia
        // larga (One Piece tiene decenas) se comería toda la cuota de su fuente.
        val personal = Recommendations.interleave(related.awaitAll(), emptySet(), Int.MAX_VALUE)
        val candidates = Recommendations.interleave(
            listOf(personal, airing.await(), top.await()), owned, Recommendations.MAX_CANDIDATES
        )

        val out = mutableListOf<Series>()
        // Por tandas pequeñas y en orden: se para en cuanto hay bastantes, sin pedir las 16 fichas
        // de golpe, y el orden de la mezcla se conserva dentro de cada tanda.
        for (batch in candidates.chunked(BATCH)) {
            if (out.size >= Recommendations.MAX_SLIDES) break
            batch.map { slug -> async { sharpSeriesOrNull(slug) } }.awaitAll()
                .filterNotNull()
                .forEach { if (out.size < Recommendations.MAX_SLIDES) out += it }
        }
        // Los logos de título, ANTES de publicar las diapositivas: así el banner los saca de la
        // caché al enseñar cada una (TitleLogos.cached) en vez de enseñar el título y saltar al logo.
        // En paralelo y con su propio tope (5 s): uno que no contesta no retrasa más que eso.
        out.map { async { TitleLogos.resolve(it.malId) } }.awaitAll()
        out
    }

    private suspend fun catalogSlugs(filter: CatalogFilter): List<String> =
        slugsOrEmpty { AnimeRepository.getCatalog(page = 1, filter = filter).results.map { it.slug } }

    /** Una fuente que falla no tumba el banner: se queda sin aportar y siguen las demás. */
    private suspend fun slugsOrEmpty(block: suspend () -> List<String>): List<String> =
        runCatching { block() }.onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())

    private suspend fun sharpSeriesOrNull(slug: String): Series? = runCatching {
        val series = AnimeRepository.getSeries(slug)
        series.takeIf { hasSharpBackdrop(it.backdropUrl) }
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    /**
     * Descarga el backdrop con la MISMA petición que usa el banner para pintarlo (tope de ancho,
     * INEXACT), así que al mostrarlo sale de la caché de Coil. Ver la ficha para por qué así.
     */
    private suspend fun hasSharpBackdrop(url: String): Boolean {
        val app = getApplication<Application>()
        val result = app.imageLoader.execute(bannerRequest(ImageRequest.Builder(app).data(url)).build())
        return result is SuccessResult && AnimeImages.isSharpBanner(result.drawable.intrinsicWidth)
    }

    companion object {
        /** Series de las listas del perfil de las que se sacan relacionadas. */
        private const val MAX_SEEDS = 3

        private const val BATCH = 4

        /** Tamaño de decodificación compartido por la comprobación y por el banner que la pinta. */
        fun bannerRequest(builder: ImageRequest.Builder): ImageRequest.Builder = builder
            .size(Size(Dimension(AnimeImages.BANNER_DECODE_WIDTH_PX), Dimension.Undefined))
            .precision(Precision.INEXACT)
    }
}
