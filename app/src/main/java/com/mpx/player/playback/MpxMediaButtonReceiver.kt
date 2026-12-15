package com.mpx.player.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Parcelable
import android.view.KeyEvent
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
        // 1) Decisão da camada A (inalterada).
        val start = shouldStartForQueue()
        // 2) Só se o serviço VAI subir: HEADSETHOOK (79) -> PLAY_PAUSE (85) no PRÓPRIO intent.
        if (start) normalizeHeadsetHookInPlace(intent)
        return start
    }

    private fun shouldStartForQueue(): Boolean {
        // Contexto do processo (MpxApp.onCreate já rodou quando o receiver roda). Sem ele, mantém o
        // padrão do Media3: a camada B no serviço cobre.
        val ctx = MpxApp.appContext ?: return true
        return hasResumableQueueFile(File(ctx.filesDir, QUEUE_FILE))
    }

    /**
     * EFEITO COLATERAL PROPOSITAL num método "should...": no Media3 1.5.1 o clique único de
     * HEADSETHOOK (79, botão do fone com fio) com o app fechado é descartado em silêncio
     * (MediaSessionImpl.applyMediaButtonKeyEvent não tem case 79; só o duplo toque vira NEXT), e o
     * PLAY_PAUSE (85) faz o mesmo caminho (inclusive o duplo toque = NEXT) mas toca. Por isso a
     * tecla é regravada como 85 ANTES de chegar ao serviço.
     *
     * Feito aqui porque é o ÚNICO ponto sobrescrevível: MediaButtonReceiver.onReceive é FINAL no
     * Media3 1.5.1 e usa a MESMA referência do intent em setComponent -> shouldStartForegroundService
     * -> ContextCompat.startForegroundService. Isso DEPENDE DA VERSÃO da biblioteca: ao subir o
     * Media3, reavaliar (o teste-guarda em HeadsetHookReceiverTest falha se o intent entregue ao
     * serviço deixar de ser o mesmo objeto ou de carregar o 85). O intent já está desserializado
     * neste processo: mutá-lo não afeta ninguém fora. Nunca lança; em falha fica o intent original.
     */
    private fun normalizeHeadsetHookInPlace(intent: Intent) {
        runCatching {
            if (intent.action != Intent.ACTION_MEDIA_BUTTON) return@runCatching
            @Suppress("DEPRECATION") // getParcelableExtra(String, Class) só existe no API 33+; minSdk 29.
            val ev = intent.getParcelableExtra<Parcelable>(Intent.EXTRA_KEY_EVENT) as? KeyEvent ?: return@runCatching
            val normalized = normalizeMediaButtonKey(ev)
            if (normalized !== ev) intent.putExtra(Intent.EXTRA_KEY_EVENT, normalized)
        }
    }

    companion object {
        const val QUEUE_FILE = "queue_state.json"
    }
}

/**
 * PURA: HEADSETHOOK (79) vira PLAY_PAUSE (85) preservando action, repeatCount, downTime, eventTime,
 * metaState, deviceId, scanCode, flags e source. Qualquer outro keyCode devolve o MESMO objeto.
 */
fun normalizeMediaButtonKey(ev: KeyEvent): KeyEvent =
    if (ev.keyCode != KeyEvent.KEYCODE_HEADSETHOOK) ev
    else KeyEvent(
        ev.downTime, ev.eventTime, ev.action, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, ev.repeatCount,
        ev.metaState, ev.deviceId, ev.scanCode, ev.flags, ev.source,
    )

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
