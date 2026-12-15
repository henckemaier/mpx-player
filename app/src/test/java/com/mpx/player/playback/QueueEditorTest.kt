package com.mpx.player.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSourceFactory
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.Future
import kotlin.random.Random

/** 1.8 M3: edição da fila (tocar a seguir, adicionar, remover, arrastar, limpar, reembaralhar) + DESFAZER. */
@RunWith(AndroidJUnit4::class)
class QueueEditorTest {

    private lateinit var player: ExoPlayer
    private lateinit var ed: QueueEditor
    private var transitions = 0

    @Before fun setUp() {
        player = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setClock(FakeClock(true)).setMediaSourceFactory(FakeMediaSourceFactory()).build()
        QueueEngine(player, Random(3)).attach()
        ed = QueueEditor(player, Random(5))
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { transitions++ }
        })
    }

    @After fun tearDown() = player.release()

    private fun settle() = repeat(5) { shadowOf(Looper.getMainLooper()).idle() }
    private fun item(id: Int) = trackMediaItem(id.toLong(), Uri.parse("fake://$id"), "T$id", "A", "B", 1)
    private fun ids() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId.toInt() }
    private fun cur() = player.currentMediaItem!!.mediaId.toInt()

    private fun load(n: Int, start: Int = 0) {
        player.setMediaItems((1..n).map { item(it).withKeys(it - 1.0, 0) }, start, 0)
        player.prepare(); TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY); settle()
    }

    @Test fun `TOCAR A SEGUIR entra logo depois da atual, tambem na ordem original (desligar o shuffle)`() {
        load(8, start = 2)
        player.shuffleModeEnabled = true; settle()
        val e = ed.playNext(listOf(item(50)))!!; settle()
        assertEquals("> TOCA A SEGUIR: T50", e.text)
        assertEquals(50, ids()[player.currentMediaItemIndex + 1])
        player.shuffleModeEnabled = false; settle()
        assertEquals(listOf(1, 2, 3, 50, 4, 5, 6, 7, 8), ids())
        assertEquals(3, cur())
    }

    @Test fun `TOCAR A SEGUIR com varias mantem a ordem delas e DESFAZER tira so elas`() {
        load(5, start = 1)
        val e = ed.playNext(listOf(item(60), item(61), item(62)))!!; settle()
        assertEquals(listOf(1, 2, 60, 61, 62, 3, 4, 5), ids())
        e.undo!!(); settle()
        assertEquals(listOf(1, 2, 3, 4, 5), ids())
    }

    @Test fun `ADICIONAR A FILA vai p o fim com POS e DESFAZER`() {
        load(6)
        val e = ed.addToQueue(listOf(item(70)))!!; settle()
        assertEquals("> ADICIONADA À FILA (POS 07)", e.text)
        assertEquals(70, ids().last())
        e.undo!!(); settle()
        assertEquals((1..6).toList(), ids())
    }

    @Test fun `ADICIONAR com REPEAT ALL e shuffle entra antes da proxima volta anexada`() {
        load(5)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(4) {
            player.play(); TestPlayerRunHelper.runUntilPositionDiscontinuity(player, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
            player.pause(); settle()
        }
        assertEquals(9, player.mediaItemCount) // ciclo 5 + volta anexada 4
        ed.addToQueue(listOf(item(80))); settle()
        assertEquals(80, ids()[5])
        assertEquals(6, cycleEndOf(List(player.mediaItemCount) { player.getMediaItemAt(it).lap() }, player.currentMediaItemIndex))
    }

    @Test fun `REMOVER e DESFAZER - a atual nao sai`() {
        load(6, start = 2)
        assertNull(ed.removeAt(2))
        val e = ed.removeAt(4)!!; settle()
        assertEquals("> REMOVIDA: T5", e.text)
        assertEquals(listOf(1, 2, 3, 4, 6), ids())
        e.undo!!(); settle()
        assertEquals((1..6).toList(), ids())
        assertEquals(3, cur())
    }

    @Test fun `ARRASTAR e TOCAR A SEGUIR na QUEUE (de antes e de depois da atual)`() {
        load(6, start = 2)
        ed.move(5, 3); settle()
        assertEquals(listOf(1, 2, 3, 6, 4, 5), ids())
        ed.move(2, 0); settle() // atual não se move
        assertEquals(listOf(1, 2, 3, 6, 4, 5), ids())
        val e = ed.moveToNext(5)!!; settle()
        assertEquals(listOf(1, 2, 3, 5, 6, 4), ids())
        e.undo!!(); settle()
        assertEquals(listOf(1, 2, 3, 6, 4, 5), ids())
        ed.moveToNext(0); settle()
        assertEquals(listOf(2, 3, 1, 6, 4, 5), ids())
        assertEquals(3, cur())
    }

    @Test fun `LIMPAR com DESFAZER nao corta a atual`() {
        load(7, start = 3)
        val t0 = transitions
        val e = ed.clear()!!; settle()
        assertEquals(listOf(4), ids())
        e.undo!!(); settle()
        assertEquals((1..7).toList(), ids())
        assertEquals(4, cur())
        assertEquals(t0, transitions)
    }

    @Test fun `REEMBARALHAR so com shuffle, com DESFAZER`() {
        load(9)
        assertNull(ed.reshuffle())
        player.shuffleModeEnabled = true; settle()
        val before = ids()
        val e = ed.reshuffle()!!; settle()
        assertEquals(before[0], ids()[0])
        assertEquals(before.toSet(), ids().toSet())
        e.undo!!(); settle()
        assertEquals(before, ids())
    }

    @Test fun `fila vazia - TOCAR A SEGUIR vira a fila`() {
        val e = ed.playNext(listOf(item(1), item(2)))!!; settle()
        assertEquals(listOf(1, 2), ids())
        assertTrue(e.text.startsWith("> ADICIONADAS"))
    }

    private fun <T> Future<T>.await(): T {
        repeat(200) { settle(); if (isDone) return get(); Thread.sleep(5) }
        error("future nao completou")
    }

    @Test fun `pelo MediaController - itens sem URI local sao resolvidos e chegam com chave`() {
        load(4, start = 1)
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val session = MediaSession.Builder(ctx, player).setId("ed").setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(
                mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
            ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(resolveLocalUris(mediaItems))
        }).build()
        val c = MediaController.Builder(ctx, session.token).buildAsync().await()
        try {
            val e = QueueEditor(c).playNext(listOf(item(90)))!!
            settle()
            assertEquals(listOf(1, 2, 90, 3, 4), ids())
            val m = player.getMediaItemAt(2)
            assertNotNull(m.localConfiguration)
            assertTrue(m.ord() > 1.0 && m.ord() < 2.0)
            e.undo!!(); settle()
            assertEquals(listOf(1, 2, 3, 4), ids())
        } finally {
            c.release(); session.release()
        }
    }
}
