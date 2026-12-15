package com.mpx.player.data

import org.json.JSONArray
import org.json.JSONObject

/** Uma faixa da fila salva: id do MediaStore, ordem original (NaN = sem) e volta do REPEAT ALL. */
data class SavedEntry(val id: Long, val ord: Double = Double.NaN, val lap: Int = 0)

/** Fila persistida. [repeat] = Player.REPEAT_MODE_* (0..2). */
data class SavedQueue(
    val items: List<SavedEntry>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeat: Int,
    val label: String,
    val savedAt: Long,
)

/** Codec PURO (JSON {"v":1,...}) e regras de saneamento da fila salva. */
object QueueCodec {
    const val VERSION = 1
    const val MAX_ENTRIES = 5000

    /** Corta [q] para [max] entradas mantendo o índice válido (janela em torno da faixa atual). */
    fun limited(q: SavedQueue, max: Int = MAX_ENTRIES): SavedQueue {
        if (q.items.size <= max) return q
        val start = (q.index - max / 2).coerceIn(0, q.items.size - max)
        return q.copy(items = q.items.subList(start, start + max).toList(), index = q.index - start)
    }

    fun toJson(q: SavedQueue): String {
        val l = limited(q)
        val arr = JSONArray()
        l.items.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    if (!e.ord.isNaN() && !e.ord.isInfinite()) put("ord", e.ord) // NaN não existe em JSON
                    if (e.lap != 0) put("lap", e.lap)
                },
            )
        }
        return JSONObject().apply {
            put("v", VERSION)
            put("index", l.index)
            put("pos", l.positionMs)
            put("shuffle", l.shuffle)
            put("repeat", l.repeat)
            put("label", l.label)
            put("savedAt", l.savedAt)
            put("items", arr)
        }.toString()
    }

    /**
     * Lê a fila. Lança (JSONException etc.) se o texto for inválido ou truncado; devolve null para
     * versão desconhecida ou fila vazia. Entradas inválidas são descartadas (índice ajustado) e o
     * índice é limitado ao intervalo válido.
     */
    fun fromJson(text: String): SavedQueue? {
        val o = JSONObject(text)
        if (o.optInt("v", -1) != VERSION) return null
        val arr = o.getJSONArray("items")
        val rawIndex = o.optInt("index", 0)
        val items = ArrayList<SavedEntry>(arr.length())
        var droppedBeforeIndex = 0
        var chosen = -1 // posição (na lista limpa) da faixa atual original
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i)
            val id = e?.optLong("id", -1L) ?: -1L
            if (e == null || !e.has("id") || id < 0) {
                if (i < rawIndex) droppedBeforeIndex++
                continue
            }
            if (i == rawIndex) chosen = items.size
            items += SavedEntry(id, if (e.has("ord")) e.optDouble("ord", Double.NaN) else Double.NaN, e.optInt("lap", 0))
        }
        if (items.isEmpty()) return null
        val index = (if (chosen >= 0) chosen else (rawIndex - droppedBeforeIndex)).coerceIn(0, items.lastIndex)
        return limited(
            SavedQueue(
                items = items,
                index = index,
                positionMs = o.optLong("pos", 0L).coerceAtLeast(0L),
                shuffle = o.optBoolean("shuffle", false),
                repeat = o.optInt("repeat", 0).coerceIn(0, 2),
                label = o.optString("label", ""),
                savedAt = o.optLong("savedAt", 0L),
            ),
        )
    }
}

/**
 * Remove da fila salva os ids que não existem mais ([exists]) e ajusta o índice.
 * - faixa atual existe: segue nela (índice recalculado, posição mantida);
 * - atual sumiu: vai para a próxima existente (posição 0); se não há próxima, a última existente;
 * - nada sobrou: null.
 */
fun pruneMissing(saved: SavedQueue, exists: (Long) -> Boolean): SavedQueue? {
    if (saved.items.isEmpty()) return null
    val keep = saved.items.map { exists(it.id) }
    val kept = saved.items.filterIndexed { i, _ -> keep[i] }
    if (kept.isEmpty()) return null
    if (kept.size == saved.items.size) return saved
    val cur = saved.index.coerceIn(0, saved.items.lastIndex)
    val before = (0 until cur).count { keep[it] }
    return if (keep[cur]) {
        saved.copy(items = kept, index = before)
    } else {
        // `before` já é o índice da primeira existente depois da atual; se estourou, usa a última.
        saved.copy(items = kept, index = before.coerceAtMost(kept.lastIndex), positionMs = 0L)
    }
}
