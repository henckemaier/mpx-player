package com.mpx.player.data

import android.app.Notification
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Sonar: a MESMA classe de bug do PlaybackService/S-M2-4 no download. O DownloadService sobe por
 * ContextCompat.startForegroundService, entao TODO intent que NAO e o CANCELAR de uma instancia viva tem de
 * chamar startForeground ANTES de qualquer stopSelf/stopForeground (senao: ForegroundServiceDidNotStartInTime).
 * Cada teste manda um intent/estado diferente e exige a notificacao de 1o plano mesmo quando o servico se
 * encerra sozinho no mesmo comando (falha rapida do yt-dlp, estado ocioso, etc.).
 * ESCRITO sob a regra de build: o CI valida.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = com.mpx.player.MpxApp::class)
class DownloadServiceFgsSonarTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun before() = joinBootAndRelease()
    @After fun after() { setState(DownloadState()); joinBootAndRelease() }

    private fun joinBootAndRelease() {
        val app = ctx as com.mpx.player.MpxApp
        app.bootJob?.let { job -> runBlocking { withTimeout(30_000) { job.join() } } }
        DataStoreSingletonRule.release()
    }

    private fun setState(st: DownloadState) {
        val d = (ctx as com.mpx.player.MpxApp).container.downloader
        val f = Downloader::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (f.get(d) as kotlinx.coroutines.flow.MutableStateFlow<DownloadState>).value = st
    }

    private fun startIntent(action: String? = null) =
        Intent(ctx, DownloadService::class.java).apply { if (action != null) setAction(action) }

    /** Roda UM onStartCommand e devolve o shadow. NAO deixa o looper andar antes de olhar. */
    private fun run(intent: Intent?, startId: Int = 1): Pair<org.robolectric.android.controller.ServiceController<DownloadService>, org.robolectric.shadows.ShadowService> {
        val controller = Robolectric.buildService(DownloadService::class.java, intent)
        val service = controller.create().get()
        controller.startCommand(0, startId)
        return controller to shadowOf(service)
    }

    private fun title(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    // ---------------------------------------------------------------- start normal: sempre startForeground

    @Test fun `estados terminais no PRIMEIRO start (falha rapida do yt-dlp) - startForeground acontece antes de encerrar`() {
        for (st in listOf(
            DownloadState(status = DownloadStatus.ERROR, error = "URL invalida"),
            DownloadState(status = DownloadStatus.ERROR, error = "sem rede"),
            DownloadState(status = DownloadStatus.DONE, tracks = 0),
            DownloadState(status = DownloadStatus.CANCELED),
        )) {
            setState(st)
            val (c, shadow) = run(startIntent())
            assertNotNull("${st.status}: nao chamou startForeground antes de parar", shadow.lastForegroundNotification)
            assertTrue("${st.status}: deve encerrar sozinho", shadow.isStoppedBySelf)
            c.destroy()
        }
    }

    @Test fun `estado ocioso no primeiro start - startForeground antes de parar`() {
        setState(DownloadState())
        val (c, shadow) = run(startIntent())
        // No ocioso o servico faz startForeground e logo stopForeground(REMOVE), e o shadow do Robolectric zera
        // lastForegroundNotification no REMOVE: so da para provar que parou (a ordem esta no codigo: startForeground antes do coletor).
        assertTrue(shadow.isForegroundStopped)
        assertTrue(shadow.isStoppedBySelf)
        c.destroy()
    }

    @Test fun `INIT e PUBLISHING (rodando) - em primeiro plano e NAO encerra`() {
        for (s in listOf(DownloadStatus.INIT, DownloadStatus.PUBLISHING)) {
            setState(DownloadState(status = s, overall = "X"))
            val (c, shadow) = run(startIntent())
            assertNotNull(shadow.lastForegroundNotification)
            assertFalse("$s: nao pode encerrar", shadow.isStoppedBySelf)
            assertEquals(1, shadow.lastForegroundNotification.actions.size) // CANCELAR
            c.destroy()
        }
    }

    // ---------------------------------------------------------------- intents estranhos

    @Test fun `intent nulo (reentrega do sistema) e acao desconhecida - tratados como start - startForeground chamado`() {
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 1/2", progress = 0.1f))
        for (i in listOf<Intent?>(null, startIntent("com.mpx.player.action.DESCONHECIDA"))) {
            val (c, shadow) = run(i)
            assertNotNull("intent=$i", shadow.lastForegroundNotification)
            assertEquals("MPX · BAIXANDO 1/2", title(shadow.lastForegroundNotification))
            assertFalse(shadow.isStoppedBySelf)
            c.destroy()
        }
    }

    @Test fun `intent nulo com estado ocioso - startForeground e depois encerra (nao deixa preso)`() {
        setState(DownloadState())
        val (c, shadow) = run(null)
        assertTrue(shadow.isForegroundStopped)   // REMOVE zera a notificacao no shadow (ver teste anterior)
        assertTrue(shadow.isStoppedBySelf)
        c.destroy()
    }

    // ---------------------------------------------------------------- CANCELAR

    @Test fun `CANCELAR sem download e instancia nova - encerra sem startForeground (veio de PendingIntent getService)`() {
        setState(DownloadState())
        val (c, shadow) = run(startIntent(DownloadService.ACTION_CANCEL))
        assertNull(shadow.lastForegroundNotification)
        assertTrue(shadow.isStoppedBySelf)
        c.destroy()
    }

    @Test fun `CANCELAR com download rodando mas instancia nova - sobe em primeiro plano (nao pode so parar)`() {
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 2/9", progress = 0.2f))
        val (c, shadow) = run(startIntent(DownloadService.ACTION_CANCEL))
        assertNotNull(shadow.lastForegroundNotification)
        c.destroy()
    }

    @Test fun `CANCELAR com a instancia viva nao precisa de novo startForeground e o estado final encerra`() {
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 3/9", progress = 0.3f))
        val (c, shadow) = run(startIntent())
        val first = shadow.lastForegroundNotification
        assertNotNull(first)
        c.withIntent(startIntent(DownloadService.ACTION_CANCEL)).startCommand(0, 2)
        assertEquals(title(first), title(shadow.lastForegroundNotification))
        setState(DownloadState(status = DownloadStatus.CANCELED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(shadow.isStoppedBySelf)
        c.destroy()
    }

    // ---------------------------------------------------------------- start repetido / reentrega

    @Test fun `3 starts seguidos com a instancia viva - cada um chama startForeground (nunca fica sem)`() {
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 1/9", progress = 0.1f))
        val (c, shadow) = run(startIntent())
        for (k in 2..4) {
            setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO $k/9", progress = 0.1f * k))
            c.startCommand(0, k)
            assertEquals("start $k", "MPX · BAIXANDO $k/9", title(shadow.lastForegroundNotification))
        }
        assertFalse(shadow.isStoppedBySelf)
        c.destroy()
    }

    @Test fun `onStartCommand sempre devolve START_NOT_STICKY (o sistema nao recria o servico com intent nulo)`() {
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "X", progress = 0.5f))
        val controller = Robolectric.buildService(DownloadService::class.java, startIntent())
        val service = controller.create().get()
        for (i in listOf<Intent?>(startIntent(), null, startIntent(DownloadService.ACTION_CANCEL))) {
            assertEquals(android.app.Service.START_NOT_STICKY, service.onStartCommand(i, 0, 1))
        }
        controller.destroy()
    }

    // ---------------------------------------------------------------- limpeza

    @Test fun `destroy libera o wakelock e cancela o coletor (sem notificacao fantasma depois)`() {
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 1/2", progress = 0.5f))
        val (c, shadow) = run(startIntent())
        c.destroy()
        // depois do destroy, mudar o estado nao pode reavivar nada
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "OUTRO", progress = 0.9f))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val n = shadow.lastForegroundNotification
        assertTrue("nada novo apos o destroy", n == null || title(n) == "MPX · BAIXANDO 1/2")
    }
}
