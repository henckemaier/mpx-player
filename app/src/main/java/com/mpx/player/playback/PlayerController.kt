package com.mpx.player.playback

import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.mpx.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class RepeatMode { OFF, ALL, ONE }

data class PlayerState(
    val connected: Boolean = false,
    /** IDs MediaStore da fila, na ordem da TIMELINE (com shuffle ligado não é a ordem de reprodução). */
    val queue: List<Long> = emptyList(),
    val index: Int = -1,
    /** Próximo índice segundo o player (shuffle/repeat ALL inclusos); -1 = fim da fila. */
    val nextIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val sourceLabel: String = "",
    /** Último erro do player (texto p/ o CMD.LOG); null = sem erro. Limpo ao tocar/trocar de faixa. */
    val error: String? = null,
) {
    val currentId: Long? get() = queue.getOrNull(index)
}

data class VolumeState(val level: Int = 0, val max: Int = 15, val muted: Boolean = false)

/** Fachada da UI sobre o MediaController conectado ao [PlaybackService]. */
class PlayerController(
    private val context: Context,
    /** Log local p/ falhas de reprodução (só no aparelho; o CrashLog mascara segredos por defesa). */
    private val crashLog: com.mpx.player.data.CrashLog? = null,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controller: MediaController? = null
    private var connecting: Job? = null
    private var ticker: Job? = null
    /** A13: último comando dado antes de o MediaController conectar; roda assim que conectar. */
    private val pending = PendingCommand<MediaController>()
    /** Espelho do contador de pulos do PlaybackService (mesma regra, mesmos eventos) p/ o aviso (B2). */
    private var skipCount = 0
    private val audio = context.getSystemService(AudioManager::class.java)

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    /** Avisos curtos de uma vez só p/ o CMD.LOG (ex.: "> FIM DA FILA"). Sem replay. */
    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    private val _volume = MutableStateFlow(readVolume())
    val volume: StateFlow<VolumeState> = _volume.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()

        // Antes nada tratava o erro: a faixa ficava em 00:00, PAUSE e sem nenhuma mensagem.
        // Agora vira linha "> ERRO ..." no CMD.LOG e vai p/ o log local.
        override fun onPlayerError(error: PlaybackException) {
            val msg = playbackErrorMessage(error.errorCode)
            _state.update { it.copy(error = reducePlayerError(it.error, PlayerErrorEvent.ERROR, msg)) }
            // A2: o PlaybackService pula a faixa (até MAX_CONSECUTIVE_SKIPS); deixa rastro no CMD.LOG,
            // porque o erro em si some quando a próxima começa a tocar.
            if (nextSkipAllowed(skipCount, error.errorCode, controller?.hasNextMediaItem() == true)) {
                skipCount++
                _notices.tryEmit("> $msg · PULANDO FAIXA")
            }
            // errorCodeName (ex.: ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) não é minificado pelo R8,
            // ao contrário do nome da classe; a causa original segue no stack.
            // record faz I/O (append + releitura p/ contagem, até ~256 KB): fora da main thread.
            val wrapped = IllegalStateException("${error.errorCodeName}: ${error.message}", error)
            crashLog?.let { log -> scope.launch(Dispatchers.IO) { log.record("PLAYER", wrapped) } }
        }

        // Transição NÃO limpa o erro: o MediaController reentrega a transição (mascarada no
        // setMediaItems) junto com o estado real da sessão, às vezes depois do onPlayerError.
        // Ver reducePlayerError (reteste da Lupa: a mensagem sumia da tela).
    }

    fun connect() {
        if (controller != null || connecting?.isActive == true) return
        connecting = scope.launch {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val c = runCatching { MediaController.Builder(context, token).buildAsync().await() }.getOrNull()
            if (c == null) {
                // B5: sem isso o comando pendente sumia em silêncio. Ele continua guardado e o
                // próximo toque tenta conectar de novo (connecting terminou).
                if (pending.isPending) _notices.tryEmit("> PLAYER INDISPONÍVEL · TOQUE DE NOVO")
                return@launch
            }
            controller = c
            c.addListener(listener)
            refresh()
            pending.flush(c)
        }
    }

    /**
     * A13: no cold start o toque antes de conectar sumia em silêncio. Agora o ÚLTIMO comando fica
     * guardado e roda quando a conexão termina (e a conexão é disparada se ainda não foi).
     */
    private fun withController(cmd: (MediaController) -> Unit) {
        val c = controller
        if (c != null) { cmd(c); return }
        if (pending.set(cmd)) _notices.tryEmit("> CONECTANDO AO PLAYER...")
        connect()
    }

    private fun refresh() {
        val c = controller ?: return
        val ids = List(c.mediaItemCount) { c.getMediaItemAt(it).mediaId.toLongOrNull() ?: -1L }
        _state.update {
            it.copy(
                connected = true,
                queue = ids,
                index = if (ids.isEmpty()) -1 else c.currentMediaItemIndex,
                nextIndex = if (ids.isEmpty()) -1 else c.nextMediaItemIndex,
                isPlaying = c.isPlaying,
                error = if (c.isPlaying) reducePlayerError(it.error, PlayerErrorEvent.STARTED_PLAYING) else it.error,
                positionMs = c.currentPosition.coerceAtLeast(0),
                durationMs = c.duration.takeIf { d -> d > 0 } ?: 0L,
                shuffle = c.shuffleModeEnabled,
                repeat = when (c.repeatMode) {
                    Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                    Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                    else -> RepeatMode.OFF
                },
            )
        }
        if (c.isPlaying) skipCount = 0
        if (c.isPlaying) startTicker() else ticker?.cancel()
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                val c = controller ?: break
                _state.update { it.copy(positionMs = c.currentPosition.coerceAtLeast(0)) }
                delay(100)
            }
        }
    }

    fun play(tracks: List<Track>, startIndex: Int, label: String) {
        // Só URIs locais: entrada remota antiga (http://... do desktop-sync da 1.7.0) é pulada.
        val (queue, start) = playableQueue(tracks, startIndex) { it.uri.scheme }
        if (queue.isEmpty()) return
        val items = queue.map { it.toMediaItem() }
        withController { c ->
            _state.update { it.copy(sourceLabel = label, error = null) }
            // A4 (decisão 1): NÃO desliga mais o shuffle. Com ele ligado, o PlaybackService põe a
            // faixa escolhida primeiro na ordem embaralhada (todas tocam, mesmo com repeat OFF).
            c.setMediaItems(items, start, 0L)
            c.prepare()
            c.play()
        }
    }

    /** M4 (corpo PROVISÓRIO até o motor novo): TOCAR = ordem do álbum/playlist, com o shuffle desligado. */
    fun playInOrder(tracks: List<Track>, label: String) {
        withController { it.shuffleModeEnabled = false }
        play(tracks, 0, label)
    }

    /** M4 (corpo PROVISÓRIO até o motor novo): ALEATÓRIO = liga o shuffle e começa por uma faixa sorteada. */
    fun playShuffled(tracks: List<Track>, label: String) {
        if (tracks.isEmpty()) return
        withController { it.shuffleModeEnabled = true }
        play(tracks, kotlin.random.Random.nextInt(tracks.size), label)
    }

    fun toggle() = withController { c ->
        if (c.isPlaying) c.pause() else {
            _state.update { it.copy(error = null) }
            if (c.playbackState == Player.STATE_ENDED) {
                // A9: recomeça pela 1ª da ORDEM (embaralhada se o shuffle estiver ligado).
                val tl = c.currentTimeline
                val first = firstWindowToRestart(
                    tl.isEmpty,
                    if (tl.isEmpty) 0 else tl.getFirstWindowIndex(true),
                    if (tl.isEmpty) 0 else tl.getFirstWindowIndex(false),
                    c.shuffleModeEnabled,
                )
                c.seekTo(first, 0)
            }
            c.prepare(); c.play()
        }
    }

    fun play() = withController { it.prepare(); it.play() }
    private fun clearErrorByUser() = _state.update { it.copy(error = reducePlayerError(it.error, PlayerErrorEvent.USER_ACTION)) }

    fun next() = withController { c ->
        clearErrorByUser()
        // L5: NEXT na última com repeat OFF não fazia nada nem avisava.
        if (shouldAnnounceEndOfQueue(c.mediaItemCount, c.hasNextMediaItem(), c.repeatMode)) {
            _notices.tryEmit("> FIM DA FILA")
        }
        c.seekToNext()
    }
    fun previous() = withController { c -> clearErrorByUser(); c.seekToPrevious() }
    fun seekToFraction(f: Float) = controller?.run { if (duration > 0) seekTo((duration * f.coerceIn(0f, 1f)).toLong()) }
    fun seekToIndex(i: Int) = withController { c ->
        if (i !in 0 until c.mediaItemCount) return@withController
        clearErrorByUser(); c.seekTo(i, 0L); c.prepare(); c.play()
    }
    fun toggleShuffle() = withController { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun cycleRepeat() = withController {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /**
     * Remove da fila do player todas as ocorrências dos ids (A1/A2: faixa excluída pela LIB não
     * fica mais na fila). De trás p/ frente p/ os índices não andarem.
     */
    fun removeIds(ids: Set<Long>) {
        val c = controller ?: return
        if (ids.isEmpty()) return
        for (i in c.mediaItemCount - 1 downTo 0) {
            if (c.getMediaItemAt(i).mediaId.toLongOrNull() in ids) c.removeMediaItem(i)
        }
    }

    /** Embaralha a fila mantendo a faixa atual no topo e sem interromper a reprodução. */
    fun shuffleQueue() {
        val c = controller ?: return
        val n = c.mediaItemCount
        if (n < 2) return
        val cur = c.currentMediaItemIndex
        if (cur != 0) c.moveMediaItem(cur, 0)
        val order = (1 until n).shuffled()
        val items = order.map { c.getMediaItemAt(it) }
        c.removeMediaItems(1, n)
        c.addMediaItems(1, items)
    }

    /** Remove tudo da fila exceto a faixa atual. */
    fun clearQueue() {
        val c = controller ?: return
        val cur = c.currentMediaItemIndex
        if (c.mediaItemCount == 0) return
        if (cur + 1 < c.mediaItemCount) c.removeMediaItems(cur + 1, c.mediaItemCount)
        if (cur > 0) c.removeMediaItems(0, cur)
    }

    fun readVolume(): VolumeState = VolumeState(
        level = audio.getStreamVolume(AudioManager.STREAM_MUSIC),
        max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
        muted = audio.isStreamMute(AudioManager.STREAM_MUSIC),
    )

    fun pollVolume() {
        _volume.value = readVolume()
    }

    /** fraction 0..1 → volume de mídia do sistema. */
    fun setVolume(fraction: Float) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        }
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (fraction * max).toInt().coerceIn(0, max), 0)
        pollVolume()
    }

    fun toggleMute() {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0)
        pollVolume()
    }

    private fun Track.toMediaItem(): MediaItem = MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(ContentUris.withAppendedId(ALBUM_ART, albumId))
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setExtras(Bundle().apply { putLong("albumId", albumId) })
                .build(),
        )
        .build()

    private companion object {
        val ALBUM_ART: Uri = Uri.parse("content://media/external/audio/albumart")
    }
}
