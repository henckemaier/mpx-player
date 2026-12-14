package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** M1 (scan com erro libera o boot). */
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

}
