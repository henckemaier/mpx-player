package com.mpx.player.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSourceFactory
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.RobolectricUtil
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import android.os.Looper
import kotlin.random.Random

/** 1.8 M1c: modelo único de shuffle com ExoPlayer REAL (Robolectric + media3-test-utils). */
@RunWith(AndroidJUnit4::class)
class QueueEngineTest {

    private lateinit var player: ExoPlayer
    private lateinit var engine: QueueEngine
    private var transitions = 0

    @Before fun setUp() {
        player = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setClock(FakeClock(true))
            .setMediaSourceFactory(FakeMediaSourceFactory())
            .build()
        engine = QueueEngine(player, Random(20261214)).also { it.attach() }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { transitions++ }
        })
    }

    @After fun tearDown() = player.release()

    private fun item(id: Int) = MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(Uri.parse("fake://track/$id"))
        .setMediaMetadata(MediaMetadata.Builder().setTitle("T$id").build())
        .build()

    /** Roda as reações do motor (postadas p/ depois do evento). */
    private fun settle() = repeat(5) { shadowOf(Looper.getMainLooper()).idle() }

    private fun ids() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId.toInt() }
    private fun cur() = player.currentMediaItem!!.mediaId.toInt()

    private fun load(n: Int, start: Int = 0, newPlaylist: Boolean = true) {
        engine.newPlaylistPending = newPlaylist
        player.setMediaItems((1..n).map { item(it) }, start, 0L)
        player.prepare()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
        settle()
    }

    /** Toca até a próxima transição automática; devolve o id que começou. */
    private fun playToNext(): Int {
        player.play()
        TestPlayerRunHelper.runUntilPositionDiscontinuity(player, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        player.pause(); settle(); player.play()
        return cur()
    }

    private fun playUntilEnded(): List<Int> {
        val out = mutableListOf(cur())
        player.play()
        while (true) {
            val before = player.currentMediaItemIndex to cur()
            RobolectricUtil.runMainLooperUntil { player.playbackState == Player.STATE_ENDED || (player.currentMediaItemIndex to cur()) != before }
            if (player.playbackState == Player.STATE_ENDED) break
            settle()
            out += cur()
        }
        return out
    }

    @Test fun `ligar no meio - historico fica, atual continua e TODAS as proximas tocam (A5)`() {
        load(10, start = 0)
        player.seekTo(3, 0); settle(); TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
        val t0 = transitions
        player.shuffleModeEnabled = true; settle()
        assertEquals(t0, transitions) // sem transição: o áudio não corta
        assertEquals(4, cur())
        assertEquals(listOf(1, 2, 3, 4), ids().take(4))
        assertEquals((5..10).toSet(), ids().drop(4).toSet())
        val played = playUntilEnded()
        assertEquals(listOf(4) + ids().drop(4), played)
        assertEquals(7, played.toSet().size)
    }

    @Test fun `ordem nova a cada vez que liga (A6) e desligar restaura a original a partir da atual (A7)`() {
        load(12)
        player.shuffleModeEnabled = true; settle()
        val first = ids()
        player.shuffleModeEnabled = false; settle()
        assertEquals((1..12).toList(), ids())
        assertEquals(1, cur())
        player.shuffleModeEnabled = true; settle()
        assertNotEquals(first, ids())
    }

    @Test fun `desligar no meio de uma fila embaralhada mantem a atual tocando no lugar original`() {
        load(8)
        player.shuffleModeEnabled = true; settle()
        repeat(3) { playToNext() }
        val playing = cur()
        val t0 = transitions
        player.shuffleModeEnabled = false; settle()
        assertEquals(t0, transitions)
        assertEquals((1..8).toList(), ids())
        assertEquals(playing, cur())
        assertEquals(playing - 1, player.currentMediaItemIndex)
    }

    @Test fun `fila nova com shuffle - a escolhida primeiro e todas as outras depois (decisao 1)`() {
        player.shuffleModeEnabled = true; settle()
        load(9, start = 4)
        assertEquals(0, player.currentMediaItemIndex)
        assertEquals(5, cur())
        assertEquals((1..9).toSet(), ids().toSet())
        assertEquals(9, playUntilEnded().size)
    }

    @Test fun `REPEAT ALL com shuffle - cada faixa 1x por volta, sem repetir em seguida, 1a e ultima variam`() {
        load(6)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        val played = mutableListOf(cur())
        repeat(5 * 6) { played += playToNext() }
        // Volta 1 = 6 primeiras; depois cada volta = última da anterior + 5 novas.
        assertEquals(6, played.take(6).toSet().size)
        var i = 5
        val firsts = mutableSetOf<Int>(); val lasts = mutableSetOf<Int>()
        while (i + 5 < played.size) {
            val lap = played.subList(i, i + 6)
            assertEquals("volta $lap", 6, lap.toSet().size)
            firsts += lap[1]; lasts += lap[5]
            i += 5
        }
        for (k in 1 until played.size) assertNotEquals("repetiu em seguida em $k: $played", played[k - 1], played[k])
        assertTrue(firsts.size > 1 && lasts.size > 1)
        assertTrue("lista não cresce: ${player.mediaItemCount}", player.mediaItemCount <= 11)
    }

    @Test fun `N4 - PREV logo ao entrar na ultima volta para a que tocou de verdade`() {
        load(5)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        val played = mutableListOf(cur())
        repeat(4) { played += playToNext() } // entrou na última da volta
        player.seekToPreviousMediaItem(); settle()
        assertEquals(played[3], cur())
        // E também depois de virar a volta: PREV na 1ª da volta nova volta na última da anterior.
        player.seekToNextMediaItem(); settle() // de volta à última
        val last = cur()
        playToNext()
        player.seekToPreviousMediaItem(); settle()
        assertEquals(last, cur())
    }

    @Test fun `REPEAT ALL para OFF tira a volta anexada e desligar shuffle na janela nao duplica`() {
        load(5)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(4) { playToNext() }
        assertEquals(9, player.mediaItemCount) // 5 + 4 anexadas
        player.repeatMode = Player.REPEAT_MODE_OFF; settle()
        assertEquals(5, player.mediaItemCount)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        assertEquals(9, player.mediaItemCount)
        player.shuffleModeEnabled = false; settle()
        assertEquals((1..5).toList(), ids())
    }

    @Test fun `fila de 2 e de 1 nao quebram`() {
        load(2)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(4) { playToNext() }
        assertEquals(2, player.mediaItemCount)
        load(1)
        player.shuffleModeEnabled = false; settle()
        player.shuffleModeEnabled = true; settle()
        assertEquals(listOf(1), ids())
    }

    @Test fun `fila de 1000 - ligar e desligar rapido e correto`() {
        load(1000)
        player.seekTo(500, 0); settle()
        val t = System.nanoTime()
        player.shuffleModeEnabled = true; settle()
        player.shuffleModeEnabled = false; settle()
        val ms = (System.nanoTime() - t) / 1_000_000
        assertEquals((1..1000).toList(), ids())
        assertEquals(501, cur())
        assertTrue("levou $ms ms", ms < 3000)
    }
}
