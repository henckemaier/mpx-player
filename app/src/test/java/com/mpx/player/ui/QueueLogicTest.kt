package com.mpx.player.ui

import com.mpx.player.playback.RepeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueLogicTest {
    @Test fun contagens_meio_da_fila() {
        assertEquals(QueueCounts(4, 37, 0), queueCounts(index = 4, queueSize = 42, cycleSize = 42))
    }

    @Test fun contagens_com_proxima_volta() {
        // 10 faixas no ciclo, 10 na próxima volta; atual = 3.
        assertEquals(QueueCounts(3, 6, 10), queueCounts(3, 20, 10))
    }

    @Test fun contagens_sem_atual_ou_na_ultima() {
        assertEquals(QueueCounts(0, 5, 0), queueCounts(-1, 5, 5))
        assertEquals(QueueCounts(4, 0, 0), queueCounts(4, 5, 5))
        assertEquals(QueueCounts(0, 0, 0), queueCounts(-1, 0, 0))
    }

    @Test fun contagens_com_ciclo_invalido_vira_fila_toda() {
        assertEquals(QueueCounts(1, 3, 0), queueCounts(1, 5, 99))
    }

    @Test fun linhas_recolhidas() {
        val rows = buildQueueRows(index = 2, queueSize = 5, cycleSize = 5, playedExpanded = false)
        assertEquals(
            listOf(
                QueueRow.PlayedHeader(2, false),
                QueueRow.Track(2, QueueKind.NOW),
                QueueRow.Divider("A SEGUIR", 2),
                QueueRow.Track(3, QueueKind.UP_NEXT),
                QueueRow.Track(4, QueueKind.UP_NEXT),
            ),
            rows,
        )
    }

    @Test fun linhas_expandidas_e_proxima_volta() {
        val rows = buildQueueRows(index = 1, queueSize = 5, cycleSize = 3, playedExpanded = true)
        assertEquals(QueueRow.PlayedHeader(1, true), rows[0])
        assertEquals(QueueRow.Track(0, QueueKind.PLAYED), rows[1])
        assertEquals(QueueRow.Track(1, QueueKind.NOW), rows[2])
        assertEquals(QueueRow.Divider("A SEGUIR", 1), rows[3])
        assertEquals(QueueRow.Track(2, QueueKind.UP_NEXT), rows[4])
        assertEquals(QueueRow.Divider("PRÓXIMA VOLTA", 2), rows[5])
        assertEquals(QueueRow.Track(4, QueueKind.NEXT_LAP), rows[7])
        assertEquals(8, rows.size)
    }

    @Test fun fila_vazia_nao_tem_linhas() {
        assertTrue(buildQueueRows(-1, 0, 0, true).isEmpty())
    }

    @Test fun chaves_sao_unicas_mesmo_com_id_repetido_e_estaveis() {
        val k = queueKeys(listOf(7, 8, 7, 7))
        assertEquals(listOf("7#0", "8#0", "7#1", "7#2"), k)
        assertEquals(4, k.toSet().size)
        // Mover o item 8 para o fim não muda as chaves das demais ocorrências do 7.
        val moved = queueKeys(listOf(7, 7, 7, 8))
        assertEquals("7#1", moved[1])
        assertEquals("8#0", moved[3])
    }

    @Test fun chave_das_linhas() {
        val keys = queueKeys(listOf(5, 6))
        assertEquals("t:6#0", queueRowKey(QueueRow.Track(1, QueueKind.UP_NEXT), keys))
        assertEquals("hdr:A SEGUIR", queueRowKey(QueueRow.Divider("A SEGUIR", 1), keys))
        assertEquals("hdr:played", queueRowKey(QueueRow.PlayedHeader(1, false), keys))
    }

    @Test fun cabecalho() {
        assertEquals("FILA: 42 FAIXAS · SHUFFLE ON · REPEAT ALL", queueHeaderLine(42, true, RepeatMode.ALL))
        assertEquals("FILA: 1 FAIXA · SHUFFLE OFF · REPEAT OFF", queueHeaderLine(1, false, RepeatMode.OFF))
        assertEquals("FILA: 3 FAIXAS · SHUFFLE OFF · REPEAT ONE", queueHeaderLine(3, false, RepeatMode.ONE))
    }

    @Test fun arraste_fica_na_propria_secao() {
        // atual=2, ciclo=6, fila=9: A SEGUIR = 3..5, PRÓXIMA VOLTA = 6..8
        assertEquals(3..5, dragRange(4, 2, 9, 6))
        assertEquals(6..8, dragRange(7, 2, 9, 6))
        assertTrue(dragRange(2, 2, 9, 6).isEmpty()) // atual
        assertTrue(dragRange(1, 2, 9, 6).isEmpty()) // já tocada
        assertTrue(dragRange(9, 2, 9, 6).isEmpty()) // fora
    }

    @Test fun destino_do_arraste_e_preso() {
        val r = 3..5
        assertEquals(5, dragTarget(3, 10, r))
        assertEquals(3, dragTarget(4, -10, r))
        assertEquals(5, dragTarget(4, 1, r))
        assertEquals(4, dragTarget(4, 0, r))
        assertEquals(4, dragTarget(4, 3, IntRange.EMPTY))
    }

    @Test fun passo_para_leitor_de_tela() {
        val r = 3..5
        assertNull(stepTarget(3, -1, r))
        assertNull(stepTarget(5, 1, r))
        assertEquals(3, stepTarget(4, -1, r))
        assertEquals(5, stepTarget(4, 1, r))
        assertNull(stepTarget(1, 1, r))
    }
}
