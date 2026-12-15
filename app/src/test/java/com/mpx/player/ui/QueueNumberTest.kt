package com.mpx.player.ui

import com.mpx.player.playback.PlayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class QueueNumberTest {
    @Test fun a_seguir_e_ja_tocadas_usam_posicao_absoluta() {
        assertEquals(1, queueNumber(QueueKind.PLAYED, 0, 10))
        assertEquals(5, queueNumber(QueueKind.NOW, 4, 10))
        assertEquals(6, queueNumber(QueueKind.UP_NEXT, 5, 10)) // igual ao "PRÓXIMA: 06" do NOW PLAYING
    }

    @Test fun proxima_volta_recomeca_com_a_primeira_sendo_02() {
        // ciclo de 10 (0..9); a faixa 9 toca agora e é a "01" da volta nova.
        assertEquals(2, queueNumber(QueueKind.NEXT_LAP, 10, 10))
        assertEquals(3, queueNumber(QueueKind.NEXT_LAP, 11, 10))
    }

    @Test fun mesma_numeracao_da_linha_proxima_do_now_playing() {
        // Mesma conta de nextLineText(ui): nextIndex - cycleSize + 1, mostrado como +1.
        val cycle = 10
        val next = 10
        val nowPlayingShown = (next - cycle + 1) + 1
        assertEquals(nowPlayingShown, queueNumber(QueueKind.NEXT_LAP, next, cycle))
    }

    @Test fun ui_reaproveita_a_mesma_lista_de_fila() {
        val q = (1L..700L).map { QueueEntry(it, null) }
        val p = PlayerState(queue = q.map { it.id }, index = 3, positionMs = 123)
        val a = buildPlayerUi(p, q)
        val b = buildPlayerUi(p.copy(positionMs = 456), q)
        assertSame(a.queue, b.queue) // posição nova não reconstrói as 700 entradas
        assertEquals(456, b.positionMs)
    }

    @Test fun totais_sem_alocar_batem_com_a_soma_do_ciclo() {
        val ui = PlayerUi(
            queue = listOf(QueueEntry(1, null), QueueEntry(2, null), QueueEntry(3, null)),
            index = 1, cycleSize = 2,
        )
        assertEquals(0L, ui.totalMs)
        assertEquals(0L, ui.remainingAt(0))
    }
}
