package com.mpx.player.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.Future

/**
 * Sonar, 1.8 M4 (#17): regra A (TOCAR / ALEATORIO / faixa especifica) pelo caminho real
 * controller -> sessao -> QueueEngine, em TODAS as combinacoes, com e sem ciclos de looper entre o
 * comando de modo e o setMediaItems (na Binder real cada comando e uma mensagem separada).
 */
@RunWith(AndroidJUnit4::class)
class AlbumPlayModesSonarTest {

    private fun idle() = repeat(20) { shadowOf(Looper.getMainLooper()).idle() }
    private fun <T> Future<T>.await(): T {
        repeat(200) { idle(); if (isDone) return get(); Thread.sleep(5) }
        error("future nao completou")
    }

    private fun item(id: Int, ord: Double) = MediaItem.Builder()
        .setMediaId("$id")
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse("fake://$id")).build())
        .setMediaMetadata(MediaMetadata.Builder().setTitle("T$id").build())
        .build().withKeys(ord, 0)

    private enum class Cmd { TOCAR, ALEATORIO, FAIXA }

    private class Snap(val ids: List<String>, val cur: String?, val shuffle: Boolean)

    private fun scenario(preShuffle: Boolean, repeat: Int, n: Int, cmd: Cmd, interleave: Boolean, start: Int) {
        val tag = "pre=$preShuffle rep=$repeat n=$n $cmd inter=$interleave start=$start"
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val player: ExoPlayer = TestExoPlayerBuilder(ctx).setClock(FakeClock(true)).setMediaSourceFactory(FakeMediaSourceFactory()).build()
        val engine = QueueEngine(player).also { it.attach() }
        val session = MediaSession.Builder(ctx, player).setId("m4").setCallback(object : MediaSession.Callback {
            override fun onSetMediaItems(
                mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long,
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                engine.newPlaylistPending = true
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }
            override fun onAddMediaItems(
                mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
            ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(resolveLocalUris(mediaItems))
        }).build()
        val c = MediaController.Builder(ctx, session.token).buildAsync().await()
        try {
            fun ids() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }
            // Estado anterior: fila antiga de 5 (ids 101..105) tocando a 102, com os modos pedidos.
            c.shuffleModeEnabled = preShuffle; c.repeatMode = repeat
            c.setMediaItems((101..105).map { item(it, (it - 101).toDouble()) }, 1, 0); c.prepare(); c.play(); idle()
            TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY); idle()
            val oldIds = ids().toSet(); val oldCur = player.currentMediaItem!!.mediaId

            val snaps = mutableListOf<Snap>(); val transitions = mutableListOf<String>()
            player.addListener(object : Player.Listener {
                fun snap() { snaps += Snap(ids(), player.currentMediaItem?.mediaId, player.shuffleModeEnabled) }
                override fun onTimelineChanged(t: androidx.media3.common.Timeline, r: Int) = snap()
                override fun onShuffleModeEnabledChanged(b: Boolean) = snap()
                override fun onMediaItemTransition(m: MediaItem?, r: Int) { m?.let { transitions += it.mediaId }; snap() }
            })

            val newIds = (1..n).map { "$it" }.toSet()
            val chosen = when (cmd) { Cmd.TOCAR -> 0; Cmd.ALEATORIO -> n / 2; Cmd.FAIXA -> start.coerceIn(0, n - 1) }
            val newShuffle = when (cmd) { Cmd.TOCAR -> false; Cmd.ALEATORIO -> true; Cmd.FAIXA -> preShuffle }
            // == PlayerController.playWith ==
            if (cmd != Cmd.FAIXA) c.shuffleModeEnabled = newShuffle
            if (interleave) idle()
            c.setMediaItems((1..n).map { item(it, it - 1.0) }, chosen, 0L); c.prepare(); c.play()
            idle()
            TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY); idle()

            // Estado final
            assertEquals("$tag shuffle", newShuffle, player.shuffleModeEnabled)
            assertEquals("$tag repeat", repeat, player.repeatMode)
            assertEquals("$tag atual", "${chosen + 1}", player.currentMediaItem!!.mediaId)
            val fin = ids()
            assertTrue("$tag contem so a fila nova: $fin", fin.toSet() == newIds || (fin.toSet().containsAll(newIds) && fin.size <= 2 * n - 1))
            if (!newShuffle) {
                assertEquals("$tag ordem do album", (1..n).map { "$it" }, fin.take(n))
                assertEquals("$tag indice", chosen, player.currentMediaItemIndex)
            } else {
                if (n > 1) assertEquals("$tag escolhida primeiro", 0, player.currentMediaItemIndex)
                assertEquals("$tag todas presentes", newIds, fin.toSet().filter { it in newIds }.toSet())
            }
            // Nenhum estado intermediario errado
            for ((k, s) in snaps.withIndex()) {
                val set = s.ids.toSet()
                assertTrue("$tag snap#$k mistura filas: ${s.ids}", set.all { it in oldIds } || set.all { it in newIds })
                if (n > 1 && set.all { it in newIds }) assertTrue("$tag snap#$k fila nova incompleta ${s.ids}", set.containsAll(newIds))
            }
            assertTrue("$tag transicoes $transitions", transitions.all { it == oldCur || it == "${chosen + 1}" })
            // Idempotente: nenhuma reacao posterior mexe na lista
            idle(); assertEquals("$tag estavel", fin, ids())
            // Desligar depois devolve a ordem do album (quando ha chaves)
            if (newShuffle) {
                c.shuffleModeEnabled = false; idle()
                assertEquals("$tag original", (1..n).map { "$it" }, ids())
                assertEquals("$tag atual apos desligar", "${chosen + 1}", player.currentMediaItem!!.mediaId)
            }
        } finally {
            c.release(); session.release(); player.release()
        }
    }

    @Test fun `regra A - TOCAR em todas as combinacoes (shuffle antes x repeat x tamanho x intercalado)`() {
        for (pre in listOf(false, true)) for (rep in 0..2) for (n in listOf(1, 2, 6)) for (inter in listOf(false, true))
            scenario(pre, rep, n, Cmd.TOCAR, inter, 0)
    }

    @Test fun `regra A - ALEATORIO em todas as combinacoes`() {
        for (pre in listOf(false, true)) for (rep in 0..2) for (n in listOf(1, 2, 6)) for (inter in listOf(false, true))
            scenario(pre, rep, n, Cmd.ALEATORIO, inter, 0)
    }

    @Test fun `regra A - faixa especifica MANTEM o shuffle (primeira, meio, ultima)`() {
        for (pre in listOf(false, true)) for (rep in 0..2) for (n in listOf(1, 2, 6)) for (inter in listOf(false, true))
            for (st in listOf(0, n / 2, n - 1)) scenario(pre, rep, n, Cmd.FAIXA, inter, st)
    }

    @Test fun `comandos em sequencia rapida sem idle - TOCAR, ALEATORIO, TOCAR - vale o ultimo e a fila e coerente`() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val player = TestExoPlayerBuilder(ctx).setClock(FakeClock(true)).setMediaSourceFactory(FakeMediaSourceFactory()).build()
        val engine = QueueEngine(player).also { it.attach() }
        val session = MediaSession.Builder(ctx, player).setId("m4b").setCallback(object : MediaSession.Callback {
            override fun onSetMediaItems(
                mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long,
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                engine.newPlaylistPending = true
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }
            override fun onAddMediaItems(
                mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
            ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(resolveLocalUris(mediaItems))
        }).build()
        val c = MediaController.Builder(ctx, session.token).buildAsync().await()
        try {
            for (round in 0 until 20) {
                c.shuffleModeEnabled = false; c.setMediaItems((1..6).map { item(it, it - 1.0) }, 0, 0L)
                c.shuffleModeEnabled = true; c.setMediaItems((11..16).map { item(it, it - 11.0) }, 3, 0L)
                c.shuffleModeEnabled = false; c.setMediaItems((21..26).map { item(it, it - 21.0) }, 0, 0L)
                c.prepare(); c.play(); idle()
                val ids = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId.toInt() }
                assertFalse("round=$round shuffle", player.shuffleModeEnabled)
                assertEquals("round=$round", (21..26).toList(), ids)
                assertEquals(21, player.currentMediaItem!!.mediaId.toInt())
            }
            // E ao contrario: termina em ALEATORIO
            c.shuffleModeEnabled = true; c.setMediaItems((31..36).map { item(it, it - 31.0) }, 2, 0L); c.prepare(); c.play(); idle()
            assertTrue(player.shuffleModeEnabled)
            assertEquals("33", player.currentMediaItem!!.mediaId); assertEquals(0, player.currentMediaItemIndex)
            assertEquals((31..36).map { "$it" }.toSet(), List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }.toSet())
        } finally {
            c.release(); session.release(); player.release()
        }
    }
}
