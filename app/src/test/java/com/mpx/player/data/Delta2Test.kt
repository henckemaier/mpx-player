package com.mpx.player.data

import com.mpx.player.playback.MAX_CONSECUTIVE_SKIPS
import com.mpx.player.playback.nextSkipAllowed
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

/** Delta 8283789..f5dfa03: M1 (afterScan), B2 (contador espelho), B3 (param last), B7b (NFC). JVM puro. */
class Delta2Test {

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

    @Test fun `M1 ArchiveLogic sozinho ainda zera com scanned true (por isso o Downloader precisa combinar com scanFailed - N2)`() {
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
