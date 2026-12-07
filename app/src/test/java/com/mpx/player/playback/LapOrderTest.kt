package com.mpx.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** N1: a volta do REPEAT ALL com shuffle sorteia ao ENTRAR na última; 1ª e última variam. */
class LapOrderTest {

    /** Simula [laps] voltas como o PlaybackService: ao entrar na última, nova ordem com ela primeiro. */
    private fun simulate(n: Int, laps: Int, rnd: Random): List<List<Int>> {
        var order = shuffledWithFirst(n, 0, rnd).toList()
        var prev = -1
        val played = mutableListOf<List<Int>>()
        repeat(laps) {
            val lap = mutableListOf<Int>()
            for (pos in order.indices) {
                val cur = order[pos]
                if (pos > 0 || played.isEmpty()) lap += cur // a 1ª da volta nova já tocou como última da anterior
                if (isEnteringLastOfOrder(n, cur, order.last())) {
                    val next = lapOrder(n, cur, prev, rnd).toList()
                    played += lap
                    prev = cur
                    order = next
                    break
                }
                prev = cur
            }
        }
        return played
    }

    @Test fun `nova volta comeca pela atual e e permutacao completa`() {
        repeat(300) { s ->
            val o = lapOrder(7, current = 3, previous = 5, random = Random(s))
            assertEquals(3, o[0])
            assertEquals((0 until 7).toSet(), o.toSet())
        }
    }

    @Test fun `n maior ou igual a 4 - a que tocou antes nao vem logo depois`() {
        repeat(500) { s ->
            val o = lapOrder(5, current = 0, previous = 4, random = Random(s))
            assertNotEquals(4, o[1])
        }
    }

    @Test fun `n igual a 3 - ordem nao fica congelada`() {
        val seen = (0 until 200).map { lapOrder(3, 0, 2, Random(it)).toList() }.toSet()
        assertEquals(2, seen.size)
    }

    @Test fun `primeira e ultima variam entre voltas (n=10, 40 voltas)`() {
        val rnd = Random(42)
        var order = shuffledWithFirst(10, 0, rnd)
        val firsts = mutableSetOf<Int>()
        val lasts = mutableSetOf<Int>()
        repeat(40) {
            firsts += order.first(); lasts += order.last()
            order = lapOrder(10, order.last(), order[order.size - 2], rnd)
        }
        assertTrue("primeiras distintas: $firsts", firsts.size > 5)
        assertTrue("ultimas distintas: $lasts", lasts.size > 5)
    }

    @Test fun `isEnteringLastOfOrder so com n maior ou igual a 3`() {
        assertTrue(isEnteringLastOfOrder(3, 2, 2))
        assertFalse(isEnteringLastOfOrder(2, 1, 1))
        assertFalse(isEnteringLastOfOrder(5, 1, 4))
        assertFalse(isEnteringLastOfOrder(5, -1, -1))
    }

    @Test fun `cada faixa toca uma vez por volta na simulacao`() {
        simulate(8, 20, Random(7)).drop(1).forEach { lap -> assertEquals(lap.toSet().size, lap.size) }
    }
}
