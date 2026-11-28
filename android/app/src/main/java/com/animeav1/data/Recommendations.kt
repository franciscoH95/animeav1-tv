package com.animeav1.data

import com.animeav1.data.model.Relation

/**
 * Mitad PURA del banner de recomendadas de Inicio: cómo se mezclan las fuentes.
 *
 * Las fuentes llegan por orden de relevancia (las relacionadas con lo que ve el perfil, lo que está
 * en emisión, lo mejor valorado) y se **intercalan de una en una**, en vez de ponerlas una detrás de
 * otra: si no, el banner sería solo de la primera fuente que tuviera bastantes series.
 */
object Recommendations {

    /** Con menos diapositivas que esto el banner no se enseña: un carrusel de una no es carrusel. */
    const val MIN_SLIDES = 3

    /** Diapositivas como mucho. */
    const val MAX_SLIDES = 8

    /**
     * Candidatas que se llegan a mirar como mucho. Cada una cuesta pedir su ficha y su backdrop, y
     * muchas no tienen un backdrop nítido (el CDN da 403), así que hace falta margen sobre
     * [MAX_SLIDES], pero con tope: sin él una sesión sin backdrops pediría el catálogo entero.
     */
    const val MAX_CANDIDATES = 16

    /** `Relation.type` de una precuela. */
    private const val PREQUEL = 1

    /**
     * Las relacionadas de una serie que vale la pena recomendar: todas **menos las precuelas**.
     * Quien está viendo la 2.ª temporada ya ha visto la 1.ª, o ha decidido saltársela; el banner
     * se la ofrecía igualmente como si fuera un descubrimiento.
     */
    fun relatedSlugs(relations: List<Relation>): List<String> =
        relations.filter { it.type != PREQUEL }.map { it.slug }

    /**
     * Intercala [sources] de una en una, sin repetir ninguna serie, sin las de [excluded] (lo que el
     * perfil ya tiene: recomendar es descubrir) y hasta [limit] elementos.
     */
    fun interleave(sources: List<List<String>>, excluded: Set<String>, limit: Int): List<String> {
        val out = LinkedHashSet<String>()
        val longest = sources.maxOfOrNull { it.size } ?: 0
        for (i in 0 until longest) {
            for (source in sources) {
                if (out.size >= limit) return out.toList()
                val slug = source.getOrNull(i) ?: continue
                if (slug !in excluded) out.add(slug)
            }
        }
        return out.toList()
    }
}
