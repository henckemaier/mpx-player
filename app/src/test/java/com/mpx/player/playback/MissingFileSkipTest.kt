package com.mpx.player.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSourceFactory
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.RobolectricUtil
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * Lupa (M1, 1x no 7b93516): faixa apagada (FileNotFound) teria deixado o player em BUFFERING.
 * Reproduz com um arquivo que NÃO existe (DataSource real) no meio de faixas falsas, com o MESMO
 * pulo do PlaybackService (seekToNextMediaItem + prepare + play, fora do callback) e o QueueEngine.
 */
@RunWith(AndroidJUnit4::class)
class MissingFileSkipTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var player: ExoPlayer

    @After fun tearDown() = player.release()

    /** file:// -> fonte real (dá FileNotFound); o resto -> fonte falsa. */
    private class MixedFactory(ctx: android.content.Context) : MediaSource.Factory {
        private val real = DefaultMediaSourceFactory(ctx)
        private val fake = FakeMediaSourceFactory()
        override fun setDrmSessionManagerProvider(p: DrmSessionManagerProvider) = this.also { real.setDrmSessionManagerProvider(p); fake.setDrmSessionManagerProvider(p) }
        override fun setLoadErrorHandlingPolicy(p: LoadErrorHandlingPolicy) = this.also { real.setLoadErrorHandlingPolicy(p); fake.setLoadErrorHandlingPolicy(p) }
        override fun getSupportedTypes(): IntArray = real.supportedTypes
        override fun createMediaSource(mediaItem: MediaItem): MediaSource =
            if (mediaItem.localConfiguration?.uri?.scheme == "file") real.createMediaSource(mediaItem) else fake.createMediaSource(mediaItem)
    }

    private fun build(): ExoPlayer {
        val p = TestExoPlayerBuilder(ctx).setClock(FakeClock(true)).setMediaSourceFactory(MixedFactory(ctx)).build()
        QueueEngine(p, Random(1)).attach()
        var skips = 0
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (!nextSkipAllowed(skips, error.errorCode, p.hasNextMediaItem())) return
                skips++
                android.os.Handler(p.applicationLooper).post {
                    if (!p.hasNextMediaItem()) return@post
                    p.seekToNextMediaItem(); p.prepare(); p.play()
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) skips = 0 }
        })
        return p
    }

    private val missing = Uri.fromFile(File("/sdcard/Music/nao-existe-${System.nanoTime()}.mp3"))
    private fun item(id: Int, uri: Uri = Uri.parse("fake://$id")) =
        trackMediaItem(id.toLong(), uri, "T$id", "A", "B", 1).withKeys(id - 1.0, 0)

    private fun cur() = player.currentMediaItem!!.mediaId.toInt()

    @Test fun `faixa apagada no meio - pula e segue tocando (nao fica em BUFFERING)`() {
        player = build()
        player.setMediaItems(listOf(item(1), item(2), item(3, missing), item(4), item(5)), 1, 0)
        player.prepare(); player.play()
        // Passa pela 2 e chega na 3 (apagada): tem que pular para a 4 e TOCAR.
        RobolectricUtil.runMainLooperUntil { player.currentMediaItem?.mediaId == "4" && player.isPlaying }
        assertEquals(4, cur())
        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test fun `faixa apagada como ULTIMA da volta com REPEAT ALL e shuffle - pula para a volta anexada`() {
        player = build()
        val items = listOf(item(1), item(2), item(3), item(4, missing), item(5))
        player.setMediaItems(items, 0, 0)
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.prepare()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
        player.shuffleModeEnabled = true
        player.play()
        // Toca até passar pela apagada (onde quer que o sorteio a tenha posto) e seguir tocando.
        var sawMissing = false
        RobolectricUtil.runMainLooperUntil {
            if (player.currentMediaItem?.mediaId == "4") sawMissing = true
            sawMissing && player.currentMediaItem?.mediaId != "4" && player.isPlaying
        }
        assertTrue(player.isPlaying)
        assertTrue(player.playbackState != Player.STATE_BUFFERING)
    }

    @Test fun `faixa apagada logo na PRIMEIRA (fila nova) - pula e toca a seguinte`() {
        player = build()
        player.setMediaItems(listOf(item(1, missing), item(2), item(3)), 0, 0)
        player.prepare(); player.play()
        RobolectricUtil.runMainLooperUntil { player.currentMediaItem?.mediaId == "2" && player.isPlaying }
        assertEquals(Player.STATE_READY, player.playbackState)
    }
}
