package com.mpx.player.playback

import androidx.media3.common.PlaybackException
import kotlin.random.Random

/**
 * Ordem embaralhada de [n] itens com [first] na frente e o resto sorteado (Fisher-Yates via
 * shuffled). É o formato que o DefaultShuffleOrder(int[], seed) do Media3 espera: posição -> índice.
 * n <= 0 -> vazio; [first] fora da faixa é ajustado. PURO p/ teste JVM.
 *
 * Por que: o Media3 sorteia a ordem só no setMediaItems e NUNCA de novo; a faixa atual cai em
 * posição aleatória e, com repeat OFF, as que ficaram "antes" dela nunca tocam (A5), e desligar/
 * religar ou cada volta do REPEAT ALL repetem a mesma ordem (A6).
 */
fun shuffledWithFirst(n: Int, first: Int, random: Random = Random.Default, last: Int = -1): IntArray {
    if (n <= 0) return IntArray(0)
    val f = first.coerceIn(0, n - 1)
    val rest = (0 until n).filter { it != f }.shuffled(random).toMutableList()
    // B3: [last] (a que acabou de tocar na volta do REPEAT ALL) vai p/ o fim, não logo em seguida.
    if (last != f && rest.remove(last)) rest.add(last)
    return IntArray(n) { if (it == 0) f else rest[it - 1] }
}

/**
 * N1: entrou na ÚLTIMA faixa da ordem embaralhada (com shuffle + REPEAT ALL). É aí que a próxima
 * volta é sorteada: a atual (última da volta velha) vira a 1ª da nova, então a 1ª e a última
 * mudam a cada volta e cada faixa toca uma vez por volta. n < 3: nada a sortear. PURO.
 */
fun isEnteringLastOfOrder(n: Int, currentIndex: Int, lastInOrder: Int): Boolean =
    n >= 3 && currentIndex >= 0 && currentIndex == lastInOrder

/**
 * N1: ordem da próxima volta. [current] primeiro (já está tocando) e o resto sorteado; com n >= 4
 * a faixa que tocou logo antes ([previous]) não pode ser a seguinte (evita "Y, Z, Y"). Com n == 3
 * a restrição forçaria sempre a mesma ordem, então fica livre. PURO.
 */
fun lapOrder(n: Int, current: Int, previous: Int, random: Random = Random.Default): IntArray {
    val order = shuffledWithFirst(n, current, random)
    if (n >= 4 && order[1] == previous && previous != order[0]) {
        val j = 2 + random.nextInt(n - 2)
        order[1] = order[j].also { order[j] = order[1] }
    }
    return order
}

/**
 * Volta completa do REPEAT ALL com shuffle: a transição automática saiu da ÚLTIMA da ordem
 * embaralhada e entrou na PRIMEIRA. Só aí sorteamos uma ordem nova (A6). PURO.
 */
fun isShuffleLap(previousIndex: Int, currentIndex: Int, lastInOrder: Int, firstInOrder: Int): Boolean =
    previousIndex >= 0 && previousIndex == lastInOrder && currentIndex == firstInOrder && previousIndex != currentIndex

/**
 * Erro que justifica pular p/ a próxima faixa (A2): I/O (arquivo apagado, sem permissão, SD
 * removido), parsing e decodificação (2000..4999). Não pula erro de saída de áudio (5xxx), DRM
 * (6xxx) nem genéricos (1xxx), em que a próxima faixa falharia igual. PURO.
 */
fun shouldSkipOnError(errorCode: Int): Boolean = errorCode in 2000..4999 &&
    errorCode != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED &&
    errorCode != PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT

/** Máximo de faixas puladas seguidas por erro antes de desistir (fila inteira inválida). */
const val MAX_CONSECUTIVE_SKIPS = 5

/** A2: pode pular mais uma? Erro pulável, abaixo do limite de pulos seguidos e com próxima. PURO. */
fun nextSkipAllowed(consecutive: Int, errorCode: Int, hasNext: Boolean): Boolean =
    hasNext && consecutive < MAX_CONSECUTIVE_SKIPS && shouldSkipOnError(errorCode)

/**
 * L5: NEXT deve avisar "> FIM DA FILA"? Fila não vazia, sem próxima e fora do REPEAT ONE
 * ([repeatMode] = Player.REPEAT_MODE_*, 1 = ONE). PURO.
 */
fun shouldAnnounceEndOfQueue(count: Int, hasNext: Boolean, repeatMode: Int): Boolean =
    count > 0 && !hasNext && repeatMode != 1

/**
 * A9: índice onde o PLAY recomeça com a fila terminada: a 1ª da ordem embaralhada com shuffle
 * ligado, senão a 1ª da timeline; timeline vazia -> 0. PURO.
 */
fun firstWindowToRestart(isEmpty: Boolean, firstShuffled: Int, firstLinear: Int, shuffle: Boolean): Int =
    if (isEmpty) 0 else if (shuffle) firstShuffled else firstLinear

/**
 * A13: guarda só o ÚLTIMO comando dado antes de conectar e o entrega uma vez ao conectar.
 * Genérico (T = o controller) p/ teste JVM sem Media3.
 */
class PendingCommand<T> {
    private var cmd: ((T) -> Unit)? = null
    val isPending: Boolean get() = cmd != null

    /** Guarda [c] no lugar do anterior. Retorna true se não havia nenhum pendente. */
    fun set(c: (T) -> Unit): Boolean {
        val first = cmd == null
        cmd = c
        return first
    }

    /** Roda e limpa o pendente (se houver). */
    fun flush(target: T) {
        val c = cmd ?: return
        cmd = null
        c(target)
    }
}

/**
 * Volume alvo do crossfade (A10/E25). PURO.
 * - fade-in em curso tem prioridade;
 * - fade-out só nos últimos [fadeOutMs] quando há PRÓXIMA faixa e NÃO é REPEAT ONE (no ONE o
 *   hasNextMediaItem do Media3 diz true no meio da fila, mas a faixa se repete: antes abafava e
 *   depois saltava o volume).
 */
fun crossfadeTarget(
    nowMs: Long,
    fadeInUntilMs: Long,
    fadeInMs: Long,
    durationMs: Long,
    positionMs: Long,
    fadeOutMs: Long,
    hasNext: Boolean,
    repeatOne: Boolean,
): Float {
    val remaining = durationMs - positionMs
    return when {
        fadeInUntilMs > nowMs -> (1f - (fadeInUntilMs - nowMs).toFloat() / fadeInMs).coerceIn(0f, 1f)
        durationMs > 0 && remaining in 0..fadeOutMs && hasNext && !repeatOne ->
            (remaining.toFloat() / fadeOutMs).coerceIn(0.05f, 1f)
        else -> 1f
    }
}
