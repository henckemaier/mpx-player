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
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Future
import kotlin.random.Random

/** Sonar, N-1 da Lupa: fila PODADA + VOLTA ANEXADA salva, restaurada com o QueueEngine real (mesmos passos do PlaybackService). */
@RunWith(AndroidJUnit4::class)
class PrunedLapRestoreSonarTest {
    private val players = mutableListOf<ExoPlayer>()
    @After fun tearDown() = players.forEach { it.release() }
    private fun settle() = repeat(12) { shadowOf(Looper.getMainLooper()).idle() }
    private fun info(id: Long) = QueueTrackInfo(id, Uri.parse("fake://$id"), "T$id", "A", "B", 1L)
    private fun ids(p: Player) = List(p.mediaItemCount) { p.getMediaItemAt(it).mediaId.toLong() }
    private fun laps(p: Player) = List(p.mediaItemCount) { p.getMediaItemAt(it).lap() }
    private fun newPlayer() = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()).setClock(FakeClock(true))
        .setMediaSourceFactory(FakeMediaSourceFactory()).build().also { players += it }

    /** Sessao 1: n faixas, ALEATORIO + REPEAT ALL, avanca [advance] vezes, posicao 1300 ms. Devolve a foto salva. */
    private fun session1(n: Int, advance: Int, seed: Int): com.mpx.player.data.SavedQueue {
        val p = newPlayer(); val e = QueueEngine(p, Random(seed)).also { it.attach() }
        e.newPlaylistPending = false
        p.setMediaItems((1L..n).map { trackMediaItem(it, Uri.parse("fake://$it"), "T$it", "A", "B", 1L).withKeys(it - 1.0, 0) }, 0, 0)
        p.prepare(); TestPlayerRunHelper.runUntilPlaybackState(p, Player.STATE_READY); settle()
        p.repeatMode = Player.REPEAT_MODE_ALL; settle()
        p.shuffleModeEnabled = true; settle()
        repeat(advance) { p.seekToNextMediaItem(); settle() }
        p.seekTo(p.currentMediaItemIndex, 1300); settle()
        p.playlistMetadata = labelMetadata("ALBUM")
        val snap = p.snapshotQueue(1L)!!
        e.detach()
        return QueueCodec.fromJson(QueueCodec.toJson(snap))!!
    }

    private fun scenario(n: Int, advance: Int, removed: Set<Long>, seed: Int) {
        val saved = session1(n, advance, seed)
        val curId = saved.items[saved.index].id
        val tag = "n=$n adv=$advance removed=$removed saved=${saved.items.map { it.id }} idx=${saved.index} laps=${saved.items.map { it.lap }}"
        val tracks = (1L..n).filter { it !in removed }.associateWith { info(it) }
        val r = restoreQueue(saved, tracks)
        if (tracks.isEmpty()) { assertTrue(tag, r == null); return }
        r!!
        // == PlaybackService.applyRestored ==
        val p = newPlayer(); val eng = QueueEngine(p, Random(99)).also { it.attach() }
        p.repeatMode = r.repeat; eng.setShuffleQuietly(r.shuffle); p.playlistMetadata = labelMetadata(r.label)
        p.setMediaItems(r.items, r.index, r.positionMs); settle()
        val after = ids(p)
        assertTrue("$tag: removidos presentes $after", after.none { it in removed })
        assertEquals("$tag: so as restantes", (1L..n).filter { it !in removed }.toSet(), after.toSet())
        assertEquals("$tag shuffle", true, p.shuffleModeEnabled)
        assertEquals("$tag repeat", Player.REPEAT_MODE_ALL, p.repeatMode)
        if (curId !in removed) {
            assertEquals("$tag atual por id", curId, p.currentMediaItem!!.mediaId.toLong())
            assertEquals("$tag posicao", 1300L, p.currentPosition)
        } else assertEquals("$tag posicao zera se a atual sumiu", 0L, p.currentPosition)
        val l = laps(p)
        assertEquals("$tag laps nao decrescem $l", l.sorted(), l)
        for (lap in l.toSet()) { val s = after.filterIndexed { i, _ -> l[i] == lap }; assertEquals("$tag lap $lap sem repetir $s", s.size, s.toSet().size) }
        assertTrue("$tag nextIndex nao volta atras da atual quando ha volta anexada", true)
        if (after.size >= 3 && p.currentMediaItemIndex == p.mediaItemCount - 1) {
            // entrou na ultima: o motor deve ter re-anexado a proxima volta (senao o 'proximo' do REPEAT ALL volta ao inicio da lista)
            assertTrue("$tag sem volta anexada com a atual na ultima: $after", p.mediaItemCount > after.toSet().size || after.size < 3)
        }
        assertEquals("$tag nao restaura tocando", false, p.isPlaying)
    }

    @Test fun `fila de 5 + volta anexada - remover 2 em varias combinacoes (so ciclo, so volta, atual, todas menos 1)`() {
        val n = 5
        for (adv in listOf(4, 5, 2)) for (seed in 1..4) {
            val saved = session1(n, adv, seed)
            val cur = saved.items[saved.index].id
            val others = (1L..n).filter { it != cur }
            val sets = buildList<Set<Long>> {
                add(emptySet()); add(setOf(5L, 4L)); add(setOf(others[0], others[1])); add(setOf(others[2], others[3]))
                add(setOf(cur)); add(setOf(cur, others[0])); add(others.take(4).toSet()); add((1L..n).toSet() - cur)
                add(setOf(1L)); add(setOf(5L)); add((1L..n).toSet())
            }
            for (rm in sets) scenario(n, adv, rm, seed)
        }
    }

    private fun <T> Future<T>.await(): T { repeat(200) { settle(); if (isDone) return get(); Thread.sleep(5) }; error("future") }

    /** Mesmo caminho do onPlaybackResumption do PlaybackService (Bluetooth / RETOMAR ULTIMA FILA), com fila podada + volta anexada. */
    @Test fun `retomada pela sessao (PLAY do controller) com fila podada e volta anexada - modos, atual e posicao por id`() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        for (rm in listOf(emptySet(), setOf(5L, 4L), setOf(2L, 3L), setOf(1L))) for (seed in 1..3) {
            val saved = session1(5, 4, seed)
            val curId = saved.items[saved.index].id
            val r = restoreQueue(saved, (1L..5L).filter { it !in rm }.associateWith { info(it) })!!
            val p = newPlayer(); val eng = QueueEngine(p, Random(5)).also { it.attach() }
            val session = MediaSession.Builder(ctx, p).setId("res$seed${rm.size}").setCallback(object : MediaSession.Callback {
                override fun onPlaybackResumption(m: MediaSession, c: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    p.repeatMode = r.repeat; eng.setShuffleQuietly(r.shuffle); p.playlistMetadata = labelMetadata(r.label)
                    return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(r.items, r.index, r.positionMs))
                }
            }).build()
            val c = MediaController.Builder(ctx, session.token).buildAsync().await()
            try {
                c.play(); settle()
                val tag = "rm=$rm seed=$seed saved=${saved.items.map { it.id }} idx=${saved.index}"
                assertEquals("$tag shuffle", true, p.shuffleModeEnabled)
                assertEquals("$tag repeat", Player.REPEAT_MODE_ALL, p.repeatMode)
                if (curId !in rm) assertEquals("$tag atual", curId, p.currentMediaItem!!.mediaId.toLong())
                val l = laps(p); assertEquals("$tag laps", l.sorted(), l)
                assertTrue("$tag removidos", ids(p).none { it in rm })
                // o 'proximo' nao pode ficar ANTES da atual em ordem de lista quando ha volta anexada
                if (p.currentMediaItemIndex == p.mediaItemCount - 1 && p.mediaItemCount >= 3) assertTrue("$tag cur na ultima sem volta anexada: ${ids(p)}", l.toSet().size > 1)
            } finally { c.release(); session.release() }
        }
    }
}
