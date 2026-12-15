package com.mpx.player.ui

import com.mpx.player.playback.RepeatMode

/** Tipo de uma linha de faixa da QUEUE por seção. */
enum class QueueKind { PLAYED, NOW, UP_NEXT, NEXT_LAP }

/** Linhas da QUEUE em seções (proto 3). */
sealed interface QueueRow {
    /** "▸ JÁ TOCADAS (n)": recolhida/expandida. */
    data class PlayedHeader(val count: Int, val expanded: Boolean) : QueueRow

    /** "── A SEGUIR (n) ──" ou "── PRÓXIMA VOLTA (n) ──". */
    data class Divider(val label: String, val count: Int) : QueueRow

    /** Faixa da fila; [index] é o índice no player (= na lista exibida). */
    data class Track(val index: Int, val kind: QueueKind) : QueueRow
}

/** Contagens das seções. PURO. */
data class QueueCounts(val played: Int, val upNext: Int, val nextLap: Int)

/**
 * JÁ TOCADAS = entradas antes da atual; A SEGUIR = depois da atual até o fim do ciclo
 * ([cycleSize]); PRÓXIMA VOLTA = de [cycleSize] em diante. Sem faixa atual ([index] < 0) nada foi tocado.
 */
fun queueCounts(index: Int, queueSize: Int, cycleSize: Int): QueueCounts {
    val cycle = cycleSize.coerceIn(0, queueSize)
    val cur = if (index in 0 until queueSize) index else -1
    return QueueCounts(
        played = if (cur > 0) cur else 0,
        upNext = (cycle - (cur + 1)).coerceAtLeast(0),
        nextLap = queueSize - cycle,
    )
}

/** Monta as linhas da QUEUE na ordem de exibição. PURO. */
fun buildQueueRows(index: Int, queueSize: Int, cycleSize: Int, playedExpanded: Boolean): List<QueueRow> {
    val n = queueCounts(index, queueSize, cycleSize)
    val cycle = cycleSize.coerceIn(0, queueSize)
    val cur = if (index in 0 until queueSize) index else -1
    val rows = ArrayList<QueueRow>(queueSize + 4)
    if (n.played > 0) {
        rows += QueueRow.PlayedHeader(n.played, playedExpanded)
        if (playedExpanded) for (i in 0 until cur) rows += QueueRow.Track(i, QueueKind.PLAYED)
    }
    if (cur >= 0) rows += QueueRow.Track(cur, QueueKind.NOW)
    if (n.upNext > 0) {
        rows += QueueRow.Divider("A SEGUIR", n.upNext)
        for (i in cur + 1 until cycle) rows += QueueRow.Track(i, QueueKind.UP_NEXT)
    }
    if (n.nextLap > 0) {
        rows += QueueRow.Divider("PRÓXIMA VOLTA", n.nextLap)
        for (i in cycle until queueSize) rows += QueueRow.Track(i, QueueKind.NEXT_LAP)
    }
    return rows
}

/**
 * Número exibido na linha. Mesma convenção da linha "PRÓXIMA" do NOW PLAYING: posição na volta (1-based);
 * na PRÓXIMA VOLTA a "01" é a faixa que toca agora (última do ciclo), então a 1ª dela é "02". PURO.
 */
fun queueNumber(kind: QueueKind, index: Int, cycleSize: Int): Int =
    if (kind == QueueKind.NEXT_LAP) index - cycleSize + 2 else index + 1

/** Chave estável da linha: sobrevive a mover/remover OUTRAS linhas (id + nº da ocorrência do mesmo id). PURO. */
fun queueKeys(ids: List<Long>): List<String> {
    val seen = HashMap<Long, Int>()
    return ids.map { id ->
        val n = seen.getOrDefault(id, 0)
        seen[id] = n + 1
        "$id#$n"
    }
}

fun queueRowKey(row: QueueRow, keys: List<String>): String = when (row) {
    is QueueRow.PlayedHeader -> "hdr:played"
    is QueueRow.Divider -> "hdr:" + row.label
    is QueueRow.Track -> "t:" + keys[row.index]
}

/** Segunda linha do cabeçalho: "FILA: 42 FAIXAS · SHUFFLE ON · REPEAT ALL" (estados reais). PURO. */
fun queueHeaderLine(cycleSize: Int, shuffle: Boolean, repeat: RepeatMode): String =
    "FILA: $cycleSize ${if (cycleSize == 1) "FAIXA" else "FAIXAS"} · SHUFFLE ${if (shuffle) "ON" else "OFF"} · REPEAT ${repeat.name}"

/**
 * Faixas que o arraste pode alcançar: dentro da própria seção (A SEGUIR, ou PRÓXIMA VOLTA).
 * Vazia quando [from] não é arrastável (atual, já tocadas). PURO.
 */
fun dragRange(from: Int, index: Int, queueSize: Int, cycleSize: Int): IntRange {
    val cycle = cycleSize.coerceIn(0, queueSize)
    return when {
        from < 0 || from >= queueSize -> IntRange.EMPTY
        from >= cycle -> cycle until queueSize
        from > index -> (index + 1).coerceAtLeast(0) until cycle
        else -> IntRange.EMPTY
    }
}

/** Destino do arraste: [from] deslocado de [deltaRows] linhas, preso a [range]. PURO. */
fun dragTarget(from: Int, deltaRows: Int, range: IntRange): Int =
    if (range.isEmpty()) from else (from + deltaRows).coerceIn(range.first, range.last)

/** Destino de "mover para cima/baixo" (acessibilidade): [dir] = -1/+1; null se já está na borda. PURO. */
fun stepTarget(from: Int, dir: Int, range: IntRange): Int? =
    (from + dir).takeIf { it != from && it in range && from in range }
