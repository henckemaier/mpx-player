package com.mpx.player.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QueueStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val errors = mutableListOf<Throwable>()
    private fun store(name: String = "queue_state.json") = QueueStore(java.io.File(tmp.root, name)) { errors += it }
    private val file get() = java.io.File(tmp.root, "queue_state.json")

    private fun q(n: Int, index: Int = 0, pos: Long = 1234L) = SavedQueue(
        items = (1..n).map { SavedEntry(it.toLong(), it * 1.5, it % 3) },
        index = index, positionMs = pos, shuffle = true, repeat = 2, label = "ALBUM X", savedAt = 99L,
    )

    @Test fun roundtrip() = runBlocking {
        val s = store()
        s.save(q(5, 3))
        assertEquals(q(5, 3), s.load())
        assertTrue(errors.isEmpty())
    }

    @Test fun nanIdaEVolta() = runBlocking {
        val s = store()
        val queue = q(3).copy(items = listOf(SavedEntry(1, Double.NaN, 0), SavedEntry(2, 2.5, 1), SavedEntry(3, Double.POSITIVE_INFINITY, 2)))
        s.save(queue)
        assertFalse("NaN/Infinity nao podem ir para o JSON", file.readText().contains("NaN") || file.readText().contains("Infinity"))
        val back = s.load()!!
        assertTrue(back.items[0].ord.isNaN())
        assertEquals(2.5, back.items[1].ord, 0.0)
        assertTrue(back.items[2].ord.isNaN())
        assertEquals(listOf(0, 1, 2), back.items.map { it.lap })
    }

    @Test fun ausenteVazioELixo_retornamNullSemExcecao() = runBlocking {
        val s = store()
        assertNull(s.load()) // ausente
        file.writeText(""); assertNull(s.load())
        file.writeText("   \n"); assertNull(s.load())
        assertTrue("ausente/vazio nao sao erro", errors.isEmpty())
        file.writeText("isso nao e json"); assertNull(s.load())
        file.writeText("{\"v\":1,\"index\":0,\"items\":[{\"id\":1},"); assertNull(s.load()) // truncado
        assertEquals(2, errors.size)
    }

    @Test fun arquivoTruncadoDeVerdade() = runBlocking {
        val full = QueueCodec.toJson(q(50, 10))
        for (cut in listOf(1, 10, full.length / 2, full.length - 1)) {
            file.writeText(full.substring(0, cut))
            assertNull("corte em $cut", store().load())
        }
    }

    @Test fun versaoDesconhecidaOuAusente_null() = runBlocking {
        file.writeText(QueueCodec.toJson(q(3)).replace("\"v\":1", "\"v\":99"))
        assertNull(store().load())
        file.writeText("{\"index\":0,\"items\":[{\"id\":1}]}")
        assertNull(store().load())
    }

    @Test fun indexForaDaFaixa_ehCorrigido() = runBlocking {
        file.writeText(QueueCodec.toJson(q(4, 2)).replace("\"index\":2", "\"index\":77"))
        assertEquals(3, store().load()!!.index)
        file.writeText(QueueCodec.toJson(q(4, 2)).replace("\"index\":2", "\"index\":-5"))
        assertEquals(0, store().load()!!.index)
    }

    @Test fun entradasInvalidasSaoDescartadasEIndiceAcompanha() = runBlocking {
        file.writeText(
            "{\"v\":1,\"index\":3,\"pos\":-5,\"repeat\":9,\"items\":[{\"id\":10},{\"x\":1},{\"id\":-4},{\"id\":20},{\"id\":30}]}",
        )
        val r = store().load()!!
        assertEquals(listOf(10L, 20L, 30L), r.items.map { it.id })
        assertEquals(1, r.index) // continua apontando para a id 20
        assertEquals(0L, r.positionMs)
        assertEquals(2, r.repeat)
    }

    @Test fun limite5000_mantemIndiceValidoEAtual() = runBlocking {
        val s = store()
        for (idx in listOf(0, 2500, 7000, 11999)) {
            s.save(q(12_000, idx))
            val r = s.load()!!
            assertEquals(5000, r.items.size)
            assertTrue(r.index in 0 until 5000)
            assertEquals("faixa atual preservada (idx=$idx)", (idx + 1).toLong(), r.items[r.index].id)
        }
        s.save(q(5000, 4999))
        assertEquals(5000, s.load()!!.items.size)
    }

    @Test fun saveConcorrente_naoCorrompe() = runBlocking {
        val s = store()
        (1..60).map { n -> async(kotlinx.coroutines.Dispatchers.Default) { s.save(q(200 + n, n)) } }.awaitAll()
        val r = s.load()
        assertNotNull(r)
        assertTrue(r!!.items.size in 201..260)
        assertEquals(r.items.size - 200, r.index) // size = 200+n, index = n
        assertTrue(errors.isEmpty())
        assertFalse("tmp nao deve sobrar", java.io.File(tmp.root, "queue_state.json.tmp").exists())
    }

    @Test fun clear_removeArquivo() = runBlocking {
        val s = store()
        s.save(q(2))
        s.clear()
        assertFalse(file.exists())
        assertNull(s.load())
        s.clear() // idempotente
    }

    @Test fun diretorioInexistenteECriado() = runBlocking {
        val s = QueueStore(java.io.File(tmp.root, "sub/dir/queue_state.json")) { errors += it }
        s.save(q(2))
        assertNotNull(s.load())
    }

    // ---- pruneMissing

    private fun ids(q: SavedQueue?) = q?.items?.map { it.id }

    @Test fun prune_nenhumaSumiu_devolveIgual() {
        val s = q(5, 2)
        assertEquals(s, pruneMissing(s) { true })
    }

    @Test fun prune_atualExiste_indiceRecalculado() {
        val r = pruneMissing(q(6, 4, 777)) { it != 1L && it != 2L }!! // ids 1,2 somem; atual = id 5
        assertEquals(listOf(3L, 4L, 5L, 6L), ids(r))
        assertEquals(2, r.index)
        assertEquals(777L, r.positionMs)
    }

    @Test fun prune_atualSumiu_vaiParaProximaExistente() {
        val r = pruneMissing(q(6, 2, 777)) { it != 3L && it != 4L }!! // atual = id 3 (some), 4 some, proxima = 5
        assertEquals(listOf(1L, 2L, 5L, 6L), ids(r))
        assertEquals(2, r.index)
        assertEquals(5L, r.items[r.index].id)
        assertEquals(0L, r.positionMs)
    }

    @Test fun prune_atualNoFimSumiu_vaiParaUltimaExistente() {
        val r = pruneMissing(q(5, 4, 50)) { it != 5L }!!
        assertEquals(listOf(1L, 2L, 3L, 4L), ids(r))
        assertEquals(3, r.index)
        assertEquals(0L, r.positionMs)
    }

    @Test fun prune_todasSumiram_null() {
        assertNull(pruneMissing(q(4, 1)) { false })
        assertNull(pruneMissing(q(1).copy(items = emptyList())) { true })
    }

    @Test fun prune_indexNoFim_eAtualExiste() {
        val r = pruneMissing(q(5, 4)) { it != 1L }!!
        assertEquals(3, r.index)
        assertEquals(5L, r.items[r.index].id)
    }
}
