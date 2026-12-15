package com.mpx.player.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mpx.player.MainActivity
import com.mpx.player.MpxApp
import com.mpx.player.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Serviço em primeiro plano (`dataSync`) que mantém o processo vivo e mostra a notificação de
 * progresso enquanto o [Downloader] (que roda no escopo do app) baixa. A UI continua lendo o mesmo
 * `Downloader.state`.
 *
 * ANDROID 14+: `dataSync` tem orçamento de ~6 h por dia por app. Ao estourar:
 *  - API 35+: o sistema chama [onTimeout] e nós cancelamos o download e encerramos o serviço;
 *  - API 34 (Android 14): [onTimeout] NÃO existe/NÃO é chamado — o sistema simplesmente para o app
 *    (o download morre sem aviso; o histórico só é gravado após publicar, então re-baixar é seguro).
 * Se o usuário negar POST_NOTIFICATIONS (API 33+) o download ainda roda, só sem notificação visível.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val downloader = (application as MpxApp).container.downloader
        val cancel = intent?.action == ACTION_CANCEL
        if (cancel) downloader.cancel()
        // CANCELAR chega por PendingIntent.getService (startService comum, sem obrigação de
        // startForeground). Sem download em andamento (notificação antiga, intent atrasado após
        // stopSelf, processo reiniciado) não há o que mostrar: só encerra, sem subir em 1º plano.
        if (!started && cancel && !downloader.state.value.running) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // Todo intent de start() (sem CANCEL) DEVE chamar startForeground, mesmo com a instância
        // antiga ainda viva após um stopSelf (senão: ForegroundServiceDidNotStartInTimeException).
        if (!cancel || !started) {
            // Canal e notificação DENTRO do runCatching: uma falha aqui não pode impedir o
            // startForeground (Sonar).
            val ok = runCatching { ensureChannel(); startForegroundCompat(build(downloader.state.value)) }.isSuccess
            if (!ok) { // ex.: ForegroundServiceStartNotAllowedException iniciando do 2º plano
                // Tenta ainda cumprir o contrato com uma notificação mínima antes de parar.
                runCatching { startForegroundCompat(minimalNotification()) }
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf(startId)
                return START_NOT_STICKY
            }
            acquireWakeLock()
        }
        if (!started) { // coletor ÚNICO por instância
            started = true
            scope.launch {
                downloader.state.collect { s ->
                    if (s.running) {
                        notify(build(s))
                    } else if (s.status == DownloadStatus.IDLE) {
                        // Nada rodando nem a rodar (estado ocioso): não deixa o serviço preso.
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        // Terminou (DONE/ERROR/CANCELED): notificação final removível e encerra.
                        stopForeground(STOP_FOREGROUND_DETACH)
                        notify(build(s, ongoing = false))
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    /** API 35: o sistema esgotou o orçamento do tipo dataSync. */
    @RequiresApi(35)
    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as MpxApp).container.downloader.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        scope.cancel()
        super.onDestroy()
    }

    /** Notificação mínima (sem estado do download), para o caminho de falha. */
    private fun minimalNotification(): Notification {
        runCatching { ensureChannel() }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("MPX")
            .setSilent(true)
            .build()
    }

    private fun startForegroundCompat(n: Notification) {
        // minSdk 29: a sobrecarga com o tipo de FGS sempre existe.
        startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock?.isHeld == true) return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mpx:download").apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_MAX_MS) // teto de segurança
            }
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "MPX · DOWNLOADS", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
        }
    }

    private fun notify(n: Notification) {
        // Sem POST_NOTIFICATIONS (API 33+) o sistema simplesmente não exibe; nunca lança.
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n) }
    }

    private fun build(s: DownloadState, ongoing: Boolean = true): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(DownloadNotice.title(s))
            .setContentText(DownloadNotice.text(s))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (ongoing) {
            val pct = DownloadNotice.percent(s)
            b.setProgress(100, pct ?: 0, pct == null)
            val cancel = PendingIntent.getService(
                this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, "CANCELAR", cancel)
        } else {
            b.setAutoCancel(true)
        }
        return b.build()
    }

    companion object {
        const val CHANNEL_ID = "mpx_download"
        const val NOTIFICATION_ID = 4107
        const val ACTION_CANCEL = "com.mpx.player.action.CANCEL_DOWNLOAD"
        private const val WAKE_LOCK_MAX_MS = 3L * 60 * 60 * 1000

        /** Sobe o serviço em primeiro plano. Falha ao subir não impede o download (só perde o FGS). */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
        }
    }
}
