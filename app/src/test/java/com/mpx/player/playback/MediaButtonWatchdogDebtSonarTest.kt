package com.mpx.player.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.test.utils.StubPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

/**
 * DIVIDA registrada pelo Claude Code (vai para a 1.8.1): no PRAZO de 3 s a decisao 'inativo -> foregroundThenStop'
 * NAO tem a tolerancia de 2 ticks da ponte. Se o prazo cair num IDLE PASSAGEIRO (pulo de faixa apos erro, ou entre o fim do
 * onPlaybackResumption e o prepare do Media3), uma retomada legitima e encerrada (o usuario aperta PLAY de novo).
 * Este teste CARACTERIZA o comportamento de HOJE (passa hoje) e documenta a janela; se a tolerancia for implementada, o teste
 * deve ser invertido (esperar 0 chamadas e a ponte).
 */
@RunWith(AndroidJUnit4::class)
class MediaButtonWatchdogDebtSonarTest {

    private class FakePlayer(var pwr: Boolean, var state: Int) : StubPlayer() {
        override fun getPlayWhenReady() = pwr
        override fun getPlaybackState() = state
    }

    private class Calls { var bridge = 0; var fgThenStop = 0; var endBridge = 0 }

    private fun watchdog(p: FakePlayer, c: Calls) = MediaButtonWatchdog(
        handler = Handler(Looper.getMainLooper()),
        mediaInForeground = { false },
        player = { p },
        startBridge = { c.bridge++; true },
        endBridge = { c.endBridge++ },
        foregroundThenStop = { c.fgThenStop++; true },
        note = { },
    )

    @Test fun `CARACTERIZACAO - IDLE passageiro exatamente no prazo de 3 s encerra uma retomada legitima (sem a tolerancia da ponte)`() {
        val p = FakePlayer(pwr = true, state = Player.STATE_IDLE)   // entre o fim da retomada e o prepare
        val c = Calls()
        val w = watchdog(p, c)
        w.arm()
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        // um instante depois o Media3 poria o player em BUFFERING (retomada legitima)...
        p.state = Player.STATE_BUFFERING
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        // ...mas o vigia ja decidiu: encerrou (1 chamada de foregroundThenStop) e NAO fez a ponte.
        assertEquals("hoje o IDLE passageiro no prazo derruba a retomada", 1, c.fgThenStop)
        assertEquals(0, c.bridge)
    }

    @Test fun `CONTRASTE - o mesmo IDLE passageiro DENTRO da ponte e tolerado (1 tick inativo nao encerra)`() {
        val p = FakePlayer(pwr = true, state = Player.STATE_BUFFERING)   // ativo no prazo -> ponte
        val c = Calls()
        val w = watchdog(p, c)
        w.arm()
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        assertEquals(1, c.bridge)
        p.state = Player.STATE_IDLE
        shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)   // ~1 tick (250 ms)
        p.state = Player.STATE_BUFFERING
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals("a ponte tolera 1 tick inativo", 0, c.endBridge)
        assertEquals(0, c.fgThenStop)
    }
}
