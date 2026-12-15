package com.mpx.player.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeMediaSourceFactory
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlin.random.Random

/**
 * Sonar, TASK 8 (conta de testes 1.7.2 -> 1.8): repoe a cobertura que a remocao de shuffledWithFirst /
 * isShuffleLap / lapOrder levou embora (vies estatistico, justica entre voltas, A9 com a fila terminada).
 */
@RunWith(AndroidJUnit4::class)
class CoverageGapSonarTest {

    private val players = mutableListOf<ExoPlayer>()
    @After fun tearDown() = players.forEach { it.release() }

    private fun settle() = repeat(8) { shadowOf(Looper.getMainLooper()).idle() }
    private fun item(id: Int) = MediaItem.Builder().setMediaId("$id").setUri(Uri.parse("fake://$id"))
        .setMediaMetadata(MediaMetadata.Builder().setTitle("T$id").build()).build().withKeys(id - 1.0, 0)

    private fun engineAndPlayer(seed: Int): Pair<ExoPlayer, QueueEngine> {
        val p = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setClock(FakeClock(true)).setMediaSourceFactory(FakeMediaSourceFactory()).build().also { players += it }
        return p to QueueEngine(p, Random(seed)).also { it.attach() }
    }

    private fun chi2(counts: Collection<Int>, expected: Double) = counts.sumOf { (it - expected) * (it - expected) / expected }

    // ---------------------------------------------------------------- vies do sorteio (chi2, semente fixa)

    @Test fun `startFirstShuffled - as 24 ordens do resto de n 5 sao uniformes (fila nova com shuffle)`() {
        val rnd = Random(20261214); val trials = 120_000; val counts = HashMap<List<Int>, Int>()
        repeat(trials) { counts.merge(startFirstShuffled(5, 2, rnd).toList(), 1, Int::plus) }
        assertEquals(24, counts.size)
        val chi = chi2(counts.values, trials / 24.0)
        assertTrue("chi2(23 gl)=$chi (critico 0,001 = 49,7)", chi < 49.7)
    }

    @Test fun `upcomingShuffled - sem vies de posicao com n 50 (a faixa X cai em qualquer posicao futura com a mesma chance)`() {
        val rnd = Random(7); val n = 50; val cur = 10; val trials = 40_000; val pos = IntArray(n)
        repeat(trials) { pos[upcomingShuffled(n, cur, rnd).indexOf(30)]++ }
        for (i in 0..cur) assertEquals(0, pos[i])
        val e = trials / (n - cur - 1.0)
        val chi = chi2((cur + 1 until n).map { pos[it] }, e)
        assertTrue("chi2(${n - cur - 2} gl)=$chi (critico 0,001 ~ 70)", chi < 72)
    }

    @Test fun `lapToAppend - a 1a da volta nova e uniforme entre as elegiveis (n 5, sem a atual e sem a anterior)`() {
        val rnd = Random(99); val ords = listOf(0.0, 1.0, 2.0, 3.0, 4.0); val laps = List(5) { 0 }
        val trials = 60_000; val c = IntArray(5)
        repeat(trials) { c[lapToAppend(ords, laps, 4, rnd)[0]]++ }
        assertEquals(0, c[4]); assertEquals(0, c[3])                 // nem a atual (4) nem a anterior (3)
        val chi = chi2(listOf(c[0], c[1], c[2]), trials / 3.0)
        assertTrue("chi2(2 gl)=$chi (critico 13,8)", chi < 13.8)
    }

    @Test fun `lapToAppend - as ordens possiveis variam (n 3 e n 4 alcancam todas as permutacoes validas)`() {
        val rnd = Random(3)
        val o3 = (1..300).map { lapToAppend(listOf(0.0, 1.0, 2.0), listOf(0, 0, 0), 2, rnd).toList() }.toSet()
        assertEquals(setOf(listOf(0, 1), listOf(1, 0)), o3)
        val o4 = (1..600).map { lapToAppend(listOf(0.0, 1.0, 2.0, 3.0), List(4) { 0 }, 3, rnd).toList() }.toSet()
        assertTrue("n=4 ordens=${o4.size}", o4.size >= 4)           // 6 ordens, menos as que comecam pela anterior (2)
        assertTrue(o4.none { it[0] == 2 })
    }

    // ---------------------------------------------------------------- justica entre voltas (ExoPlayer real)

    @Test fun `justica - REPEAT ALL com shuffle, todas as faixas tocam quase o mesmo numero de vezes (n 3, 5, 10, 31 em 300 voltas)`() {
        for (n in listOf(3, 5, 10, 31)) {
            val (p, e) = engineAndPlayer(n)
            e.newPlaylistPending = false
            p.setMediaItems((1..n).map { item(it) }, 0, 0L); p.prepare()
            TestPlayerRunHelper.runUntilPlaybackState(p, Player.STATE_READY); settle()
            p.repeatMode = Player.REPEAT_MODE_ALL; settle()
            p.shuffleModeEnabled = true; settle()
            val counts = IntArray(n + 1)
            repeat((n - 1) * 300) { counts[p.currentMediaItem!!.mediaId.toInt()]++; p.seekToNextMediaItem(); settle() }
            val c = counts.drop(1)
            val spread = c.max() - c.min()
            assertTrue("n=$n counts=$c", spread <= c.average() * 0.10 + 1)
        }
    }

    // ---------------------------------------------------------------- A9: PLAY com a fila terminada

    @Test fun `A9 - fila terminada com shuffle ligado e repeat OFF - PLAY recomeca na 1a da ordem e todas tocam de novo`() {
        for (n in listOf(2, 5, 12)) {
            val (p, e) = engineAndPlayer(n)
            e.newPlaylistPending = true
            p.shuffleModeEnabled = true; settle()
            p.setMediaItems((1..n).map { item(it) }, n / 2, 0L); p.prepare(); settle()
            TestPlayerRunHelper.runUntilPlaybackState(p, Player.STATE_READY); settle()
            val order = List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId.toInt() }
            p.play()
            TestPlayerRunHelper.runUntilPlaybackState(p, Player.STATE_ENDED); settle()
            // Mesma conta do PlayerController.play(): primeira janela da ORDEM (embaralhada se ligado).
            val first = firstWindowToRestart(
                isEmpty = p.currentTimeline.isEmpty,
                firstShuffled = p.currentTimeline.getFirstWindowIndex(p.shuffleModeEnabled),
                firstLinear = p.currentTimeline.getFirstWindowIndex(false),
                shuffle = p.shuffleModeEnabled,
            )
            assertEquals("n=$n a ordem real comeca na 0", 0, first)
            p.seekTo(first, 0L); p.prepare(); p.play(); settle()
            assertEquals("n=$n recomeca na escolhida", "${n / 2 + 1}", p.currentMediaItem!!.mediaId)
            assertEquals("n=$n lista intacta", order, List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId.toInt() })
            val seen = mutableSetOf(p.currentMediaItem!!.mediaId)
            repeat(n - 1) { p.seekToNextMediaItem(); settle(); seen += p.currentMediaItem!!.mediaId }
            assertEquals("n=$n todas tocam na 2a passada", n, seen.size)
        }
    }
}
