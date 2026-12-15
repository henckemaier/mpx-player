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
        p.repeatMode = Player.REPEAT_MODE_ONE
        p.repeatMode = Player.REPEAT_MODE_ALL
        // onEvents chega por mensagem do player (relógio falso): espera ela e o debounce.
        androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil {
            ts.advanceTimeBy(20); ts.runCurrent(); saved.isNotEmpty()
        }
        ts.advanceTimeBy(500); ts.runCurrent(); settle()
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

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `S-M2-2 - restauracao podada nao apaga do arquivo as faixas ausentes ate a fila mudar`() {
        val saved = SavedQueue((1L..6L).map { com.mpx.player.data.SavedEntry(it, it - 1.0) }, 3, 777, false, 0, "/x", 0)
        // SD desmontado: 2 e 5 não foram achadas agora.
        val r = restoreQueue(saved, listOf(1L, 3L, 4L, 6L).associateWith { info(it) })!!
        assertTrue(r.pruned)
        val p = newPlayer()
        val ts = kotlinx.coroutines.test.TestScope()
        val out = mutableListOf<SavedQueue>()
        val sv = QueueSaver(p, ts, { 5L }, { out += it }, debounceMs = 10)
        sv.attach()
        p.setMediaItems(r.items, r.index, r.positionMs); sv.keepMissingFrom(r)
        androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil {
            ts.advanceTimeBy(20); ts.runCurrent(); out.isNotEmpty()
        }
        // Grava o arquivo ORIGINAL (6 faixas), com o índice apontando p/ a mesma faixa (4).
        assertEquals((1L..6L).toList(), out.last().items.map { it.id })
        assertEquals(4L, out.last().items[out.last().index].id)
        // O usuário mexe na fila: a partir daí vale a fila real.
        p.removeMediaItem(0)
        androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil {
            ts.advanceTimeBy(20); ts.runCurrent(); out.last().items.size == 3
        }
        assertEquals(listOf(3L, 4L, 6L), out.last().items.map { it.id })
        sv.detach()
    }

    @Test fun `S-M2-3 - tique periodico pula se so a posicao andou pouco`() {
        val a = SavedQueue(listOf(com.mpx.player.data.SavedEntry(1)), 0, 10_000, false, 0, "", 1)
        assertTrue(onlySmallPositionChange(a, a.copy(positionMs = 25_000, savedAt = 2), 30_000))
        assertTrue(!onlySmallPositionChange(a, a.copy(positionMs = 45_000), 30_000))
        assertTrue(!onlySmallPositionChange(a, a.copy(index = 0, shuffle = true, positionMs = 11_000), 30_000))
        assertTrue(!onlySmallPositionChange(null, a, 30_000))
    }

    @Test fun `S-M2-5 - foto final ao fechar o app com fila restaurada podada guarda as faixas ausentes`() {
        val saved = SavedQueue((1L..5L).map { com.mpx.player.data.SavedEntry(it, it - 1.0) }, 2, 4_000, true, 2, "/y", 0)
        val r = restoreQueue(saved, listOf(1L, 3L, 5L).associateWith { info(it) })!! // SD parcial: 2 e 4 ausentes
        val p = newPlayer()
        val sv = QueueSaver(p, scope, { 9L }, { })
        p.setMediaItems(r.items, r.index, r.positionMs); sv.keepMissingFrom(r); settle()
        // Usuário fecha o app sem mexer na fila: onTaskRemoved/onDestroy -> finalSnapshot.
        val fin = sv.finalSnapshot()!!
        assertEquals((1L..5L).toList(), fin.items.map { it.id })
        assertEquals(3L, fin.items[fin.index].id)
        // Desligado (restauração em andamento) não grava nada.
        sv.enabled = false
        assertNull(sv.finalSnapshot())
        // Depois de mexer na fila, a foto final é a fila real.
        sv.enabled = true
        p.removeMediaItem(2); settle()
        assertEquals(listOf(1L, 3L), sv.finalSnapshot()!!.items.map { it.id })
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `N-1 - pausar grava ja (sem esperar o debounce), para force-stop logo depois`() {
        val p = newPlayer()
        val ts = kotlinx.coroutines.test.TestScope()
        val out = mutableListOf<SavedQueue>()
        val sv = QueueSaver(p, ts, { 1L }, { out += it }, debounceMs = 60_000)
        sv.attach()
        p.setMediaItems((1L..3L).map { item(it, it.toDouble()) })
        p.prepare(); TestPlayerRunHelper.runUntilPlaybackState(p, Player.STATE_READY)
        p.play()
        androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil { p.isPlaying }
        out.clear()
        p.pause()
        androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil { ts.runCurrent(); out.isNotEmpty() }
        assertEquals(listOf(1L, 2L, 3L), out.last().items.map { it.id }) // debounce de 60 s NÃO foi esperado
        sv.detach()
    }
}
