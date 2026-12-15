package com.mpx.player.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSourceFactory
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S1 (Lupa, 1.7.2): "crossfade + REPEAT ONE parou uma vez". Reprodução com ExoPlayer REAL:
 * o player NÃO para (repete indefinidamente); o que derrubava o som era o fade-in do app em cada
 * repetição (volume ~0 sem fade-out antes) e o relógio de parede no cálculo do fade.
 */
@RunWith(AndroidJUnit4::class)
class RepeatOneCrossfadeTest {

    @Test fun `REPEAT ONE com o player real repete 5 vezes sem parar`() {
        val player: ExoPlayer = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setClock(FakeClock(true))
            .setMediaSourceFactory(FakeMediaSourceFactory())
            .build()
        QueueEngine(player).attach()
        var repeats = 0
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    repeats++
                    // O que o service decide nesta transição:
                    assertFalse(shouldFadeIn(true, reason, player.repeatMode))
                }
            }
        })
        player.setMediaItems((1..3).map { MediaItem.Builder().setMediaId("$it").setUri(Uri.parse("fake://$it")).build() }, 2, 0)
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.shuffleModeEnabled = true // com o motor novo ligado também
        player.prepare(); player.play()
        repeat(5) { TestPlayerRunHelper.runUntilPositionDiscontinuity(player, Player.DISCONTINUITY_REASON_AUTO_TRANSITION) }
        assertEquals(5, repeats)
        assertTrue(player.isPlaying)
        assertEquals(Player.STATE_READY, player.playbackState)
        player.release()
    }

    @Test fun `fade-in so em transicao automatica com fade-out antes`() {
        val auto = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
        val rep = Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        assertTrue(shouldFadeIn(true, auto, Player.REPEAT_MODE_OFF))
        assertTrue(shouldFadeIn(true, auto, Player.REPEAT_MODE_ALL))
        assertTrue(shouldFadeIn(true, rep, Player.REPEAT_MODE_ALL)) // fila de 1 com ALL: houve fade-out
        assertFalse(shouldFadeIn(true, rep, Player.REPEAT_MODE_ONE)) // S1
        assertFalse(shouldFadeIn(false, auto, Player.REPEAT_MODE_OFF))
        assertFalse(shouldFadeIn(true, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, Player.REPEAT_MODE_OFF))
        assertFalse(shouldFadeIn(true, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, Player.REPEAT_MODE_OFF))
    }

    @Test fun `REPEAT ONE nao tem fade-out no fim (volume cheio ate a repeticao)`() {
        val v = crossfadeTarget(nowMs = 0, fadeInUntilMs = 0, fadeInMs = 1500, durationMs = 200_000,
            positionMs = 199_000, fadeOutMs = 4000, hasNext = true, repeatOne = true)
        assertEquals(1f, v, 0f)
    }
}
