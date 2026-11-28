package com.animeav1.ui.series

import org.junit.Assert.assertEquals
import org.junit.Test

class SeriesCtaTest {

    private val min = 60_000L
    private val eps = listOf(1, 2, 3, 4)

    @Test fun `sin nada visto ni empezado es reproducir el primero`() {
        assertEquals(SeriesCta.Play(1), SeriesCta.of(eps, watched = emptySet(), progress = emptyMap()))
    }

    @Test fun `el siguiente sin ver sin progreso es continuar`() {
        assertEquals(SeriesCta.Continue(3), SeriesCta.of(eps, setOf(1, 2), emptyMap()))
    }

    @Test fun `el siguiente sin ver a medias es reanudar con los minutos que quedan`() {
        assertEquals(
            SeriesCta.Resume(3, minutesLeft = 12),
            SeriesCta.of(eps, setOf(1, 2), mapOf(3 to (12 * min to 24 * min)))
        )
    }

    @Test fun `el primero a medias sin nada visto tambien es reanudar`() {
        assertEquals(
            SeriesCta.Resume(1, minutesLeft = 20),
            SeriesCta.of(eps, emptySet(), mapOf(1 to (4 * min to 24 * min)))
        )
    }

    @Test fun `todo visto es volver a ver desde el primero`() {
        assertEquals(SeriesCta.Rewatch(1), SeriesCta.of(eps, setOf(1, 2, 3, 4), emptyMap()))
    }

    @Test fun `progreso sin duracion no promete minutos`() {
        assertEquals(SeriesCta.Continue(3), SeriesCta.of(eps, setOf(1, 2), mapOf(3 to (5 * min to 0L))))
    }

    @Test fun `sin episodios no hay boton`() {
        assertEquals(null, SeriesCta.of(emptyList(), emptySet(), emptyMap()))
    }
}
