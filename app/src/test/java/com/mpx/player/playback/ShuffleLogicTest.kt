package com.mpx.player.playback

import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.source.ShuffleOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** A5/A6 (shuffledWithFirst, isShuffleLap), A2 (shouldSkipOnError, limite), A10/E25 (crossfadeTarget). JVM puro. */
class ShuffleLogicTest {

    // ------------------------------------------------------------ shuffledWithFirst (A5/A6)

    @Test fun `n zero ou negativo devolve vazio`() {
        assertEquals(0, shuffledWithFirst(0, 0).size)
        assertEquals(0, shuffledWithFirst(-3, 0).size)
    }

    @Test fun `n um devolve so o zero`() {
        assertArrayEquals(intArrayOf(0), shuffledWithFirst(1, 0))
        assertArrayEquals(intArrayOf(0), shuffledWithFirst(1, 7))   // first fora da faixa
    }

    @Test fun `n dois a atual primeiro e a outra depois`() {
        assertArrayEquals(intArrayOf(1, 0), shuffledWithFirst(2, 1))
        assertArrayEquals(intArrayOf(0, 1), shuffledWithFirst(2, 0))
    }

    @Test fun `a atual fica sempre na primeira posicao e e permutacao completa (varios n e first)`() {
        for (n in listOf(2, 3, 10, 50, 700, 1500)) {
            for (first in listOf(0, n / 2, n - 1)) {
                val o = shuffledWithFirst(n, first)
                assertEquals(n, o.size)
                assertEquals("n=$n first=$first", first, o[0])
                assertEquals("permutacao n=$n", (0 until n).toList(), o.sorted())
            }
        }
    }

    @Test fun `first fora da faixa e ajustado e nunca estoura`() {
        assertEquals(0, shuffledWithFirst(10, -5)[0])
        assertEquals(9, shuffledWithFirst(10, 99)[0])
        assertEquals((0 until 10).toList(), shuffledWithFirst(10, 99).sorted())
    }

    @Test fun `cada chamada sorteia ordem nova (n 700 e n 12)`() {
        assertFalse(shuffledWithFirst(700, 350).contentEquals(shuffledWithFirst(700, 350)))
        val distintas = (1..40).map { shuffledWithFirst(12, 5).toList() }.toSet().size
        assertTrue("distintas=$distintas/40", distintas > 35)
    }

    @Test fun `mesma semente da mesma ordem (determinismo p teste)`() {
        assertArrayEquals(shuffledWithFirst(50, 7, Random(42)), shuffledWithFirst(50, 7, Random(42)))
        assertFalse(shuffledWithFirst(50, 7, Random(1)).contentEquals(shuffledWithFirst(50, 7, Random(2))))
    }

    @Test fun `sem vies - as 24 permutacoes do resto de n 5 sao uniformes (qui-quadrado)`() {
        val trials = 120_000; val counts = HashMap<List<Int>, Int>()
        repeat(trials) { counts.merge(shuffledWithFirst(5, 2).toList(), 1, Int::plus) }
        assertEquals(24, counts.size)
        val e = trials / 24.0
        val chi = counts.values.sumOf { (it - e) * (it - e) / e }
        assertTrue("chi2(23 gl)=$chi (critico 0,001 = 49,7)", chi < 49.7)
    }

    @Test fun `sem vies de posicao com n 700`() {
        val n = 700; val trials = 70_000; val pos = IntArray(n)
        repeat(trials) { pos[shuffledWithFirst(n, 0).indexOf(350)]++ }
        assertEquals(0, pos[0])                       // posicao 0 e sempre a atual
        val e = trials / (n - 1.0)
        val chi = (1 until n).sumOf { (pos[it] - e) * (pos[it] - e) / e }
        assertTrue("chi2(698 gl)=$chi (critico 0,001 ~ 788)", chi < 788)
    }

    @Test fun `integra com DefaultShuffleOrder do Media3 - atual primeiro e todas alcancaveis`() {
        // A5: com repeat OFF, partindo da atual TODAS as faixas tocam (antes: media 10,8 de 20).
        repeat(50) {
            val n = 20; val cur = 10
            val so = ShuffleOrder.DefaultShuffleOrder(shuffledWithFirst(n, cur), Random.nextLong())
            assertEquals(cur, so.firstIndex)
            var i = so.firstIndex; var count = 0; val seen = HashSet<Int>()
            while (i != -1) { seen += i; count++; i = so.getNextIndex(i) }
            assertEquals(n, count); assertEquals(n, seen.size)
            assertEquals(-1, so.getPreviousIndex(cur))
        }
    }

    // ------------------------------------------------------------ isShuffleLap (A6)

    @Test fun `volta completa so quando sai da ultima da ordem e entra na primeira`() {
        assertTrue(isShuffleLap(previousIndex = 4, currentIndex = 9, lastInOrder = 4, firstInOrder = 9))
    }

    @Test fun `nao e volta no meio da ordem`() {
        assertFalse(isShuffleLap(2, 5, lastInOrder = 4, firstInOrder = 9))
        assertFalse(isShuffleLap(4, 5, lastInOrder = 4, firstInOrder = 9))   // saiu da ultima mas nao entrou na primeira
        assertFalse(isShuffleLap(3, 9, lastInOrder = 4, firstInOrder = 9))   // entrou na primeira mas nao saiu da ultima
    }

    @Test fun `sem faixa anterior (indice negativo) nunca e volta`() {
        assertFalse(isShuffleLap(-1, 0, lastInOrder = -1, firstInOrder = 0))
    }

    @Test fun `fila de 1 faixa com REPEAT ALL (previous igual current) nao embaralha`() {
        assertFalse(isShuffleLap(0, 0, lastInOrder = 0, firstInOrder = 0))
    }

    // ------------------------------------------------------------ shouldSkipOnError (A2)

    @Test fun `erros de arquivo e decodificacao pulam`() {
        assertTrue(shouldSkipOnError(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))        // 2005
        assertTrue(shouldSkipOnError(PlaybackException.ERROR_CODE_IO_NO_PERMISSION))         // 2006
        assertTrue(shouldSkipOnError(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)) // 3001
        assertTrue(shouldSkipOnError(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))      // 4001
        assertTrue(shouldSkipOnError(PlaybackException.ERROR_CODE_DECODING_FAILED))          // 4003
    }

    @Test fun `rede nao pula (a proxima falharia igual)`() {
        assertFalse(shouldSkipOnError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertFalse(shouldSkipOnError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
    }

    @Test fun `saida de audio, DRM, genericos e fora de faixa nao pulam (limites)`() {
        assertFalse(shouldSkipOnError(PlaybackException.ERROR_CODE_UNSPECIFIED))              // 1000
        assertFalse(shouldSkipOnError(PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK))     // 1004
        assertFalse(shouldSkipOnError(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))  // 5001
        assertFalse(shouldSkipOnError(PlaybackException.ERROR_CODE_DRM_UNSPECIFIED))          // 6000
        assertFalse(shouldSkipOnError(1999)); assertTrue(shouldSkipOnError(2000))
        assertTrue(shouldSkipOnError(4999)); assertFalse(shouldSkipOnError(5000))
        assertFalse(shouldSkipOnError(0)); assertFalse(shouldSkipOnError(-1)); assertFalse(shouldSkipOnError(Int.MAX_VALUE))
    }

    @Test fun `limite de pulos seguidos e 5`() {
        assertEquals(5, MAX_CONSECUTIVE_SKIPS)
    }

    // ------------------------------------------------------------ crossfadeTarget (A10/E25)

    private fun fade(
        now: Long = 100_000, fadeInUntil: Long = 0, fadeInMs: Long = 1_500, dur: Long = 200_000, pos: Long = 100_000,
        fadeOutMs: Long = 4_000, hasNext: Boolean = true, repeatOne: Boolean = false,
    ) = crossfadeTarget(now, fadeInUntil, fadeInMs, dur, pos, fadeOutMs, hasNext, repeatOne)

    @Test fun `meio da faixa volume cheio`() = assertEquals(1f, fade(), 0f)

    @Test fun `fade-out linear nos ultimos 4s quando ha proxima`() {
        assertEquals(0.5f, fade(pos = 198_000), 0.001f)      // restam 2s de 4s
        assertEquals(1f, fade(pos = 196_000), 0.001f)        // limite: exatamente 4s
        assertEquals(0.25f, fade(pos = 199_000), 0.001f)
    }

    @Test fun `A10 REPEAT ONE nao faz fade-out mesmo com hasNext true`() {
        assertEquals(1f, fade(pos = 199_000, repeatOne = true), 0f)
        assertEquals(1f, fade(pos = 199_900, repeatOne = true), 0f)
    }

    @Test fun `sem proxima nao ha fade-out`() = assertEquals(1f, fade(pos = 199_000, hasNext = false), 0f)

    @Test fun `piso de 5 por cento no fim`() {
        assertEquals(0.05f, fade(pos = 199_990), 0.0001f)
        assertEquals(0.05f, fade(pos = 200_000), 0.0001f)    // restam 0
    }

    @Test fun `duracao desconhecida ou posicao alem do fim nao abafa`() {
        assertEquals(1f, fade(dur = 0, pos = 0), 0f)
        assertEquals(1f, fade(dur = -1, pos = 5_000), 0f)    // C.TIME_UNSET
        assertEquals(1f, fade(pos = 201_000), 0f)            // remaining negativo
    }

    @Test fun `fade-in tem prioridade e sobe de 0 a 1`() {
        assertEquals(0f, fade(now = 100_000, fadeInUntil = 101_500), 0.001f)
        assertEquals(0.5f, fade(now = 100_750, fadeInUntil = 101_500), 0.001f)
        assertEquals(1f, fade(now = 101_500, fadeInUntil = 101_500), 0f)       // acabou
        // fade-in em curso vence o fade-out
        assertEquals(0f, fade(now = 100_000, fadeInUntil = 101_500, pos = 199_000), 0.001f)
    }

    @Test fun `resultado sempre dentro de 0 a 1`() {
        for (pos in listOf(-5_000L, 0L, 150_000L, 196_500L, 199_999L, 200_000L, 250_000L))
            for (ro in listOf(false, true)) for (hn in listOf(false, true)) for (fi in listOf(0L, 100_500L, 99_000L, 500_000L)) {
                val v = fade(pos = pos, repeatOne = ro, hasNext = hn, fadeInUntil = fi)
                assertTrue("v=$v", v in 0f..1f)
            }
    }

    @Test fun `ordens diferentes entre chamadas (nao constante)`() {
        assertNotEquals(shuffledWithFirst(30, 3).toList(), shuffledWithFirst(30, 3).toList())
    }
}
