package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistMatcherTest {
    private val lib = listOf(
        "Music/Disco A/01.mp3",
        "Music/Disco B/01.mp3",
        "Music/Disco B/02.mp3",
        "Music/Solo/unica.flac",
    )

    @Test fun nomeUnico_casaMesmoSemPasta() {
        assertEquals(listOf<Int?>(2, 3), PlaylistMatcher.match(listOf("02.mp3", "UNICA.FLAC"), lib))
    }

    @Test fun nomeRepetido_semPasta_naoCasa() {
        assertEquals(listOf<Int?>(null), PlaylistMatcher.match(listOf("01.mp3"), lib))
    }

    @Test fun caminhoRelativoAoM3u_distingueAlbuns() {
        assertEquals(listOf<Int?>(0, 1), PlaylistMatcher.match(listOf("Disco A/01.mp3", "../Disco B/01.mp3"), lib))
    }

    @Test fun caminhoAbsolutoAndroidEWindows() {
        val r = PlaylistMatcher.match(
            listOf("/storage/emulated/0/Music/Disco B/01.mp3", "C:\\Users\\x\\Music\\Disco A\\01.mp3"),
            lib,
        )
        assertEquals(listOf<Int?>(1, 0), r)
    }

    @Test fun pastaSemCorrespondencia_comNomeRepetido_naoCasa() {
        assertEquals(listOf<Int?>(null), PlaylistMatcher.match(listOf("Disco C/01.mp3"), lib))
    }

    @Test fun ausenteEVazio() {
        assertEquals(listOf<Int?>(null, null), PlaylistMatcher.match(listOf("nada.mp3", ""), lib))
    }

    @Test fun segments() {
        assertEquals(listOf("a", "b.mp3"), PlaylistMatcher.segments("C:\\A\\.\\..\\b.mp3"))
    }
}
