package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LrcMatcherTest {
    private fun c(id: String, base: String, vararg dirs: String) = LrcCandidate(id, base, dirs.toList())

    @Test fun semCandidatoDeMesmoNome_null() {
        assertNull(LrcMatcher.pick(listOf(c("1", "Outra")), listOf("Track 01"), listOf("Music"), "A", "B"))
    }

    @Test fun candidatoUnico_aceito() {
        val r = LrcMatcher.pick(listOf(c("1", "Track 01", "x")), listOf("track 01"), listOf("Music", "Disco"), "A", "B")
        assertEquals("1", r?.id)
    }

    @Test fun candidatoUnico_comAlbumContraditorio_rejeitado() {
        val cand = c("1", "Track 01")
        val r = LrcMatcher.pick(listOf(cand), listOf("Track 01"), emptyList(), "A", "Disco B") { LrcTags(album = "Disco A") }
        assertNull(r)
    }

    @Test fun varios_pastaDecide() {
        val a = c("a", "Track 01", "lrc", "Disco A")
        val b = c("b", "Track 01", "lrc", "Disco B")
        assertEquals("b", LrcMatcher.pick(listOf(a, b), listOf("Track 01"), listOf("Music", "Disco B"), null, null)?.id)
        assertEquals("a", LrcMatcher.pick(listOf(a, b), listOf("Track 01"), listOf("Music", "disco a"), null, null)?.id)
    }

    @Test fun varios_semPastaEmComum_usaTags() {
        val a = c("a", "Track 01", "x")
        val b = c("b", "Track 01", "y")
        val tags = mapOf("a" to LrcTags(album = "Alfa"), "b" to LrcTags(album = "Beta"))
        val r = LrcMatcher.pick(listOf(a, b), listOf("Track 01"), listOf("Music", "z"), null, "beta") { tags.getValue(it.id) }
        assertEquals("b", r?.id)
    }

    @Test fun varios_ambiguo_retornaNull() {
        val a = c("a", "Track 01", "x")
        val b = c("b", "Track 01", "y")
        assertNull(LrcMatcher.pick(listOf(a, b), listOf("Track 01"), listOf("Music", "z"), "Art", "Alb"))
    }

    @Test fun varios_empateDePasta_semTags_null() {
        val a = c("a", "Track 01", "p", "Disco")
        val b = c("b", "Track 01", "q", "Disco")
        assertNull(LrcMatcher.pick(listOf(a, b), listOf("Track 01"), listOf("Music", "Disco"), null, null))
    }

    @Test fun primeiroNomeComCandidatoVence() {
        val byTitle = c("t", "Titulo")
        val r = LrcMatcher.pick(listOf(byTitle), listOf("arquivo", "Titulo"), emptyList(), null, null)
        assertEquals("t", r?.id)
    }

    @Test fun parseTags() {
        val t = LrcMatcher.parseTags("[ar: Fulano ]\n[al:Disco]\n[ti:Musica]\n[00:01.00]oi")
        assertEquals(LrcTags("Fulano", "Disco", "Musica"), t)
        assertEquals(LrcTags(), LrcMatcher.parseTags("[00:01.00]oi"))
    }

    @Test fun commonSuffix() {
        assertEquals(2, LrcMatcher.commonSuffix(listOf("a", "b", "c"), listOf("x", "b", "c")))
        assertEquals(0, LrcMatcher.commonSuffix(listOf("a"), listOf("b")))
    }
}
