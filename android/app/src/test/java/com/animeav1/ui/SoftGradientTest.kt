package com.animeav1.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftGradientTest {

    @Test fun `opaque side has max alpha`() {
        assertEquals(0.9f, SoftGradient.alphaAt(0f, 0.9f, 0.8f), 1e-6f)
    }

    @Test fun `transparent from reach onwards`() {
        assertEquals(0f, SoftGradient.alphaAt(0.8f, 0.9f, 0.8f), 1e-6f)
        assertEquals(0f, SoftGradient.alphaAt(1f, 0.9f, 0.8f), 1e-6f)
    }

    @Test fun `half way is half alpha and the curve only decreases`() {
        assertEquals(0.5f, SoftGradient.alphaAt(0.5f, 1f, 1f), 1e-6f)
        var prev = 1f
        for (i in 0..100) {
            val a = SoftGradient.alphaAt(i / 100f, 1f, 1f)
            assertTrue(a <= prev)
            prev = a
        }
    }

    @Test fun `flat at both ends so there is no visible edge`() {
        // Smoothstep: near the ends the alpha barely changes (no "elbow" or hard line).
        assertTrue(1f - SoftGradient.alphaAt(0.02f, 1f, 1f) < 0.002f)
        assertTrue(SoftGradient.alphaAt(0.98f, 1f, 1f) < 0.002f)
    }

    @Test fun `zero reach is fully transparent`() {
        assertEquals(0f, SoftGradient.alphaAt(0f, 1f, 0f), 1e-6f)
    }

    @Test fun `hold keeps max alpha until it then fades to reach`() {
        assertEquals(0.9f, SoftGradient.alphaAt(0.2f, 0.9f, 1f, hold = 0.2f), 1e-6f)
        assertEquals(0.45f, SoftGradient.alphaAt(0.6f, 0.9f, 1f, hold = 0.2f), 1e-6f)
        assertEquals(0f, SoftGradient.alphaAt(1f, 0.9f, 1f, hold = 0.2f), 1e-6f)
    }
}
