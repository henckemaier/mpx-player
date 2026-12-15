package com.mpx.player.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player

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
 * L5/B4: NEXT deve avisar "> FIM DA FILA"? Fila não vazia e sem próxima. Vale também no REPEAT ONE
 * (o NEXT na última não fazia nada e não avisava, B4); o REPEAT ALL sempre tem próxima. PURO.
 */
fun shouldAnnounceEndOfQueue(count: Int, hasNext: Boolean): Boolean = count > 0 && !hasNext

/** N3: comando que o PlaybackService transmite ao pular uma faixa com erro (arg [SKIP_MSG]). */
const val CMD_SKIPPED = "mpx.skipped"
const val SKIP_MSG = "msg"
/** N3: extras da sessão com o contador de pulos seguidos do service (fonte única). */
const val EXTRA_SKIPS = "mpx.skips"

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
 * S1: a transição merece fade-in? Só com crossfade ligado e em transição automática. NÃO no
 * REPEAT ONE: ali não houve fade-out (crossfadeTarget), então o fade-in derrubava o volume a ~0 no
 * início de cada repetição e ele subia em 1,5 s ("parou e voltou"). PURO.
 */
fun shouldFadeIn(crossfade: Boolean, reason: Int, repeatMode: Int): Boolean {
    if (!crossfade) return false
    return when (reason) {
        Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> true
        Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> repeatMode != Player.REPEAT_MODE_ONE
        else -> false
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

/** M4-5: linha do CMD.LOG para a troca de shuffle feita pelo usuário. PURO. */
fun shuffleLine(on: Boolean): String = if (on) "> SHUFFLE ON" else "> SHUFFLE OFF"

/** M4-5: linha do CMD.LOG para a troca de repeat feita pelo usuário ([mode] = Player.REPEAT_MODE_*). PURO. */
fun repeatLine(mode: Int): String = when (mode) {
    Player.REPEAT_MODE_ALL -> "> REPEAT ALL"
    Player.REPEAT_MODE_ONE -> "> REPEAT ONE"
    else -> "> REPEAT OFF"
}
