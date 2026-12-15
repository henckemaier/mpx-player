package com.mpx.player.playback

import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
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
    /** IDs MediaStore da fila na ORDEM REAL DE REPRODUÇÃO (1.8: o shuffle reordena a lista de verdade). */
    val queue: List<Long> = emptyList(),
    val index: Int = -1,
    /** Próximo índice segundo o player (shuffle/repeat ALL inclusos); -1 = fim da fila. */
    val nextIndex: Int = -1,
    /** S-M1-3: fim (exclusivo) do ciclo atual em [queue]; depois dele, a próxima volta anexada. -1 = fila toda. */
    val cycleEnd: Int = -1,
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

/** Aviso com DESFAZER (proto 3/4). [id] muda a cada aviso (reinicia o timer da UI). */
data class UndoNotice(val text: String, val id: Long)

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
            // A2/N3: o aviso "PULANDO FAIXA" vem do PlaybackService (CMD_SKIPPED), que é quem pula.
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

    /** N3: o service avisa quando pula uma faixa com erro (deixa rastro no CMD.LOG). */
    private val sessionListener = object : MediaController.Listener {
        override fun onCustomCommand(
            controller: MediaController,
            command: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (command.customAction == CMD_SKIPPED) {
                _notices.tryEmit("> ${args.getString(SKIP_MSG).orEmpty()} · PULANDO FAIXA")
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    fun connect() {
        if (controller != null || connecting?.isActive == true) return
        connecting = scope.launch {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val c = runCatching {
                MediaController.Builder(context, token).setListener(sessionListener).buildAsync().await()
            }.getOrNull()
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
                cycleEnd = if (ids.isEmpty()) -1 else cycleEndOf(List(c.mediaItemCount) { i -> c.getMediaItemAt(i).lap() }, c.currentMediaItemIndex),
                isPlaying = c.isPlaying,
                error = if (c.isPlaying) reducePlayerError(it.error, PlayerErrorEvent.STARTED_PLAYING) else it.error,
                positionMs = c.currentPosition.coerceAtLeast(0),
                durationMs = c.duration.takeIf { d -> d > 0 } ?: 0L,
                shuffle = c.shuffleModeEnabled,
                sourceLabel = c.queueLabel(),
                repeat = when (c.repeatMode) {
                    Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                    Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                    else -> RepeatMode.OFF
                },
            )
        }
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

    /** Tocar a lista a partir de [startIndex] MANTENDO o shuffle atual (decisão 1; faixa específica). */
    fun play(tracks: List<Track>, startIndex: Int, label: String) = playWith(tracks, startIndex, label, shuffle = null)

    /** Decisão do usuário (opção A): TOCAR = ordem do álbum/playlist e DESLIGA o shuffle. */
    fun playInOrder(tracks: List<Track>, label: String) = playWith(tracks, 0, label, shuffle = false)

    /** Opção A: ALEATÓRIO = LIGA o shuffle e embaralha (a 1ª é sorteada, todas as outras depois). */
    fun playShuffled(tracks: List<Track>, label: String) {
        if (tracks.isEmpty()) return
        playWith(tracks, kotlin.random.Random.nextInt(tracks.size), label, shuffle = true)
    }

    /**
     * Um comando só (A13: antes de conectar, só o ÚLTIMO comando pendente sobrevive). A ordem
     * importa: o modo muda ANTES da fila nova, e o QueueEngine aplica a regra de fila nova
     * (shuffle ligado = escolhida primeiro + resto sorteado). A troca do modo aparece no botão
     * SHUF e no CMD.LOG pelo estado do player.
     */
    private fun playWith(tracks: List<Track>, startIndex: Int, label: String, shuffle: Boolean?) {
        // Só URIs locais: entrada remota antiga (http://... do desktop-sync da 1.7.0) é pulada.
        val (queue, start) = playableQueue(tracks, startIndex) { it.uri.scheme }
        if (queue.isEmpty()) return
        // 1.8: chave da ordem original = posição na lista escolhida (o shuffle reordena de verdade).
        val items = queue.mapIndexed { i, t -> t.toMediaItem().withKeys(i.toDouble(), 0) }
        withController { c ->
            _state.update { it.copy(error = null) }
            if (shuffle != null && shuffle != c.shuffleModeEnabled) {
                c.shuffleModeEnabled = shuffle
                _notices.tryEmit(shuffleLine(shuffle)) // opção A: a troca aparece no CMD.LOG
            }
            // A11: o rótulo vive no player (playlistMetadata) p/ ser salvo junto com a fila.
            c.playlistMetadata = labelMetadata(label)
            c.setMediaItems(items, start, 0L)
            c.prepare()
            c.play()
        }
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

    /**
     * A11 (proto 5): RETOMAR ÚLTIMA FILA. PLAY com o player vazio faz a sessão chamar
     * onPlaybackResumption (o mesmo caminho do Bluetooth); sem fila salva, avisa.
     */
    fun resumeLastQueue() = withController { c ->
        if (c.mediaItemCount > 0) return@withController
        c.play()
        scope.launch {
            delay(1_500)
            if (controller?.mediaItemCount == 0) _notices.tryEmit("> NENHUMA FILA SALVA")
        }
    }
    private fun clearErrorByUser() = _state.update { it.copy(error = reducePlayerError(it.error, PlayerErrorEvent.USER_ACTION)) }

    fun next() = withController { c ->
        clearErrorByUser()
        // L5/B4: NEXT na última (repeat OFF ou ONE) não fazia nada nem avisava.
        if (shouldAnnounceEndOfQueue(c.mediaItemCount, c.hasNextMediaItem())) {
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
    fun toggleShuffle() = withController {
        it.shuffleModeEnabled = !it.shuffleModeEnabled
        _notices.tryEmit(shuffleLine(it.shuffleModeEnabled))
    }
    fun cycleRepeat() = withController {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        _notices.tryEmit(repeatLine(it.repeatMode))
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

    // ------------------------------------------------------------ M3: edição da fila com DESFAZER

    private val _undo = MutableStateFlow<UndoNotice?>(null)
    /** Último aviso desfazível ("> REMOVIDA: X" + [DESFAZER]); a UI mostra por 4 s. */
    val undo: StateFlow<UndoNotice?> = _undo.asStateFlow()
    private var undoAction: (() -> Boolean)? = null
    private var undoSeq = 0L

    private fun edit(block: (QueueEditor) -> QueueEditor.Edit?) = withController { c ->
        val e = block(QueueEditor(c)) ?: return@withController
        undoAction = e.undo
        _undo.value = if (e.undo != null) UndoNotice(e.text, ++undoSeq) else null
        _notices.tryEmit(e.text)
    }

    /** DESFAZER do último aviso. */
    fun undoLast() {
        val a = undoAction ?: return
        undoAction = null
        _undo.value = null
        // M3-1: feedback honesto quando a fila mudou demais para desfazer.
        withController { if (!a()) _notices.tryEmit("> NÃO FOI POSSÍVEL DESFAZER") }
    }

    fun dismissUndo() { undoAction = null; _undo.value = null }

    private fun items(tracks: List<Track>) =
        playableQueue(tracks, 0) { it.uri.scheme }.first.map { it.toMediaItem() }

    /** TOCAR A SEGUIR (menu da faixa, proto 4). */
    fun playNext(tracks: List<Track>) = items(tracks).let { m -> edit { it.playNext(m) } }
    /** ADICIONAR À FILA (menu da faixa, proto 4). */
    fun addToQueue(tracks: List<Track>) = items(tracks).let { m -> edit { it.addToQueue(m) } }
    /** [×] / deslizar / REMOVER (proto 3). */
    fun removeAt(index: Int) = edit { it.removeAt(index) }
    /** Arrastar (proto 3). */
    fun move(from: Int, to: Int) = edit { it.move(from, to) }
    /** TOCAR A SEGUIR / IR PARA O TOPO na QUEUE. */
    fun moveToNext(index: Int) = edit { it.moveToNext(index) }
    /** REEMBARALHAR (A7: só com shuffle ligado), troca atômica (A8), com DESFAZER. */
    fun reshuffle() = edit { it.reshuffle() }
    /** CLEAR: tudo menos a atual, com DESFAZER. */
    fun clearQueue() = edit { it.clear() }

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

    private fun Track.toMediaItem(): MediaItem = trackMediaItem(id, uri, title, artist, album, albumId)
}
