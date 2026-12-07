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
}
