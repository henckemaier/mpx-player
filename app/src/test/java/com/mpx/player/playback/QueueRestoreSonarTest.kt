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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlin.random.Random

/** Sonar, 1.8 M2: fila salva no meio de uma volta do REPEAT ALL + shuffle volta coerente (ord/lap) e o motor continua certo. */
@RunWith(AndroidJUnit4::class)
class QueueRestoreSonarTest {
    private val players = mutableListOf<ExoPlayer>()
    @After fun tearDown() = players.forEach { it.release() }

    private fun newPlayer() = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
        .setClock(FakeClock(true)).setMediaSourceFactory(FakeMediaSourceFactory()).build().also { players += it }
    private fun settle() = repeat(10) { shadowOf(Looper.getMainLooper()).idle() }
    private fun ids(p: Player) = List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId.toLong() }
    private fun info(id: Long) = QueueTrackInfo(id, Uri.parse("fake://$id"), "T$id", "A", "B", 1L)

    @Test fun `salvar em varias posicoes da volta (inclusive com a volta anexada) e restaurar - lista, atual e modos identicos e o motor nao mexe`() {
        for (stop in listOf(0, 2, 4, 5, 6, 9)) {
            val n = 6
            val p1 = newPlayer(); val e1 = QueueEngine(p1, Random(stop)).also { it.attach() }
            p1.setMediaItems((1L..n).map { trackMediaItem(it, Uri.parse("fake://$it"), "T$it", "A", "B", 1L).withKeys(it - 1.0, 0) }, 0, 0)
            p1.prepare(); TestPlayerRunHelper.runUntilPlaybackState(p1, Player.STATE_READY); settle()
            p1.repeatMode = Player.REPEAT_MODE_ALL; settle()
            p1.shuffleModeEnabled = true; settle()
            repeat(stop) { p1.seekToNextMediaItem(); settle() }
            val before = ids(p1); val curBefore = p1.currentMediaItemIndex
            val snap = p1.snapshotQueue(1L)!!
            e1.detach()

            val back = QueueCodec.fromJson(QueueCodec.toJson(snap))!!
            val r = restoreQueue(back, (1L..n).associateWith { info(it) })!!
            val p2 = newPlayer(); val e2 = QueueEngine(p2, Random(99)).also { it.attach() }
            p2.repeatMode = r.repeat; e2.setShuffleQuietly(r.shuffle)
            p2.setMediaItems(r.items, r.index, r.positionMs); settle()
            assertEquals("stop=$stop lista", before, ids(p2))
            assertEquals("stop=$stop atual", curBefore, p2.currentMediaItemIndex)
            assertTrue(p2.shuffleModeEnabled); assertEquals(Player.REPEAT_MODE_ALL, p2.repeatMode)
            assertEquals("restaurar nao toca", false, p2.isPlaying)

            // O jogo continua de onde parou: 2 voltas sem repetir em seguida.
            val played = mutableListOf(p2.currentMediaItem!!.mediaId.toInt())
            repeat(2 * n) { p2.seekToNextMediaItem(); settle(); played += p2.currentMediaItem!!.mediaId.toInt() }
            for (k in 1 until played.size) assertNotEquals("stop=$stop k=$k $played", played[k - 1], played[k])
            assertTrue("stop=$stop tamanho ${p2.mediaItemCount}", p2.mediaItemCount <= 2 * n)
            p2.shuffleModeEnabled = false; settle()
            assertEquals("stop=$stop original", (1L..n).toList(), ids(p2))
        }
    }

    @Test fun `restaurar com shuffle ligado e fila de 1 ou 2 faixas nao quebra`() {
        for (n in 1..2) {
            val p = newPlayer(); val e = QueueEngine(p, Random(1)).also { it.attach() }
            e.setShuffleQuietly(true)
            p.setMediaItems((1L..n).map { trackMediaItem(it, Uri.parse("fake://$it"), "T$it", "A", "B", 1L).withKeys(it - 1.0, 0) }, n - 1, 500); settle()
            p.repeatMode = Player.REPEAT_MODE_ALL; settle()
            p.shuffleModeEnabled = false; settle()
            assertEquals((1L..n).toList(), ids(p))
        }
    }
}
