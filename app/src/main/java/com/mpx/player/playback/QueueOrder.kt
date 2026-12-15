package com.mpx.player.playback

import kotlin.random.Random

/*
 * 1.8 - MODELO ÚNICO DE SHUFFLE (A3/A5/A6/A7/A8/B8/N4). Funções PURAS (teste JVM).
 *
 * A lista do player é SEMPRE a ordem real de reprodução (o ShuffleOrder do Media3 é identidade).
 * Cada entrada guarda:
 *  - ord: posição na ORDEM ORIGINAL (Double, p/ inserir entre duas sem renumerar). NaN = sem chave.
 *  - lap: volta do REPEAT ALL com shuffle (as cópias anexadas p/ a volta seguinte têm lap + 1).
 */

/** Chaves das entradas da fila guardadas em MediaMetadata.extras. */
object QueueKeys {
    const val ORD = "mpx.ord"
    const val LAP = "mpx.lap"
    /** Marca da edição (DESFAZER de TOCAR A SEGUIR/ADICIONAR). Não vai para as cópias da volta. */
    const val EDIT = "mpx.edit"
}

/**
 * Ligar o shuffle / REEMBARALHAR: posições 0..[current] ficam (histórico + atual), as depois da
 * atual são sorteadas. Retorna a permutação completa (posição nova -> índice antigo).
 */
fun upcomingShuffled(n: Int, current: Int, random: Random): IntArray {
    if (n <= 0) return IntArray(0)
    val c = current.coerceIn(-1, n - 1)
    val tail = ((c + 1) until n).shuffled(random)
    return IntArray(n) { if (it <= c) it else tail[it - c - 1] }
}

/**
 * Fila nova com shuffle ligado (decisão 1): a escolhida ([start]) primeiro e TODAS as outras
 * sorteadas depois (nada vira "histórico" que não tocou). Permutação completa.
 */
fun startFirstShuffled(n: Int, start: Int, random: Random): IntArray {
    if (n <= 0) return IntArray(0)
    val s = start.coerceIn(0, n - 1)
    val rest = (0 until n).filter { it != s }.shuffled(random)
    return IntArray(n) { if (it == 0) s else rest[it - 1] }
}

/**
 * Chaves efetivas: entrada sem chave (NaN) herda a da anterior + um passo mínimo (fica logo depois
 * dela na ordem original). Primeira sem chave = -1.
 */
fun effectiveOrds(ords: List<Double>): DoubleArray {
    val out = DoubleArray(ords.size)
    var prev = Double.NEGATIVE_INFINITY
    for (i in ords.indices) {
        val o = ords[i]
        out[i] = if (o.isNaN()) (if (prev == Double.NEGATIVE_INFINITY) -1.0 else prev + 1e-9) else o
        prev = out[i]
    }
    return out
}

/**
 * Desligar o shuffle: ordem original. Retorna os índices físicos a manter, já ordenados pela chave.
 * Durante a janela da volta anexada há cópias com a mesma chave: fica uma por chave (a [current]
 * para a chave dela; para as outras, a primeira ocorrência). Empate de chave = ordem física.
 */
fun originalOrder(ords: List<Double>, current: Int): IntArray {
    if (ords.isEmpty()) return IntArray(0)
    val eff = effectiveOrds(ords)
    val chosen = LinkedHashMap<Double, Int>()
    if (current in ords.indices) chosen[eff[current]] = current
    for (i in ords.indices) if (eff[i] !in chosen) chosen[eff[i]] = i
    return chosen.values.sortedWith(compareBy<Int>({ eff[it] }, { it })).toIntArray()
}

/**
 * Volta do REPEAT ALL com shuffle (A6/N1/N4). Chamar ao ENTRAR na última entrada da lista.
 * Retorna os índices físicos de ORIGEM a copiar (na ordem nova) p/ anexar depois da atual com
 * lap + 1; vazio = não anexa (menos de 3 faixas distintas: o REPEAT ALL nativo já serve).
 * A atual (que acabou de começar) não entra: ela é a 1ª da volta nova (1 vez por volta).
 * Com 4+ distintas, a que tocou logo antes ([current] - 1) não vem logo depois.
 */
fun lapToAppend(ords: List<Double>, laps: List<Int>, current: Int, random: Random): IntArray {
    if (current !in ords.indices || current != ords.lastIndex) return IntArray(0)
    val eff = effectiveOrds(ords)
    val lap = laps.getOrElse(current) { 0 }
    // Uma origem por chave, preferindo a da volta atual; a chave da atual fica de fora.
    val byOrd = LinkedHashMap<Double, Int>()
    for (i in ords.indices) {
        if (eff[i] == eff[current]) continue
        val prevChoice = byOrd[eff[i]]
        if (prevChoice == null || (laps.getOrElse(prevChoice) { 0 } != lap && laps.getOrElse(i) { 0 } == lap)) {
            byOrd[eff[i]] = i
        }
    }
    if (byOrd.size + 1 < 3) return IntArray(0)
    val next = byOrd.values.shuffled(random).toMutableList()
    val prevOrd = if (current > 0) eff[current - 1] else Double.NaN
    if (byOrd.size + 1 >= 4 && eff[next[0]] == prevOrd) {
        val j = 1 + random.nextInt(next.size - 1)
        next[0] = next[j].also { next[j] = next[0] }
    }
    return next.toIntArray()
}

/**
 * Histórico de voltas antigas a remover do começo: ao entrar numa volta nova, só fica a última
 * faixa da volta anterior (o PREV volta nela). Retorna quantas entradas remover a partir do 0.
 */
fun staleHistoryCount(laps: List<Int>, current: Int): Int {
    if (current !in laps.indices) return 0
    val lap = laps[current]
    val k = laps.indexOfFirst { it == lap }
    return (k - 1).coerceAtLeast(0)
}

/**
 * Volta anexada que deve sair quando o shuffle ou o REPEAT ALL desligam: entradas DEPOIS da atual
 * com lap maior que o dela. Retorna o 1º índice dessa cauda, ou -1.
 */
fun appendedLapStart(laps: List<Int>, current: Int): Int {
    if (current !in laps.indices) return -1
    val lap = laps[current]
    for (i in current + 1 until laps.size) if (laps[i] > lap) return i
    return -1
}

/**
 * S-M1-3: fim (exclusivo) do ciclo que a UI conta: a volta anexada do REPEAT ALL com shuffle (cópias
 * da próxima volta) fica de fora de TRK, FILES, TOTAL e RESTANTE.
 */
fun cycleEndOf(laps: List<Int>, current: Int): Int {
    val start = appendedLapStart(laps, current)
    return if (start >= 0) start else laps.size
}

/**
 * Chave da entrada inserida por TOCAR A SEGUIR: logo depois da atual na ordem original (entre a
 * chave da atual e a próxima chave maior). Fila sem atual: 0.
 */
fun ordAfter(ords: List<Double>, current: Int): Double {
    if (current !in ords.indices) return (effectiveOrds(ords).maxOrNull() ?: -1.0) + 1.0
    val eff = effectiveOrds(ords)
    val c = eff[current]
    val nextBigger = eff.filter { it > c }.minOrNull()
    return if (nextBigger == null) c + 1.0 else (c + nextBigger) / 2.0
}

/**
 * [count] chaves crescentes logo depois da atual na ordem original (TOCAR A SEGUIR com várias
 * faixas): espaçadas entre a chave da atual e a próxima chave maior.
 */
fun ordsAfter(ords: List<Double>, current: Int, count: Int): DoubleArray {
    if (count <= 0) return DoubleArray(0)
    if (current !in ords.indices) { val b = ordAtEnd(ords); return DoubleArray(count) { b + it } }
    val eff = effectiveOrds(ords)
    val c = eff[current]
    val next = eff.filter { it > c }.minOrNull()
    val step = if (next == null) 1.0 else (next - c) / (count + 1)
    return DoubleArray(count) { c + step * (it + 1) }
}

/** Chave da entrada inserida por ADICIONAR À FILA: fim da ordem original. */
fun ordAtEnd(ords: List<Double>): Double = (effectiveOrds(ords).maxOrNull() ?: -1.0) + 1.0
