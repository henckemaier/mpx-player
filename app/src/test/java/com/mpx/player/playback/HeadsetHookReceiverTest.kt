package com.mpx.player.playback

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mpx.player.MpxApp
import com.mpx.player.data.DataStoreSingletonRule
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 1.8 - HEADSETHOOK (79, botão do fone com fio) com o app FECHADO (Lupa, 86a64da: 79 não retomava;
 * 85/126 sim). O Media3 1.5.1 descarta o clique único de 79 (applyMediaButtonKeyEvent sem case 79);
 * a camada A regrava 79 -> 85 no intent antes de o serviço subir.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = MpxApp::class)
class HeadsetHookReceiverTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val app get() = ApplicationProvider.getApplicationContext<MpxApp>()
    private val queueFile get() = File(ctx.filesDir, MpxMediaButtonReceiver.QUEUE_FILE)

    @Before fun setUp() { join(); DataStoreSingletonRule.release(); queueFile.delete(); drainStarted() }
    @After fun tearDown() { queueFile.delete(); join(); DataStoreSingletonRule.release() }

    private fun join() {
        app.bootJob?.let { job -> runBlocking { withTimeout(30_000) { job.join() } } }
    }

    private fun drainStarted() { while (shadowOf(app).nextStartedService != null) Unit }

    /** Expõe o gancho protegido do Media3. */
    private class TestReceiver : MpxMediaButtonReceiver() {
        fun check(i: Intent) = shouldStartForegroundService(i)
    }

    /** KeyEvent com TODOS os campos diferentes do padrão, para provar que a conversão os preserva. */
    private fun fullEvent(code: Int, action: Int = KeyEvent.ACTION_DOWN, repeat: Int = 0) = KeyEvent(
        1_000L, 1_005L, action, code, repeat, KeyEvent.META_SHIFT_ON, 7, 42,
        KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD,
    )

    private fun mediaButton(ev: KeyEvent) = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, ev)

    @Suppress("DEPRECATION")
    private fun keyOf(i: Intent): KeyEvent? = i.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_KEY_EVENT) as? KeyEvent

    private fun writeQueue() = queueFile.writeText("{\"v\":1,\"items\":[]}")

    private fun assertSameFieldsAs85(src: KeyEvent, out: KeyEvent, ctxMsg: String) {
        assertEquals("$ctxMsg: keyCode", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, out.keyCode)
        assertEquals("$ctxMsg: action", src.action, out.action)
        assertEquals("$ctxMsg: repeatCount", src.repeatCount, out.repeatCount)
        assertEquals("$ctxMsg: downTime", src.downTime, out.downTime)
        assertEquals("$ctxMsg: eventTime", src.eventTime, out.eventTime)
        assertEquals("$ctxMsg: metaState", src.metaState, out.metaState)
        assertEquals("$ctxMsg: deviceId", src.deviceId, out.deviceId)
        assertEquals("$ctxMsg: scanCode", src.scanCode, out.scanCode)
        assertEquals("$ctxMsg: flags", src.flags, out.flags)
        assertEquals("$ctxMsg: source", src.source, out.source)
    }

    // ------------------------------------------------------------------ função pura

    @Test fun `normalizeMediaButtonKey - 79 vira 85 preservando os campos (DOWN, UP e repeticao)`() {
        for (src in listOf(fullEvent(79), fullEvent(79, KeyEvent.ACTION_UP), fullEvent(79, repeat = 3))) {
            val out = normalizeMediaButtonKey(src)
            assertTrue("nova instancia", out !== src)
            assertSameFieldsAs85(src, out, "action=${src.action} repeat=${src.repeatCount}")
        }
    }

    @Test fun `normalizeMediaButtonKey - outros keyCodes voltam a MESMA instancia`() {
        for (code in listOf(85, 126, 127, 87, 88, 86, 0)) {
            val src = fullEvent(code)
            assertSame("keyCode $code", src, normalizeMediaButtonKey(src))
        }
    }

    // ------------------------------------------------------------------ gancho da camada A

    @Test fun `gancho - 79 com fila sobe e o extra passa a ser 85 com os mesmos campos`() {
        writeQueue()
        val src = fullEvent(79)
        val i = mediaButton(src)
        assertTrue(TestReceiver().check(i))
        assertSameFieldsAs85(src, requireKey(keyOf(i)), "extra regravado")
    }

    private fun requireKey(k: KeyEvent?): KeyEvent { assertNotNull("KEY_EVENT presente", k); return k!! }

    @Test fun `gancho - 79 SEM fila nao sobe e o intent fica INTOCADO`() {
        val src = fullEvent(79)
        val i = mediaButton(src)
        assertFalse(TestReceiver().check(i))
        assertSame("o extra continua o MESMO 79", src, keyOf(i))
    }

    @Test fun `gancho - 85, 126 e 87 com fila passam iguais (mesma instancia)`() {
        writeQueue()
        for (code in listOf(85, 126, 87)) {
            val src = fullEvent(code)
            val i = mediaButton(src)
            assertTrue("keyCode $code sobe", TestReceiver().check(i))
            assertSame("keyCode $code intocado", src, keyOf(i))
        }
    }

    @Test fun `gancho - sem KeyEvent, extra invalido ou outra action nao lanca e nao altera`() {
        writeQueue()
        val r = TestReceiver()
        val semExtra = Intent(Intent.ACTION_MEDIA_BUTTON)
        assertTrue(r.check(semExtra))
        assertNull(keyOf(semExtra))

        val invalido = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, "lixo")
        assertTrue(r.check(invalido))
        @Suppress("DEPRECATION")
        assertEquals("lixo", invalido.extras?.get(Intent.EXTRA_KEY_EVENT))

        val src = fullEvent(79)
        val outraAction = Intent("com.mpx.OUTRA").putExtra(Intent.EXTRA_KEY_EVENT, src)
        assertTrue(r.check(outraAction))
        assertSame("so ACTION_MEDIA_BUTTON e regravado", src, keyOf(outraAction))
    }

    // ------------------------------------------------------------------ onReceive REAL do Media3

    /**
     * TESTE-GUARDA do contrato do Media3 1.5.1 (onReceive FINAL que repassa ao startForegroundService
     * o MESMO intent que passou ao shouldStartForegroundService). Se um upgrade do Media3 copiar o
     * intent ou mudar a ordem, este teste falha: reavaliar a correção do HEADSETHOOK.
     */
    @Test fun `GUARDA Media3 - onReceive real com 79 DOWN e fila entrega ao servico KEY_EVENT 85`() {
        writeQueue()
        val src = fullEvent(79)
        val sent = mediaButton(src)
        MpxMediaButtonReceiver().onReceive(ctx, sent)
        val started = shadowOf(app).nextStartedService
        assertNotNull("79 com fila salva deveria subir o PlaybackService", started)
        assertSame(
            "CONTRATO DO MEDIA3 MUDOU: o intent entregue ao servico nao e o mesmo objeto recebido pelo " +
                "onReceive. A troca 79->85 feita no shouldStartForegroundService NAO chega ao servico; " +
                "reavaliar MpxMediaButtonReceiver.normalizeHeadsetHookInPlace apos o upgrade do Media3.",
            sent, started,
        )
        val delivered = keyOf(started!!)
        assertNotNull("intent do servico sem KEY_EVENT", delivered)
        assertEquals(
            "CONTRATO DO MEDIA3 MUDOU (ou a ordem do onReceive): o servico recebeu keyCode ${delivered!!.keyCode} em vez de 85.",
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, delivered.keyCode,
        )
        assertSameFieldsAs85(src, delivered, "intent entregue ao servico")
        assertEquals(PlaybackService::class.java.name, started.component?.className)
    }

    @Test fun `onReceive real - 79 SEM fila nao sobe o servico e o intent fica intocado`() {
        val src = fullEvent(79)
        val sent = mediaButton(src)
        MpxMediaButtonReceiver().onReceive(ctx, sent)
        assertNull("sem fila nao sobe", shadowOf(app).nextStartedService)
        assertSame(src, keyOf(sent))
    }

    @Test fun `onReceive real - 85, 126 com fila sobem intocados, 79 UP e 87 nao sobem`() {
        writeQueue()
        for (code in listOf(85, 126)) {
            val src = fullEvent(code)
            MpxMediaButtonReceiver().onReceive(ctx, mediaButton(src))
            val started = shadowOf(app).nextStartedService
            assertNotNull("keyCode $code sobe", started)
            assertSame("keyCode $code intocado", src, keyOf(started!!))
        }
        // O Media3 só segue com ACTION_DOWN sem repetição e, no API 26+, só PLAY/PLAY_PAUSE/HOOK.
        MpxMediaButtonReceiver().onReceive(ctx, mediaButton(fullEvent(79, KeyEvent.ACTION_UP)))
        MpxMediaButtonReceiver().onReceive(ctx, mediaButton(fullEvent(87)))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun `onReceive real - sem KeyEvent ou extra invalido nao lanca e nao sobe`() {
        writeQueue()
        MpxMediaButtonReceiver().onReceive(ctx, Intent(Intent.ACTION_MEDIA_BUTTON))
        MpxMediaButtonReceiver().onReceive(ctx, Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, "lixo"))
        assertNull(shadowOf(app).nextStartedService)
    }

    // ------------------------------------------------------------------ até o play (Robolectric)

    /**
     * Ponta a ponta até onde o Robolectric alcança: o intent que o receiver entrega (79 -> 85) sobe
     * o PlaybackService real, arma o vigia e o Media3 trata a tecla como PLAY (chama
     * onPlaybackResumption). Fila salva sem nada restaurável (faixa fora do MediaStore): a camada B
     * desarma o vigia e para ANTES dos 3 s do vigia (relógio virtual parado em 1 s), o que só
     * acontece se o onPlaybackResumption rodou.
     */
    @Test fun `79 via receiver arma o vigia e chega ao play (onPlaybackResumption) antes do vigia`() {
        queueFile.writeText(
            "{\"v\":1,\"items\":[{\"id\":987654}],\"index\":0,\"positionMs\":0,\"shuffle\":false,\"repeat\":0,\"label\":\"\",\"savedAt\":1}",
        )
        app.container.crashLog.clear()
        MpxMediaButtonReceiver().onReceive(ctx, mediaButton(fullEvent(79)))
        val delivered = shadowOf(app).nextStartedService
        assertNotNull(delivered)
        val controller = Robolectric.buildService(PlaybackService::class.java, delivered)
        try {
            val service = controller.create().get()
            // onStartCommand DIRETO (não controller.startCommand): o ServiceController drena o looper
            // principal logo depois, o que já roda a tecla postada pelo Media3 e, se o IO da retomada
            // terminar dentro dessa drenagem, a camada B desarma o vigia ANTES da asserção (corrida
            // vista no CI do merge do #31). Assim o estado é lido antes de qualquer tarefa postada.
            service.onStartCommand(delivered, 0, 1)
            assertEquals("tecla arma o vigia", MediaButtonWatchdog.State.ARMED, service.watchdog.state)
            val looper = shadowOf(Looper.getMainLooper())
            looper.idleFor(1, TimeUnit.SECONDS) // espera de duplo toque do Media3 (~300 ms); vigia = 3 s
            val shadow = shadowOf(service)
            // Sem avançar o relógio virtual (o vigia não pode ser o autor da parada): só o IO real.
            waitUntilRealTime { looper.idle(); shadow.isStoppedBySelf }
            fun diag() = "vigia=${service.watchdog.state} parou=${shadow.isStoppedBySelf} fgId=${shadow.lastForegroundNotificationId} log=[${app.container.crashLog.readAll()}]"
            assertTrue("parou pela camada B (onPlaybackResumption rodou) em ${TEST_WAIT_MS} ms reais: ${diag()}", shadow.isStoppedBySelf)
            assertEquals("camada B desarmou o vigia: ${diag()}", MediaButtonWatchdog.State.IDLE, service.watchdog.state)
            waitUntilRealTime { looper.idle(); app.container.crashLog.readAll().contains("SEM FILA RESTAURAVEL (porTecla=true)") }
            val log = app.container.crashLog.readAll()
            assertTrue("onPlaybackResumption rodou por tecla: $log", log.contains("SEM FILA RESTAURAVEL (porTecla=true)"))
            assertFalse("quem parou NAO foi o vigia: $log", log.contains("VIGIA:"))
        } finally {
            runCatching { controller.destroy() }
            app.container.crashLog.clear()
        }
    }

    /** Espera em tempo REAL sem avançar o relógio virtual do looper. */
    private fun waitUntilRealTime(timeoutMs: Long = TEST_WAIT_MS, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < end) Thread.sleep(10)
    }
}
