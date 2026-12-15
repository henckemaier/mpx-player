package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Estado exposto à tela CFG: notas de diagnóstico (sem falha) precisam aparecer e ser exportáveis,
 * sem inflar o contador de falhas. JVM puro.
 */
class CrashLogContentStateTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun log(maxBytes: Long = CrashLog.DEFAULT_MAX_BYTES) =
        CrashLog(tmp.newFolder(), maxBytes = maxBytes, clock = { 1_700_000_000_000L })

    @Test fun `vazio - VAZIO, sem conteudo, export nulo`() {
        val l = log()
        val i = l.info.value
        assertEquals(0, i.count); assertEquals(0, i.notes); assertFalse(i.hasContent)
        assertEquals("VAZIO", i.summary)
        assertNull(l.export())
    }

    @Test fun `so notas - 0 falhas e N notas, com conteudo e exportavel`() {
        val l = log()
        l.note("QUEUE-RESTORE", "restore PODADA")
        l.note("PLAY-RESUME", "VIGIA: ponte")
        l.note("PLAY-RESUME", "SEM FILA RESTAURAVEL")
        val i = l.info.value
        assertEquals(0, i.count); assertEquals(3, i.notes); assertTrue(i.hasContent)
        assertNull("nota nao vira 'ultima falha'", i.last)
        assertEquals("0 FALHA(S) · 3 NOTA(S)", i.summary)
        val f = l.export()
        assertNotNull("so notas tambem exporta", f)
        val text = f!!.readText()
        assertTrue(text.contains("[PLAY-RESUME] VIGIA: ponte"))
    }

    @Test fun `so falhas - resumo sem a parte de notas`() {
        val l = log()
        l.record("DOWNLOAD", IllegalStateException("x"))
        l.record("PLAYER", RuntimeException("y"))
        val i = l.info.value
        assertEquals(2, i.count); assertEquals(0, i.notes); assertTrue(i.hasContent)
        assertEquals("2 FALHA(S)", i.summary)
    }

    @Test fun `ambos - contadores separados`() {
        val l = log()
        l.note("QUEUE-RESTORE", "a")
        l.record("DOWNLOAD", IllegalStateException("x"))
        l.note("PLAY-RESUME", "b")
        val i = l.info.value
        assertEquals(1, i.count); assertEquals(2, i.notes)
        assertEquals("1 FALHA(S) · 2 NOTA(S)", i.summary)
        assertTrue(i.last!!.contains("[DOWNLOAD]"))
    }

    @Test fun `linha de nota dentro de stack trace nao conta como nota`() {
        val l = log()
        l.record("X", IllegalStateException("cabecalho\n----- falsa nota\n===== falso registro"))
        val i = l.info.value
        assertEquals(1, i.count); assertEquals(0, i.notes)
    }

    @Test fun `rotacao - conta o rotacionado e descarta o mais antigo, notas inclusive`() {
        val l = log(maxBytes = 400)
        repeat(30) { l.note("PLAY-RESUME", "nota numero $it com algum texto para ocupar espaco") }
        val i = l.info.value
        assertTrue(i.hasContent)
        val onDisk = l.readAll().lines().count { it.startsWith(CrashLog.NOTE_MARK) }
        assertEquals("contador = o que esta em disco (atual + .1)", onDisk, i.notes)
        assertTrue("rotacao descartou as antigas", i.notes in 1 until 30)
        assertTrue(l.readAll().contains("nota numero 29"))
        assertFalse(l.readAll().contains("nota numero 0 "))
    }

    @Test fun `limpar - volta a VAZIO`() {
        val l = log()
        l.note("PLAY-RESUME", "a"); l.record("X", RuntimeException("b"))
        l.clear()
        val i = l.info.value
        assertEquals(0, i.count); assertEquals(0, i.notes); assertFalse(i.hasContent)
        assertEquals("VAZIO", i.summary)
    }

    @Test fun `texto solto sem marca (arquivo antigo ou truncado) ainda e exportavel`() {
        val dir = tmp.newFolder()
        java.io.File(dir, CrashLog.FILE_NAME).writeText("lixo sem marca\n")
        val i = CrashLog(dir).info.value
        assertEquals(0, i.count); assertEquals(0, i.notes); assertTrue(i.hasContent)
        assertEquals("0 FALHA(S)", i.summary)
    }
}
