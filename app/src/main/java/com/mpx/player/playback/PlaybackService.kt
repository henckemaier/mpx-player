package com.mpx.player.playback

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.mpx.player.MainActivity
import com.mpx.player.MpxApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import com.mpx.player.data.SavedQueue
import kotlinx.coroutines.withContext

class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private var effects: AudioEffects? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var crossfade = false
    private var fadeInUntil = 0L

    /** 1.8: modelo único de shuffle (a lista do player é a ordem real de reprodução). */
    private var engine: QueueEngine? = null
    /** 1.8 M2 (A11): grava a fila; desligado enquanto restaura. */
    private var saver: QueueSaver? = null
    private var consecutiveSkips = 0
    /** true enquanto aplica o modo salvo (essas mudanças não são "do usuário" nem são regravadas). */
    private var restoringModes = false
    /** O usuário mudou shuffle/repeat antes de a leitura do DataStore terminar: o salvo não se aplica (B1). */
    private var userChangedModes = false

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val container = (application as MpxApp).container
        val settings = container.settings
        val sessionId = getSystemService(AudioManager::class.java).generateAudioSessionId()

        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.audioSessionId = sessionId
        val eng = QueueEngine(player).also { it.attach() }
        engine = eng
        val sv = QueueSaver(player, scope, System::currentTimeMillis, { container.queueStore.save(it) })
        sv.enabled = false
        sv.attach()
        saver = sv

        val fx = AudioEffects(sessionId)
        effects = fx
        scope.launch { settings.settings.map { it.eq }.distinctUntilChanged().collect { fx.apply(it) } }
        scope.launch { settings.settings.map { it.crossfade }.distinctUntilChanged().collect { crossfade = it } }

        // A4 + A11: o service só passa pelo onCreate com player novo. Restaura a FILA salva (com
        // shuffle/repeat/rótulo dela) se o player ainda está vazio; senão só os modos (DataStore).
        scope.launch {
            val saved = runCatching { settings.settings.first() }.getOrNull()
            val restored = if (player.mediaItemCount == 0 && !userChangedModes) loadRestorable() else null
            // Guarda B1: só aplica se o usuário ainda não mexeu nos modos. NÃO exige fila vazia: se o
            // 1o play() chegou antes da leitura, ainda queremos o shuffle salvo (decisão 1).
            restoringModes = true
            try {
                if (restored != null && player.mediaItemCount == 0 && !userChangedModes) {
                    applyRestored(player, eng, restored)
                } else {
                    // Diagnóstico (N-1): havia fila salva válida mas ela não foi aplicada.
                    if (restored != null) noteRestore("IGNORADA (fila=${player.mediaItemCount}, userChangedModes=$userChangedModes)", restored)
                    if (saved != null && !userChangedModes) {
                        player.repeatMode = saved.repeatMode
                        player.shuffleModeEnabled = saved.shuffle
                    }
                }
            } finally {
                restoringModes = false
                sv.enabled = true
            }
        }

        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // A10/S1: fade-in só em transição automática COM fade-out antes (não no REPEAT ONE).
                if (shouldFadeIn(crossfade, reason, player.repeatMode)) {
                    // S1: relógio monotônico; com o de parede, um ajuste de hora p/ trás deixava o
                    // volume perto de 0 por minutos (parecia que tinha parado).
                    fadeInUntil = SystemClock.elapsedRealtime() + FADE_IN_MS
                } else {
                    fadeInUntil = 0L
                    player.volume = 1f
                }
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                // A reordenação física (ligar/desligar) é do QueueEngine; aqui só persiste o modo.
                if (!restoringModes) {
                    userChangedModes = true
                    scope.launch { runCatching { settings.setShuffle(shuffleModeEnabled) } }
                }
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                if (!restoringModes) {
                    userChangedModes = true
                    scope.launch { runCatching { settings.setRepeatMode(repeatMode) } }
                }
            }

            // A2: faixa apagada/ilegível não trava mais a fila; pula até MAX_CONSECUTIVE_SKIPS seguidas.
            override fun onPlayerError(error: PlaybackException) {
                if (!nextSkipAllowed(consecutiveSkips, error.errorCode, player.hasNextMediaItem())) return
                setSkips(consecutiveSkips + 1)
                // N3: o aviso "PULANDO FAIXA" sai daqui (fonte única), não de um contador espelho.
                session?.broadcastCustomCommand(
                    SessionCommand(CMD_SKIPPED, Bundle.EMPTY),
                    Bundle().apply { putString(SKIP_MSG, playbackErrorMessage(error.errorCode)) },
                )
                // Fora do callback do erro (o player acabou de ir p/ IDLE); mesma thread (Main).
                scope.launch(Dispatchers.Main) {
                    if (!player.hasNextMediaItem()) return@launch
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && consecutiveSkips != 0) setSkips(0)
            }
        })
        scope.launch { fadeLoop(player) }

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                override fun onSetMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                    startIndex: Int,
                    startPositionMs: Long,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    engine?.newPlaylistPending = true
                    return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
                }

                // O MediaController remove a URI local ao enviar os itens; ela volta pelo requestMetadata.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(resolveLocalUris(mediaItems))

                // A11: PLAY do Bluetooth/carro/card de mídia (ou RETOMAR ÚLTIMA FILA) com o player
                // vazio retoma a última fila salva, sem tocar no estado dos modos de quem já mexeu.
                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
                    // Sem nada restaurável (sem arquivo, JSON inválido/v=99, faixas apagadas, sem permissão
                    // de mídia): o future falha. Se o serviço subiu por tecla de mídia
                    // (startForegroundService), cumpre o contrato do Android antes (camada B): sem isso
                    // era ANR/crash "startForegroundService() did not then call startForeground()".
                    // (ii) a marca de "subiu por tecla" vale só para ESTA retomada: um RETOMAR da UI
                    // depois, na mesma instância, não dispara a camada B.
                    val byKey = startedByMediaButton
                    startedByMediaButton = false
                    resumptionInFlight = true
                    val loaded = try { runCatching { loadRestorable() } } finally { resumptionInFlight = false }
                    val r = loaded
                        .onFailure { e -> noteResumption("ERRO ${e.javaClass.simpleName}: ${e.message}") }
                        .getOrNull()
                    if (r == null) {
                        noteResumption("SEM FILA RESTAURAVEL (porTecla=$byKey)")
                        if (byKey) {
                            watchdog.disarm() // a camada B cumpre o contrato aqui; o vigia não repete
                            if (!foregroundThenStop()) noteResumption("startForeground minimo FALHOU (camada B)")
                        }
                        throw UnsupportedOperationException("sem fila salva")
                    }
                    restoringModes = true
                    try {
                        player.repeatMode = r.repeat
                        eng.setShuffleQuietly(r.shuffle)
                        player.playlistMetadata = labelMetadata(r.label)
                        saver?.keepMissingFrom(r)
                    } finally {
                        restoringModes = false
                    }
                    MediaSession.MediaItemsWithStartPosition(r.items, r.index, r.positionMs)
                }
            })
            .build()
    }

    /** Fila salva pronta p/ o player (ids que sumiram do MediaStore descartados), ou null. */
    private suspend fun loadRestorable(): RestoredQueue? {
        val container = (application as MpxApp).container
        val saved = container.queueStore.load() ?: return null
        val tracks = container.mediaLookup.tracksFor(saved.items.map { it.id }.toSet())
        val r = restoreQueue(saved, tracks)
        // Diagnóstico (N-1, local no CrashLog, exportável em CFG): só em anomalia (fila podada/vazia).
        if (r == null) noteRestore("NADA RESTAURADO (achadas ${tracks.size}/${saved.items.size})", null, saved)
        else if (r.pruned) noteRestore("PODADA", r)
        return r
    }

    /** N-1: registro local do que o arquivo tinha e do que foi restaurado (sem nomes de faixa). */
    private suspend fun noteRestore(what: String, r: RestoredQueue?, savedIfNull: SavedQueue? = null) {
        val s = r?.source ?: savedIfNull ?: return
        val msg = "restore $what: salvas=${s.items.size} idx=${s.index} pos=${s.positionMs} shuffle=${s.shuffle} " +
            "repeat=${s.repeat} salvoEm=${s.savedAt} -> restauradas=${r?.items?.size ?: 0} idx=${r?.index} pos=${r?.positionMs}"
        val log = (application as MpxApp).container.crashLog
        // Nota informativa: sai no EXPORTAR do log, mas não soma no contador de falhas.
        withContext(Dispatchers.IO) { log.note("QUEUE-RESTORE", msg) }
    }

    /** Põe a fila restaurada no player SEM tocar e sem reordenar (já vem na ordem real). */
    private fun applyRestored(player: ExoPlayer, eng: QueueEngine, r: RestoredQueue) {
        player.repeatMode = r.repeat
        eng.setShuffleQuietly(r.shuffle)
        player.playlistMetadata = labelMetadata(r.label)
        player.setMediaItems(r.items, r.index, r.positionMs)
        saver?.keepMissingFrom(r)
    }

    /** Última foto da fila antes de o service/processo sair (I/O fora do scope que vai ser cancelado). */
    private fun persistNow() {
        // S-M2-5: mesmo caminho do QueueSaver (keepMissing), não a foto crua do player.
        val snap = saver?.finalSnapshot() ?: return
        val store = (application as MpxApp).container.queueStore
        PERSIST_SCOPE.launch { store.save(snap) }
    }

    /** N3: contador de pulos seguidos, exposto nos extras da sessão. */
    private fun setSkips(n: Int) {
        consecutiveSkips = n
        session?.setSessionExtras(Bundle().apply { putInt(EXTRA_SKIPS, n) })
    }

    /** Crossfade simplificado: fade-out nos últimos 4 s e fade-in no início da próxima faixa. */
    private suspend fun fadeLoop(player: ExoPlayer) {
        while (scope.isActive) {
            delay(100)
            if (!crossfade) {
                // E25: desligar o crossfade no meio de um fade deixava o volume preso baixo.
                fadeInUntil = 0L
                if (player.volume != 1f) player.volume = 1f
                continue
            }
            if (!player.isPlaying) continue
            val target = crossfadeTarget(
                nowMs = SystemClock.elapsedRealtime(),
                fadeInUntilMs = fadeInUntil,
                fadeInMs = FADE_IN_MS,
                durationMs = player.duration,
                positionMs = player.currentPosition,
                fadeOutMs = FADE_OUT_MS,
                hasNext = player.hasNextMediaItem(),
                repeatOne = player.repeatMode == Player.REPEAT_MODE_ONE,
            )
            if (player.volume != target) player.volume = target
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** O serviço subiu por tecla de mídia (MpxMediaButtonReceiver -> startForegroundService). */
    private var startedByMediaButton = false

    /**
     * Vigia do start por tecla (ver [MediaButtonWatchdog]): cobre a fila VÁLIDA cuja reprodução falha
     * logo / foco negado, em que o Media3 1.5.1 nunca chama startForeground. Main thread.
     */
    @VisibleForTesting
    internal val watchdog = MediaButtonWatchdog(
        handler = Handler(Looper.getMainLooper()),
        mediaInForeground = { media3InForeground() },
        player = { session?.player },
        startBridge = { startBridgeForeground() },
        endBridge = { stopService -> endBridgeForeground(stopService) },
        foregroundThenStop = { foregroundThenStop() },
        // Escopo que sobrevive ao onDestroy (o vigia pode parar o serviço logo depois da nota).
        note = { msg -> val log = (application as MpxApp).container.crashLog; PERSIST_SCOPE.launch { log.note("PLAY-RESUME", msg) } },
        busy = { resumptionInFlight },
    )

    /** onPlaybackResumption carregando a fila salva (para o vigia não matar uma retomada lenta). */
    private var resumptionInFlight = false

    @OptIn(UnstableApi::class)
    private fun media3InForeground(): Boolean = isPlaybackOngoing

    @OptIn(UnstableApi::class)
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON) {
            startedByMediaButton = true
            // TESTE 'SEM O VIGIA' (nao mergear): watchdog.arm() desligado para provar o furo no CI
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /** Ponte do vigia: cumpre o contrato com a notificação mínima SEM parar (o player está ativo). */
    private fun startBridgeForeground(): Boolean = runCatching {
        startForeground(
            FALLBACK_NOTIFICATION_ID,
            fallbackNotification(text = "RETOMANDO..."),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
    }.isSuccess

    /** Fim da ponte: some a notificação mínima; sem o Media3 em 1º plano, sai do 1º plano e para. */
    private fun endBridgeForeground(stopService: Boolean) {
        if (stopService) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            runCatching { getSystemService(NotificationManager::class.java).cancel(FALLBACK_NOTIFICATION_ID) }
            runCatching { stopSelf() }
        } else {
            // O Media3 já chamou startForeground com a notificação dele: só tira a nossa.
            runCatching { getSystemService(NotificationManager::class.java).cancel(FALLBACK_NOTIFICATION_ID) }
        }
    }

    /** Nota informativa no log local (sai no EXPORTAR, não soma no contador de falhas). */
    private suspend fun noteResumption(msg: String) {
        val log = (application as MpxApp).container.crashLog
        withContext(Dispatchers.IO) { log.note("PLAY-RESUME", msg) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistNow()
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        watchdog.cancel()
        persistNow()
        saver?.detach()
        saver = null
        scope.cancel()
        engine?.detach()
        engine = null
        session?.run {
            player.release()
            release()
        }
        session = null
        effects?.release()
        effects = null
        super.onDestroy()
    }

    private companion object {
        /** Gravação final da fila: sobrevive ao cancelamento do scope do service. */
        val PERSIST_SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        const val FADE_OUT_MS = 4_000L
        const val FADE_IN_MS = 1_500L
    }
}
