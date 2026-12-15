package com.mpx.player.playback

import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.Player

/**
 * 1.8 - VIGIA do start por tecla de mídia (fone/BT/carro com o app fechado).
 *
 * O MediaButtonReceiver sobe o PlaybackService com startForegroundService(). No Media3 1.5.1 quem
 * chama startForeground é o MediaNotificationManager, e SÓ quando, no callback assíncrono do
 * provider, o player está com playWhenReady && (BUFFERING || READY); não há timeout interno. Se a
 * retomada falha logo (arquivo sumiu com o MediaStore desatualizado -> IDLE com erro), o foco de
 * áudio é negado (playWhenReady=false) ou o provider demora, ninguém chama startForeground -> ANR
 * "startForegroundService() did not then call startForeground()".
 *
 * O vigia é armado SÓ no onStartCommand com ACTION_MEDIA_BUTTON e dispara [delayMs] depois:
 *  - Media3 já em 1º plano ([mediaInForeground]) -> nada (caminho feliz: sem notificação mínima);
 *  - player ATIVO mas o Media3 ainda não assumiu -> PONTE: startForeground com a notificação mínima
 *    SEM parar, e re-checagem a cada [RECHECK_MS] até UM desfecho: (a) o Media3 assumiu -> some a
 *    nossa notificação; (b) o player deixou de estar ativo -> stopForeground(REMOVE) + stopSelf.
 *    Nunca sobra a notificação mínima com o player parado;
 *  - player parado/IDLE/erro -> [foregroundThenStop] (cumpre o contrato e para).
 * "Ativo" = playWhenReady && (BUFFERING || READY), ou a retomada ainda carregando ([busy]). Na ponte,
 * só encerra após [STOP_AFTER_INACTIVE_TICKS] re-checagens inativas seguidas (o pulo de faixa após
 * erro do PlaybackService é postado e passa por IDLE).
 *
 * Enquanto armado, re-checa a cada [RECHECK_MS]: se o Media3 entrar em 1º plano antes do prazo, o
 * vigia é desarmado. Idempotente: uma 2ª tecla com o vigia armado não arma outro (o prazo da 1ª é o
 * mais curto). Tudo na thread do [handler] (main). PURO quanto ao Android além do Handler: o serviço
 * injeta as ações, o que permite testar a máquina de estados com o looper do Robolectric.
 */
internal class MediaButtonWatchdog(
    private val handler: Handler,
    private val mediaInForeground: () -> Boolean,
    private val player: () -> Player?,
    /** startForeground com a notificação mínima, SEM parar. true se não lançou. */
    private val startBridge: () -> Boolean,
    /** Tira a nossa notificação mínima. [stopService]: stopForeground(REMOVE) + stopSelf. */
    private val endBridge: (stopService: Boolean) -> Unit,
    /** Camada B: startForeground mínimo + stopForeground + stopSelf. true se o startForeground não lançou. */
    private val foregroundThenStop: () -> Boolean,
    private val note: (String) -> Unit,
    /** onPlaybackResumption ainda carregando a fila (MediaStore lento): conta como ativo. */
    private val busy: () -> Boolean = { false },
    private val delayMs: Long = MEDIA_BUTTON_WATCHDOG_MS,
) {
    enum class State { IDLE, ARMED, BRIDGING }

    var state: State = State.IDLE
        private set
    private var deadline = 0L
    /** Ponte: ticks seguidos com o player inativo (tolera a troca de faixa após erro, que é postada). */
    private var inactiveTicks = 0

    private val tick = Runnable { onTick() }

    /** onStartCommand com ACTION_MEDIA_BUTTON. */
    fun arm() {
        if (state != State.IDLE) return // 2 teclas seguidas: não arma outro; ponte ativa já é 1º plano
        state = State.ARMED
        deadline = SystemClock.uptimeMillis() + delayMs
        handler.postDelayed(tick, minOf(RECHECK_MS, delayMs))
    }

    /** A camada B (onPlaybackResumption) já cumpriu o contrato e parou: nada a vigiar. */
    fun disarm() {
        if (state == State.ARMED) cancel()
    }

    /** onDestroy: cancela tudo (o sistema já tira o 1º plano/notificação do serviço destruído). */
    fun cancel() {
        handler.removeCallbacks(tick)
        state = State.IDLE
        inactiveTicks = 0
    }

    private fun onTick() {
        when (state) {
            State.IDLE -> Unit
            State.ARMED -> onArmedTick()
            State.BRIDGING -> onBridgeTick()
        }
    }

    private fun onArmedTick() {
        if (mediaInForeground()) { cancel(); return } // Media3 assumiu antes do prazo
        val left = deadline - SystemClock.uptimeMillis()
        if (left > 0) { handler.postDelayed(tick, minOf(RECHECK_MS, left)); return }
        when (decide(mediaInForeground = false, active = isActive(player()) || busy())) {
            Action.NONE -> cancel()
            Action.BRIDGE -> {
                state = State.BRIDGING
                inactiveTicks = 0
                if (!startBridge()) note("VIGIA: startForeground da ponte falhou")
                note("VIGIA: ponte (player ativo sem 1o plano do Media3 em ${delayMs} ms)")
                handler.postDelayed(tick, RECHECK_MS)
            }
            Action.FOREGROUND_AND_STOP -> {
                cancel()
                note("VIGIA: sem reproducao ativa em ${delayMs} ms -> startForeground minimo e para")
                if (!foregroundThenStop()) note("VIGIA: startForeground minimo falhou")
            }
        }
    }

    private fun onBridgeTick() {
        val active = isActive(player()) || busy()
        inactiveTicks = if (active) 0 else inactiveTicks + 1
        when (bridgeOutcome(mediaInForeground(), active, inactiveTicks)) {
            BridgeOutcome.KEEP -> handler.postDelayed(tick, RECHECK_MS)
            BridgeOutcome.MEDIA3_TOOK_OVER -> { cancel(); endBridge(false) }
            BridgeOutcome.STOP -> {
                cancel()
                note("VIGIA: player deixou de estar ativo durante a ponte -> para")
                endBridge(true)
            }
        }
    }

    enum class Action { NONE, BRIDGE, FOREGROUND_AND_STOP }
    enum class BridgeOutcome { KEEP, MEDIA3_TOOK_OVER, STOP }

    companion object {
        /** 3 s a partir do onStartCommand (decisão do Claude Code: NÃO subir). */
        const val MEDIA_BUTTON_WATCHDOG_MS = 3_000L
        const val RECHECK_MS = 250L

        fun isActive(p: Player?): Boolean = p != null && p.playWhenReady &&
            (p.playbackState == Player.STATE_BUFFERING || p.playbackState == Player.STATE_READY)

        /** Ticks inativos seguidos (x [RECHECK_MS]) antes de encerrar a ponte. */
        const val STOP_AFTER_INACTIVE_TICKS = 2

        fun decide(mediaInForeground: Boolean, active: Boolean): Action = when {
            mediaInForeground -> Action.NONE
            active -> Action.BRIDGE
            else -> Action.FOREGROUND_AND_STOP
        }

        fun bridgeOutcome(mediaInForeground: Boolean, active: Boolean, inactiveTicks: Int): BridgeOutcome = when {
            mediaInForeground -> BridgeOutcome.MEDIA3_TOOK_OVER
            active || inactiveTicks < STOP_AFTER_INACTIVE_TICKS -> BridgeOutcome.KEEP
            else -> BridgeOutcome.STOP
        }
    }
}
