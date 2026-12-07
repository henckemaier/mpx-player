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
fun shuffledWithFirst(n: Int, first: Int, random: Random = Random.Default): IntArray {
    if (n <= 0) return IntArray(0)
    val f = first.coerceIn(0, n - 1)
    val rest = (0 until n).filter { it != f }.shuffled(random)
    return IntArray(n) { if (it == 0) f else rest[it - 1] }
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
