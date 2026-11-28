package com.animeav1.ui.home

/**
 * Mitad PURA de la tarjeta de *Continuar viendo*: cuánto queda y qué porcentaje se ha visto.
 * "Episodio 5 · quedan 12 min" dice más que una barra sola (Netflix, Apple TV "Siguiente").
 */
object ContinueText {

    private const val MINUTE_MS = 60_000L

    /**
     * Minutos que quedan, redondeando hacia ARRIBA (30 s que quedan no son "0 min"). Null si no se
     * sabe la duración o la posición ya la ha pasado: mejor no decir nada que decir algo falso.
     */
    fun minutesLeft(positionMs: Long, durationMs: Long): Int? {
        if (durationMs <= 0 || positionMs >= durationMs) return null
        val left = durationMs - positionMs.coerceAtLeast(0)
        return ((left + MINUTE_MS - 1) / MINUTE_MS).toInt()
    }

    /** Porcentaje visto, de 0 a 100 (0 sin duración conocida). */
    fun percent(positionMs: Long, durationMs: Long): Int =
        if (durationMs <= 0) 0 else ((positionMs * 100) / durationMs).toInt().coerceIn(0, 100)
}
