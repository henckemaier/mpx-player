package com.mpx.player.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSourceFactory
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Semente da infra Robolectric + media3-test-utils (M1b): ExoPlayer REAL na JVM, com relógio e
 * fontes falsas. Prova as premissas da fila/shuffle da 1.8.
 */
@RunWith(AndroidJUnit4::class)
class RobolectricSmokeTest {

    private lateinit var player: ExoPlayer

    @Before fun setUp() {
        player = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setClock(FakeClock(/* isAutoAdvancing= */ true))
            .setMediaSourceFactory(FakeMediaSourceFactory())
            .build()
    }

    @After fun tearDown() = player.release()

    private fun item(id: Int, ord: Double = id.toDouble()) = MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(Uri.parse("fake://track/$id"))
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle("T$id").setExtras(Bundle().apply { putDouble("ord", ord) }).build(),
        )
        .build()

    private fun ids() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }

    /** Ordem de reprodução (a partir da faixa atual) com shuffle ligado. */
    private fun shuffleWalk(): List<String> {
        val tl = player.currentTimeline
        val out = mutableListOf<String>()
        var i = player.currentMediaItemIndex
        out += player.getMediaItemAt(i).mediaId
        while (true) {
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true)
            if (i == androidx.media3.common.C.INDEX_UNSET) break
            out += player.getMediaItemAt(i).mediaId
        }
        return out
    }

    private fun load5(startIndex: Int = 0) {
        player.setMediaItems((1..5).map { item(it) }, startIndex, 0L)
        player.prepare()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
    }

    private fun physicalShuffle() {
        player.setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(player.mediaItemCount))
        player.shuffleModeEnabled = true
    }

    // (a)
    @Test fun seekToNext_mudaIndice() {
        load5()
        assertEquals(0, player.currentMediaItemIndex)
        player.seekToNext()
        TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("2", player.currentMediaItem?.mediaId)
    }

    // (b)
    @Test fun unshuffledOrder_segueOrdemFisica() {
        load5()
        physicalShuffle()
        assertEquals(listOf("1", "2", "3", "4", "5"), shuffleWalk())
        assertEquals(1, player.currentTimeline.getNextWindowIndex(0, Player.REPEAT_MODE_OFF, true))
    }

    @Test fun unshuffledOrder_sobreviveAdd() {
        load5(startIndex = 1)
        physicalShuffle()
        player.addMediaItems(2, listOf(item(6), item(7)))
        player.addMediaItem(item(8))
        TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
        assertEquals(listOf("1", "2", "6", "7", "3", "4", "5", "8"), ids())
        assertEquals(ids().drop(1), shuffleWalk())
    }

    @Test fun unshuffledOrder_sobreviveRemove() {
        load5()
        physicalShuffle()
        player.removeMediaItem(2)
        TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
        assertEquals(listOf("1", "2", "4", "5"), shuffleWalk())
    }

    @Test fun unshuffledOrder_sobreviveMove() {
        load5()
        physicalShuffle()
        player.moveMediaItem(4, 1) // [1,5,2,3,4]
        TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
        assertEquals(listOf("1", "5", "2", "3", "4"), ids())
        assertEquals(ids(), shuffleWalk())
    }

    @Test fun unshuffledOrder_sobreviveNovoSetMediaItems() {
        load5()
        physicalShuffle()
        player.setMediaItems(listOf(item(10), item(11), item(12)), 0, 0L)
        TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
        assertEquals(listOf("10", "11", "12"), shuffleWalk())
    }

    // (c)
    @Test fun replaceMediaItems_naoMudaAtualNemTransiciona() {
        load5(startIndex = 1)
        player.play()
        TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
        val transitions = mutableListOf<Int>()
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { transitions += reason }
        }
        player.addListener(listener)
        player.replaceMediaItems(2, 5, listOf(item(20), item(21)))
        TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
        assertEquals(listOf("1", "2", "20", "21"), ids())
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("2", player.currentMediaItem?.mediaId)
        assertEquals(Player.STATE_READY, player.playbackState)
        assertTrue(player.playWhenReady)
        assertEquals("transicoes inesperadas: $transitions", emptyList<Int>(), transitions)
        player.removeListener(listener)
    }

    // (d)
    @Test fun extrasDoMediaMetadata_sobrevivemNaTimeline() {
        player.setMediaItems(listOf(item(1, 1.5), item(2, 2.25), item(3, 0.125)))
        player.prepare()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
        assertEquals(1.5, player.getMediaItemAt(0).mediaMetadata.extras!!.getDouble("ord"), 0.0)
        assertEquals(2.25, player.getMediaItemAt(1).mediaMetadata.extras!!.getDouble("ord"), 0.0)
        val w = androidx.media3.common.Timeline.Window()
        assertEquals(0.125, player.currentTimeline.getWindow(2, w).mediaItem.mediaMetadata.extras!!.getDouble("ord"), 0.0)
    }
}
