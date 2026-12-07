package com.mpx.player.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** As 4 funcoes puras extraidas no refactor 8283789: nextSkipAllowed, shouldAnnounceEndOfQueue, firstWindowToRestart, PendingCommand. */
class QueuePureFunctionsTest {

    private val fileNotFound = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
    private val network = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
    private val audioSink = PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED

    // ---------------------------------------------------------------- nextSkipAllowed (A2)

    @Test fun `pula quando erro pulavel, tem proxima e abaixo do limite`() {
        assertTrue(nextSkipAllowed(0, fileNotFound, hasNext = true))
        assertTrue(nextSkipAllowed(MAX_CONSECUTIVE_SKIPS - 1, fileNotFound, hasNext = true))   // 4 -> 5o pulo permitido
    }

    @Test fun `limite de 5 pulos seguidos - o sexto nao acontece`() {
        assertFalse(nextSkipAllowed(MAX_CONSECUTIVE_SKIPS, fileNotFound, hasNext = true))
        assertFalse(nextSkipAllowed(MAX_CONSECUTIVE_SKIPS + 1, fileNotFound, hasNext = true))
        assertFalse(nextSkipAllowed(Int.MAX_VALUE, fileNotFound, hasNext = true))
    }

    @Test fun `sem proxima nao pula`() = assertFalse(nextSkipAllowed(0, fileNotFound, hasNext = false))

    @Test fun `erro nao pulavel nao pula (rede, audio, desconhecido)`() {
        assertFalse(nextSkipAllowed(0, network, true))
        assertFalse(nextSkipAllowed(0, audioSink, true))
        assertFalse(nextSkipAllowed(0, PlaybackException.ERROR_CODE_UNSPECIFIED, true))
    }

    @Test fun `simulacao - fila inteira invalida para depois de 5 pulos (A2)`() {
        // espelha o ciclo do PlaybackService: onPlayerError -> se permitido, consecutive++ ; reset so quando toca
        var consecutive = 0; var skipped = 0
        repeat(20) { if (nextSkipAllowed(consecutive, fileNotFound, true)) { consecutive++; skipped++ } }
        assertEquals(5, skipped)
        consecutive = 0                                  // onIsPlayingChanged(true) zera
        assertTrue(nextSkipAllowed(consecutive, fileNotFound, true))
    }

    // ---------------------------------------------------------------- shouldAnnounceEndOfQueue (L5)

    @Test fun `NEXT na ultima com repeat OFF avisa FIM DA FILA`() =
        assertTrue(shouldAnnounceEndOfQueue(10, hasNext = false, repeatMode = Player.REPEAT_MODE_OFF))

    @Test fun `com proxima nao avisa`() {
        for (r in listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL))
            assertFalse(shouldAnnounceEndOfQueue(10, hasNext = true, repeatMode = r))
    }

    @Test fun `fila vazia nao avisa`() {
        assertFalse(shouldAnnounceEndOfQueue(0, hasNext = false, repeatMode = Player.REPEAT_MODE_OFF))
        assertFalse(shouldAnnounceEndOfQueue(-1, hasNext = false, repeatMode = Player.REPEAT_MODE_OFF))
    }

    @Test fun `fila de uma faixa sem proxima avisa`() =
        assertTrue(shouldAnnounceEndOfQueue(1, hasNext = false, repeatMode = Player.REPEAT_MODE_OFF))

    @Test fun `constante 1 usada pela funcao e mesmo REPEAT_MODE_ONE do Media3`() {
        assertEquals(1, Player.REPEAT_MODE_ONE)
        assertFalse(shouldAnnounceEndOfQueue(10, hasNext = false, repeatMode = Player.REPEAT_MODE_ONE))
    }

    @Test fun `repeat ALL sem proxima (so em fila vazia do Media3) nao quebra`() =
        assertTrue(shouldAnnounceEndOfQueue(3, hasNext = false, repeatMode = Player.REPEAT_MODE_ALL))

    // ---------------------------------------------------------------- firstWindowToRestart (A9)

    @Test fun `timeline vazia reinicia em zero`() {
        assertEquals(0, firstWindowToRestart(isEmpty = true, firstShuffled = 7, firstLinear = 3, shuffle = true))
        assertEquals(0, firstWindowToRestart(isEmpty = true, firstShuffled = 7, firstLinear = 3, shuffle = false))
    }

    @Test fun `com shuffle usa a primeira da ordem embaralhada`() =
        assertEquals(7, firstWindowToRestart(false, firstShuffled = 7, firstLinear = 0, shuffle = true))

    @Test fun `sem shuffle usa a primeira da timeline`() =
        assertEquals(0, firstWindowToRestart(false, firstShuffled = 7, firstLinear = 0, shuffle = false))

    @Test fun `integra com ShuffleOrder - A9 reinicia na primeira da ordem`() {
        val order = shuffledWithFirst(10, 4)
        val so = androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(order, 1L)
        assertEquals(4, firstWindowToRestart(false, so.firstIndex, 0, shuffle = true))
        assertEquals(0, firstWindowToRestart(false, so.firstIndex, 0, shuffle = false))
    }

    // ---------------------------------------------------------------- PendingCommand (A13)

    @Test fun `comando guardado roda uma vez ao conectar`() {
        val p = PendingCommand<StringBuilder>()
        p.set { it.append("A") }
        val sb = StringBuilder()
        p.flush(sb); p.flush(sb)
        assertEquals("A", sb.toString())
        assertFalse(p.isPending)
    }

    @Test fun `so o ULTIMO comando vale`() {
        val p = PendingCommand<StringBuilder>()
        p.set { it.append("1") }; p.set { it.append("2") }; p.set { it.append("3") }
        val sb = StringBuilder(); p.flush(sb)
        assertEquals("3", sb.toString())
    }

    @Test fun `set devolve true so no primeiro (aviso CONECTANDO sai uma vez)`() {
        val p = PendingCommand<Int>()
        assertTrue(p.set { }); assertFalse(p.set { }); assertFalse(p.set { })
        p.flush(0)
        assertTrue("apos flush volta a ser o primeiro", p.set { })
    }

    @Test fun `flush sem pendente nao faz nada`() {
        val p = PendingCommand<Int>()
        p.flush(1)   // nao lanca
        assertFalse(p.isPending)
    }

    @Test fun `isPending reflete o estado`() {
        val p = PendingCommand<Int>()
        assertFalse(p.isPending); p.set { }; assertTrue(p.isPending); p.flush(0); assertFalse(p.isPending)
    }

    @Test fun `comando que reagenda dentro do flush fica pendente (nao e perdido nem roda em loop)`() {
        val p = PendingCommand<Int>()
        var runs = 0
        p.set { runs++; p.set { runs += 100 } }
        p.flush(0)
        assertEquals(1, runs); assertTrue(p.isPending)
        p.flush(0)
        assertEquals(101, runs); assertFalse(p.isPending)
    }

    @Test fun `comando que lanca nao deixa pendente preso (limpa antes de rodar)`() {
        val p = PendingCommand<Int>()
        p.set { throw IllegalStateException("boom") }
        try { p.flush(0) } catch (_: IllegalStateException) { }
        assertFalse("nao pode re-disparar a cada conexao", p.isPending)
    }

    @Test fun `o alvo recebido no flush e o passado`() {
        val p = PendingCommand<String>()
        var got: String? = null
        p.set { got = it }; p.flush("controller")
        assertEquals("controller", got); assertNull(null)
    }
}
