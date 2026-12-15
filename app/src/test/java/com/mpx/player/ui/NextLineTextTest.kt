package com.mpx.player.ui

import com.mpx.player.playback.RepeatMode
import com.mpx.player.ui.screens.nextLineText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextLineTextTest {
    private fun line(
        size: Int = 5, shuffle: Boolean = false, repeat: RepeatMode = RepeatMode.OFF,
        next: Int = 2, track: Pair<String, String>? = "Signal Decay" to "Null Sector",
    ) = nextLineText(size, shuffle, repeat, next, track)

    @Test fun filaVaziaNaoMostra() = assertNull(line(size = 0, next = -1, track = null))

    @Test fun normal() = assertEquals("▸ PRÓXIMA: 03 SIGNAL DECAY - NULL SECTOR", line())

    // 1.8: a fila é a ordem real, então com shuffle a PRÓXIMA mostra o nome de verdade.
    @Test fun shuffleLigado() = assertEquals("▸ PRÓXIMA: 03 SIGNAL DECAY - NULL SECTOR", line(shuffle = true))

    @Test fun repeatUm() = assertEquals("▸ PRÓXIMA: REPETE ESTA FAIXA", line(repeat = RepeatMode.ONE))

    @Test fun repeatUmPrevaleceComShuffle() = assertEquals("▸ PRÓXIMA: REPETE ESTA FAIXA", line(shuffle = true, repeat = RepeatMode.ONE))

    @Test fun fimDaFila() = assertEquals("▸ PRÓXIMA: — FIM DA FILA", line(next = -1, track = null))

    @Test fun repeatAllNaUltimaApontaParaZero() =
        assertEquals("▸ PRÓXIMA: 01 SIGNAL DECAY - NULL SECTOR", line(repeat = RepeatMode.ALL, next = 0))

    @Test fun arquivoAusente() = assertEquals("▸ PRÓXIMA: 03 <ARQUIVO AUSENTE>", line(track = null))
}
