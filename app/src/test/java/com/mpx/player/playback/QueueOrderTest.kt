package com.mpx.player.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 1.8 M1c: funções puras do modelo único de shuffle. JVM puro. */
class QueueOrderTest {
    private val nan = Double.NaN

    @Test fun `upcomingShuffled mantem historico e atual e permuta so o resto`() {
        repeat(100) { s ->
            val p = upcomingShuffled(8, 3, Random(s))
            assertEquals(listOf(0, 1, 2, 3), p.take(4))
            assertEquals((4..7).toSet(), p.drop(4).toSet())
        }
        assertEquals(0, upcomingShuffled(0, 0, Random(1)).size)
    }

    @Test fun `startFirstShuffled poe a escolhida primeiro e todas as outras depois`() {
        repeat(100) { s ->
            val p = startFirstShuffled(6, 4, Random(s))
            assertEquals(4, p[0]); assertEquals((0..5).toSet(), p.toSet())
        }
    }

    @Test fun `effectiveOrds preenche chave ausente logo depois da anterior`() {
        val e = effectiveOrds(listOf(nan, 5.0, nan, 2.0))
        assertEquals(-1.0, e[0], 0.0); assertEquals(5.0, e[1], 0.0)
        assertTrue(e[2] > 5.0 && e[2] < 5.001); assertEquals(2.0, e[3], 0.0)
    }

    @Test fun `originalOrder ordena pela chave e deduplica mantendo a atual`() {
        // [h2, h0, L1, copias 0 e 2 da volta seguinte]
        val ords = listOf(2.0, 0.0, 1.0, 0.0, 2.0)
        assertArrayEquals(intArrayOf(1, 2, 0), originalOrder(ords, current = 2))
        assertArrayEquals(intArrayOf(3, 2, 0), originalOrder(ords, current = 3))
    }

    @Test fun `staleHistoryCount deixa so a ultima da volta anterior`() {
        assertEquals(0, staleHistoryCount(listOf(0, 0, 0), 2))
        assertEquals(3, staleHistoryCount(listOf(0, 0, 0, 0, 1, 1), 4))
        assertEquals(3, staleHistoryCount(listOf(0, 0, 0, 0, 1, 1), 5))
        assertEquals(0, staleHistoryCount(listOf(0, 1, 1), 1))
    }

    @Test fun `appendedLapStart acha a volta anexada depois da atual`() {
        assertEquals(3, appendedLapStart(listOf(0, 0, 0, 1, 1), 2))
        assertEquals(-1, appendedLapStart(listOf(0, 0, 0), 1))
        assertEquals(-1, appendedLapStart(listOf(0, 1, 1), 1))
    }

    @Test fun `lapToAppend - so na ultima, sem a atual, e a anterior nao vem logo depois com 4+`() {
        val ords = listOf(0.0, 1.0, 2.0, 3.0, 4.0)
        val laps = List(5) { 0 }
        assertEquals(0, lapToAppend(ords, laps, 2, Random(1)).size) // não é a última
        repeat(300) { s ->
            val a = lapToAppend(ords, laps, 4, Random(s))
            assertEquals(setOf(0, 1, 2, 3), a.toSet())
            assertNotEquals(3, a[0])
        }
        assertEquals(0, lapToAppend(listOf(0.0, 1.0), listOf(0, 0), 1, Random(1)).size) // < 3 distintas
        assertEquals(2, lapToAppend(listOf(0.0, 1.0, 2.0), listOf(0, 0, 0), 2, Random(1)).size)
    }

    @Test fun `ordAfter e ordAtEnd - tocar a seguir fica logo depois da atual na ordem original`() {
        val ords = listOf(3.0, 0.0, 1.0, 2.0) // shuffle: atual = chave 0 no índice 1
        assertEquals(0.5, ordAfter(ords, 1), 0.0)
        assertEquals(4.0, ordAfter(ords, 0), 0.0)
        assertEquals(4.0, ordAtEnd(ords), 0.0)
        assertEquals(0.0, ordAtEnd(emptyList()), 0.0)
    }

    @Test fun `sorteio sem vies - as 24 ordens das 4 proximas sao uniformes (qui-quadrado, semente fixa)`() {
        val rnd = Random(20261214)
        val trials = 24_000
        val counts = HashMap<List<Int>, Int>()
        repeat(trials) { counts.merge(upcomingShuffled(6, 1, rnd).drop(2), 1, Int::plus) }
        assertEquals(24, counts.size)
        val exp = trials / 24.0
        val chi2 = counts.values.sumOf { (it - exp) * (it - exp) / exp }
        assertTrue("chi2=$chi2", chi2 < 49.7) // gl=23, p=0.001
    }
}
