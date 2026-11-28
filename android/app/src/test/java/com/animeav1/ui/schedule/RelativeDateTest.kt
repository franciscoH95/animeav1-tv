package com.animeav1.ui.schedule

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class RelativeDateTest {

    /** Mediodía del 2026-11-27 en la zona del aparato: lejos de la medianoche en ambos sentidos. */
    private val now = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 27, 12, 0, 0) }.timeInMillis

    @Test fun `un episodio de hoy es de hoy`() {
        assertTrue(RelativeDate.isToday("2026-11-27", now))
    }

    @Test fun `uno de ayer o de hace una semana no lo es`() {
        assertFalse(RelativeDate.isToday("2026-11-26", now))
        assertFalse(RelativeDate.isToday("2026-11-20", now))
    }

    @Test fun `una fecha ilegible no cuenta como hoy`() {
        assertFalse(RelativeDate.isToday("ayer", now))
    }
}
