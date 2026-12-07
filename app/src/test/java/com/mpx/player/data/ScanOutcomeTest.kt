package com.mpx.player.data

import com.mpx.player.playback.shuffledWithFirst
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** M1 (scan com erro libera o boot) e B3 (volta do REPEAT ALL não repete a que acabou). */
class ScanOutcomeTest {

    @Test fun `M1 - scan com erro mantem a lista anterior, marca falha e conta como escaneado`() {
        val out = afterScan(emptyList(), Result.failure(IllegalStateException("cursor nulo")))
        assertTrue("boot precisa de scanned=true para sair do passo 3", out.scanned)
        assertTrue(out.failed)
        assertEquals(emptyList<Any>(), out.tracks)
    }

    @Test fun `M1 - scan com sucesso substitui a lista e limpa a falha`() {
        val out = afterScan(emptyList(), Result.success(emptyList()))
        assertTrue(out.scanned)
        assertFalse(out.failed)
    }

    @Test fun `B3 - a que acabou de tocar vai para o fim da nova ordem`() {
        repeat(200) { seed ->
            val order = shuffledWithFirst(6, first = 2, random = Random(seed), last = 4)
            assertEquals(2, order.first())
            assertEquals(4, order.last())
            assertEquals((0 until 6).toSet(), order.toSet())
        }
    }

    @Test fun `B3 - last igual a first ou fora da faixa nao altera a regra`() {
        val a = shuffledWithFirst(5, first = 1, random = Random(7), last = 1)
        assertEquals(1, a.first()); assertEquals(5, a.toSet().size)
        val b = shuffledWithFirst(5, first = 1, random = Random(7), last = 99)
        assertEquals(1, b.first()); assertEquals(5, b.toSet().size)
    }
}
