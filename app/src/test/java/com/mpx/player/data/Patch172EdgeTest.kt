package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Bordas adicionais 1.7.2: E2 (VersionCompare), E10 (LrcMatcher), E12/E13 (PlaylistMatcher), E3 (regras de backup), E9 (ArchiveLogic). */
class Patch172EdgeTest {

    // ================================================================ E2 VersionCompare
    private fun newer(a: String, b: String) = VersionCompare.isNewer(a, b)
    private fun cmp(a: String, b: String) = VersionCompare.compare(a, b)

    @Test fun `E2 1_10 maior que 1_9 e 1_7_10 maior que 1_7_9`() {
        assertTrue(newer("1.10", "1.9")); assertTrue(newer("1.10.0", "1.9.9")); assertTrue(newer("1.7.10", "1.7.9"))
        assertFalse(newer("1.9", "1.10"))
    }

    @Test fun `E2 prefixos e espacos`() {
        assertEquals(0, cmp(" v1.7.2 ", "1.7.2")); assertEquals(0, cmp("V1.7.2", "v1.7.2"))
        assertTrue(newer("v1.7.2", "v1.7.1"))
    }

    @Test fun `E2 pre-release menor que a final e maior que a anterior`() {
        assertTrue(newer("1.7.2", "1.7.2-rc1")); assertFalse(newer("1.7.2-rc1", "1.7.2"))
        assertTrue(newer("1.7.2-rc1", "1.7.1")); assertTrue(newer("1.7.2-rc2", "1.7.2-rc1"))
        assertTrue(newer("1.7.2-rc1", "1.7.2-beta9"))                 // beta < rc
        assertTrue(newer("1.7.2-beta.10", "1.7.2-beta.9"))           // numerico, nao texto
        assertFalse(newer("1.7.2-RC1", "1.7.2-rc1"))                 // caixa
    }

    @Test fun `E2 qa nao e pre-release`() {
        assertEquals(0, cmp("1.7.2-qa", "1.7.2")); assertEquals(0, cmp("1.7.2-QA", "1.7.2"))
        assertTrue(newer("1.7.3", "1.7.2-qa"))
    }

    @Test fun `E2 metadados de build sao ignorados e quarto campo conta`() {
        assertEquals(0, cmp("1.7.2+abc", "1.7.2+xyz")); assertTrue(newer("1.7.2.1", "1.7.2"))
        assertEquals(0, cmp("1.7.2.0", "1.7.2"))
    }

    @Test fun `E2 zeros a esquerda e campos faltantes`() {
        assertEquals(0, cmp("1.04", "1.4.0")); assertEquals(0, cmp("1", "1.0.0")); assertTrue(newer("2", "1.99.99"))
    }

    @Test fun `E2 lixo nunca lanca e nunca e mais novo que uma versao real`() {
        for (g in listOf("", " ", "latest", "v", "-", "+", "abc.def", "...", "v-rc1")) {
            assertFalse("g='$g'", newer(g, "1.0.0"))
            cmp(g, "1.0.0"); cmp("1.0.0", g)   // nao lanca
        }
    }

    @Test fun `E2 caracterizacao - segmento vazio e descartado (1 ponto ponto 2 vale 1_2)`() {
        assertEquals(0, cmp("1..2", "1.2"))   // igual ao comportamento antigo; so em tags malformadas
    }

    @Test fun `E2 antissimetria e transitividade num conjunto de versoes`() {
        val vs = listOf("1.9", "1.10", "1.7.1", "1.7.2-rc1", "1.7.2-rc2", "1.7.2-beta3", "1.7.2", "1.7.2-qa", "1.7.2.1", "2.0.0-rc1", "2.0.0", "v1.7.2", "1.07.2")
        for (a in vs) for (b in vs) assertEquals("$a x $b", -Integer.signum(cmp(b, a)), Integer.signum(cmp(a, b)))
        for (a in vs) for (b in vs) for (c in vs)
            if (cmp(a, b) <= 0 && cmp(b, c) <= 0) assertTrue("$a <= $b <= $c", cmp(a, c) <= 0)
    }

    @Test fun `E2 o versionName atual do app (1_7_1) nao e mais novo que 1_7_2 e vice-versa`() {
        assertTrue(newer("1.7.2", "1.7.1")); assertFalse(newer("1.7.1", "1.7.2")); assertFalse(newer("1.7.1", "1.7.1"))
    }

    @Test fun `E2 GAP caracterizado - segmento numerico enorme e descartado (overflow de Long)`() {
        // 20 digitos nao cabem em Long: o segmento some e o alinhamento muda. Irrelevante p/ tags reais; fica registrado.
        assertEquals(0, cmp("1.99999999999999999999.5", "1.5"))
    }

    // ================================================================ E10 LrcMatcher
    private fun c(id: String, base: String, vararg dirs: String) = LrcCandidate(id, base, dirs.toList())

    @Test fun `E10 mesmo nome com caixa diferente conta como candidatos distintos e desempata por pasta`() {
        val a = c("a", "Track 01", "Disco A"); val b = c("b", "track 01", "Disco B")
        assertEquals("b", LrcMatcher.pick(listOf(a, b), listOf("TRACK 01"), listOf("music", "disco b"), null, null)?.id)
    }

    @Test fun `E10 pastas empatadas e tags iguais - ambiguo vira null (melhor sem letra)`() {
        val a = c("a", "01", "x"); val b = c("b", "01", "y")
        assertNull(LrcMatcher.pick(listOf(a, b), listOf("01"), listOf("music"), "Art", "Alb") { LrcTags("Art", "Alb") })
    }

    @Test fun `E10 varios candidatos, pasta nao decide, tag de album decide`() {
        val a = c("a", "01"); val b = c("b", "01")
        val r = LrcMatcher.pick(listOf(a, b), listOf("01"), listOf("music"), "Art", "Disco B") {
            if (it.id == "a") LrcTags(album = "Disco A") else LrcTags(album = "Disco B")
        }
        assertEquals("b", r?.id)
    }

    @Test fun `E10 vencedor por pasta que contradiz a tag e rejeitado`() {
        val a = c("a", "01", "Disco A"); val b = c("b", "01", "Disco B")
        val r = LrcMatcher.pick(listOf(a, b), listOf("01"), listOf("disco a"), "Art", "Disco A") { LrcTags(album = "OUTRO") }
        assertNull(r)
    }

    @Test fun `E10 ordem dos nomes - o primeiro nome com candidatos vence mesmo que o segundo case melhor`() {
        val byFile = c("f", "Arquivo"); val byTitle = c("t", "Titulo")
        assertEquals("f", LrcMatcher.pick(listOf(byTitle, byFile), listOf("Arquivo", "Titulo"), emptyList(), null, null)?.id)
        assertEquals("t", LrcMatcher.pick(listOf(byTitle, byFile), listOf("Inexistente", "Titulo"), emptyList(), null, null)?.id)
    }

    @Test fun `E10 nomes vazios ou so espacos nao casam candidato de nome vazio`() {
        assertNull(LrcMatcher.pick(listOf(c("e", "")), listOf("", "  "), emptyList(), null, null))
    }

    @Test fun `E10 lista de candidatos vazia`() = assertNull(LrcMatcher.pick(emptyList(), listOf("a"), emptyList(), null, null))

    @Test fun `E10 parseTags - caixa, espacos, vazio e limite de 30 linhas`() {
        val t = LrcMatcher.parseTags("[AR: Fulano ]\n[al:Disco]\n[ti:]\n[00:01.00]letra")
        assertEquals("Fulano", t.artist); assertEquals("Disco", t.album); assertNull(t.title)
        val longo = (1..40).joinToString("\n") { "[00:$it.00]x" } + "\n[ar:Tarde]"
        assertNull("depois da linha 30 nao le", LrcMatcher.parseTags(longo).artist)
        assertEquals(LrcTags(), LrcMatcher.parseTags(""))
    }

    @Test fun `E10 parseTags - linha de letra com tag no inicio nao e confundida`() {
        assertEquals(LrcTags(), LrcMatcher.parseTags("[ar:x][00:01.00]texto"))
    }

    @Test fun `E10 parseTags com CRLF`() {
        assertEquals("A", LrcMatcher.parseTags("[ar:A]\r\n[al:B]\r\n").artist)
    }

    // ================================================================ E12/E13 PlaylistMatcher
    private val lib = listOf(
        "Music/Disco A/01.mp3", "Music/Disco B/01.mp3", "Music/Disco A/Track 02.mp3", "Music/Solo/Unica.flac",
        "Music/X/Disco A/03.mp3",
    )

    @Test fun `E13 Track 01 de albuns diferentes - sem pasta nao casa, com pasta casa o certo`() {
        val l = listOf("Music/Alb1/Track 01.mp3", "Music/Alb2/Track 01.mp3", "Music/Alb3/Track 01.mp3")
        assertEquals(listOf<Int?>(null), PlaylistMatcher.match(listOf("Track 01.mp3"), l))
        assertEquals(listOf<Int?>(1), PlaylistMatcher.match(listOf("Alb2/Track 01.mp3"), l))
        assertEquals(listOf<Int?>(2), PlaylistMatcher.match(listOf("/sdcard/Music/Alb3/Track 01.mp3"), l))
    }

    @Test fun `E12 maior sufixo vence - pasta aninhada com mesmo nome`() {
        // "Disco A/03.mp3" so existe em Music/X/Disco A; "Music/Disco A/01.mp3" idem p/ 01
        assertEquals(listOf<Int?>(4, 0), PlaylistMatcher.match(listOf("Disco A/03.mp3", "Disco A/01.mp3"), lib))
    }

    @Test fun `E12 empate no maior sufixo e ambiguo`() {
        val l = listOf("A/Disco/01.mp3", "B/Disco/01.mp3")
        assertEquals(listOf<Int?>(null), PlaylistMatcher.match(listOf("Disco/01.mp3"), l))
        assertEquals(listOf<Int?>(1), PlaylistMatcher.match(listOf("B/Disco/01.mp3"), l))
    }

    @Test fun `E12 entradas repetidas e ordem preservada`() {
        assertEquals(listOf<Int?>(3, null, 3), PlaylistMatcher.match(listOf("unica.flac", "nada.mp3", "UNICA.FLAC"), lib))
    }

    @Test fun `E12 barras invertidas, ponto, ponto-ponto, drive e file-scheme`() {
        val r = PlaylistMatcher.match(
            listOf("..\\Disco B\\01.mp3", ".\\Solo\\Unica.flac", "file:///storage/emulated/0/Music/Disco A/Track 02.mp3", "D:\\musica\\Disco A\\01.mp3"), lib,
        )
        assertEquals(listOf<Int?>(1, 3, 2, 0), r)
    }

    @Test fun `E12 diretorio vazio, so barras e nome so espacos nao casam`() {
        assertEquals(listOf<Int?>(null, null, null), PlaylistMatcher.match(listOf("/", "   ", "C:\\"), lib))
    }

    @Test fun `E12 biblioteca vazia e entradas vazias`() {
        assertEquals(listOf<Int?>(null), PlaylistMatcher.match(listOf("a.mp3"), emptyList()))
        assertEquals(emptyList<Int?>(), PlaylistMatcher.match(emptyList(), lib))
    }

    @Test fun `E12 escala 5000 faixas x 5000 entradas termina rapido`() {
        val big = (0 until 5000).map { "Music/Alb${it % 500}/${it}.mp3" }
        val entries = (0 until 5000).map { "Alb${it % 500}/$it.mp3" }
        val t0 = System.nanoTime()
        val r = PlaylistMatcher.match(entries, big)
        val ms = (System.nanoTime() - t0) / 1e6
        assertEquals((0 until 5000).toList(), r)
        assertTrue("levou ${ms}ms", ms < 10_000)
    }

    @Test fun `E12 escala com 3000 faixas de MESMO nome (pior caso de candidatos)`() {
        val big = (0 until 3000).map { "Music/Alb$it/Track 01.mp3" }
        val t0 = System.nanoTime()
        val r = PlaylistMatcher.match((0 until 3000).map { "Alb$it/Track 01.mp3" }, big)
        val ms = (System.nanoTime() - t0) / 1e6
        assertEquals((0 until 3000).toList(), r)
        assertTrue("quadratico? ${ms}ms", ms < 30_000)
    }

    @Test fun `E12 GAP caracterizado - nome unico com pasta CONTRADITORIA ainda casa (decisao de desenho)`() {
        // 'Unica.flac' so existe em Music/Solo; a entrada diz Outra/Unica.flac. O contrato diz
        // 'nome so se unico' e aceita; um leitor de playlist estrito rejeitaria. Fica registrado.
        assertEquals(listOf<Int?>(3), PlaylistMatcher.match(listOf("Outra/Unica.flac"), lib))
    }

    @Test fun `E12 B7b - acento decomposto (NFD de m3u gerado no macOS) casa com NFC`() {
        val nfd = "Caf\u0065\u0301.mp3"      // e + acento combinante
        val nfc = "Caf\u00e9.mp3"           // e acentuado
        assertEquals(listOf<Int?>(0), PlaylistMatcher.match(listOf(nfd), listOf("Music/$nfc")))
        assertEquals(listOf<Int?>(0), PlaylistMatcher.match(listOf(nfc), listOf("Music/$nfc")))
    }

    // ================================================================ E3 regras de backup (XML reais)
    private fun xml(name: String): org.w3c.dom.Document {
        val f = listOf("src/main/res/xml/$name", "app/src/main/res/xml/$name").map(::File).first { it.isFile }
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
    }

    private fun excludes(parent: org.w3c.dom.Element): Set<String> {
        val n = parent.getElementsByTagName("exclude")
        return (0 until n.length).map { (n.item(it) as org.w3c.dom.Element).getAttribute("path") }.toSet()
    }

    @Test fun `E3 backup_rules exclui historico do yt-dlp e nao tem mais os legados`() {
        val root = xml("backup_rules.xml").documentElement
        assertEquals("full-backup-content", root.tagName)
        val ex = excludes(root)
        assertTrue("ytdlp_archive.txt" in ex)
        // 1.8 (M5): exclusoes legadas do desktop-sync removidas de proposito (LegacyDesktopCleanup ainda limpa no start).
        assertFalse("datastore/ds_pairing.preferences_pb" in ex); assertFalse("sync_index.json" in ex)
    }

    @Test fun `E3 data_extraction_rules exclui nas DUAS secoes (nuvem e transferencia)`() {
        val root = xml("data_extraction_rules.xml").documentElement
        assertEquals("data-extraction-rules", root.tagName)
        for (sec in listOf("cloud-backup", "device-transfer")) {
            val el = root.getElementsByTagName(sec).item(0) as org.w3c.dom.Element?
            assertNotNull(sec, el)
            val ex = excludes(el!!)
            assertTrue("$sec sem ytdlp_archive.txt", "ytdlp_archive.txt" in ex)
            assertFalse("$sec ainda com ds_pairing legado", "datastore/ds_pairing.preferences_pb" in ex)
            assertFalse("$sec ainda com sync_index legado", "sync_index.json" in ex)
        }
    }

    @Test fun `E3 as tres listas de exclusao sao identicas (nada esquecido em uma delas)`() {
        val a = excludes(xml("backup_rules.xml").documentElement)
        val r = xml("data_extraction_rules.xml").documentElement
        val b = excludes(r.getElementsByTagName("cloud-backup").item(0) as org.w3c.dom.Element)
        val c = excludes(r.getElementsByTagName("device-transfer").item(0) as org.w3c.dom.Element)
        assertEquals(a, b); assertEquals(b, c)
    }

    @Test fun `E3 todo exclude e do dominio file e nao exclui o DataStore principal (config_sys)`() {
        for (n in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            val list = xml(n).documentElement.getElementsByTagName("exclude")
            for (i in 0 until list.length) {
                val e = list.item(i) as org.w3c.dom.Element
                assertEquals("file", e.getAttribute("domain"))
                assertFalse(e.getAttribute("path").contains("config_sys"))
                assertFalse(e.getAttribute("path").contains("playlists") || e.getAttribute("path").contains("overrides"))
            }
        }
    }

    @Test fun `E3 o nome excluido e exatamente o que o Downloader grava`() {
        val src = listOf("src/main/java/com/mpx/player/data/Downloader.kt", "app/src/main/java/com/mpx/player/data/Downloader.kt").map(::File).first { it.isFile }.readText()
        assertTrue(src.contains("\"ytdlp_archive.txt\""))
    }

    // ================================================================ E9 ArchiveLogic
    @Test fun `E9 merge - CRLF, espacos, linhas vazias e preserva ordem`() {
        assertEquals("a\nb\nc\n", ArchiveLogic.merge("a\r\n b \n", "b\n\nc\r\n"))
    }

    @Test fun `E9 merge idempotente e comutativo no conteudo`() {
        val m1 = ArchiveLogic.merge("a\nb\n", "b\nc\n")
        assertEquals(m1, ArchiveLogic.merge(m1, m1))
        assertEquals(setOf("a", "b", "c"), ArchiveLogic.merge("b\nc\n", "a\nb\n").lines().filter { it.isNotEmpty() }.toSet())
    }

    @Test fun `E9 merge de 10000 ids e rapido e sem duplicata`() {
        val a = (0 until 10_000).joinToString("\n") { "youtube id$it" }
        val m = ArchiveLogic.merge(a, a)
        assertEquals(10_000, ArchiveLogic.entries(m))
    }

    @Test fun `E9 shouldReset tabela completa`() {
        for (entries in listOf(0, 1, 50)) for (dl in listOf(0, 1, 9)) for (scanned in listOf(false, true))
            assertEquals("e=$entries d=$dl s=$scanned", scanned && entries > 0 && dl == 0, ArchiveLogic.shouldReset(entries, dl, scanned))
    }

    @Test fun `E9 entries ignora linhas em branco e so espacos`() {
        assertEquals(2, ArchiveLogic.entries("a\n   \n\t\nb"))
        assertEquals(0, ArchiveLogic.entries(""))
    }
}
