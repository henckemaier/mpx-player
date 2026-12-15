package com.mpx.player.playback

import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mpx.player.playback.MediaButtonWatchdog.Action
import com.mpx.player.playback.MediaButtonWatchdog.BridgeOutcome
import com.mpx.player.playback.MediaButtonWatchdog.Companion.MEDIA_BUTTON_WATCHDOG_MS
import com.mpx.player.playback.MediaButtonWatchdog.Companion.RECHECK_MS
import com.mpx.player.playback.MediaButtonWatchdog.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * Máquina de estados do vigia (sem serviço): "ativo" controlado por [busy] (player nulo), o looper do
 * Robolectric avança o relógio. Os testes do serviço integrado (ExoPlayer real + FileNotFound) são
 * do Sonar.
 */
@RunWith(AndroidJUnit4::class)
class MediaButtonWatchdogTest {

    private var inFg = false
    private var active = false
    private val events = mutableListOf<String>()

    private val w = MediaButtonWatchdog(
        handler = Handler(Looper.getMainLooper()),
        mediaInForeground = { inFg },
        player = { null },
        startBridge = { events += "bridge"; true },
        endBridge = { stop -> events += if (stop) "endBridge+stop" else "endBridge" },
        foregroundThenStop = { events += "fgThenStop"; true },
        note = { },
        busy = { active },
    )

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun `decisao pura`() {
        assertEquals(Action.NONE, MediaButtonWatchdog.decide(mediaInForeground = true, active = false))
        assertEquals(Action.BRIDGE, MediaButtonWatchdog.decide(mediaInForeground = false, active = true))
        assertEquals(Action.FOREGROUND_AND_STOP, MediaButtonWatchdog.decide(mediaInForeground = false, active = false))
        assertEquals(BridgeOutcome.MEDIA3_TOOK_OVER, MediaButtonWatchdog.bridgeOutcome(true, false, 9))
        assertEquals(BridgeOutcome.KEEP, MediaButtonWatchdog.bridgeOutcome(false, true, 0))
        assertEquals(BridgeOutcome.KEEP, MediaButtonWatchdog.bridgeOutcome(false, false, 1))
        assertEquals(BridgeOutcome.STOP, MediaButtonWatchdog.bridgeOutcome(false, false, 2))
    }

    @Test fun `caminho feliz - Media3 assume antes de 3 s, vigia desarma sem notificacao minima`() {
        w.arm()
        advance(1_000); inFg = true
        advance(RECHECK_MS)
        assertEquals(State.IDLE, w.state)
        advance(MEDIA_BUTTON_WATCHDOG_MS)
        assertTrue(events.toString(), events.isEmpty())
    }

    @Test fun `nada ativo em 3 s - startForeground minimo e para, nao antes do prazo`() {
        w.arm()
        advance(MEDIA_BUTTON_WATCHDOG_MS - RECHECK_MS)
        assertTrue("nao dispara antes de 3 s", events.isEmpty())
        advance(RECHECK_MS)
        assertEquals(listOf("fgThenStop"), events)
        assertEquals(State.IDLE, w.state)
    }

    @Test fun `ativo sem Media3 - ponte, e Media3 assumindo tira so a nossa notificacao`() {
        active = true
        w.arm(); advance(MEDIA_BUTTON_WATCHDOG_MS)
        assertEquals(listOf("bridge"), events)
        assertEquals(State.BRIDGING, w.state)
        inFg = true; advance(RECHECK_MS)
        assertEquals(listOf("bridge", "endBridge"), events)
        assertEquals(State.IDLE, w.state)
    }

    @Test fun `ativo e depois erro - ponte termina sem 1o plano e para (nunca sobra a notificacao)`() {
        active = true
        w.arm(); advance(MEDIA_BUTTON_WATCHDOG_MS)
        active = false
        advance(RECHECK_MS)
        assertEquals("1 tick inativo ainda tolera (pulo de faixa postado)", State.BRIDGING, w.state)
        advance(RECHECK_MS)
        assertEquals(listOf("bridge", "endBridge+stop"), events)
        assertEquals(State.IDLE, w.state)
    }

    @Test fun `pulo de faixa - 1 tick inativo e volta a ativo mantem a ponte`() {
        active = true
        w.arm(); advance(MEDIA_BUTTON_WATCHDOG_MS)
        active = false; advance(RECHECK_MS)
        active = true; advance(RECHECK_MS * 4)
        assertEquals(listOf("bridge"), events)
        assertEquals(State.BRIDGING, w.state)
    }

    @Test fun `2 teclas seguidas - um unico vigia, prazo da 1a`() {
        w.arm()
        advance(1_000); w.arm()
        advance(MEDIA_BUTTON_WATCHDOG_MS - 1_000)
        assertEquals(listOf("fgThenStop"), events)
        advance(MEDIA_BUTTON_WATCHDOG_MS * 2)
        assertEquals(listOf("fgThenStop"), events)
    }

    @Test fun `cancel (onDestroy) e disarm (camada B) - nada dispara`() {
        w.arm(); advance(1_000); w.cancel()
        advance(MEDIA_BUTTON_WATCHDOG_MS * 2)
        w.arm(); w.disarm()
        advance(MEDIA_BUTTON_WATCHDOG_MS * 2)
        assertTrue(events.toString(), events.isEmpty())
        assertEquals(State.IDLE, w.state)
    }
}
