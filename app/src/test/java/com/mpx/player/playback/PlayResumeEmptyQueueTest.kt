package com.mpx.player.playback

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Looper
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mpx.player.MpxApp
import com.mpx.player.data.DataStoreSingletonRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * PLAY de fone/BT/carro com o app FECHADO e SEM fila para retomar: antes era ANR/crash
 * "startForegroundService() did not then call startForeground()" (Lupa, APK a3a93a0).
 * Camada A: MpxMediaButtonReceiver não sobe o serviço sem fila salva.
 * Camada B: o serviço que subiu por tecla e não acha nada restaurável cumpre o contrato e para.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = MpxApp::class)
class PlayResumeEmptyQueueTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val queueFile get() = File(ctx.filesDir, MpxMediaButtonReceiver.QUEUE_FILE)

    @Before fun setUp() { DataStoreSingletonRule.release(); queueFile.delete() }
    @After fun tearDown() { queueFile.delete(); DataStoreSingletonRule.release() }

    /** Expõe o gancho protegido do Media3 para o teste. */
    private class TestReceiver : MpxMediaButtonReceiver() {
        fun check(i: Intent) = shouldStartForegroundService(i)
    }

    private fun mediaButton(code: Int) = Intent(Intent.ACTION_MEDIA_BUTTON)
        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code))

    // ---------------------------------------------------------------- camada A

    @Test fun `arquivo da fila - checagem leve`() {
        assertFalse(hasResumableQueueFile(queueFile)) // ausente
        queueFile.writeText(""); assertFalse(hasResumableQueueFile(queueFile)) // vazio
        queueFile.writeText("lixo"); assertFalse(hasResumableQueueFile(queueFile)) // não é JSON
        queueFile.writeText("{\"v\":1}"); assertTrue(hasResumableQueueFile(queueFile))
        queueFile.writeText("﻿  {\"v\":99}"); assertTrue(hasResumableQueueFile(queueFile)) // inválido fica p/ camada B
    }

    @Test fun `receiver - sem fila salva NAO sobe o servico, com fila sobe (PLAY, PLAY_PAUSE, HEADSETHOOK)`() {
        val r = TestReceiver()
        val keys = listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)
        for (k in keys) assertFalse("sem fila, tecla $k", r.check(mediaButton(k)))
        queueFile.writeText("{\"v\":1,\"items\":[]}")
        for (k in keys) assertTrue("com fila, tecla $k", r.check(mediaButton(k)))
    }

    // ---------------------------------------------------------------- camada B

    class DummyService : Service() {
        override fun onBind(intent: Intent?): IBinder? = null
    }

    @Test fun `foregroundThenStop - startForeground com notificacao e encerra`() {
        val controller = Robolectric.buildService(DummyService::class.java)
        val service = controller.create().get()
        // Notificação válida: small icon monocromático (o mesmo da reprodução), canal existente.
        val n = service.fallbackNotification()
        assertNotNull("smallIcon", n.smallIcon)
        assertEquals("smallIcon = o da notificação de reprodução", FALLBACK_SMALL_ICON, n.smallIcon.resId)
        assertEquals(FALLBACK_CHANNEL, n.channelId)
        assertTrue("startForeground chamado sem exceção", service.foregroundThenStop())
        val shadow = shadowOf(service)
        // O Robolectric limpa lastForegroundNotification no stopForeground(REMOVE); o id e o tipo ficam.
        assertEquals("startForeground chamado", FALLBACK_NOTIFICATION_ID, shadow.lastForegroundNotificationId)
        assertTrue("saiu do 1º plano", shadow.isForegroundStopped)
        assertTrue("stopSelf", shadow.isStoppedBySelf)
        controller.destroy()
    }

    /**
     * PlaybackService real + tecla PLAY sem nada restaurável: (a) sem arquivo, (c) faixas que não
     * existem no MediaStore (= permissão revogada, (e)), (d) JSON inválido/v=99. O serviço cumpre
     * o contrato (startForeground) e para.
     */
    @Test fun `PlaybackService - PLAY sem fila restauravel cumpre startForeground e para`() {
        val casos = listOf(
            null, // (a) sem arquivo
            "{\"v\":1,\"items\":[{\"id\":987654}],\"index\":0,\"positionMs\":0,\"shuffle\":false,\"repeat\":0,\"label\":\"\",\"savedAt\":1}", // (c)/(e)
            "{\"v\":99}", // (d) versão desconhecida
            "{ lixo", // (d) corrompido
        )
        for (conteudo in casos) {
            queueFile.delete()
            if (conteudo != null) queueFile.writeText(conteudo)
            val controller = Robolectric.buildService(PlaybackService::class.java, mediaButton(KeyEvent.KEYCODE_MEDIA_PLAY))
            val service = controller.create().startCommand(0, 1).get()
            val shadow = shadowOf(service)
            waitUntil { shadowOf(Looper.getMainLooper()).idle(); shadow.lastForegroundNotificationId != 0 && shadow.isStoppedBySelf }
            assertTrue("caso $conteudo: startForeground", shadow.lastForegroundNotificationId != 0)
            assertTrue("caso $conteudo: encerrou", shadow.isStoppedBySelf)
            controller.destroy()
            DataStoreSingletonRule.release()
        }
    }

    /**
     * Matriz de teclas com o app "fechado" (só o receiver): no API 26+ o próprio Media3 1.5.1 só
     * tenta subir o serviço para PLAY/PLAY_PAUSE/HEADSETHOOK (as outras são ignoradas antes do
     * gancho); o nosso gancho ainda barra quando não há fila salva.
     */
    @Test fun `teclas - so PLAY, PLAY_PAUSE e HEADSETHOOK com fila salva sobem o servico`() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val r = MpxMediaButtonReceiver()
        fun started(code: Int): Boolean {
            while (shadowOf(app).nextStartedService != null) Unit // esvazia
            r.onReceive(ctx, mediaButton(code))
            return shadowOf(app).nextStartedService != null
        }
        val play = listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)
        val others = listOf(
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
        )
        queueFile.delete()
        for (k in play + others) assertFalse("sem fila, tecla $k nao sobe", started(k))
        queueFile.writeText("{\"v\":1,\"items\":[]}")
        for (k in play) assertTrue("com fila, tecla $k sobe", started(k))
        for (k in others) assertFalse("com fila, tecla $k nao sobe (Media3 ignora no API 26+)", started(k))
    }
}
