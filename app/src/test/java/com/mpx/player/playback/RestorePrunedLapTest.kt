package com.mpx.player.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSourceFactory
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mpx.player.data.QueueCodec
import com.mpx.player.data.QueueTrackInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlin.random.Random

/** Lupa N-1: restaurar fila PODADA salva com a VOLTA ANEXADA (REPEAT ALL + shuffle na última). */
@RunWith(AndroidJUnit4::class)
class RestorePrunedLapTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val players = mutableListOf<ExoPlayer>()
    @After fun tearDown() = players.forEach { it.release() }

    private fun newPlayer() = TestExoPlayerBuilder(ctx).setClock(FakeClock(true))
        .setMediaSourceFactory(FakeMediaSourceFactory()).build().also { players += it }
    private fun settle() = repeat(10) { shadowOf(Looper.getMainLooper()).idle() }
    private fun ids(p: Player) = List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId.toLong() }
    private fun info(id: Long) = QueueTrackInfo(id, Uri.parse("fake://$id"), "B$id", "A", "B", 1L)
    private fun item(id: Long) = trackMediaItem(id, Uri.parse("fake://$id"), "B$id", "A", "B", 1L).withKeys(id - 1.0, 0)

    /** Monta a situação da Lupa e devolve (foto salva, id atual). */
    private fun savedAtLastOfLap(seed: Int): Pair<com.mpx.player.data.SavedQueue, Long> {
        val p = newPlayer()
        val e = QueueEngine(p, Random(seed)).also { it.attach() }
        p.setMediaItems((1L..5L).map { item(it) }, 0, 0)
        p.prepare(); TestPlayerRunHelper.runUntilPlaybackState(p, Player.STATE_READY); settle()
        p.repeatMode = Player.REPEAT_MODE_ALL; settle()
        p.shuffleModeEnabled = true; settle()
        repeat(4) {
            p.play(); TestPlayerRunHelper.runUntilPositionDiscontinuity(p, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
            p.pause(); settle()
        }
        assertEquals(9, p.mediaItemCount) // ciclo 5 + volta anexada 4
        val snap = p.snapshotQueue(1L)!!.copy(positionMs = 19_500)
        e.detach()
        return QueueCodec.fromJson(QueueCodec.toJson(snap))!! to p.currentMediaItem!!.mediaId.toLong()
    }

    private fun restoreInto(saved: com.mpx.player.data.SavedQueue, gone: Set<Long>): ExoPlayer {
        val r = restoreQueue(saved, (1L..5L).filter { it !in gone }.associateWith { info(it) })!!
        val p = newPlayer()
        val e = QueueEngine(p, Random(9)).also { it.attach() }
        // Mesmo caminho do PlaybackService.applyRestored.
        p.repeatMode = r.repeat
        e.setShuffleQuietly(r.shuffle)
        p.playlistMetadata = labelMetadata(r.label)
        p.setMediaItems(r.items, r.index, r.positionMs) // restauração não dá prepare (não toca sozinha)
        settle()
        return p
    }

    @Test fun `N-1 - removidas 2 que NAO sao a atual - atual, posicao, modos e ordem coerente`() {
        for (seed in 1..6) {
            val (saved, curId) = savedAtLastOfLap(seed)
            val gone = (1L..5L).filter { it != curId }.take(2).toSet()
            val before = saved.items.map { it.id }
            val p = restoreInto(saved, gone)
            assertEquals("seed $seed", curId, p.currentMediaItem!!.mediaId.toLong())
            assertEquals(19_500L, p.currentPosition)
            assertTrue(p.shuffleModeEnabled)
            assertEquals(Player.REPEAT_MODE_ALL, p.repeatMode)
            assertEquals(before.filter { it !in gone }, ids(p)) // ordem salva, só sem as removidas
        }
    }

    @Test fun `N-1 - removidas so da volta anexada ou incluindo a atual`() {
        val (saved, curId) = savedAtLastOfLap(3)
        // Removida a própria atual: vai p/ a próxima existente, posição 0, modos intactos.
        val p = restoreInto(saved, setOf(curId))
        assertTrue(p.shuffleModeEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, p.repeatMode)
        assertTrue(curId !in ids(p))
        assertEquals(0L, p.currentPosition)
    }
}
