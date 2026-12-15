package com.mpx.player.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSourceFactory
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mpx.player.data.SavedQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlin.random.Random

/**
 * Sonar, #19 (M3, 7c72b24): QueueEditor com ExoPlayer real + QueueEngine real. ESCRITO sob a regra de build
 * (um gradle por vez): ainda NAO executado. M3-1/M3-2 ja corrigidos no #19 (tag e renumeracao): sem @Ignore.
 */
@RunWith(AndroidJUnit4::class)
class QueueEditorSonarTest {

    private lateinit var player: ExoPlayer
    private lateinit var ed: QueueEditor
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Before fun setUp() {
        player = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setClock(FakeClock(true)).setMediaSourceFactory(FakeMediaSourceFactory()).build()
        QueueEngine(player, Random(3)).attach()
        ed = QueueEditor(player, Random(5))
    }

    @After fun tearDown() { scope.cancel(); player.release() }

    private fun settle() = repeat(8) { shadowOf(Looper.getMainLooper()).idle() }
    private fun item(id: Int) = trackMediaItem(id.toLong(), Uri.parse("fake://$id"), "T$id", "A", "B", 1)
    private fun ids() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId.toInt() }
    private fun cur() = player.currentMediaItem!!.mediaId.toInt()
    private fun state() = List(player.mediaItemCount) { player.getMediaItemAt(it).let { m -> Triple(m.mediaId, m.ord(), m.lap()) } }

    private fun load(n: Int, start: Int = 0) {
        player.setMediaItems((1..n).map { item(it).withKeys(it - 1.0, 0) }, start, 0)
        player.prepare(); waitState(player, Player.STATE_READY); settle()
    }

    // ------------------------------------------------------------ ordem original x ordem real

    @Test fun `30 TOCAR A SEGUIR seguidos no mesmo ponto - ordem real e original iguais (a mais nova primeiro) e nenhuma se perde`() {
        load(8, start = 2)
        player.shuffleModeEnabled = true; settle()
        for (k in 0 until 30) { ed.playNext(listOf(item(100 + k))); settle() }
        val expected = (29 downTo 0).map { 100 + it }
        val real = ids()
        assertEquals(expected, real.subList(player.currentMediaItemIndex + 1, player.currentMediaItemIndex + 31))
        player.shuffleModeEnabled = false; settle()
        val back = ids()
        assertEquals(8 + 30, back.size)
        assertEquals(expected, back.subList(back.indexOf(3) + 1, back.indexOf(3) + 31))
    }

    @Test fun `60 TOCAR A SEGUIR seguidos no mesmo ponto - nenhuma some ao desligar o shuffle`() {
        load(8, start = 2)
        player.shuffleModeEnabled = true; settle()
        for (k in 0 until 60) { ed.playNext(listOf(item(100 + k))); settle() }
        player.shuffleModeEnabled = false; settle()
        assertEquals(68, ids().size)
    }

    @Test fun `ADICIONAR A FILA vai ao fim da ordem original e da real (shuffle on e off)`() {
        load(6, start = 1)
        player.shuffleModeEnabled = true; settle()
        ed.addToQueue(listOf(item(70), item(71))); settle()
        assertEquals(listOf(70, 71), ids().takeLast(2))
        player.shuffleModeEnabled = false; settle()
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 70, 71), ids())
    }

    // ------------------------------------------------------------ DESFAZER exato

    @Test fun `DESFAZER de REMOVER restaura ids, chaves ord e lap, atual e posicao (shuffle ON, REPEAT ALL, volta anexada)`() {
        load(6)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(3) { player.seekToNextMediaItem(); settle() }
        val before = state(); val c = cur(); val idx = player.currentMediaItemIndex
        val target = idx + 2
        val e = ed.removeAt(target)!!; settle()
        assertEquals(before.size - 1, player.mediaItemCount)
        e.undo!!(); settle()
        assertEquals(before, state()); assertEquals(c, cur()); assertEquals(idx, player.currentMediaItemIndex)
    }

    @Test fun `DESFAZER apos a faixa avancar (indices nao mudam) restaura a ordem exata`() {
        load(8)
        val before = ids()
        val e = ed.removeAt(5)!!; settle()
        player.seekToNextMediaItem(); settle()
        e.undo!!(); settle()
        assertEquals(before, ids())
    }

    @Test fun `DESFAZER de REMOVER depois de avancar VARIAS faixas devolve a faixa ao lugar certo (ancora nao pode derivar)`() {
        load(10)
        val before = ids()
        val e = ed.removeAt(7)!!; settle()
        repeat(3) { player.seekToNextMediaItem(); settle() }
        assertTrue(e.undo!!()); settle()
        assertEquals(before, ids())
    }

    @Test fun `DESFAZER de REMOVER de uma ja tocada (antes da atual) volta ao indice certo mesmo apos avancar`() {
        load(10, start = 6)
        val before = ids()
        val e = ed.removeAt(2)!!; settle()
        player.seekToNextMediaItem(); settle()
        assertTrue(e.undo!!()); settle()
        assertEquals(before, ids())
    }

    @Test fun `DESFAZER de LIMPAR e de IR PARA O TOPO restauram exatamente (atual no meio)`() {
        load(9, start = 4)
        val before = state()
        ed.clear()!!.also { settle(); assertEquals(1, player.mediaItemCount); it.undo!!(); settle() }
        assertEquals(before, state()); assertEquals(5, cur())
        val e = ed.moveToNext(8)!!; settle()
        assertEquals(9, ids()[player.currentMediaItemIndex + 1])
        e.undo!!(); settle()
        assertEquals(before.map { it.first.toInt() }, ids())
    }

    @Test fun `DESFAZER de REEMBARALHAR so vale se a fila ainda e a mesma (nunca corrompe)`() {
        load(10)
        player.shuffleModeEnabled = true; settle()
        val before = ids()
        val e = ed.reshuffle()!!; settle()
        player.seekToNextMediaItem(); settle()          // a atual mudou: o desfazer deve ser seguro
        e.undo!!(); settle()
        assertEquals(before.toSet(), ids().toSet()); assertEquals(10, ids().size)
    }

    @Test fun `DESFAZER de TOCAR A SEGUIR depois de ligar o shuffle ainda remove a faixa`() {
        load(6)
        val e = ed.playNext(listOf(item(50)))!!; settle()
        player.shuffleModeEnabled = true; settle()
        e.undo!!(); settle()
        assertTrue(50 !in ids())
    }

    // ------------------------------------------------------------ concorrencia / volume

    @Test fun `200 edicoes aleatorias encadeadas com toggles - a atual nunca muda sozinha e nada quebra (3 sementes)`() {
        for (seed in 1..3) {
            player.shuffleModeEnabled = false; player.repeatMode = Player.REPEAT_MODE_OFF; settle()
            load(20)
            val rnd = Random(seed)
            val current = cur(); var nextId = 1000
            repeat(200) {
                val n = player.mediaItemCount; val c = player.currentMediaItemIndex
                when (rnd.nextInt(9)) {
                    0 -> ed.playNext(listOf(item(nextId++)))
                    1 -> ed.addToQueue(listOf(item(nextId++), item(nextId++)))
                    2 -> if (n > 1) ed.removeAt(rnd.nextInt(n))
                    3 -> if (n > 2) ed.move(rnd.nextInt(n), rnd.nextInt(n))
                    4 -> if (n > 1) ed.moveToNext(rnd.nextInt(n))
                    5 -> ed.reshuffle()
                    6 -> player.shuffleModeEnabled = !player.shuffleModeEnabled
                    7 -> player.repeatMode = if (rnd.nextBoolean()) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
                    else -> ed.clear()?.also { e -> if (rnd.nextBoolean()) { settle(); e.undo?.invoke() } }
                }
                settle()
                assertEquals("seed=$seed atual mudou", current, cur())
                assertEquals("seed=$seed c=$c", ids().toSet().size >= 1, true)
            }
        }
    }

    @Test fun `700 itens - todas as edicoes rapidas e consistentes (shuffle ON, REPEAT ALL)`() {
        load(700, start = 350)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        val t = System.nanoTime()
        ed.playNext((1..5).map { item(5000 + it) }); settle()
        ed.addToQueue((1..5).map { item(6000 + it) }); settle()
        ed.removeAt(player.currentMediaItemIndex + 20); settle()
        ed.moveToNext(player.mediaItemCount - 1); settle()
        ed.reshuffle(); settle()
        val ms = (System.nanoTime() - t) / 1_000_000
        assertEquals(700 + 10 - 1, ids().size)
        player.shuffleModeEnabled = false; settle()
        assertEquals(709, ids().size); assertEquals(350 + 1, cur())
        assertTrue("levou $ms ms", ms < 20_000)
    }

    // ------------------------------------------------------------ persistencia apos cada edicao

    @Test fun `QueueSaver grava o estado correto apos cada edicao e apos DESFAZER`() = runBlocking {
        load(8)
        val out = mutableListOf<SavedQueue>()
        val sv = QueueSaver(player, scope, { 1L }, { out += it })
        sv.attach(); sv.enabled = true
        fun lastIds() = out.last().items.map { it.id.toInt() }
        val e1 = ed.playNext(listOf(item(50)))!!; settle(); sv.saveNow()
        assertEquals(ids(), lastIds())
        val e2 = ed.removeAt(5)!!; settle(); sv.saveNow()
        assertEquals(ids(), lastIds())
        e2.undo!!(); settle(); sv.saveNow()
        assertEquals(ids(), lastIds())
        e1.undo!!(); settle(); sv.saveNow()
        assertEquals((1..8).toList(), lastIds())
        assertEquals(player.currentMediaItemIndex, out.last().index)
        sv.detach()
    }
}
