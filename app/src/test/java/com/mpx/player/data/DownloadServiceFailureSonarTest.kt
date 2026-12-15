package com.mpx.player.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationManager
import org.robolectric.shadows.ShadowService

/** Sonar, #24: falhas INJETADAS (shadows proprios) no startForeground e no createNotificationChannel do DownloadService. */
@Implements(Service::class)
class FailingFgsShadow : ShadowService() {
    @Implementation
    protected override fun startForeground(id: Int, notification: Notification, type: Int) {
        calls++
        if (failures > 0) { failures--; throw IllegalStateException("startForeground simulado: falha") }
        super.startForeground(id, notification, type)
    }

    companion object {
        @JvmField var calls = 0
        @JvmField var failures = 0
    }
}

@Implements(NotificationManager::class)
class ThrowingChannelShadow : ShadowNotificationManager() {
    @Implementation
    protected override fun createNotificationChannel(channel: NotificationChannel) {
        if (failChannel) throw SecurityException("canal simulado: falha")
        super.createNotificationChannel(channel)
    }

    companion object {
        @JvmField var failChannel = false
    }
}

@RunWith(AndroidJUnit4::class)
@Config(application = com.mpx.player.MpxApp::class, shadows = [FailingFgsShadow::class, ThrowingChannelShadow::class])
class DownloadServiceFailureSonarTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun before() { FailingFgsShadow.calls = 0; FailingFgsShadow.failures = 0; ThrowingChannelShadow.failChannel = false; joinBootAndRelease() }
    @After fun after() { FailingFgsShadow.failures = 0; ThrowingChannelShadow.failChannel = false; setState(DownloadState()); joinBootAndRelease() }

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

    private fun start() = Robolectric.buildService(DownloadService::class.java, Intent(ctx, DownloadService::class.java))
        .also { it.create().startCommand(0, 1) }

    @Test fun `1a chamada de startForeground falha, a 2a (notificacao minima) passa - 2 chamadas, para e nao quebra`() {
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 1/2", progress = 0.1f))
        FailingFgsShadow.failures = 1
        val c = start()
        assertEquals("tenta de novo com a notificacao minima", 2, FailingFgsShadow.calls)
        assertTrue("sem como seguir: encerra", shadowOf(c.get()).isStoppedBySelf)
        c.destroy()
    }

    @Test fun `as duas chamadas falham - nao lanca, 2 tentativas e encerra`() {
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 1/2", progress = 0.1f))
        FailingFgsShadow.failures = 5
        val c = start()
        assertEquals(2, FailingFgsShadow.calls)
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        c.destroy()
    }

    @Test fun `createNotificationChannel lancando - ainda chega ao startForeground (via notificacao minima) antes de parar`() {
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 1/2", progress = 0.1f))
        ThrowingChannelShadow.failChannel = true
        val c = start()
        assertTrue("o contrato do startForegroundService foi cumprido", FailingFgsShadow.calls >= 1)
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        c.destroy()
    }

    @Test fun `sem falhas - 1 chamada e segue em primeiro plano (regressao)`() {
        setState(DownloadState(status = DownloadStatus.DOWNLOADING, overall = "BAIXANDO 1/2", progress = 0.1f))
        val c = start()
        assertEquals(1, FailingFgsShadow.calls)
        assertTrue(!shadowOf(c.get()).isStoppedBySelf)
        c.destroy()
    }
}
