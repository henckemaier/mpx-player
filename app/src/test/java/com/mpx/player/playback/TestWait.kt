package com.mpx.player.playback

import androidx.media3.common.Player
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.robolectric.RobolectricUtil
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper

/*
 * Esperas dos testes Robolectric com folga para o runner do CI (Sonar: sob carga, o timeout padrão
 * de 10 s do TestPlayerRunHelper/runMainLooperUntil estourava em testes que passam isolados).
 * O tempo é de relógio REAL só como limite de segurança; a condição normal é cumprida em ms.
 */

/** Limite de espera dos testes (relógio real). */
const val TEST_WAIT_MS = 60_000L

/** Roda o looper principal até [condition] ser verdadeira (ou estoura em [timeoutMs]). */
fun waitUntil(timeoutMs: Long = TEST_WAIT_MS, condition: () -> Boolean) =
    RobolectricUtil.runMainLooperUntil({ condition() }, timeoutMs, Clock.DEFAULT)

/** Equivalente a TestPlayerRunHelper.runUntilPlaybackState com [TEST_WAIT_MS]. */
fun waitState(player: Player, state: Int) {
    waitUntil { player.playbackState == state || (player as? ExoPlayer)?.playerError != null }
    (player as? ExoPlayer)?.playerError?.let { if (player.playbackState != state) throw IllegalStateException(it) }
}

/** Equivalente a TestPlayerRunHelper.runUntilPositionDiscontinuity com [TEST_WAIT_MS]. */
fun waitDiscontinuity(player: Player, reason: Int) {
    var hit = false
    val l = object : Player.Listener {
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, r: Int) {
            if (r == reason) hit = true
        }
    }
    player.addListener(l)
    try { waitUntil { hit } } finally { player.removeListener(l) }
}

/** Comandos pendentes do player tratados (curto; mantém o helper do media3). */
fun waitPending(player: ExoPlayer) = TestPlayerRunHelper.runUntilPendingCommandsAreFullyHandled(player)
