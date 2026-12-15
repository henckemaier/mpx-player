package com.mpx.player.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import com.mpx.player.MpxApp
import java.io.File

/**
 * 1.8 - PLAY de fone/Bluetooth/carro com o app FECHADO.
 *
 * O MediaButtonReceiver do Media3 SEMPRE sobe o PlaybackService com startForegroundService(); sem
 * fila para retomar não há reprodução, a notificação de mídia nunca é postada e o serviço não chama
 * startForeground() -> ANR/crash "startForegroundService() did not then call startForeground()".
 *
 * Camada A (esta classe): gancho oficial do Media3 1.5.1, shouldStartForegroundService(Intent).
 * Sem fila salva (arquivo ausente/vazio/inválido, checagem leve), o serviço nem sobe e a tecla é
 * ignorada. Com fila salva, comportamento do Media3 inalterado (retoma).
 * Camada B ([foregroundThenStop], no PlaybackService): o arquivo existe mas nada é restaurável.
 */
@UnstableApi
open class MpxMediaButtonReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(intent: Intent): Boolean {
        // Contexto do processo (MpxApp.onCreate já rodou quando o receiver roda). Sem ele, mantém o
        // padrão do Media3: a camada B no serviço cobre.
        val ctx = MpxApp.appContext ?: return true
        return hasResumableQueueFile(File(ctx.filesDir, QUEUE_FILE))
    }

    companion object {
        const val QUEUE_FILE = "queue_state.json"
    }
}

/**
 * Checagem LEVE (o onReceive roda na main thread): arquivo existe, tem tamanho plausível e começa
 * com '{' (o QueueStore grava JSON). A validação completa e o MediaStore ficam com o serviço. PURO
 * sobre o arquivo.
 */
fun hasResumableQueueFile(f: File): Boolean = runCatching {
    if (!f.isFile || f.length() < 2) return@runCatching false
    f.inputStream().use { input ->
        var c = input.read()
        while (c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code || c == 0xEF || c == 0xBB || c == 0xBF) c = input.read()
        c == '{'.code
    }
}.getOrDefault(false)

/**
 * Camada B: o serviço foi iniciado com startForegroundService() mas não há o que tocar. Cumpre o
 * contrato (startForeground com notificação mínima, tipo mediaPlayback) e para em seguida. Sem
 * POST_NOTIFICATIONS a notificação só não aparece; o startForeground continua válido. Nunca lança.
 * Devolve true se o startForeground foi chamado sem exceção.
 */
fun Service.foregroundThenStop(channelId: String = FALLBACK_CHANNEL, notificationId: Int = FALLBACK_NOTIFICATION_ID): Boolean {
    val started = runCatching {
        startForeground(notificationId, fallbackNotification(channelId), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }.isSuccess
    runCatching { stopForeground(Service.STOP_FOREGROUND_REMOVE) }
    runCatching { stopSelf() }
    return started
}

/**
 * Notificação mínima da camada B. Small icon = o MESMO monocromático da notificação de reprodução
 * (o DefaultMediaNotificationProvider do Media3 usa media3_notification_small_icon), não o
 * foreground colorido do launcher.
 */
fun Service.fallbackNotification(channelId: String = FALLBACK_CHANNEL, text: String = "NENHUMA FILA PARA RETOMAR"): Notification {
    val nm = getSystemService(NotificationManager::class.java)
    if (nm.getNotificationChannel(channelId) == null) {
        nm.createNotificationChannel(NotificationChannel(channelId, "MPX · PLAYER", NotificationManager.IMPORTANCE_LOW))
    }
    return NotificationCompat.Builder(this, channelId)
        .setSmallIcon(FALLBACK_SMALL_ICON)
        .setContentTitle("MPX")
        .setContentText(text)
        .setSilent(true)
        .build()
}

val FALLBACK_SMALL_ICON: Int = androidx.media3.session.R.drawable.media3_notification_small_icon

const val FALLBACK_CHANNEL = "mpx_player_fallback"
const val FALLBACK_NOTIFICATION_ID = 4108
