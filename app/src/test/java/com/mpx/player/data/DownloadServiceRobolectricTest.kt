package com.mpx.player.data

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** O serviço sobe em primeiro plano com notificação "MPX · ..." e botão CANCELAR. */
@RunWith(AndroidJUnit4::class)
// Único teste que precisa do MpxApp (usa (ctx as MpxApp).container); o padrão global é Application.
@Config(application = com.mpx.player.MpxApp::class)
class DownloadServiceRobolectricTest {

    /**
     * Este teste sobe o MpxApp, cujo onCreate lança uma coroutine de IO (purgeLegacyDesktop +
     * dropUngrantedLrcTree) que abre o DataStore config_sys. Antes e depois: espera ela terminar
     * (bootJob) e SÓ ENTÃO libera o singleton do DataStore (DataStoreSingletonRule.release), para
     * nada ficar ativo no arquivo para a próxima classe do sandbox.
     */
    @Before fun waitBootThenReleaseDataStore() = joinBootAndRelease()

    @After fun waitBootThenReleaseDataStoreAfter() = joinBootAndRelease()

    private fun joinBootAndRelease() {
        val app = ApplicationProvider.getApplicationContext<Context>() as com.mpx.player.MpxApp
        // Falha rápido e com mensagem (withTimeout) em vez de cair no timeout do job do CI.
        app.bootJob?.let { job -> runBlocking { withTimeout(30_000) { job.join() } } }
        DataStoreSingletonRule.release()
    }

    /** Downloader._state é privado: força o estado por reflexão (o Downloader real, do AppContainer). */
    private fun setDownloadState(ctx: Context, st: DownloadState) {
        val d = (ctx as com.mpx.player.MpxApp).container.downloader
        val f = Downloader::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (f.get(d) as kotlinx.coroutines.flow.MutableStateFlow<DownloadState>).value = st
    }

    @Test fun sobeEmPrimeiroPlanoComNotificacaoECancelar() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        setDownloadState(ctx, DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 3/12", progress = 0.4f))
        val controller = Robolectric.buildService(DownloadService::class.java, Intent(ctx, DownloadService::class.java))
        val service = controller.create().startCommand(0, 1).get()
        val shadow = shadowOf(service)
        val n: Notification = shadow.lastForegroundNotification
        assertNotNull(n)
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertEquals("MPX · BAIXANDO 3/12", title)
        assertFalse("rodando: nao pode encerrar", shadow.isStoppedBySelf)
        assertEquals(1, n.actions.size)
        assertEquals("CANCELAR", n.actions[0].title.toString())
        val nm = ctx.getSystemService(NotificationManager::class.java)
        assertNotNull(nm.getNotificationChannel(DownloadService.CHANNEL_ID))
        // terminou -> encerra sozinho
        setDownloadState(ctx, DownloadState(status = DownloadStatus.DONE, tracks = 2))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("DONE deve encerrar o servico", shadow.isStoppedBySelf)
        controller.destroy()
        setDownloadState(ctx, DownloadState())
    }

    @Test fun cancelSemDownload_soEncerra_semSubirEmPrimeiroPlano() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(ctx, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL)
        val controller = Robolectric.buildService(DownloadService::class.java, intent)
        val service = controller.create().startCommand(0, 1).get()
        val shadow = shadowOf(service)
        assertNull("nao deve ter chamado startForeground", shadow.lastForegroundNotification)
        assertTrue("deve ter encerrado (stopSelf)", shadow.isStoppedBySelf)
        controller.destroy()
    }

    @Test fun estadoOciosoSemCancel_naoFicaPresoEmPrimeiroPlano() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val controller = Robolectric.buildService(DownloadService::class.java, Intent(ctx, DownloadService::class.java))
        val service = controller.create().startCommand(0, 1).get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("IDLE nao pode manter o servico", shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }

    @Test fun novoStartComInstanciaViva_chamaStartForegroundDeNovo() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        setDownloadState(ctx, DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 1/12", progress = 0.1f))
        val controller = Robolectric.buildService(DownloadService::class.java, Intent(ctx, DownloadService::class.java))
        val service = controller.create().startCommand(0, 1).get()
        val shadow = shadowOf(service)
        fun fgTitle() = shadow.lastForegroundNotification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertEquals("MPX · BAIXANDO 1/12", fgTitle())
        // o coletor so atualiza via notify(); so um NOVO startForeground muda a notificacao de 1o plano
        setDownloadState(ctx, DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 5/12", progress = 0.5f))
        assertEquals("ainda o antigo", "MPX · BAIXANDO 1/12", fgTitle())
        controller.startCommand(0, 2) // novo start() sem CANCEL, mesma instancia
        assertEquals("MPX · BAIXANDO 5/12", fgTitle())
        assertFalse(shadow.isStoppedBySelf)
        // CANCEL com a instancia viva e rodando NAO re-chama startForeground
        setDownloadState(ctx, DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 9/12", progress = 0.9f))
        val cancel = Intent(ctx, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL)
        controller.withIntent(cancel).startCommand(0, 3)
        assertEquals("MPX · BAIXANDO 5/12", fgTitle())
        controller.destroy()
        setDownloadState(ctx, DownloadState())
    }

    /** startForegroundService + download que já FALHOU antes do onStartCommand (yt-dlp cai cedo). */
    @Test fun falhaInstantanea_chamaStartForegroundAntesDeParar() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        setDownloadState(ctx, DownloadState(status = DownloadStatus.ERROR, overall = "ERRO", error = "sem rede"))
        val controller = Robolectric.buildService(DownloadService::class.java, Intent(ctx, DownloadService::class.java))
        val service = controller.create().startCommand(0, 1).get()
        val shadow = shadowOf(service)
        assertNotNull("startForeground antes de parar", shadow.lastForegroundNotification)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("terminou -> encerra", shadow.isStoppedBySelf)
        controller.destroy()
        setDownloadState(ctx, DownloadState())
    }
}
