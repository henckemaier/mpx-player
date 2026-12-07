package com.mpx.player.playback

import androidx.media3.exoplayer.source.ShuffleOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * N1 (f271a30): propriedades da volta do REPEAT ALL com shuffle, simulando o PlaybackService com a
 * sequencia REAL de reproducao (avanca na ordem, ao ENTRAR na ultima aplica lapOrder). JVM puro.
 */
class LapPropertyTest {

    /** Sequencia de [plays] faixas tocadas + indice dos pivos (onde a ordem foi re-sorteada). */
    private class Run(val seq: List<Int>, val pivots: List<Int>)

    private fun run(n: Int, plays: Int, rnd: Random, startFirst: Int = 0): Run {
        var order = shuffledWithFirst(n, startFirst, rnd).toList()
        var pos = 0
        var prev = -1
        val seq = ArrayList<Int>(); val pivots = ArrayList<Int>()
        repeat(plays) {
            val cur = order[pos]
            seq += cur
            if (isEnteringLastOfOrder(n, cur, order.last())) {
                order = lapOrder(n, cur, prev, rnd).toList()   // atual vira a 1a da ordem nova
                pos = 0
                pivots += seq.lastIndex
            }
            prev = cur
            pos = (pos + 1) % n                                // REPEAT ALL: avanca e da a volta
        }
        return Run(seq, pivots)
    }

    @Test fun `nunca toca a mesma faixa duas vezes seguidas (n 3 a 50)`() {
        for (n in listOf(3, 4, 5, 8, 10, 25, 50)) {
            val r = run(n, 3000, Random(n))
            for (i in 1 until r.seq.size) assertNotEquals("n=$n i=$i", r.seq[i - 1], r.seq[i])
        }
    }

    @Test fun `n 4 ou mais - nunca ocorre Y Z Y (a anterior ao pivo nao e a seguinte)`() {
        for (n in listOf(4, 5, 6, 10, 30)) {
            val r = run(n, 4000, Random(100 + n))
            for (i in 1 until r.seq.size - 1) assertNotEquals("n=$n i=$i", r.seq[i - 1], r.seq[i + 1])
        }
    }

    @Test fun `entre dois pivos seguidos tocam n-1 faixas todas distintas e sem o pivo`() {
        for (n in listOf(3, 4, 7, 20)) {
            val r = run(n, 2000, Random(7 * n))
            for (k in 0 until r.pivots.size - 1) {
                val a = r.pivots[k]; val b = r.pivots[k + 1]
                val between = r.seq.subList(a + 1, b + 1)           // da seguinte ao pivo ate o proximo pivo
                assertEquals("n=$n volta=$k", n - 1, between.size)
                assertEquals("repetida na volta n=$n k=$k", between.size, between.toSet().size)
                assertFalse("pivo reaparece dentro da propria volta", r.seq[a] in between)
            }
        }
    }

    @Test fun `justica - todas as faixas tocam quase o mesmo numero de vezes (dentro de 10 por cento)`() {
        for (n in listOf(3, 5, 10, 31)) {
            val r = run(n, n * 400, Random(n + 9))
            val counts = IntArray(n); r.seq.forEach { counts[it]++ }
            val spread = counts.max() - counts.min()
            assertTrue("n=$n counts=${counts.toList()}", spread <= counts.average() * 0.10)
        }
    }

    @Test fun `os pivos variam (nao fica sempre a mesma faixa) para n 5 ou mais`() {
        for (n in listOf(5, 10, 40)) {
            val r = run(n, 3000, Random(n + 21))
            val pivotTracks = r.pivots.map { r.seq[it] }.toSet()
            assertTrue("n=$n pivos=${pivotTracks.size}", pivotTracks.size >= minOf(n - 1, 4))
        }
    }

    @Test fun `n menor que 3 nunca dispara (nada a sortear)`() {
        for (n in 1..2) for (cur in 0 until n) assertFalse(isEnteringLastOfOrder(n, cur, n - 1))
        assertEquals(0, run(2, 100, Random(1)).pivots.size)
        assertEquals(0, run(1, 100, Random(1)).pivots.size)
    }

    @Test fun `lapOrder n 1 e n 2 e previous invalido nunca quebram`() {
        assertEquals(listOf(0), lapOrder(1, 0, -1, Random(1)).toList())
        assertEquals(listOf(1, 0), lapOrder(2, 1, 0, Random(1)).toList())
        for (n in listOf(3, 4, 10)) for (prev in listOf(-5, -1, 0, n - 1, n, 999)) {
            val o = lapOrder(n, 1, prev, Random(n + prev))
            assertEquals((0 until n).toList(), o.sorted()); assertEquals(1, o[0])
        }
    }

    @Test fun `lapOrder previous igual a current nao troca nada (n 4)`() {
        val o = lapOrder(4, 2, 2, Random(3))
        assertEquals(2, o[0]); assertEquals((0 until 4).toList(), o.sorted())
    }

    @Test fun `lapOrder com n grande (700) e permutacao com a atual primeiro e previous fora da 2a posicao`() {
        repeat(40) { s ->
            val o = lapOrder(700, 350, 17, Random(s))
            assertEquals(350, o[0]); assertNotEquals(17, o[1]); assertEquals((0 until 700).toList(), o.sorted())
        }
    }

    @Test fun `sem viés - a 2a da nova volta e uniforme entre as elegiveis (n 5, chi2)`() {
        val rnd = Random(20261207)  // semente fixa: chi2 nao flaky no CI
        val trials = 60_000; val c = IntArray(5)
        repeat(trials) { c[lapOrder(5, 0, 4, rnd)[1]]++ }
        assertEquals(0, c[0]); assertEquals(0, c[4])                 // nem a atual nem a anterior
        val e = trials / 3.0
        val chi = (1..3).sumOf { (c[it] - e) * (c[it] - e) / e }
        assertTrue("chi2(2 gl)=$chi (critico 0,001=13,8)", chi < 13.8)
    }

    @Test fun `integra com DefaultShuffleOrder - ordem nova tem a atual primeiro e cobre todas`() {
        repeat(30) {
            val n = 9; val cur = 6
            val so = ShuffleOrder.DefaultShuffleOrder(lapOrder(n, cur, 2, Random.Default), 1L)
            assertEquals(cur, so.firstIndex)
            var i = so.firstIndex; var cnt = 0
            while (i != -1) { cnt++; i = so.getNextIndex(i) }
            assertEquals(n, cnt)
        }
    }

    @Test fun `CARACTERIZACAO N4 - o PREV logo apos entrar na ultima NAO volta a faixa que acabou de tocar`() {
        // Com a atual primeira da ordem nova, o 'anterior' dela (REPEAT ALL) e a ULTIMA da nova ordem
        // (sorteada), nao a que tocou antes. Mede em quantas voltas o PREV cai na faixa certa.
        val n = 10; val rnd = Random(5); var hit = 0; val laps = 400
        repeat(laps) {
            val old = shuffledWithFirst(n, 0, rnd).toList()
            val pivot = old.last(); val heard = old[n - 2]
            val so = ShuffleOrder.DefaultShuffleOrder(lapOrder(n, pivot, heard, rnd), 1L)
            val prevDest = if (so.getPreviousIndex(pivot) == -1) so.lastIndex else so.getPreviousIndex(pivot)
            if (prevDest == heard) hit++
        }
        assertTrue("PREV certo em $hit/$laps (esperado ~1/9)", hit < laps / 3)
    }
}
