package com.mpx.player.data

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** O serviço sobe em primeiro plano com notificação "MPX · ..." e botão CANCELAR. */
@RunWith(AndroidJUnit4::class)
class DownloadServiceRobolectricTest {

    @Test fun sobeEmPrimeiroPlanoComNotificacaoECancelar() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val controller = Robolectric.buildService(DownloadService::class.java, Intent(ctx, DownloadService::class.java))
        val service = controller.create().startCommand(0, 1).get()
        val shadow = shadowOf(service)
        val n: Notification = shadow.lastForegroundNotification
        assertNotNull(n)
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertTrue(title, title.startsWith("MPX · "))
        assertEquals(1, n.actions.size)
        assertEquals("CANCELAR", n.actions[0].title.toString())
        val nm = ctx.getSystemService(NotificationManager::class.java)
        assertNotNull(nm.getNotificationChannel(DownloadService.CHANNEL_ID))
        controller.destroy()
    }
}
