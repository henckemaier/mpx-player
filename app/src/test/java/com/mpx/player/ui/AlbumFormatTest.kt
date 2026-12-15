package com.mpx.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumFormatTest {
    @Test fun metaFormataFaixasEDuracao() = assertEquals("12 TRK · 47:38", albumMeta(12, (47 * 60 + 38) * 1000L))

    @Test fun metaComUmDigitoGanhaZero() = assertEquals("05 TRK · 00:42", albumMeta(5, 42_000L))

    @Test fun metaDeAlbumLongoUsaHoras() = assertEquals("20 TRK · 1:05:00", albumMeta(20, 3_900_000L))

    @Test fun subtituloComAno() = assertEquals("LEGIÃO URBANA · 1986", albumSubtitle("Legião Urbana", 1986))

    @Test fun subtituloSemAnoSoArtista() = assertEquals("LEGIÃO URBANA", albumSubtitle("Legião Urbana", null))

    @Test fun anoDaListaVaziaOuSemAnoENulo() = assertNull(albumYear(emptyList()))
}
