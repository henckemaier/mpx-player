package com.mpx.player.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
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
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.Future

/**
 * 1.8 M1c: o caminho real app -> MediaController -> MediaSession -> QueueEngine (como no
 * PlaybackService): setMediaItems com shuffle, ligar/desligar pelo controller e REEMBARALHAR
 * (replaceMediaItems com itens vindos do controller, que chegam SEM URI local).
 */
@RunWith(AndroidJUnit4::class)
class QueueViaControllerTest {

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

    @Test fun `fila pelo controller - shuffle, reembaralhar e desligar mantem URI, chaves e a atual`() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val player = TestExoPlayerBuilder(ctx).setClock(FakeClock(true)).setMediaSourceFactory(FakeMediaSourceFactory()).build()
        val engine = QueueEngine(player).also { it.attach() }
        val session = MediaSession.Builder(ctx, player).setId("q").setCallback(object : MediaSession.Callback {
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
            c.shuffleModeEnabled = true
            c.setMediaItems((1..8).map { item(it, it - 1.0) }, 5, 0)
            c.prepare(); c.play()
            idle()
            TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
            idle()
            assertEquals("6", player.currentMediaItem!!.mediaId)
            assertEquals(0, player.currentMediaItemIndex)
            assertEquals((1..8).map { "$it" }.toSet(), List(8) { player.getMediaItemAt(it).mediaId }.toSet())

            // REEMBARALHAR como o PlayerController faz: itens lidos do CONTROLLER (sem URI local).
            val tail = (1 until c.mediaItemCount).map { c.getMediaItemAt(it) }.reversed()
            c.replaceMediaItems(1, c.mediaItemCount, tail)
            idle()
            assertEquals("6", player.currentMediaItem!!.mediaId)
            for (i in 0 until player.mediaItemCount) {
                val m = player.getMediaItemAt(i)
                assertNotNull("URI local resolvida em $i", m.localConfiguration)
                assertEquals(m.mediaId.toInt() - 1.0, m.ord(), 0.0)
            }

            c.shuffleModeEnabled = false
            idle()
            assertEquals((1..8).map { "$it" }, List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId })
            assertEquals(5, player.currentMediaItemIndex)
            assertEquals((1..8).map { "$it" }, List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId })
        } finally {
            c.release(); session.release(); player.release()
        }
    }

    @Test fun `opcao A - TOCAR desliga o shuffle e toca em ordem, ALEATORIO liga e embaralha`() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val player = TestExoPlayerBuilder(ctx).setClock(FakeClock(true)).setMediaSourceFactory(FakeMediaSourceFactory()).build()
        val engine = QueueEngine(player).also { it.attach() }
        val session = MediaSession.Builder(ctx, player).setId("a").setCallback(object : MediaSession.Callback {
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
        fun ids() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }
        try {
            // Mesmo bloco que PlayerController.playWith: modo ANTES da fila nova.
            c.shuffleModeEnabled = true
            c.setMediaItems((1..6).map { item(it, it - 1.0) }, 0, 0); c.prepare(); c.play(); idle()
            // TOCAR (shuffle estava ligado):
            c.shuffleModeEnabled = false
            c.setMediaItems((1..6).map { item(it, it - 1.0) }, 0, 0); c.prepare(); c.play(); idle()
            assertEquals(false, player.shuffleModeEnabled)
            assertEquals((1..6).map { "$it" }, ids())
            assertEquals("1", player.currentMediaItem!!.mediaId)
            // ALEATÓRIO (shuffle estava desligado), começando pela sorteada (aqui a 4):
            c.shuffleModeEnabled = true
            c.setMediaItems((1..6).map { item(it, it - 1.0) }, 3, 0); c.prepare(); c.play(); idle()
            assertEquals(true, player.shuffleModeEnabled)
            assertEquals(0, player.currentMediaItemIndex)
            assertEquals("4", player.currentMediaItem!!.mediaId)
            assertEquals((1..6).map { "$it" }.toSet(), ids().toSet())
            // Desligar depois devolve a ordem do álbum.
            c.shuffleModeEnabled = false; idle()
            assertEquals((1..6).map { "$it" }, ids())
        } finally {
            c.release(); session.release(); player.release()
        }
    }
}
