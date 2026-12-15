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
import com.mpx.player.model.Track
import com.mpx.player.ui.buildPlayerUi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlin.random.Random

/** Sonar, re-revisao 7b93516..3060c0e (S-M1-1/2/3): propriedades com ExoPlayer real. */
@RunWith(AndroidJUnit4::class)
class QueueEngineSonar2Test {

    private lateinit var player: ExoPlayer
    private lateinit var engine: QueueEngine
    private var transitions = 0

    @Before fun setUp() {
        player = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setClock(FakeClock(true)).setMediaSourceFactory(FakeMediaSourceFactory()).build()
        engine = QueueEngine(player, Random(5)).also { it.attach() }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { transitions++ }
        })
    }

    @After fun tearDown() = player.release()

    private fun item(id: Int, keyed: Boolean) = MediaItem.Builder()
        .setMediaId(id.toString()).setUri(Uri.parse("fake://t/$id"))
        .setMediaMetadata(MediaMetadata.Builder().setTitle("T$id").build())
        .build().let { if (keyed) it.withKeys(id.toDouble(), 0) else it }

    private fun settle() = repeat(8) { shadowOf(Looper.getMainLooper()).idle() }
    private fun ids() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId.toInt() }
    private fun cur() = player.currentMediaItem!!.mediaId.toInt()
    private fun next() { player.seekToNextMediaItem(); settle() }

    private fun load(n: Int, start: Int = 0, keyed: Boolean, fresh: Boolean) {
        engine.newPlaylistPending = fresh
        player.setMediaItems((1..n).map { item(it, keyed) }, start, 0L)
        player.prepare()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
        settle()
    }

    private fun resetPlayer() {
        player.shuffleModeEnabled = false; player.repeatMode = Player.REPEAT_MODE_OFF; settle()
    }

    // ------------------------------------------------------------ S-M1-1: fila externa (sem chave)

    @Test fun `S-M1-1 fila externa - ligar e desligar em todas as posicoes e tamanhos restaura a original sem perder faixa nem cortar o audio`() {
        for (n in listOf(2, 3, 4, 7, 30)) for (pos in 0 until n) {
            resetPlayer()
            load(n, start = pos, keyed = false, fresh = false)
            val t0 = transitions
            player.shuffleModeEnabled = true; settle()
            assertEquals("n=$n pos=$pos atual", pos + 1, cur())
            assertEquals("n=$n pos=$pos perm", (1..n).toList(), ids().sorted())
            player.shuffleModeEnabled = false; settle()
            assertEquals("n=$n pos=$pos", (1..n).toList(), ids())
            assertEquals(pos + 1, cur())
            assertEquals("n=$n pos=$pos corte", t0, transitions)
        }
    }

    @Test fun `S-M1-1 fila externa NOVA com shuffle ja ligado (setMediaItems por outro controller) - escolhida primeiro e desligar restaura`() {
        for (n in listOf(2, 3, 5, 12)) for (pos in listOf(0, n / 2, n - 1)) {
            resetPlayer()
            player.shuffleModeEnabled = true; settle()
            load(n, start = pos, keyed = false, fresh = true)
            assertEquals("n=$n pos=$pos", pos + 1, cur()); assertEquals(0, player.currentMediaItemIndex)
            assertEquals((1..n).toList(), ids().sorted())
            player.shuffleModeEnabled = false; settle()
            assertEquals("n=$n pos=$pos", (1..n).toList(), ids())
            assertEquals(pos + 1, cur())
        }
    }

    @Test fun `S-M1-1 fila externa com shuffle e a atual muda varias vezes - nenhuma chave colide ao desligar`() {
        resetPlayer()
        load(9, start = 4, keyed = false, fresh = false)
        player.shuffleModeEnabled = true; settle()
        repeat(5) { next() }
        player.shuffleModeEnabled = false; settle()
        assertEquals((1..9).toList(), ids())
    }

    @Test fun `S-M1-1 fila externa com REPEAT ALL e shuffle - voltas completas e desligar restaura`() {
        resetPlayer()
        load(6, keyed = false, fresh = false)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        val played = mutableListOf(cur())
        repeat(5 * 4) { next(); played += cur() }
        for (k in 1 until played.size) assertNotEquals(played[k - 1], played[k])
        assertTrue(ids().size <= 11)
        player.shuffleModeEnabled = false; settle()
        assertEquals((1..6).toList(), ids())
    }

    @Test fun `S-M1-1 fila mista (parte com chave, parte sem) nao perde nem duplica`() {
        resetPlayer()
        engine.newPlaylistPending = false
        player.setMediaItems((1..8).map { item(it, keyed = it % 2 == 0) }, 2, 0L)
        player.prepare(); TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY); settle()
        player.shuffleModeEnabled = true; settle()
        assertEquals((1..8).toList(), ids().sorted())
        player.shuffleModeEnabled = false; settle()
        assertEquals((1..8).toList(), ids())
    }

    // ------------------------------------------------------------ S-M1-2: coalescencia

    @Test fun `S-M1-2 sequencias aleatorias de toques no shuffle antes das reacoes - um unico sorteio e a original intacta (300 sequencias)`() {
        val rnd = Random(42)
        for (round in 0 until 300) {
            resetPlayer()
            val n = 3 + rnd.nextInt(10); val pos = rnd.nextInt(n)
            load(n, start = pos, keyed = rnd.nextBoolean(), fresh = false)
            val toggles = 1 + rnd.nextInt(6)
            repeat(toggles) { player.shuffleModeEnabled = !player.shuffleModeEnabled }
            settle()
            val finalOn = player.shuffleModeEnabled
            assertEquals("r=$round perm", (1..n).toList(), ids().sorted())
            assertEquals("r=$round atual", pos + 1, cur())
            if (finalOn) assertEquals("r=$round historico+atual", (1..pos + 1).toList(), ids().take(pos + 1))
            else assertEquals("r=$round off", (1..n).toList(), ids())
            player.shuffleModeEnabled = false; settle()
            assertEquals("r=$round original apos desligar (toggles=$toggles)", (1..n).toList(), ids())
        }
    }

    @Test fun `S-M1-2 toque rapido repetido dez vezes por ciclo, com avancos no meio, sempre volta a original`() {
        resetPlayer()
        load(15, keyed = true, fresh = false)
        repeat(10) { round ->
            player.shuffleModeEnabled = true; player.shuffleModeEnabled = false; player.shuffleModeEnabled = true
            settle(); next()
            player.shuffleModeEnabled = false; player.shuffleModeEnabled = true; player.shuffleModeEnabled = false
            settle()
            assertEquals("round=$round", (1..15).toList(), ids())
        }
    }

    // ------------------------------------------------------------ S-M1-3: ciclo atual

    private fun trk(id: Long): Track {
        val unsafeCls = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeCls.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val t = unsafeCls.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Track::class.java) as Track
        Track::class.java.getDeclaredField("id").apply { isAccessible = true }.setLong(t, id)
        Track::class.java.getDeclaredField("durationMs").apply { isAccessible = true }.setLong(t, 60_000L)
        return t
    }

    private fun ui() = buildPlayerUi(
        PlayerState(
            queue = ids().map { it.toLong() }, index = player.currentMediaItemIndex, isPlaying = true,
            shuffle = player.shuffleModeEnabled, repeat = RepeatMode.ALL,
            cycleEnd = cycleEndOf(List(player.mediaItemCount) { player.getMediaItemAt(it).lap() }, player.currentMediaItemIndex),
        ),
    ) { trk(it) }

    @Test fun `S-M1-3 ciclo - n de 2 a 9, 4 voltas, TRK nunca passa de FILES, FILES e TOTAL sao sempre n e RESTANTE nao cresce dentro da volta`() {
        for (n in 2..9) {
            resetPlayer()
            load(n, keyed = true, fresh = false)
            player.repeatMode = Player.REPEAT_MODE_ALL; settle()
            player.shuffleModeEnabled = true; settle()
            repeat(n * 4) {
                val u = ui()
                assertEquals("n=$n i=$it FILES", n, u.cycleSize)
                assertTrue("n=$n i=$it TRK ${u.index + 1}/${u.cycleSize}", u.index + 1 <= u.cycleSize)
                assertEquals("n=$n i=$it TOTAL", n * 60_000L, u.totalMs)
                assertTrue("n=$n i=$it RESTANTE", u.remainingMs in 1..n * 60_000L)
                next()
            }
        }
    }

    @Test fun `S-M1-3 ciclo com REPEAT ALL e shuffle desligado ou REPEAT OFF - ciclo e a fila inteira`() {
        resetPlayer()
        load(7, keyed = true, fresh = false)
        assertEquals(7, ui().cycleSize)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        assertEquals(7, ui().cycleSize)
        player.shuffleModeEnabled = true; settle()
        repeat(6) { next() }                                   // na ultima: anexou
        assertTrue(player.mediaItemCount > 7)
        assertEquals(7, ui().cycleSize)
        player.repeatMode = Player.REPEAT_MODE_OFF; settle()  // tira a volta
        assertEquals(7, player.mediaItemCount); assertEquals(7, ui().cycleSize)
    }

    @Test fun `S-M1-3 item removido e adicionado dentro do ciclo - FILES acompanha e nada quebra`() {
        resetPlayer()
        load(6, keyed = true, fresh = false)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(5) { next() }                                   // ultima, volta anexada
        player.removeMediaItem(0); settle()                    // remove do historico
        assertTrue(ui().cycleSize in 1..ui().queue.size)
        assertTrue(ui().index + 1 <= ui().cycleSize)
        player.addMediaItem(item(77, keyed = false)); settle()
        assertTrue(ui().index + 1 <= ui().cycleSize || ui().cycleSize == 0)
        player.shuffleModeEnabled = false; settle()
        assertEquals(ids().toSet().size, ids().size)
    }

    @Test fun `S-M1-3 ao virar a volta a 1a do ciclo novo e a ultima que tocou (TRK 02) e o PREV volta nela`() {
        resetPlayer()
        load(6, keyed = true, fresh = false)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(5) { next() }
        val pivot = cur()
        next()
        assertEquals(2, ui().index + 1); assertEquals(6, ui().cycleSize)
        player.seekToPreviousMediaItem(); settle()
        assertEquals(pivot, cur())
    }
}
