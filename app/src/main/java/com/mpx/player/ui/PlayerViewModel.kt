package com.mpx.player.ui

import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mpx.player.AppContainer
import com.mpx.player.data.LibraryState
import com.mpx.player.data.PlaylistLogic
import com.mpx.player.model.LyricLine
import com.mpx.player.model.Playlist
import com.mpx.player.model.Track
import com.mpx.player.playback.PlayerState
import com.mpx.player.playback.RepeatMode
import com.mpx.player.playback.VolumeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ============================================================ PLAYER (Now Playing + Fila)

/**
 * Item da fila ALINHADO com a fila real do player (A1): [track] é null quando o id não está mais
 * na biblioteca (faixa excluída, arquivo movido, SD removido). A UI mostra `<ARQUIVO AUSENTE>`.
 */
data class QueueEntry(val id: Long, val track: Track?)

data class PlayerUi(
    val current: Track? = null,
    /** Mesmo tamanho e mesma ordem da fila do player: [index] vale direto aqui (A1/A15). */
    val queue: List<QueueEntry> = emptyList(),
    val index: Int = -1,
    /** Próxima faixa REAL segundo o player (respeita repeat ALL); -1 = fim da fila. Com shuffle, ver [shuffle]. */
    val nextIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val sourceLabel: String = "",
    val error: String? = null,
    /**
     * S-M1-3: tamanho do ciclo atual (TRK, FILES, TOTAL, RESTANTE). Com REPEAT ALL + shuffle, as
     * entradas de [cycleSize] em diante são a PRÓXIMA VOLTA já sorteada e não contam.
     */
    val cycleSize: Int = queue.size,
) {
    /** Soma das durações em [from, to) sem alocar listas (a QUEUE pede isso a cada 100 ms). */
    private fun sumRange(from: Int, to: Int): Long {
        var s = 0L
        for (i in from until to.coerceAtMost(queue.size)) s += queue[i].track?.durationMs ?: 0L
        return s
    }

    val totalMs: Long get() = sumRange(0, cycleSize)

    /** Restante do ciclo com a posição [pos] (a posição vive fora do [PlayerUi] estável). */
    fun remainingAt(pos: Long): Long =
        sumRange(index.coerceAtLeast(0), cycleSize) - pos.coerceAtMost(current?.durationMs ?: 0)

    val remainingMs: Long get() = remainingAt(positionMs)
}

/**
 * Estado da UI do player a partir do estado do player e da biblioteca. PURO (testável em JVM).
 * A fila NÃO é filtrada: ids ausentes da biblioteca viram [QueueEntry] com track null, então
 * [PlayerUi.index] continua apontando para o mesmo item (antes: mapNotNull desalinhava, A1).
 */
fun buildPlayerUi(p: PlayerState, track: (Long) -> Track?): PlayerUi =
    buildPlayerUi(p, p.queue.map { QueueEntry(it, track(it)) })

/** Igual à outra, reaproveitando [queue] já resolvida (mesma ordem/tamanho de [PlayerState.queue]). */
fun buildPlayerUi(p: PlayerState, queue: List<QueueEntry>): PlayerUi {
    val current = queue.getOrNull(p.index)?.track
    return PlayerUi(
        current = current,
        queue = queue,
        index = if (p.index in queue.indices) p.index else -1,
        nextIndex = if (p.nextIndex in queue.indices) p.nextIndex else -1,
        isPlaying = p.isPlaying,
        positionMs = p.positionMs,
        durationMs = if (p.durationMs > 0) p.durationMs else (current?.durationMs ?: 0),
        shuffle = p.shuffle,
        repeat = p.repeat,
        sourceLabel = p.sourceLabel,
        error = p.error,
        cycleSize = if (p.cycleEnd in 1..queue.size) p.cycleEnd else queue.size,
    )
}

data class TechInfo(val format: String = "---", val bitrate: String = "---", val sampleRate: String = "---", val extra: String = "")

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModel(private val app: AppContainer) : ViewModel() {

    private val player = app.player

    // Cache da fila resolvida: só refaz as ~700 QueueEntry quando a fila ou a biblioteca mudam.
    private var cachedIds: List<Long>? = null
    private var cachedLib: LibraryState? = null
    private var cachedEntries: List<QueueEntry> = emptyList()

    /**
     * Estado ESTÁVEL do player: SEM a posição (positionMs = 0), então só emite quando algo relevante
     * muda (faixa, fila, shuffle...). A posição (tick de 100 ms) vive em [position]/[live]; assim rolar
     * e desenhar a QUEUE/LIB não recomputa a lista a cada tick.
     */
    val ui: StateFlow<PlayerUi> = combine(
        player.state.map { it.copy(positionMs = 0L) }.distinctUntilChanged(),
        app.library.state,
    ) { p: PlayerState, lib: LibraryState ->
        if (cachedLib !== lib || cachedIds != p.queue) {
            cachedEntries = p.queue.map { QueueEntry(it, lib.track(it)) }
            cachedIds = p.queue
            cachedLib = lib
        }
        buildPlayerUi(p, cachedEntries)
    }.state(this, PlayerUi())

    /** Posição de reprodução (ms), atualizada a cada ~100 ms. */
    val position: StateFlow<Long> = player.state.map { it.positionMs }.distinctUntilChanged().state(this, 0L)

    /** [ui] com a posição ao vivo: só para quem desenha o tempo (NOW PLAYING). */
    val live: StateFlow<PlayerUi> = combine(ui, position) { u, pos -> u.copy(positionMs = pos) }.state(this, PlayerUi())

    /** M4-3: existe fila salva válida (p/ mostrar RETOMAR ÚLTIMA FILA só quando faz sentido). */
    val hasSavedQueue: StateFlow<Boolean> = player.state.map { it.queue.isEmpty() }.distinctUntilChanged()
        .map { empty -> empty && runCatching { app.queueStore.load() != null }.getOrDefault(false) }
        .state(this, false)

    private val currentTrack = ui.map { it.current }.distinctUntilChanged { a, b -> a?.id == b?.id }

    val lyrics: StateFlow<List<LyricLine>> = combine(
        currentTrack,
        app.settings.settings.map { it.lrcTreeUri }.distinctUntilChanged(),
        app.lyrics.version,
    ) { t, tree, _ -> t to tree }
        .flatMapLatest { (t, tree) -> if (t == null) flowOf(emptyList()) else flow { emit(app.lyrics.load(t, tree)) } }
        .state(this, emptyList())

    val tech: StateFlow<TechInfo> = currentTrack
        .flatMapLatest { t -> if (t == null) flowOf(TechInfo()) else flow { emit(readTech(t)) } }
        .state(this, TechInfo())

    val volume: StateFlow<VolumeState> = player.volume

    /** Linhas avulsas p/ o CMD.LOG vindas do player (ex.: "> FIM DA FILA"). */
    val notices: kotlinx.coroutines.flow.SharedFlow<String> = player.notices

    init {
        viewModelScope.launch {
            while (true) {
                player.pollVolume(); delay(1_000)
            }
        }
    }

    private suspend fun readTech(t: Track): TechInfo = withContext(Dispatchers.IO) {
        var rate = "---"
        var bitrate = t.bitrate?.let { "${it / 1000}K" } ?: "---"
        val retr = MediaMetadataRetriever()
        try {
            retr.setDataSource(app.context, t.uri)
            if (bitrate == "---") retr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()?.let { bitrate = "${it / 1000}K" }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                retr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()?.let {
                    rate = if (it % 1000 == 0) "${it / 1000}kHz" else String.format(java.util.Locale.US, "%.1fkHz", it / 1000f)
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { retr.release() }
        }
        TechInfo(
            format = t.format,
            bitrate = bitrate,
            sampleRate = rate,
            extra = t.year?.let { "ANO - $it" } ?: "TRK - %02d".format(t.trackNumber.coerceAtLeast(1)),
        )
    }

    fun toggle() = player.toggle()
    fun next() = player.next()
    fun previous() = player.previous()
    fun seek(f: Float) = player.seekToFraction(f)
    fun toggleShuffle() = player.toggleShuffle()
    fun cycleRepeat() = player.cycleRepeat()
    fun setVolume(f: Float) = player.setVolume(f)
    fun toggleMute() = player.toggleMute()
    fun playIndex(i: Int) = player.seekToIndex(i)
    fun reshuffle() = player.reshuffle()
    fun resumeLastQueue() = player.resumeLastQueue()
    fun clearQueue() = player.clearQueue()

    // M3: edição da fila (proto 3/4)
    val undo: StateFlow<com.mpx.player.playback.UndoNotice?> = player.undo
    fun playNext(tracks: List<Track>) = player.playNext(tracks)
    fun addToQueue(tracks: List<Track>) = player.addToQueue(tracks)
    fun removeAt(index: Int) = player.removeAt(index)
    fun move(from: Int, to: Int) = player.move(from, to)
    fun moveToNext(index: Int) = player.moveToNext(index)
    fun undoLast() = player.undoLast()
    fun dismissUndo() = player.dismissUndo()
    fun play() = player.play()

    // ---- favoritos / playlists (botão de marcador no Now Playing)
    val favorite: StateFlow<Boolean> = combine(currentTrack, app.playlists.playlists) { t, pls ->
        t != null && PlaylistLogic.isFavorite(pls, t.key)
    }.state(this, false)

    val playlists: StateFlow<List<Playlist>> = app.playlists.playlists

    fun toggleFavorite() { ui.value.current?.let { app.playlists.toggleFavorite(it.key) } }
    fun addCurrentToPlaylist(id: String) { ui.value.current?.let { app.playlists.addTrack(id, it.key) } }
}
