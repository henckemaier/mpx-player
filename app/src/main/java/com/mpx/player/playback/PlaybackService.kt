package com.mpx.player.playback

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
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
import kotlinx.coroutines.launch
import kotlin.random.Random

class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private var effects: AudioEffects? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var crossfade = false
    private var fadeInUntil = 0L

    /** setMediaItems chegou: no próximo PLAYLIST_CHANGED a ordem embaralhada começa pela escolhida. */
    private var reshuffleOnNewPlaylist = false
    /** Índice antes da última transição (p/ detectar a volta do REPEAT ALL com shuffle). */
    private var lastIndex = -1
    private var consecutiveSkips = 0
    /** true enquanto aplica o modo salvo (essas mudanças não são "do usuário" nem são regravadas). */
    private var restoringModes = false
    /** O usuário mudou shuffle/repeat antes de a leitura do DataStore terminar: o salvo não se aplica (B1). */
    private var userChangedModes = false

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val settings = (application as MpxApp).container.settings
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

        val fx = AudioEffects(sessionId)
        effects = fx
        scope.launch { settings.settings.map { it.eq }.distinctUntilChanged().collect { fx.apply(it) } }
        scope.launch { settings.settings.map { it.crossfade }.distinctUntilChanged().collect { crossfade = it } }

        // A4: shuffle e repeat sobrevivem à troca de fila e ao fim do processo. O service só passa
        // pelo onCreate com player novo, então aplicar o valor salvo aqui não sobrescreve sessão viva.
        scope.launch {
            val saved = runCatching { settings.settings.first() }.getOrNull()
            // Guarda B1: só aplica se o usuário ainda não mexeu nos modos. NÃO exige fila vazia: se o
            // 1o play() chegou antes da leitura, ainda queremos o shuffle salvo (decisão 1); ligar
            // aqui já põe a faixa atual primeiro (onShuffleModeEnabledChanged).
            if (saved != null && !userChangedModes) {
                restoringModes = true
                try {
                    player.repeatMode = saved.repeatMode
                    player.shuffleModeEnabled = saved.shuffle
                } finally {
                    restoringModes = false
                }
            }
        }

        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // REPEAT conta como AUTO p/ o fade-in: antes caía no else e o volume saltava p/ 1 (A10).
                val auto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
                if (crossfade && auto) {
                    fadeInUntil = System.currentTimeMillis() + FADE_IN_MS
                } else {
                    fadeInUntil = 0L
                    player.volume = 1f
                }
                val prev = lastIndex
                lastIndex = player.currentMediaItemIndex
                // A6/N1: com shuffle + REPEAT ALL, ao ENTRAR na última da ordem sorteamos a próxima volta
                // com ela primeiro. Assim a 1ª e a última mudam a cada volta (antes ficavam fixas) e
                // cada faixa continua tocando uma vez por volta.
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                    player.shuffleModeEnabled && player.repeatMode == Player.REPEAT_MODE_ALL
                ) {
                    val tl = player.currentTimeline
                    val n = player.mediaItemCount
                    if (!tl.isEmpty && isEnteringLastOfOrder(n, lastIndex, tl.getLastWindowIndex(true))) {
                        val order = lapOrder(n, lastIndex, prev, Random.Default)
                        if (order.size == player.mediaItemCount) {
                            player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, Random.nextLong()))
                        }
                    }
                }
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED || !reshuffleOnNewPlaylist) return
                reshuffleOnNewPlaylist = false
                lastIndex = player.currentMediaItemIndex
                // Fila nova com shuffle já ligado (decisão 1): a escolhida toca primeiro e TODAS as
                // outras vêm depois, inclusive com repeat OFF (sem isso caía no A5).
                if (player.shuffleModeEnabled) reshuffleCurrentFirst(player)
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                // Ligar o shuffle (app, notificação ou Bluetooth): ordem NOVA a partir da atual (A5/A6).
                if (shuffleModeEnabled) reshuffleCurrentFirst(player)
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
                consecutiveSkips++
                // Fora do callback do erro (o player acabou de ir p/ IDLE); mesma thread (Main).
                scope.launch(Dispatchers.Main) {
                    if (!player.hasNextMediaItem()) return@launch
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) consecutiveSkips = 0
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
                    reshuffleOnNewPlaylist = true
                    return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
                }

                // O MediaController remove a URI local ao enviar os itens; ela volta pelo requestMetadata.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
                    mediaItems.map { item ->
                        item.requestMetadata.mediaUri?.let { item.buildUpon().setUri(it).build() } ?: item
                    }.toMutableList(),
                )
            })
            .build()
    }

    /**
     * Ordem embaralhada nova com a faixa atual primeiro. Roda na thread do player (callbacks do
     * listener e o scope são Main = looper do ExoPlayer). Fila vazia ou de 1 item: nada a fazer.
     */
    @OptIn(UnstableApi::class)
    private fun reshuffleCurrentFirst(player: ExoPlayer, last: Int = -1) {
        val n = player.mediaItemCount
        if (n < 2) return
        val order = shuffledWithFirst(n, player.currentMediaItemIndex, Random.Default, last)
        if (order.size != player.mediaItemCount) return
        player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, Random.nextLong()))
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
                nowMs = System.currentTimeMillis(),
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

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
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
        const val FADE_OUT_MS = 4_000L
        const val FADE_IN_MS = 1_500L
    }
}
