package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sonar: formato EXATO das notas no EXPORTAR (QUEUE-RESTORE, PLAY-RESUME, VIGIA) e legibilidade UTF-8.
 * As mensagens sao as do codigo de producao (PlaybackService.noteRestore/noteResumption, MediaButtonWatchdog).
 * O VIGIA sai com a tag PLAY-RESUME (PlaybackService passa note = log.note("PLAY-RESUME", msg)). JVM puro.
 */
class CrashLogExportFormatSonarTest {
    @get:Rule val tmp = TemporaryFolder()

    private val t0 = 1_800_000_000_000L
    private fun stamp(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))

    @Test fun `export so com notas - 3 linhas reais no formato data TAG mensagem, UTF-8 legivel e sem falhas`() {
        var now = t0
        val log = CrashLog(tmp.newFolder("logs"), clock = { now })
        log.note("QUEUE-RESTORE", "restore PODADA: salvas=9 idx=4 pos=1234 shuffle=true repeat=2 salvoEm=1799999990000 -> restauradas=5 idx=2 pos=1234")
        now += 1_000
        log.note("PLAY-RESUME", "SEM FILA RESTAURAVEL (porTecla=true)")
        now += 3_000
        log.note("PLAY-RESUME", "VIGIA: sem reproducao ativa em 3000 ms -> startForeground minimo e para")
        val f = log.export()
        assertNotNull("so notas exporta", f)
        val lines = f!!.readText(Charsets.UTF_8).lines().filter { it.startsWith(CrashLog.NOTE_MARK) }
        assertEquals(3, lines.size)
        assertEquals("----- ${stamp(t0)} [QUEUE-RESTORE] restore PODADA: salvas=9 idx=4 pos=1234 shuffle=true repeat=2 salvoEm=1799999990000 -> restauradas=5 idx=2 pos=1234", lines[0])
        assertEquals("----- ${stamp(t0 + 1_000)} [PLAY-RESUME] SEM FILA RESTAURAVEL (porTecla=true)", lines[1])
        assertEquals("----- ${stamp(t0 + 4_000)} [PLAY-RESUME] VIGIA: sem reproducao ativa em 3000 ms -> startForeground minimo e para", lines[2])
        assertEquals(0, log.info.value.count)
        assertEquals(3, log.info.value.notes)
        println("LINHAS-EXPORT>>\n" + lines.joinToString("\n"))
    }

    @Test fun `export preserva acentos e simbolos em UTF-8 e mascara segredos na nota`() {
        val log = CrashLog(tmp.newFolder("logs"), clock = { t0 })
        log.note("PLAY-RESUME", "ação ç → ok https://a.b/c?token=SEGREDO999")
        val text = log.export()!!.readBytes().toString(Charsets.UTF_8)
        assertTrue(text.contains("ação"))
        assertTrue(text.contains("→"))
        assertTrue(!text.contains("SEGREDO999"))
    }
}
