package com.mpx.player.data

import com.mpx.player.playback.MAX_CONSECUTIVE_SKIPS
import com.mpx.player.playback.nextSkipAllowed
import com.mpx.player.playback.shuffledWithFirst
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer
import kotlin.random.Random

/** Delta 8283789..f5dfa03: M1 (afterScan), B2 (contador espelho), B3 (param last), B7b (NFC). JVM puro. */
class Delta2Test {

    // ------------------------------------------------------------ B3 shuffledWithFirst(last)
    @Test fun `B3 n 1 e n 2 com last`() {
        assertEquals(listOf(0), shuffledWithFirst(1, 0, Random(1), last = 0).toList())
        assertEquals(listOf(0), shuffledWithFirst(1, 0, Random(1), last = 5).toList())
        assertEquals(listOf(1, 0), shuffledWithFirst(2, first = 1, random = Random(1), last = 0).toList())   // so ha uma opcao
        assertEquals(listOf(0, 1), shuffledWithFirst(2, first = 0, random = Random(1), last = 0).toList())   // last==first: ignora
    }

    @Test fun `B3 last negativo, enorme ou igual ao first nunca quebra a permutacao`() {
        for (n in listOf(1, 2, 3, 10, 700)) for (last in listOf(-1, -99, 0, n - 1, n, Int.MAX_VALUE, Int.MIN_VALUE)) for (first in listOf(0, n / 2, n - 1)) {
            val o = shuffledWithFirst(n, first, Random(n * 31 + last), last)
            assertEquals((0 until n).toList(), o.sorted())
            assertEquals(first.coerceIn(0, n - 1), o[0])
        }
    }

    @Test fun `B3 com last valido ele fica por ultimo (n 3, 10 e 700)`() {
        for (n in listOf(3, 10, 700)) repeat(30) { s ->
            val o = shuffledWithFirst(n, first = 0, random = Random(s), last = n - 1)
            assertEquals(n - 1, o.last())
        }
    }

    @Test fun `B3 o resto (sem first e last) continua sem vies (chi2)`() {
        val trials = 60_000; val counts = HashMap<List<Int>, Int>()
        repeat(trials) { counts.merge(shuffledWithFirst(5, 0, Random.Default, last = 4).toList(), 1, Int::plus) }
        assertEquals(6, counts.size)                       // 3! ordens do meio
        val e = trials / 6.0
        val chi = counts.values.sumOf { (it - e) * (it - e) / e }
        assertTrue("chi2(5 gl)=$chi (critico 0,001=20,5)", chi < 20.5)
    }

    /** Simula voltas do REPEAT ALL como o PlaybackService: atual=primeira da ordem, last=a que acabou (ultima da ordem). */
    private fun laps(n: Int, count: Int, seed: Int): List<List<Int>> {
        val rnd = Random(seed)
        var order = shuffledWithFirst(n, 0, rnd).toList()
        val out = mutableListOf(order)
        repeat(count) {
            val ended = order.last(); val entering = order.first()
            order = shuffledWithFirst(n, entering, rnd, last = ended).toList()
            out += order
        }
        return out
    }

    @Test fun `B3 CARACTERIZACAO - nas voltas seguintes a primeira e a ultima ficam FIXAS (so o meio muda)`() {
        val l = laps(10, 40, 1)
        assertEquals("primeira sempre a mesma", 1, l.drop(1).map { it.first() }.toSet().size)
        assertEquals("ultima sempre a mesma", 1, l.drop(1).map { it.last() }.toSet().size)
        assertTrue("o meio varia", l.drop(1).map { it.subList(1, 9) }.toSet().size > 30)
    }

    @Test fun `B3 CARACTERIZACAO - com 3 faixas a ordem nunca muda depois da primeira volta`() {
        val l = laps(3, 20, 3)
        assertEquals(1, l.drop(1).toSet().size)
    }

    @Test fun `B3 com 4 faixas ha so 2 ordens possiveis nas voltas`() {
        assertTrue(laps(4, 60, 5).drop(1).toSet().size <= 2)
    }

    // ------------------------------------------------------------ M1 afterScan
    @Test fun `M1 falha mantem a MESMA lista anterior (identidade) e scanned true`() {
        val prev = listOf<com.mpx.player.model.Track>()
        val out = afterScan(prev, Result.failure(RuntimeException("x")))
        assertTrue(out.tracks === prev); assertTrue(out.scanned); assertTrue(out.failed)
    }

    @Test fun `M1 sucesso depois de falha limpa failed e troca a lista`() {
        val fail = afterScan(emptyList(), Result.failure(RuntimeException("x")))
        val ok = afterScan(fail.tracks, Result.success(emptyList()))
        assertFalse(ok.failed); assertTrue(ok.scanned)
    }

    @Test fun `M1 qualquer excecao (inclusive Error customizado) vira falha sem lancar`() {
        for (t in listOf<Throwable>(IllegalStateException(), java.io.IOException(), SecurityException(), OutOfMemoryError()))
            assertTrue(afterScan(emptyList(), Result.failure(t)).failed)
    }

    @Test fun `M1 RISCO - falha do 1o scan (scanned true e lista vazia) faz ArchiveLogic_shouldReset zerar o historico do yt-dlp`() {
        // O Downloader decide com lib.scanned && 0 faixas em Music/MPX; nao consulta scanFailed.
        val out = afterScan(emptyList(), Result.failure(RuntimeException("MediaStore")))
        val inMpx = out.tracks.count { true }
        assertTrue("historico seria apagado por causa de um scan que FALHOU", ArchiveLogic.shouldReset(archiveEntries = 120, downloadedTracksInLibrary = inMpx, libraryScanned = out.scanned))
    }

    // ------------------------------------------------------------ B2 contador espelho (controller x service)
    /** Os dois lados usam nextSkipAllowed + contador; reset quando toca. Garante que o aviso nunca passa do limite do service. */
    @Test fun `B2 o aviso (controller) e o pulo (service) param juntos no limite`() {
        var svc = 0; var ctl = 0; var notices = 0; var skips = 0
        val code = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        repeat(12) {
            val svcAllowed = nextSkipAllowed(svc, code, true)
            val ctlAllowed = nextSkipAllowed(ctl, code, true)
            if (svcAllowed) { svc++; skips++ }
            if (ctlAllowed) { ctl++; notices++ }
        }
        assertEquals(MAX_CONSECUTIVE_SKIPS, skips); assertEquals(skips, notices)
    }

    @Test fun `B2 sem sincronismo de reset os contadores divergem (o risco do espelho)`() {
        // Se o controller zerar (refresh com isPlaying) e o service nao (ou vice-versa) o aviso mente.
        var svc = 5; var ctl = 0
        val code = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        assertFalse(nextSkipAllowed(svc, code, true)); assertTrue(nextSkipAllowed(ctl, code, true))
    }

    // ------------------------------------------------------------ B7b NFC
    private fun seg(p: String) = PlaylistMatcher.segments(p)

    @Test fun `B7b NFD e NFC viram os mesmos segmentos`() {
        val nfd = Normalizer.normalize("Música/Café/Água.mp3", Normalizer.Form.NFD)
        val nfc = Normalizer.normalize(nfd, Normalizer.Form.NFC)
        assertTrue(nfd != nfc)
        assertEquals(seg(nfc), seg(nfd))
    }

    @Test fun `B7b casa NFD da entrada com NFC da biblioteca e o inverso`() {
        val nfc = "Café.mp3"; val nfd = Normalizer.normalize(nfc, Normalizer.Form.NFD)
        assertEquals(listOf<Int?>(0), PlaylistMatcher.match(listOf(nfd), listOf("Music/$nfc")))
        assertEquals(listOf<Int?>(0), PlaylistMatcher.match(listOf(nfc), listOf("Music/$nfd")))
    }

    @Test fun `B7b maiuscula acentuada em NFD casa com minuscula NFC (lowercase depois do NFC)`() {
        val upperNfd = Normalizer.normalize("ÁGUA.MP3", Normalizer.Form.NFD)
        assertEquals(listOf<Int?>(0), PlaylistMatcher.match(listOf(upperNfd), listOf("Music/água.mp3")))
    }

    @Test fun `B7b hangul e kana em NFD tambem casam`() {
        for (name in listOf("한글.mp3", "がぎ.mp3", "パーティ.flac")) {
            val nfd = Normalizer.normalize(name, Normalizer.Form.NFD)
            assertEquals(name, listOf<Int?>(0), PlaylistMatcher.match(listOf(nfd), listOf("Music/$name")))
        }
    }

    @Test fun `B7b nao funde caracteres distintos - e e e com trema continuam diferentes`() {
        assertEquals(listOf<Int?>(null), PlaylistMatcher.match(listOf("cafe.mp3"), listOf("Music/café.mp3")))
    }

    @Test fun `B7b normalizacao nao quebra o separador nem o caminho vazio`() {
        assertEquals(emptyList<String>(), seg(""))
        assertEquals(listOf("a", "b"), seg("a\\b"))
    }
}
