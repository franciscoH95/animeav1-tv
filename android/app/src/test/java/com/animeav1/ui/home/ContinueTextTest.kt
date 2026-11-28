package com.animeav1.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class ContinueTextTest {

    private val min = 60_000L

    @Test fun `quedan los minutos que faltan, redondeando hacia arriba`() {
        assertEquals(12, ContinueText.minutesLeft(positionMs = 12 * min, durationMs = 24 * min))
        // 30 s que quedan no son "0 min": se dice 1.
        assertEquals(1, ContinueText.minutesLeft(positionMs = 23 * min + 30_000, durationMs = 24 * min))
    }

    @Test fun `sin duracion conocida no se dice nada`() {
        assertEquals(null, ContinueText.minutesLeft(positionMs = 5 * min, durationMs = 0))
    }

    @Test fun `una posicion pasada de la duracion no da minutos negativos`() {
        assertEquals(null, ContinueText.minutesLeft(positionMs = 25 * min, durationMs = 24 * min))
    }

    @Test fun `el progreso va de 0 a 100`() {
        assertEquals(50, ContinueText.percent(12 * min, 24 * min))
        assertEquals(0, ContinueText.percent(5 * min, 0))
        assertEquals(100, ContinueText.percent(30 * min, 24 * min))
    }
}
