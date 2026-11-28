package com.animeav1.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RecommendationsTest {

    @Test
    fun `intercala las fuentes de una en una`() {
        val out = Recommendations.interleave(
            listOf(listOf("p1", "p2"), listOf("a1", "a2", "a3"), listOf("t1")),
            excluded = emptySet(), limit = 10
        )
        assertEquals(listOf("p1", "a1", "t1", "p2", "a2", "a3"), out)
    }

    @Test
    fun `no repite una serie que sale en dos fuentes`() {
        val out = Recommendations.interleave(
            listOf(listOf("x", "p2"), listOf("x", "a2")),
            excluded = emptySet(), limit = 10
        )
        assertEquals(listOf("x", "p2", "a2"), out)
    }

    @Test
    fun `deja fuera lo que el perfil ya tiene`() {
        val out = Recommendations.interleave(
            listOf(listOf("mia", "p2"), listOf("a1", "mia2")),
            excluded = setOf("mia", "mia2"), limit = 10
        )
        // Ronda 0: "mia" fuera, "a1" entra. Ronda 1: "p2" entra, "mia2" fuera.
        assertEquals(listOf("a1", "p2"), out)
    }

    @Test
    fun `respeta el tope`() {
        val out = Recommendations.interleave(
            listOf(listOf("p1", "p2", "p3"), listOf("a1", "a2", "a3")),
            excluded = emptySet(), limit = 4
        )
        assertEquals(listOf("p1", "a1", "p2", "a2"), out)
    }

    @Test
    fun `una fuente vacia no corta la mezcla`() {
        val out = Recommendations.interleave(
            listOf(emptyList(), listOf("a1"), listOf("t1", "t2")),
            excluded = emptySet(), limit = 10
        )
        assertEquals(listOf("a1", "t1", "t2"), out)
    }

    @Test
    fun `sin nada que ofrecer devuelve vacio`() {
        assertEquals(
            emptyList<String>(),
            Recommendations.interleave(listOf(emptyList(), emptyList()), emptySet(), 8)
        )
    }
}
