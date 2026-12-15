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
import com.mpx.player.data.SavedEntry
import com.mpx.player.data.SavedQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Sonar, #16 94d25e5 (S-M2-2/3): SD parcial no boot e depois total; gravacao periodica so com posicao andando. */
@RunWith(AndroidJUnit4::class)
class KeepMissingSonarTest {
    private val players = mutableListOf<ExoPlayer>()
    @After fun tearDown() = players.forEach { it.release() }
    private fun info(id: Long) = QueueTrackInfo(id, Uri.parse("fake://$id"), "T$id", "A", "B", 1L)
    private fun settle() = repeat(8) { shadowOf(Looper.getMainLooper()).idle() }
    private fun saved(index: Int, pos: Long = 1000) = SavedQueue(
        (1L..8L).map { SavedEntry(it, it - 1.0, 0) }, index, pos, true, 2, "L", 1L)

    private fun boot(r: RestoredQueue): ExoPlayer {
        val p = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()).setClock(FakeClock(true))
            .setMediaSourceFactory(FakeMediaSourceFactory()).build().also { players += it }
        p.setMediaItems(r.items, r.index, r.positionMs); p.prepare()
        TestPlayerRunHelper.runUntilPlaybackState(p, Player.STATE_READY); settle()
        return p
    }

    @Test fun `SD parcial no boot - enquanto a fila nao muda o arquivo gravado mantem as ausentes, com indice e posicao novos`() {
        val gone = setOf(2L, 3L, 7L)
        val r = restoreQueue(saved(index = 4), (1L..8L).filter { it !in gone }.associateWith { info(it) })!!
        assertTrue(r.pruned)
        val p = boot(r)
        repeat(2) { p.seekToNextMediaItem(); settle() }                 // mudou so a atual
        val snap = p.snapshotQueue(5L)!!
        val out = keepMissing(snap, r)!!
        assertEquals((1L..8L).toList(), out.items.map { it.id })       // arquivo ORIGINAL (com as 3 ausentes)
        assertEquals(snap.items.map { it.id }[snap.index], out.items[out.index].id)  // indice aponta a mesma faixa
        assertEquals(snap.positionMs, out.positionMs)
        // 2o boot, agora com TODAS as faixas: restaura inteira e na faixa em que parou
        val r2 = restoreQueue(QueueCodec.fromJson(QueueCodec.toJson(out))!!, (1L..8L).associateWith { info(it) })!!
        assertFalse(r2.pruned)
        assertEquals(8, r2.items.size)
        assertEquals(out.items[out.index].id.toString(), r2.items[r2.index].mediaId)
    }

    @Test fun `na 1a mudanca real da fila vale a fila do player (ausentes saem do arquivo, por decisao)`() {
        val r = restoreQueue(saved(2), (1L..8L).filter { it != 5L }.associateWith { info(it) })!!
        val p = boot(r)
        p.removeMediaItem(0); settle()
        assertNull(keepMissing(p.snapshotQueue(1L)!!, r))
        p.addMediaItem(r.items[0]); settle()
        assertNull(keepMissing(p.snapshotQueue(1L)!!, r))
    }

    @Test fun `mudar so ordem original (ord) ou so a ordem fisica tambem invalida o keepMissing`() {
        val r = restoreQueue(saved(2), (1L..8L).filter { it != 5L }.associateWith { info(it) })!!
        val p = boot(r)
        p.moveMediaItem(0, 3); settle()
        assertNull(keepMissing(p.snapshotQueue(1L)!!, r))
    }

    @Test fun `sem nada podado nao ha keepMissing e onlySmallPositionChange respeita todos os campos`() {
        val full = restoreQueue(saved(2), (1L..8L).associateWith { info(it) })!!
        assertFalse(full.pruned)
        val p = boot(full)
        assertNull(keepMissing(p.snapshotQueue(1L)!!, full))
        val a = saved(2, 1_000); 
        assertTrue(onlySmallPositionChange(a, a.copy(positionMs = 20_000), 30_000))
        assertFalse(onlySmallPositionChange(a, a.copy(positionMs = 31_000), 30_000))
        assertFalse(onlySmallPositionChange(a, a.copy(positionMs = 1_000, index = 3), 30_000))
        assertFalse(onlySmallPositionChange(a, a.copy(shuffle = false), 30_000))
        assertFalse(onlySmallPositionChange(a, a.copy(repeat = 0), 30_000))
        assertFalse(onlySmallPositionChange(a, a.copy(label = "outro"), 30_000))
        assertFalse(onlySmallPositionChange(null, a, 30_000))
        assertTrue("voltar na posicao (seek para tras) tambem conta pelo modulo", !onlySmallPositionChange(a.copy(positionMs = 100_000), a, 30_000))
    }
}
