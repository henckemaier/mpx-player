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
import com.mpx.player.data.QueueStore
import com.mpx.player.data.QueueTrackInfo
import com.mpx.player.data.SavedEntry
import com.mpx.player.data.SavedQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * Sonar, #16 6b5cbcc (S-M2-5): TODOS os caminhos de saida do QueueSaver (debounce/periodico/finalSnapshot
 * duas vezes, como onTaskRemoved + onDestroy) com a fila restaurada PODADA, gravando num QueueStore real:
 * a fila inteira sobrevive e um 2o boot com tudo presente restaura tudo.
 */
@RunWith(AndroidJUnit4::class)
class ExitPathsSonarTest {
    @get:Rule val tmp = TemporaryFolder()
    private val players = mutableListOf<ExoPlayer>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @After fun tearDown() { scope.cancel(); players.forEach { it.release() } }

    private fun info(id: Long) = QueueTrackInfo(id, Uri.parse("fake://$id"), "T$id", "A", "B", 1L)
    private fun settle() = repeat(10) { shadowOf(Looper.getMainLooper()).idle() }
    private val file get() = java.io.File(tmp.root, "queue_state.json")

    private fun boot(saved: SavedQueue, available: Set<Long>, store: QueueStore): Pair<ExoPlayer, QueueSaver> {
        val r = restoreQueue(saved, available.associateWith { info(it) })!!
        val p = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()).setClock(FakeClock(true))
            .setMediaSourceFactory(FakeMediaSourceFactory()).build().also { players += it }
        val s = QueueSaver(p, scope, { 7L }, { store.save(it) })
        s.attach(); s.enabled = false
        p.repeatMode = r.repeat
        p.setMediaItems(r.items, r.index, r.positionMs); p.prepare()
        TestPlayerRunHelper.runUntilPlaybackState(p, Player.STATE_READY); settle()
        s.keepMissingFrom(r); s.enabled = true
        return p to s
    }

    private val original = SavedQueue((1L..5L).map { SavedEntry(it, it - 1.0, 0) }, 3, 12_000, false, 1, "ROCK", 1L)

    @Test fun `restaura podada (5 para 3), fecha duas vezes (onTaskRemoved + onDestroy) e reabre com tudo presente - fila inteira`() = runBlocking {
        val store = QueueStore(file)
        store.save(original)
        val (p, s) = boot(QueueCodec.fromJson(QueueCodec.toJson(original))!!, setOf(1L, 3L, 5L), store)
        assertEquals(3, p.mediaItemCount)
        // caminhos: debounce/timer (saveNow), timer, final x2
        s.saveNow(); s.saveNow(periodic = true)
        store.save(s.finalSnapshot()!!); store.save(s.finalSnapshot()!!)
        val onDisk = store.load()!!
        assertEquals((1L..5L).toList(), onDisk.items.map { it.id })
        val p2 = boot(onDisk, (1L..5L).toSet(), store).first
        assertEquals((1L..5L).map { "$it" }, List(p2.mediaItemCount) { p2.getMediaItemAt(it).mediaId })
    }

    @Test fun `mexeu na fila (remover) - o final grava a fila REAL e as ausentes saem (decisao documentada)`() = runBlocking {
        val store = QueueStore(file); store.save(original)
        val (p, s) = boot(original, setOf(1L, 3L, 5L), store)
        p.removeMediaItem(0); settle()
        val f = s.finalSnapshot()!!
        assertEquals(listOf(3L, 5L), f.items.map { it.id })
    }

    @Test fun `avancou de faixa sem mexer na fila - final mantem as 5 e o indice aponta a faixa certa`() = runBlocking {
        val store = QueueStore(file); store.save(original)
        val (p, s) = boot(original, setOf(1L, 3L, 5L), store)       // atual era a 4 (ausente) -> vai p/ a proxima existente (5)
        assertEquals("5", p.currentMediaItem!!.mediaId)
        p.seekToPreviousMediaItem(); settle()
        val f = s.finalSnapshot()!!
        assertEquals(5, f.items.size)
        assertEquals(3L, f.items[f.index].id)
    }

    @Test fun `finalSnapshot desligado ou fila vazia nao grava (null)`() {
        val store = QueueStore(file)
        val p = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()).build().also { players += it }
        val s = QueueSaver(p, scope, { 1L }, { store.save(it) })
        assertNull(s.finalSnapshot())            // desligado
        s.enabled = true
        assertNull(s.finalSnapshot())            // fila vazia: nao sobrescreve a ultima salva
        assertFalse(file.exists())
    }

    @Test fun `linhas do CMD LOG - shuffleLine e repeatLine`() {
        assertEquals("> SHUFFLE ON", shuffleLine(true)); assertEquals("> SHUFFLE OFF", shuffleLine(false))
        assertEquals("> REPEAT OFF", repeatLine(Player.REPEAT_MODE_OFF))
        assertEquals("> REPEAT ALL", repeatLine(Player.REPEAT_MODE_ALL))
        assertEquals("> REPEAT ONE", repeatLine(Player.REPEAT_MODE_ONE))
        assertEquals("> REPEAT OFF", repeatLine(99))
    }
}
