package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveLogicTest {
    @Test fun mergeDedupaEPreservaOrdem() {
        val r = ArchiveLogic.merge("youtube a\nyoutube b\n", "youtube b\r\nyoutube c\n\n")
        assertEquals("youtube a\nyoutube b\nyoutube c\n", r)
    }

    @Test fun mergeVazio() = assertEquals("", ArchiveLogic.merge("", "\n"))

    @Test fun entries() = assertEquals(2, ArchiveLogic.entries("a\n\nb\n"))

    @Test fun resetSoQuandoEscaneadoESemFaixasBaixadas() {
        assertTrue(ArchiveLogic.shouldReset(5, 0, true))
        assertFalse(ArchiveLogic.shouldReset(5, 0, false)) // biblioteca ainda nao escaneada
        assertFalse(ArchiveLogic.shouldReset(5, 2, true))
        assertFalse(ArchiveLogic.shouldReset(0, 0, true))
    }

    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()

    @Test fun clearFiles_apagaHistoricoEDaExecucao() {
        java.io.File(tmp.root, "ytdlp_archive.txt").writeText("youtube a")
        java.io.File(tmp.root, "ytdlp_archive.run.txt").writeText("youtube b")
        java.io.File(tmp.root, "playlists.json").writeText("[]")
        assertTrue(ArchiveLogic.clearFiles(tmp.root))
        assertFalse(java.io.File(tmp.root, "ytdlp_archive.txt").exists())
        assertFalse(java.io.File(tmp.root, "ytdlp_archive.run.txt").exists())
        assertTrue("nao toca em outros arquivos", java.io.File(tmp.root, "playlists.json").exists())
        assertTrue("idempotente", ArchiveLogic.clearFiles(tmp.root))
    }
}
