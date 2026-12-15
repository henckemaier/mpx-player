package com.mpx.player.playback

import android.app.Notification
import android.app.Service
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mpx.player.MpxApp
import com.mpx.player.data.DataStoreSingletonRule
import com.mpx.player.data.QueueCodec
import com.mpx.player.data.SavedEntry
import com.mpx.player.data.SavedQueue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowService
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.TimeUnit

/** Registra TODAS as chamadas de startForeground/stopForeground do servico (id + ordem). */
@Implements(Service::class)
class RecordingFgsShadow : ShadowService() {
    @Implementation
    protected override fun startForeground(id: Int, notification: Notification, type: Int) {
        events += "start:$id"
        super.startForeground(id, notification, type)
    }

    @Implementation
    protected override fun stopForeground(flags: Int) {
        events += "stop:$flags"
        super.stopForeground(flags)
    }

    companion object {
        @JvmField val events: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    }
}

/** MediaStore falso: acha a faixa 555 e o ARQUIVO nao abre (FileNotFound): a retomada falha logo (IDLE). */
class MissingFileMediaProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
        val cols = projection ?: arrayOf(MediaStore.Audio.Media._ID)
        return MatrixCursor(cols).also { c ->
            c.addRow(cols.map { col ->
                when (col) {
                    MediaStore.Audio.Media._ID -> 555L
                    MediaStore.Audio.Media.TITLE -> "FALTANDO"
                    MediaStore.Audio.Media.ARTIST -> "A"
                    MediaStore.Audio.Media.ALBUM -> "B"
                    MediaStore.Audio.Media.ALBUM_ID -> 1L
                    else -> null
                }
            }.toTypedArray())
        }
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? = throw FileNotFoundException("arquivo apagado (simulado)")
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
}

/**
 * Sonar, #24 (furo do Media3 1.5.1): fila salva VALIDA e restauravel, mas a reproducao FALHA logo
 * (FileNotFound -> IDLE antes de o Media3 conseguir promover a notificacao). O servico subiu por tecla
 * de midia (startForegroundService) e PRECISA chamar startForeground. SEM o vigia este teste deve FALHAR
 * (e a prova do furo); COM o vigia (3 s) passa.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = MpxApp::class, shadows = [RecordingFgsShadow::class])
class PlayResumeWatchdogSonarTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val queueFile get() = File(ctx.filesDir, MpxMediaButtonReceiver.QUEUE_FILE)

    @Before fun setUp() {
        join(); DataStoreSingletonRule.release(); queueFile.delete(); RecordingFgsShadow.events.clear()
        Robolectric.buildContentProvider(MissingFileMediaProvider::class.java).create("media")
    }

    @After fun tearDown() { controllers.forEach { runCatching { it.destroy() } }; controllers.clear(); queueFile.delete(); join(); DataStoreSingletonRule.release() }

    private fun join() {
        (ctx as MpxApp).bootJob?.let { job -> runBlocking { withTimeout(30_000) { job.join() } } }
    }

    private val controllers = mutableListOf<org.robolectric.android.controller.ServiceController<PlaybackService>>()
    private fun track(c: org.robolectric.android.controller.ServiceController<PlaybackService>) = c.also { controllers += it }

    private fun mediaButton(code: Int) = Intent(Intent.ACTION_MEDIA_BUTTON)
        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code))

    private fun writeValidQueue() = queueFile.writeText(
        QueueCodec.toJson(SavedQueue(listOf(SavedEntry(555L, 0.0, 0)), 0, 0L, false, 0, "", 1L)),
    )

    /** a) fila valida + arquivo apagado + tecla PLAY: o contrato do startForegroundService deve ser cumprido em ate 5 s virtuais. */
    @Test fun `retomada com arquivo apagado - startForeground e chamado antes de parar (sem o vigia falharia - prova o furo)`() {
        writeValidQueue()
        val controller = track(Robolectric.buildService(PlaybackService::class.java, mediaButton(KeyEvent.KEYCODE_MEDIA_PLAY)))
        val service = controller.create().startCommand(0, 1).get()
        val shadow = shadowOf(service)
        val looper = shadowOf(Looper.getMainLooper())
        // deixa a restauracao/retomada e o erro do player (thread de reproducao REAL) acontecerem
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline) { looper.idle(); Thread.sleep(25) }
        looper.idleFor(5, TimeUnit.SECONDS)      // tempo virtual: dispara o vigia de 3 s, se existir
        looper.idle()
        val ev = RecordingFgsShadow.events.toList()
        assertTrue("nenhum startForeground (eventos=$ev): ANR 'did not then call startForeground' em aparelho", ev.any { it.startsWith("start:") })
        // se parou, o startForeground veio ANTES do stop
        if (shadow.isStoppedBySelf) {
            val iStart = ev.indexOfFirst { it.startsWith("start:") }; val iStop = ev.indexOfFirst { it.startsWith("stop:") }
            assertTrue("startForeground depois do stop (eventos=$ev)", iStop < 0 || iStart in 0 until iStop)
        }
    }

    /** a2) o vigia termina o trabalho: sem 1o plano do Media3, e o servico encerra (nada fica preso). */
    @Test fun `retomada com arquivo apagado - o vigia termina em IDLE (Media3 assumiu ou o vigia cumpriu)`() {
        writeValidQueue()
        val controller = track(Robolectric.buildService(PlaybackService::class.java, mediaButton(KeyEvent.KEYCODE_MEDIA_PLAY)))
        val service = controller.create().startCommand(0, 1).get()
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline) { looper.idle(); Thread.sleep(25) }
        looper.idleFor(8, TimeUnit.SECONDS)
        looper.idle()
        assertTrue("o vigia terminou (estado=${service.watchdog.state})", service.watchdog.state == MediaButtonWatchdog.State.IDLE)
    }

    /**
     * a-B) o caso que NAO depende de corrida: foco de audio NEGADO. O player fica com playWhenReady=false (e o arquivo falha),
     * entao o shouldRunInForeground do Media3 e SEMPRE false e ele nunca chama startForeground. So o vigia cumpre o contrato.
     * SEM o vigia este teste FALHA (prova o furo, deterministica); COM o vigia passa.
     */
    @Test fun `foco de audio negado - startForeground e chamado antes de parar (sem o vigia FALHA)`() {
        writeValidQueue()
        val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        shadowOf(audio).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        val controller = track(Robolectric.buildService(PlaybackService::class.java, mediaButton(KeyEvent.KEYCODE_MEDIA_PLAY)))
        val service = controller.create().startCommand(0, 1).get()
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline) { looper.idle(); Thread.sleep(25) }
        looper.idleFor(5, TimeUnit.SECONDS); looper.idle()
        val ev = RecordingFgsShadow.events.toList()
        assertTrue("nenhum startForeground (eventos=$ev, vigia=${service.watchdog.state}): ANR em aparelho", ev.any { it.startsWith("start:") })
    }

    /** f) start que NAO e tecla de midia (UI/MediaController) nao arma o vigia nem posta a notificacao minima. */
    @Test fun `start sem ACTION_MEDIA_BUTTON nao arma o vigia e nao posta a notificacao minima`() {
        writeValidQueue()
        val controller = track(Robolectric.buildService(PlaybackService::class.java, Intent(ctx, PlaybackService::class.java)))
        val service = controller.create().startCommand(0, 1).get()
        assertTrue(service.watchdog.state == MediaButtonWatchdog.State.IDLE)
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(6, TimeUnit.SECONDS); looper.idle()
        assertTrue("sem vigia, sem notificacao minima (eventos=${RecordingFgsShadow.events})",
            RecordingFgsShadow.events.none { it == "start:$FALLBACK_NOTIFICATION_ID" })
    }

    /** e) onDestroy cancela o vigia: depois de destruir, avancar o tempo nao chama startForeground. */
    @Test fun `onDestroy cancela o vigia - nenhum startForeground depois de destruir`() {
        writeValidQueue()
        val controller = track(Robolectric.buildService(PlaybackService::class.java, mediaButton(KeyEvent.KEYCODE_MEDIA_PLAY)))
        val service = controller.create().startCommand(0, 1).get()
        assertTrue("armou (sem fila a camada B desarma na hora, por isso a fila valida) estado=${service.watchdog.state}", service.watchdog.state == MediaButtonWatchdog.State.ARMED)
        controller.destroy(); controllers.remove(controller)
        assertTrue("onDestroy desarmou", service.watchdog.state == MediaButtonWatchdog.State.IDLE)
        val before = RecordingFgsShadow.events.size
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(8, TimeUnit.SECONDS); looper.idle()
        assertTrue("startForeground depois do destroy: ${RecordingFgsShadow.events.drop(before)}",
            RecordingFgsShadow.events.drop(before).none { it.startsWith("start:") })
    }

    /** d) 2 teclas seguidas na mesma instancia: continua 1 vigia armado (idempotente). */
    @Test fun `2 teclas seguidas - o vigia continua armado uma vez so`() {
        writeValidQueue()
        val controller = track(Robolectric.buildService(PlaybackService::class.java, mediaButton(KeyEvent.KEYCODE_MEDIA_PLAY)))
        val service = controller.create().startCommand(0, 1).get()
        assertTrue(service.watchdog.state == MediaButtonWatchdog.State.ARMED)
        controller.withIntent(mediaButton(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)).startCommand(0, 2)
        assertTrue(service.watchdog.state == MediaButtonWatchdog.State.ARMED)
    }
}
