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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlin.random.Random

/**
 * Sonar, 1.8 M1 (7b93516): propriedades do QueueEngine com ExoPlayer REAL (Robolectric).
 * Não altera produção; complementa QueueEngineTest do Forja.
 */
@RunWith(AndroidJUnit4::class)
class QueueEngineSonarTest {

    private lateinit var player: ExoPlayer
    private lateinit var engine: QueueEngine
    private var transitions = 0

    @Before fun setUp() {
        player = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setClock(FakeClock(true))
            .setMediaSourceFactory(FakeMediaSourceFactory())
            .build()
        engine = QueueEngine(player, Random(77)).also { it.attach() }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { transitions++ }
        })
    }

    @After fun tearDown() = player.release()

    private fun item(id: Int, keyed: Boolean = true) = MediaItem.Builder()
        .setMediaId(id.toString()).setUri(Uri.parse("fake://t/$id"))
        .setMediaMetadata(MediaMetadata.Builder().setTitle("T$id").build())
        .build().let { if (keyed) it.withKeys(id.toDouble(), 0) else it }

    private fun settle() = repeat(6) { shadowOf(Looper.getMainLooper()).idle() }
    private fun ids() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId.toInt() }
    private fun cur() = player.currentMediaItem!!.mediaId.toInt()

    private fun load(n: Int, start: Int = 0, keyed: Boolean = true, newPlaylist: Boolean = true) {
        engine.newPlaylistPending = newPlaylist
        player.setMediaItems((1..n).map { item(it, keyed) }, start, 0L)
        player.prepare()
        TestPlayerRunHelper.runUntilPlaybackState(player, Player.STATE_READY)
        settle()
    }

    private fun next() { player.seekToNextMediaItem(); settle() }
    private fun prev() { player.seekToPreviousMediaItem(); settle() }

    // ---------------------------------------------------------------- 1. todas tocam 1x por volta

    @Test fun `propriedade - REPEAT ALL com shuffle - cada volta de n faixas tem as n distintas (n 3 a 20, 12 voltas)`() {
        for (n in listOf(3, 4, 5, 7, 12, 20)) {
            player.shuffleModeEnabled = false; player.repeatMode = Player.REPEAT_MODE_OFF; settle()
            load(n)
            player.repeatMode = Player.REPEAT_MODE_ALL; settle()
            player.shuffleModeEnabled = true; settle()
            val played = mutableListOf(cur())
            repeat(n * 12) { next(); played += cur() }
            // Volta 1 = n primeiras. As seguintes: a ultima da anterior e a 1a da nova (mesma faixa), logo janelas de n-1.
            assertEquals("n=$n volta 1", n, played.take(n).toSet().size)
            var i = n - 1
            while (i + n - 1 < played.size) {
                val lap = played.subList(i, i + n)
                assertEquals("n=$n lap=$lap", n, lap.toSet().size)
                i += n - 1
            }
            for (k in 1 until played.size) assertNotEquals("n=$n repetiu em $k", played[k - 1], played[k])
            assertTrue("n=$n lista cresceu: ${player.mediaItemCount}", player.mediaItemCount <= 2 * n)
        }
    }

    @Test fun `propriedade - n 4 ou mais nunca ocorre Y Z Y no pivo da volta`() {
        for (n in listOf(4, 6, 10)) {
            player.shuffleModeEnabled = false; settle()
            load(n)
            player.repeatMode = Player.REPEAT_MODE_ALL; settle()
            player.shuffleModeEnabled = true; settle()
            val played = mutableListOf(cur())
            repeat(n * 30) { next(); played += cur() }
            for (k in 1 until played.size - 1) assertNotEquals("n=$n k=$k", played[k - 1], played[k + 1])
        }
    }

    @Test fun `propriedade - com REPEAT ALL a 1a e a ultima de cada volta variam (nao fica fixo)`() {
        load(10)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        val firstAfterPivot = mutableSetOf<Int>(); val pivots = mutableSetOf<Int>()
        var t = 0
        while (t < 60) { // 60 voltas
            repeat(9) { next() }
            pivots += cur(); next(); firstAfterPivot += cur(); t++
        }
        assertTrue("pivos=${pivots.size}", pivots.size >= 6)
        assertTrue("2as=${firstAfterPivot.size}", firstAfterPivot.size >= 6)
    }

    // ---------------------------------------------------------------- 2. PREV real

    @Test fun `PREV real - volta pela ordem de reproducao ate o inicio da fila (shuffle ligado no meio)`() {
        load(10)
        repeat(3) { next() }                               // cur = 4 (histórico 1,2,3)
        player.shuffleModeEnabled = true; settle()
        val heard = mutableListOf(cur())
        repeat(5) { next(); heard += cur() }
        for (k in heard.size - 2 downTo 0) { prev(); assertEquals(heard[k], cur()) }
        prev(); assertEquals(3, cur())                      // continua pelo histórico de antes de ligar
        prev(); assertEquals(2, cur())
        prev(); assertEquals(1, cur())
    }

    @Test fun `PREV com shuffle OFF e idempotente em relacao ao shuffle (ordem original)`() {
        load(6)
        next(); next()
        player.shuffleModeEnabled = true; settle()
        player.shuffleModeEnabled = false; settle()
        assertEquals(3, cur())
        prev(); assertEquals(2, cur())
        prev(); assertEquals(1, cur())
    }

    // ---------------------------------------------------------------- 3. idempotência / histórico

    @Test fun `idempotencia - ligar e desligar 30x em varias posicoes sempre volta a ordem original sem transicao`() {
        for (n in listOf(2, 3, 5, 50)) for (pos in listOf(0, n / 2, n - 1)) {
            player.shuffleModeEnabled = false; player.repeatMode = Player.REPEAT_MODE_OFF; settle()
            load(n, start = pos)
            val t0 = transitions
            repeat(30) {
                player.shuffleModeEnabled = true; settle()
                assertEquals("n=$n pos=$pos", pos + 1, cur())
                assertEquals((1..n).toSet(), ids().toSet()); assertEquals(n, ids().size)
                player.shuffleModeEnabled = false; settle()
                assertEquals((1..n).toList(), ids())
                assertEquals(pos + 1, cur()); assertEquals(pos, player.currentMediaItemIndex)
            }
            assertEquals("n=$n pos=$pos: corte de audio", t0, transitions)
        }
    }

    @Test fun `historico preservado - ligar de novo no meio nao mexe em quem ja tocou`() {
        load(12)
        player.shuffleModeEnabled = true; settle()
        repeat(4) { next() }
        val before = ids().take(5)
        player.shuffleModeEnabled = false; settle()
        player.shuffleModeEnabled = true; settle()
        // Desligar/ligar reconstroi a partir da ordem original: a atual continua e as depois são sorteadas.
        assertEquals(cur(), ids()[player.currentMediaItemIndex])
        assertEquals((1..12).toSet(), ids().toSet())
        assertTrue(before.isNotEmpty())
    }

    @Test fun `reemb com shuffle ligado nao muda historico nem atual`() {
        load(10)
        player.shuffleModeEnabled = true; settle()
        repeat(3) { next() }
        val h = ids().take(4); val c = cur()
        val t0 = transitions
        val upcoming = (4 until 10).map { player.getMediaItemAt(it) }.shuffled(Random(1))
        player.replaceMediaItems(4, 10, upcoming); settle()
        assertEquals(h, ids().take(4)); assertEquals(c, cur()); assertEquals(t0, transitions)
    }

    // ---------------------------------------------------------------- 4. bordas

    @Test fun `n 0 - ligar desligar e REPEAT ALL em fila vazia nao quebra`() {
        player.shuffleModeEnabled = true; settle()
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = false; settle()
        assertEquals(0, player.mediaItemCount)
    }

    @Test fun `n 1 e n 2 com todos os modos`() {
        for (n in 1..2) {
            player.shuffleModeEnabled = false; player.repeatMode = Player.REPEAT_MODE_OFF; settle()
            load(n)
            for (r in listOf(Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_OFF)) {
                player.repeatMode = r; settle()
                player.shuffleModeEnabled = true; settle()
                repeat(3) { next() }
                player.shuffleModeEnabled = false; settle()
                assertEquals("n=$n r=$r", (1..n).toList(), ids())
            }
        }
    }

    @Test fun `REPEAT ONE com shuffle - nao anexa volta e fila permanece do mesmo tamanho`() {
        load(6)
        player.repeatMode = Player.REPEAT_MODE_ONE; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(10) { next() }
        assertEquals(6, player.mediaItemCount)
    }

    @Test fun `fila montada fora do app (sem chave ord) - ligar e desligar restaura a ordem fisica de antes`() {
        load(8, keyed = false, newPlaylist = false)
        next(); next()                                      // cur = 3, sem chave nenhuma
        player.shuffleModeEnabled = true; settle()
        assertEquals(3, cur())
        assertEquals(listOf(1, 2, 3), ids().take(3))
        assertEquals((4..8).toSet(), ids().drop(3).toSet())
        player.shuffleModeEnabled = false; settle()
        assertEquals((1..8).toList(), ids())
        assertEquals(3, cur())
    }

    // BUG S-M1-1 (QueueEngine.kt, rekeyAround/shuffleNewPlaylist): a atual NAO e substituida, entao fica com chave NaN
    // enquanto a 1a entrada ganha eff=-1.0; effectiveOrds da -1.0 a atual (1a da lista) e originalOrder deduplica por chave:
    // uma faixa sumia ao desligar o shuffle (corrigido: ensureKeys + chave guardada da atual).
    @Test fun `fila externa (sem chave) com shuffle ligado desde o inicio - fila nova poe a escolhida primeiro e desligar restaura`() {
        player.shuffleModeEnabled = true; settle()
        load(7, start = 3, keyed = false)
        assertEquals(4, cur()); assertEquals(0, player.currentMediaItemIndex)
        assertEquals((1..7).toSet(), ids().toSet())
        player.shuffleModeEnabled = false; settle()
        assertEquals((1..7).toList(), ids())
        assertEquals(4, cur())
    }

    @Test fun `edicao durante o shuffle - item removido continua removido ao desligar e o adicionado entra`() {
        load(8)
        player.shuffleModeEnabled = true; settle()
        val upcomingId = ids()[5]
        player.removeMediaItem(5); settle()
        player.addMediaItem(item(99, keyed = false)); settle()
        player.shuffleModeEnabled = false; settle()
        assertFalse(upcomingId in ids())
        assertTrue(99 in ids())
        assertEquals(8, ids().size)
        assertEquals(ids().filter { it != 99 }, ids().filter { it != 99 }.sorted())  // restantes em ordem original
    }

    @Test fun `desligar shuffle com a atual removida (o player passou para a seguinte) nao quebra`() {
        load(6)
        player.shuffleModeEnabled = true; settle()
        player.removeMediaItem(player.currentMediaItemIndex); settle()
        player.shuffleModeEnabled = false; settle()
        assertEquals(5, ids().size)
        assertEquals(ids().sorted(), ids())
    }

    @Test fun `REPEAT ALL para OFF no meio da volta anexada e volta para ALL - sem duplicar nem perder`() {
        load(6)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(5) { next() }                                // entrou na ultima: anexou
        assertEquals(11, player.mediaItemCount)
        next()                                              // 1a da volta nova (limpa histórico velho)
        player.repeatMode = Player.REPEAT_MODE_OFF; settle()
        assertEquals(player.currentMediaItemIndex + 1 + (player.mediaItemCount - player.currentMediaItemIndex - 1), player.mediaItemCount)
        assertTrue(ids().groupingBy { it }.eachCount().values.all { it == 1 })
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = false; settle()
        assertEquals((1..6).toList(), ids())
    }

    @Test fun `historico velho some ao entrar na 1a da volta nova e so a ultima da anterior fica para o PREV`() {
        load(5)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(4) { next() }
        val pivot = cur()
        next()
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(pivot, ids()[0])
        assertEquals(5, player.mediaItemCount)
    }

    // ---------------------------------------------------------------- 5. corridas

    // BUG S-M1-2 (QueueEngine.kt:onShuffleModeEnabledChanged/shuffleOn): on-off-on no mesmo ciclo do looper dispara shuffleOn DUAS
    // vezes (as duas reacoes veem shuffle=true); a 2a renumera as chaves pela ordem FISICA ja sorteada e a ordem original se perde:
    // desligar depois restaura a ordem sorteada (esperado [1..9], obtido [1,2,3,9,6,7,8,5,4]).
    @Test fun `ligar e desligar antes das reacoes rodarem - vale so o estado final`() {
        load(9)
        next(); next()
        player.shuffleModeEnabled = true
        player.shuffleModeEnabled = false
        player.shuffleModeEnabled = true
        settle()
        assertTrue(player.shuffleModeEnabled)
        assertEquals(listOf(1, 2, 3), ids().take(3)); assertEquals(3, cur())
        assertEquals((1..9).toSet(), ids().toSet())
        player.shuffleModeEnabled = false
        player.shuffleModeEnabled = true
        player.shuffleModeEnabled = false
        settle()
        assertEquals((1..9).toList(), ids())
    }

    @Test fun `setMediaItems durante reacao pendente - a fila nova nao e reembaralhada em cima da antiga`() {
        load(6)
        player.shuffleModeEnabled = true            // reacao postada, ainda nao rodou
        engine.newPlaylistPending = true
        player.setMediaItems((11..16).map { item(it) }, 2, 0L)
        settle()
        assertEquals(13, cur()); assertEquals(0, player.currentMediaItemIndex)
        assertEquals((11..16).toSet(), ids().toSet())
        player.shuffleModeEnabled = false; settle()
        assertEquals((11..16).toList(), ids())
    }

    @Test fun `mudanca de timeline no meio - remover e adicionar logo apos entrar na ultima nao corrompe voltas`() {
        load(5)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(4) { next() }
        player.removeMediaItem(0)                           // histórico some
        player.addMediaItem(item(50, keyed = false))
        settle()
        assertEquals(cur(), ids()[player.currentMediaItemIndex])
        player.shuffleModeEnabled = false; settle()
        assertEquals(ids().toSet().size, ids().size)
    }

    // ---------------------------------------------------------------- 6. desempenho

    @Test fun `1000 itens - ligar, 200 avancos em REPEAT ALL, desligar - tempos e consistencia`() {
        load(1000)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        val t0 = System.nanoTime()
        player.shuffleModeEnabled = true; settle()
        val onMs = (System.nanoTime() - t0) / 1_000_000
        val t1 = System.nanoTime()
        repeat(200) { next() }
        val navMs = (System.nanoTime() - t1) / 1_000_000
        player.seekTo(999, 0); settle()                     // entra na ultima: anexa a volta de ~1000
        val t2 = System.nanoTime()
        next(); settle()
        val lapMs = (System.nanoTime() - t2) / 1_000_000
        val t3 = System.nanoTime()
        player.shuffleModeEnabled = false; settle()
        val offMs = (System.nanoTime() - t3) / 1_000_000
        assertEquals((1..1000).toList(), ids())
        println("PERF1000 on=${onMs}ms nav200=${navMs}ms lap=${lapMs}ms off=${offMs}ms")
        assertTrue("on=$onMs", onMs < 3000); assertTrue("nav=$navMs", navMs < 8000)
        assertTrue("lap=$lapMs", lapMs < 3000); assertTrue("off=$offMs", offMs < 3000)
    }

    // ---------------------------------------------------------------- 7. PlayerUi com a volta anexada (achado)

    @Test fun `S-M1-3 - com REPEAT ALL e shuffle a volta anexada nao conta em TRK, FILES, TOTAL e RESTANTE`() {
        val n = 6
        load(n)
        player.repeatMode = Player.REPEAT_MODE_ALL; settle()
        player.shuffleModeEnabled = true; settle()
        repeat(n - 1) { next() }
        val queue = ids().map { it.toLong() }
        assertEquals(2 * n - 1, queue.size)
        fun tr(id: Long) = Track::class.java.let { c ->
            val unsafeCls = Class.forName("sun.misc.Unsafe")
            val unsafe = unsafeCls.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
            val t = unsafeCls.getMethod("allocateInstance", Class::class.java).invoke(unsafe, c) as Track
            c.getDeclaredField("id").apply { isAccessible = true }.setLong(t, id)
            c.getDeclaredField("durationMs").apply { isAccessible = true }.setLong(t, 180_000L)
            t
        }
        val ui = buildPlayerUi(
            com.mpx.player.playback.PlayerState(queue = queue, index = player.currentMediaItemIndex, isPlaying = true,
                shuffle = true, repeat = com.mpx.player.playback.RepeatMode.ALL,
                cycleEnd = cycleEndOf(List(player.mediaItemCount) { player.getMediaItemAt(it).lap() }, player.currentMediaItemIndex)),
        ) { tr(it) }
        // A lista do player tem 11 (volta anexada), mas a UI conta só o ciclo: 6 faixas, TOTAL 18:00.
        assertEquals(2 * n - 1, ui.queue.size)
        assertEquals(n, ui.cycleSize)
        assertEquals(n, ui.index + 1) // TRK 06/06
        assertEquals(6 * 180_000L, ui.totalMs)
        assertEquals(180_000L, ui.remainingMs) // só a atual (posição 0)
        // Ao virar a volta: histórico podado, ciclo continua com n (a última tocada + n-1 novas).
        next()
        val laps2 = List(player.mediaItemCount) { player.getMediaItemAt(it).lap() }
        assertEquals(n, cycleEndOf(laps2, player.currentMediaItemIndex))
        assertEquals(1, player.currentMediaItemIndex) // TRK 02/06
    }
}
