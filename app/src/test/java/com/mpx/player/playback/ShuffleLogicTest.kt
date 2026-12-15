package com.mpx.player.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A2 (shouldSkipOnError, limite), A10/E25 (crossfadeTarget). JVM puro. */
class ShuffleLogicTest {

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

}
