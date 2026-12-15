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
import com.mpx.player.data.QueueCodec
import com.mpx.player.data.QueueTrackInfo
import com.mpx.player.data.SavedQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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

/** 1.8 M2 (A11): foto da fila -> JSON -> restauração, gravação com debounce e retomada pela sessão. */
@RunWith(AndroidJUnit4::class)
class QueuePersistenceTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val players = mutableListOf<ExoPlayer>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Before fun setUp() = Unit
    @After fun tearDown() { scope.cancel(); players.forEach { it.release() } }

    private fun newPlayer(): ExoPlayer = TestExoPlayerBuilder(ctx).setClock(FakeClock(true))
        .setMediaSourceFactory(FakeMediaSourceFactory()).build().also { players += it }

    private fun settle() = repeat(10) { shadowOf(Looper.getMainLooper()).idle() }
    private fun ids(p: Player) = List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId.toLong() }

    private fun info(id: Long) = QueueTrackInfo(id, Uri.parse("fake://$id"), "T$id", "A", "B", 1L)
    private fun item(id: Long, ord: Double) = trackMediaItem(id, Uri.parse("fake://$id"), "T$id", "A", "B", 1L).withKeys(ord, 0)

    @Test fun `fila embaralhada sobrevive - ordem real, atual, posicao, modos, rotulo e a ordem original`() {
        val p1 = newPlayer()
        val e1 = QueueEngine(p1, Random(7)).also { it.attach() }
        p1.playlistMetadata = labelMetadata("/playlists/rock")
        p1.setMediaItems((1L..8L).map { item(it, it - 1.0) }, 2, 0)
        p1.prepare(); TestPlayerRunHelper.runUntilPlaybackState(p1, Player.STATE_READY); settle()
        p1.repeatMode = Player.REPEAT_MODE_ALL
        p1.shuffleModeEnabled = true; settle()
        p1.seekTo(4, 1234); settle()
        val order = ids(p1)
        val snap = p1.snapshotQueue(99L)!!
        e1.detach()

        // Arquivo (codec real) e a faixa 5 apagada da biblioteca enquanto o app estava fechado.
        val back = QueueCodec.fromJson(QueueCodec.toJson(snap))!!
        val tracks = (1L..8L).filter { it != 5L }.associateWith { info(it) }
        val r = restoreQueue(back, tracks)!!

        val p2 = newPlayer()
        val e2 = QueueEngine(p2, Random(1)).also { it.attach() }
        p2.repeatMode = r.repeat
        e2.setShuffleQuietly(r.shuffle)
        p2.playlistMetadata = labelMetadata(r.label)
        p2.setMediaItems(r.items, r.index, r.positionMs)
        settle()
        assertEquals(order.filter { it != 5L }, ids(p2)) // NÃO reembaralhou
        assertTrue(p2.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, p2.repeatMode)
        assertEquals("/playlists/rock", p2.queueLabel())
        if (order[4] != 5L) {
            assertEquals(order[4], p2.currentMediaItem!!.mediaId.toLong())
            assertEquals(1234L, r.positionMs)
        }
        assertNotNull(p2.getMediaItemAt(0).localConfiguration)
        // A ordem ORIGINAL também sobreviveu (chaves): desligar volta ao álbum.
        p2.shuffleModeEnabled = false; settle()
        assertEquals((1L..8L).filter { it != 5L }, ids(p2))
    }

    @Test fun `nada sobrou da fila salva = sem restauracao`() {
        val saved = SavedQueue(listOf(com.mpx.player.data.SavedEntry(3)), 0, 0, false, 0, "", 0)
        assertNull(restoreQueue(saved, emptyMap()))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `QueueSaver grava com debounce, nao grava desligado nem fila vazia`() {
        val p = newPlayer()
        val ts = kotlinx.coroutines.test.TestScope()
        val saved = mutableListOf<SavedQueue>()
        val sv = QueueSaver(p, ts, { 1L }, { saved += it }, debounceMs = 50, periodMs = 60_000)
        sv.attach()
        sv.enabled = false
        p.setMediaItems((1L..3L).map { item(it, it.toDouble()) }); settle()
        ts.advanceTimeBy(200); ts.runCurrent()
        assertTrue(saved.isEmpty())
        sv.enabled = true
        p.repeatMode = Player.REPEAT_MODE_ONE; settle()
        p.repeatMode = Player.REPEAT_MODE_ALL; settle()
        ts.advanceTimeBy(200); ts.runCurrent()
        assertEquals(1, saved.size) // duas mudanças, uma gravação
        assertEquals(listOf(1L, 2L, 3L), saved[0].items.map { it.id })
        assertEquals(Player.REPEAT_MODE_ALL, saved[0].repeat)
        p.clearMediaItems(); settle()
        ts.advanceTimeBy(200); ts.runCurrent()
        assertEquals(1, saved.size) // vazia não sobrescreve a última fila
        sv.detach()
    }

    private fun <T> Future<T>.await(): T {
        repeat(200) { settle(); if (isDone) return get(); Thread.sleep(5) }
        error("future nao completou")
    }

    @Test fun `PLAY de um controller com o player vazio retoma a fila salva (Bluetooth e RETOMAR ULTIMA FILA)`() {
        val p = newPlayer()
        val e = QueueEngine(p).also { it.attach() }
        val r = restoreQueue(
            SavedQueue((1L..4L).map { com.mpx.player.data.SavedEntry(it, it - 1.0) }, 2, 500, true, Player.REPEAT_MODE_OFF, "/all_tracks", 0),
            (1L..4L).associateWith { info(it) },
        )!!
        val session = MediaSession.Builder(ctx, p).setId("resume").setCallback(object : MediaSession.Callback {
            override fun onPlaybackResumption(
                mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                e.setShuffleQuietly(r.shuffle)
                p.playlistMetadata = labelMetadata(r.label)
                return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(r.items, r.index, r.positionMs))
            }
        }).build()
        val c = MediaController.Builder(ctx, session.token).buildAsync().await()
        try {
            c.play()
            settle()
            assertEquals(listOf(1L, 2L, 3L, 4L), ids(p))
            assertEquals(2, p.currentMediaItemIndex)
            assertTrue(p.shuffleModeEnabled)
            assertTrue(p.playWhenReady)
            assertEquals("/all_tracks", c.playlistMetadata.title.toString())
        } finally {
            c.release(); session.release()
        }
    }

    @Test fun `itens restaurados tem URI local e chaves`() {
        val r = restoreQueue(
            SavedQueue(listOf(com.mpx.player.data.SavedEntry(9, 4.5, 2)), 0, 0, false, 0, "", 0),
            mapOf(9L to info(9)),
        )!!
        val m: MediaItem = r.items[0]
        assertEquals(Uri.parse("fake://9"), m.localConfiguration!!.uri)
        assertEquals(4.5, m.ord(), 0.0)
        assertEquals(2, m.lap())
    }
}
