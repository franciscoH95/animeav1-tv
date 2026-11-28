package com.animeav1.data

import com.animeav1.data.WatchNextPlan.Existing
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchNextPlanTest {

    @Test fun `lo que no esta publicado se inserta`() {
        val p = WatchNextPlan.plan(listOf("1/a", "1/b"), emptyList())
        assertEquals(listOf("1/a", "1/b"), p.insert)
        assertEquals(emptyList<Pair<String, Long>>(), p.update)
        assertEquals(emptyList<Long>(), p.delete)
    }

    @Test fun `lo publicado se actualiza y lo que ya no esta se borra`() {
        val p = WatchNextPlan.plan(listOf("1/a"), listOf(Existing("1/a", 10, true), Existing("1/b", 11, true)))
        assertEquals(emptyList<String>(), p.insert)
        assertEquals(listOf("1/a" to 10L), p.update)
        assertEquals(listOf(11L), p.delete)
    }

    @Test fun `lo que el usuario quito del launcher no se vuelve a poner`() {
        val p = WatchNextPlan.plan(listOf("1/a"), listOf(Existing("1/a", 10, browsable = false)))
        assertEquals(emptyList<String>(), p.insert)
        assertEquals(emptyList<Pair<String, Long>>(), p.update)
        assertEquals(emptyList<Long>(), p.delete)
    }

    @Test fun `al cambiar de perfil se borra lo del perfil anterior`() {
        val p = WatchNextPlan.plan(listOf("2/a"), listOf(Existing("1/a", 10, true)))
        assertEquals(listOf("2/a"), p.insert)
        assertEquals(listOf(10L), p.delete)
    }

    @Test fun `una fila duplicada se borra y se queda una`() {
        val p = WatchNextPlan.plan(listOf("1/a"), listOf(Existing("1/a", 10, true), Existing("1/a", 12, true)))
        assertEquals(listOf("1/a" to 10L), p.update)
        assertEquals(listOf(12L), p.delete)
    }

    @Test fun `como mucho se publican MAX`() {
        val keys = (1..20).map { "1/s$it" }
        assertEquals(WatchNextPlan.MAX, WatchNextPlan.plan(keys, emptyList()).insert.size)
    }

    @Test fun `la clave lleva perfil y serie y se lee de vuelta`() {
        assertEquals("3/dandadan", WatchNextPlan.key(3, "dandadan"))
        assertEquals(3L to "dandadan", WatchNextPlan.parse("3/dandadan"))
        assertEquals(null, WatchNextPlan.parse("basura"))
        assertEquals(null, WatchNextPlan.parse("x/dandadan"))
    }
}
