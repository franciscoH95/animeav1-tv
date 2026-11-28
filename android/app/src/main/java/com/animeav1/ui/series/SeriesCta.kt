package com.animeav1.ui.series

import com.animeav1.ui.home.ContinueText

/**
 * Mitad PURA del botón principal de la ficha: qué episodio abre y qué dice. Como el de Netflix /
 * Apple TV, que dice exactamente qué va a pasar al pulsarlo — "Reanudar · Ep 5 · quedan 12 min" en
 * lugar de un "Continuar · Ep 5" que no avisa de que el episodio estaba a medias.
 */
sealed class SeriesCta {
    abstract val episode: Int

    data class Play(override val episode: Int) : SeriesCta()
    data class Continue(override val episode: Int) : SeriesCta()
    data class Resume(override val episode: Int, val minutesLeft: Int) : SeriesCta()
    data class Rewatch(override val episode: Int) : SeriesCta()

    companion object {
        /**
         * @param episodes números de los episodios, en orden ascendente.
         * @param progress punto de reanudación por episodio: (posición, duración) en ms.
         * @return null si la serie no tiene episodios (no hay botón).
         */
        fun of(episodes: List<Int>, watched: Set<Int>, progress: Map<Int, Pair<Long, Long>>): SeriesCta? {
            if (episodes.isEmpty()) return null
            val next = episodes.firstOrNull { it !in watched } ?: return Rewatch(episodes.first())
            val left = progress[next]?.let { (pos, dur) -> ContinueText.minutesLeft(pos, dur) }
            return when {
                left != null      -> Resume(next, left)
                watched.isEmpty() -> Play(next)
                else              -> Continue(next)
            }
        }
    }
}
