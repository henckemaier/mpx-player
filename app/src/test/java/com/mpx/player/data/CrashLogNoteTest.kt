package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Notas informativas (ex.: QUEUE-RESTORE) saem no EXPORTAR mas NÃO contam como falha. JVM puro. */
class CrashLogNoteTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `nota nao soma no contador e nao vira a ultima falha, mas sai no export`() {
        val log = CrashLog(tmp.newFolder("logs"), clock = { 1_700_000_000_000L })
        log.record("DOWNLOAD", IllegalStateException("falhou"))
        log.note("QUEUE-RESTORE", "restore PODADA: salvas=9 idx=4 -> restauradas=5")
        log.note("QUEUE-RESTORE", "restore IGNORADA (fila=3)")
        assertEquals(1, log.info.value.count)
        assertTrue(log.info.value.last!!.contains("[DOWNLOAD]"))
        val text = log.export()!!.readText()
        assertTrue(text.contains("[QUEUE-RESTORE] restore PODADA: salvas=9"))
        assertTrue(text.contains("[QUEUE-RESTORE] restore IGNORADA"))
    }

    @Test fun `so notas - contador zero`() {
        val log = CrashLog(tmp.newFolder("logs"))
        log.note("QUEUE-RESTORE", "linha 1\nlinha 2")
        assertEquals(0, log.info.value.count)
        assertTrue(log.readAll().lines().any { it.startsWith(CrashLog.NOTE_MARK) && it.contains("linha 1 linha 2") })
    }

    @Test fun `nota mascara segredos como os registros`() {
        val log = CrashLog(tmp.newFolder("logs"))
        log.note("X", "url https://a.b/c?token=SEGREDO123")
        assertTrue(!log.readAll().contains("SEGREDO123"))
    }
}
