package com.mpx.player.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** Sonar, 1.8 M2 (A11): robustez do arquivo da fila (truncado em qualquer byte, tipos errados, lixo) e do saneamento. JVM puro. */
class QueueStoreSonarTest {
    @get:Rule val tmp = TemporaryFolder()

    private val errors = mutableListOf<Throwable>()
    private val file get() = File(tmp.root, "queue_state.json")
    private fun store() = QueueStore(file) { errors += it }

    private fun q(n: Int, index: Int = 0) = SavedQueue(
        items = (1..n).map { SavedEntry(it.toLong() * 7, it * 1.5, it % 3) },
        index = index, positionMs = 4321L, shuffle = true, repeat = 1, label = "Ålbum «X» 日本語", savedAt = 5L,
    )

    @Test fun `arquivo truncado em QUALQUER byte nunca quebra - load devolve null ou fila valida`() = runBlocking {
        val full = QueueCodec.toJson(q(12, 5))
        val bytes = full.toByteArray(Charsets.UTF_8)
        for (cut in 0..bytes.size) {
            file.writeBytes(bytes.copyOf(cut))
            val r = store().load()
            if (r != null) {
                assertTrue("cut=$cut itens=${r.items.size}", r.items.isNotEmpty())
                assertTrue("cut=$cut index=${r.index}", r.index in r.items.indices)
                assertTrue(r.repeat in 0..2 && r.positionMs >= 0)
            }
        }
    }

    @Test fun `tipos errados e campos absurdos viram null ou valores saneados, sem excecao`() = runBlocking {
        val cases = listOf(
            """{"v":1,"items":"x"}""",
            """{"v":1,"items":{"id":1}}""",
            """{"v":"1","items":[{"id":1}]}""",
            """{"v":1,"index":"abc","items":[{"id":1}]}""",
            """{"v":1,"index":1e99,"items":[{"id":1},{"id":2}]}""",
            """{"v":1,"index":-99,"pos":-5,"repeat":99,"items":[{"id":1},{"id":2}]}""",
            """{"v":1,"items":[{"id":"12"},{"id":3.7},{"id":-4},{"id":9223372036854775807},null,7,"x",[]]}""",
            """{"v":1,"items":[{"id":1,"ord":"a","lap":"b"},{"id":2,"ord":1e999,"lap":2147483648}]}""",
            """[]""", """null""", """{}""", """""", """   """, "\u0000\u0000\u0000", "﻿{\"v\":1,\"items\":[{\"id\":1}]}",
        )
        for (c in cases) {
            file.writeText(c)
            val r = runCatching { store().load() }
            assertTrue("load lancou para: $c -> ${r.exceptionOrNull()}", r.isSuccess)
            r.getOrNull()?.let {
                assertTrue(c, it.index in it.items.indices)
                assertTrue(c, it.items.all { e -> e.id >= 0 })
                assertTrue(c, it.repeat in 0..2 && it.positionMs >= 0)
            }
        }
    }

    @Test fun `binario aleatorio e arquivo enorme de lixo nao quebram o boot`() = runBlocking {
        val rnd = Random(3)
        file.writeBytes(ByteArray(300_000) { rnd.nextInt().toByte() })
        assertNull(store().load())
        file.writeText("{\"v\":1,\"items\":[" + "{\"id\":1},".repeat(200_000) + "{\"id\":2}]}")
        val r = store().load()
        assertNotNull(r); assertTrue(r!!.items.size <= QueueCodec.MAX_ENTRIES)
    }

    @Test fun `tmp velho de um crash no meio da gravacao nao afeta o load e a proxima gravacao o substitui`() = runBlocking {
        val s = store()
        s.save(q(3))
        File(tmp.root, "queue_state.json.tmp").writeText("{\"v\":1,\"items\":[") // meia gravacao
        assertEquals(3, s.load()!!.items.size)
        s.save(q(4))
        assertEquals(4, s.load()!!.items.size)
        assertFalse(File(tmp.root, "queue_state.json.tmp").exists())
    }

    @Test fun `principal corrompido mas tmp valido - load devolve null (nao le o tmp) e a gravacao seguinte recupera`() = runBlocking {
        file.writeText("{corrompido")
        File(tmp.root, "queue_state.json.tmp").writeText(QueueCodec.toJson(q(2)))
        val s = store()
        assertNull(s.load())
        s.save(q(5)); assertEquals(5, s.load()!!.items.size)
    }

    @Test fun `somente ids sao gravados (nenhum caminho, titulo ou artista) - privacidade`() = runBlocking {
        val s = store(); s.save(q(3))
        val text = file.readText()
        val keys = org.json.JSONObject(text).keys().asSequence().toSet()
        assertEquals(setOf("v", "index", "pos", "shuffle", "repeat", "label", "savedAt", "items"), keys)
        val itemKeys = org.json.JSONArray(org.json.JSONObject(text).getJSONArray("items").toString())
            .let { a -> (0 until a.length()).flatMap { i -> a.getJSONObject(i).keys().asSequence().toList() }.toSet() }
        assertTrue(itemKeys.all { it in setOf("id", "ord", "lap") })
    }

    @Test fun `desempenho - 5000 entradas codifica e decodifica rapido e o arquivo e pequeno`() {
        val big = q(5000, 2500)
        val t0 = System.nanoTime()
        repeat(20) { QueueCodec.toJson(big) }
        val enc = (System.nanoTime() - t0) / 20 / 1_000_000.0
        val json = QueueCodec.toJson(big)
        val t1 = System.nanoTime()
        repeat(20) { QueueCodec.fromJson(json) }
        val dec = (System.nanoTime() - t1) / 20 / 1_000_000.0
        println("QUEUE5000 json=${json.length}B enc=${enc}ms dec=${dec}ms")
        assertTrue("json=${json.length}", json.length < 400_000)
        assertTrue("enc=$enc", enc < 250); assertTrue("dec=$dec", dec < 250)
    }

    @Test fun `pruneMissing - propriedades em 2000 casos aleatorios`() {
        val rnd = Random(11)
        repeat(2000) {
            val n = 1 + rnd.nextInt(30)
            val items = (1..n).map { SavedEntry(it.toLong()) }
            val idx = rnd.nextInt(n)
            val gone = (1..n).filter { rnd.nextInt(100) < 35 }.map { it.toLong() }.toSet()
            val saved = SavedQueue(items, idx, 777L, true, 2, "L", 1L)
            val r = pruneMissing(saved) { it !in gone }
            val kept = items.filter { it.id !in gone }
            if (kept.isEmpty()) { assertNull(r); return@repeat }
            r!!
            assertEquals(kept, r.items)                                           // ordem preservada
            assertTrue(r.index in r.items.indices)
            val curId = (idx + 1).toLong()
            if (curId !in gone) {
                assertEquals(curId, r.items[r.index].id); assertEquals(777L, r.positionMs)   // segue na atual
            } else {
                assertEquals(0L, r.positionMs)
                val nextAlive = kept.firstOrNull { it.id > curId } ?: kept.last()
                assertEquals(nextAlive.id, r.items[r.index].id)                   // proxima existente (ou a ultima)
            }
            assertEquals(saved.shuffle, r.shuffle); assertEquals(saved.repeat, r.repeat); assertEquals("L", r.label)
        }
    }

    @Test fun `chaves ord e lap sobrevivem ao pruneMissing (volta anexada coerente)`() {
        val items = listOf(SavedEntry(1, 0.0, 0), SavedEntry(2, 1.0, 0), SavedEntry(3, 2.0, 0), SavedEntry(2, 1.0, 1), SavedEntry(1, 0.0, 1))
        val r = pruneMissing(SavedQueue(items, 2, 0, true, 2, "", 0)) { it != 2L }!!
        assertEquals(listOf(SavedEntry(1, 0.0, 0), SavedEntry(3, 2.0, 0), SavedEntry(1, 0.0, 1)), r.items)
        assertEquals(1, r.index)
    }
}
