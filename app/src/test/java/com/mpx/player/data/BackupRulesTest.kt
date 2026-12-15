package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Prova (lendo os XMLs reais do módulo) o que entra e o que NÃO entra no backup/transferência. */
class BackupRulesTest {
    private val res = File("src/main/res/xml")

    private fun parse(f: File) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).documentElement

    private fun excludes(section: Element): Set<String> {
        val nodes = section.getElementsByTagName("exclude")
        return (0 until nodes.length).map { (nodes.item(it) as Element) }
            .onEach { assertEquals("file", it.getAttribute("domain")) }
            .map { it.getAttribute("path") }.toSet()
    }

    private fun section(root: Element, tag: String) = root.getElementsByTagName(tag).item(0) as Element

    private val expected = setOf(
        "ytdlp_archive.txt", "ytdlp_archive.run.txt", "queue_state.json", "queue_state.json.tmp", "logs/",
    )

    /** Regra do Android: path "dir/" exclui a pasta inteira; senão é o arquivo exato. */
    private fun excluded(path: String, rules: Set<String>) =
        rules.any { r -> if (r.endsWith("/")) path.startsWith(r) else path == r }

    private val included = listOf(
        "datastore/config_sys.preferences_pb", "playlists.json", "overrides.json",
        "covers/abc.jpg", "playlist_covers/p1.jpg", "lyrics/01.lrc",
    )
    private val notIncluded = listOf(
        "ytdlp_archive.txt", "ytdlp_archive.run.txt", "queue_state.json", "queue_state.json.tmp", "logs/crash.log",
    )

    @Test fun backupLegado_api30() {
        val rules = excludes(parse(File(res, "backup_rules.xml")))
        assertEquals(expected, rules)
        included.forEach { assertFalse("$it deve ir no backup", excluded(it, rules)) }
        notIncluded.forEach { assertTrue("$it NAO deve ir no backup", excluded(it, rules)) }
    }

    @Test fun cloudBackupEDeviceTransfer_api31() {
        val root = parse(File(res, "data_extraction_rules.xml"))
        for (tag in listOf("cloud-backup", "device-transfer")) {
            val rules = excludes(section(root, tag))
            assertEquals(tag, expected, rules)
            included.forEach { assertFalse("$tag: $it deve entrar", excluded(it, rules)) }
            notIncluded.forEach { assertTrue("$tag: $it NAO deve entrar", excluded(it, rules)) }
        }
    }

    @Test fun regrasLegadasDoDesktopSyncForamRemovidas() {
        val all = listOf("backup_rules.xml", "data_extraction_rules.xml").map { File(res, it).readText() }
        all.forEach {
            assertFalse(it.contains("<exclude domain=\"file\" path=\"datastore/ds_pairing"))
            assertFalse(it.contains("<exclude domain=\"file\" path=\"sync_index.json\""))
        }
    }

    @Test fun manifest_apontaParaAsRegras_eSemNetworkSecurityConfigLegado() {
        val text = File("src/main/AndroidManifest.xml").readText()
        assertTrue(text.contains("@xml/data_extraction_rules"))
        assertTrue(text.contains("@xml/backup_rules"))
        assertFalse(text.contains("networkSecurityConfig"))
        assertFalse(File(res, "network_security_config.xml").exists())
    }
}
