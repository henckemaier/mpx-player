package com.mpx.player.ui

import com.mpx.player.model.Track
import com.mpx.player.playback.PlayerState
import com.mpx.player.playback.RepeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A1/A15: a fila da UI tem o MESMO tamanho/ordem da do player; index e nextIndex valem direto. JVM puro. */
class PlayerUiBuildTest {

    /** Track sem Uri/Android: so id e duracao importam aqui (Unsafe + reflexao, igual ao UpdateVersionTest). */
    private fun track(id: Long, dur: Long = 100_000): Track {
        val unsafeCls = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeCls.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val t = unsafeCls.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Track::class.java) as Track
        fun set(name: String, v: Any) = Track::class.java.getDeclaredField(name).apply { isAccessible = true }.set(t, v)
        set("id", id); set("durationMs", dur)
        return t
    }

    private fun lib(vararg ids: Long): (Long) -> Track? {
        val m = ids.associateWith { track(it) }
        return { m[it] }
    }

    @Test fun `A1 faixa ausente DEPOIS da atual nao desalinha o indice (cenario do relatorio)`() {
        val ui = buildPlayerUi(PlayerState(queue = listOf(1, 2, 3, 4), index = 3), lib(1, 3, 4))   // id 2 apagado
        assertEquals(4, ui.queue.size)                                  // nao filtra
        assertEquals(3, ui.index)
        assertEquals(4L, ui.queue[ui.index].id)
        assertEquals(4L, ui.current?.id)
        assertTrue("TRK ${ui.index + 1}/${ui.queue.size}", ui.index + 1 <= ui.queue.size)
    }

    @Test fun `A1c faixa ausente ANTES da atual destaca a faixa certa`() {
        val ui = buildPlayerUi(PlayerState(queue = listOf(1, 2, 3, 4), index = 2), lib(1, 3, 4))   // tocando id 3
        assertEquals(3L, ui.queue[ui.index].id)
        assertEquals(3L, ui.current?.id)
    }

    @Test fun `entrada ausente vira QueueEntry com track nulo e id preservado`() {
        val ui = buildPlayerUi(PlayerState(queue = listOf(1, 2, 3), index = 0), lib(1, 3))
        assertEquals(listOf(1L, 2L, 3L), ui.queue.map { it.id })
        assertNull(ui.queue[1].track)
        assertEquals(1L, ui.queue[0].track?.id)
    }

    @Test fun `faixa atual ausente da biblioteca gera current nulo mas index valido`() {
        val ui = buildPlayerUi(PlayerState(queue = listOf(1, 2, 3), index = 1), lib(1, 3))
        assertNull(ui.current)
        assertEquals(1, ui.index)
    }

    @Test fun `fila vazia`() {
        val ui = buildPlayerUi(PlayerState(), lib())
        assertTrue(ui.queue.isEmpty()); assertEquals(-1, ui.index); assertEquals(-1, ui.nextIndex); assertNull(ui.current)
    }

    @Test fun `index fora do intervalo vira menos um`() {
        assertEquals(-1, buildPlayerUi(PlayerState(queue = listOf(1, 2), index = 5), lib(1, 2)).index)
        assertEquals(-1, buildPlayerUi(PlayerState(queue = listOf(1, 2), index = -1), lib(1, 2)).index)
    }

    @Test fun `A15 nextIndex vem do player (shuffle e repeat all inclusos) e e validado`() {
        val q = listOf(10L, 20L, 30L, 40L)
        assertEquals(2, buildPlayerUi(PlayerState(queue = q, index = 0, nextIndex = 2, shuffle = true), lib(10, 20, 30, 40)).nextIndex)
        // REPEAT ALL na ultima: a proxima e a 0
        assertEquals(0, buildPlayerUi(PlayerState(queue = q, index = 3, nextIndex = 0, repeat = RepeatMode.ALL), lib(10, 20, 30, 40)).nextIndex)
        // fim da fila (repeat OFF): -1
        assertEquals(-1, buildPlayerUi(PlayerState(queue = q, index = 3, nextIndex = -1), lib(10, 20, 30, 40)).nextIndex)
        // lixo fora do intervalo nao vaza p/ a UI
        assertEquals(-1, buildPlayerUi(PlayerState(queue = q, index = 0, nextIndex = 9), lib(10, 20, 30, 40)).nextIndex)
    }

    @Test fun `campos do player sao repassados`() {
        val p = PlayerState(queue = listOf(1), index = 0, isPlaying = true, positionMs = 1234, durationMs = 5000,
            shuffle = true, repeat = RepeatMode.ONE, sourceLabel = "LIB", error = "ERRO")
        val ui = buildPlayerUi(p, lib(1))
        assertTrue(ui.isPlaying); assertEquals(1234, ui.positionMs); assertEquals(5000, ui.durationMs)
        assertTrue(ui.shuffle); assertEquals(RepeatMode.ONE, ui.repeat); assertEquals("LIB", ui.sourceLabel); assertEquals("ERRO", ui.error)
    }

    @Test fun `duracao cai na da faixa quando o player ainda nao sabe`() {
        val ui = buildPlayerUi(PlayerState(queue = listOf(1), index = 0, durationMs = 0), { track(it, 77_000) })
        assertEquals(77_000, ui.durationMs)
    }

    @Test fun `remainingMs conta ausentes como zero e nunca fica negativo com index valido`() {
        val ui = buildPlayerUi(PlayerState(queue = listOf(1, 2, 3), index = 0, positionMs = 30_000), lib(1, 3))   // 2 ausente
        assertEquals(100_000 + 100_000 - 30_000, ui.remainingMs)
    }

    @Test fun `totalMs ignora ausentes`() {
        assertEquals(200_000, buildPlayerUi(PlayerState(queue = listOf(1, 2, 3), index = 0), lib(1, 3)).totalMs)
    }

    @Test fun `remainingMs com index fora do intervalo nao e negativo`() {
        val ui = buildPlayerUi(PlayerState(queue = listOf(1, 2), index = 9, positionMs = 1000), lib(1, 2))
        assertTrue("remaining=${ui.remainingMs}", ui.remainingMs >= 0)
    }

    @Test fun `fila grande 800 faixas com buracos mantem alinhamento item a item`() {
        val ids = (1L..800L).toList()
        val present = ids.filter { it % 7 != 0L }.toLongArray()          // ~114 ausentes
        val look = lib(*present)
        for (idx in listOf(0, 6, 7, 399, 700, 799)) {
            val ui = buildPlayerUi(PlayerState(queue = ids, index = idx, nextIndex = (idx + 1) % 800), look)
            assertEquals(800, ui.queue.size)
            assertEquals(idx, ui.index)
            assertEquals(ids[idx], ui.queue[ui.index].id)
            assertEquals(ids[(idx + 1) % 800], ui.queue[ui.nextIndex].id)
            ui.queue.forEachIndexed { i, e -> assertEquals(ids[i], e.id); assertEquals(ids[i] % 7 == 0L, e.track == null) }
        }
    }
}
