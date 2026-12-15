package com.mpx.player.playback

import android.content.ContentUris
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.mpx.player.data.QueueTrackInfo
import com.mpx.player.data.SavedEntry
import com.mpx.player.data.SavedQueue
import com.mpx.player.data.pruneMissing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/*
 * 1.8 M2 - PERSISTÊNCIA DA FILA (A11). A fila (ordem real + chaves do shuffle), índice, posição,
 * shuffle, repeat e o rótulo da origem (playlistMetadata.title) vão p/ o QueueStore e voltam no
 * start do service ou na retomada pelo sistema (onPlaybackResumption: Bluetooth, carro, card).
 */

/** Rótulo da origem da fila ("ORIGEM: ..."), guardado no playlistMetadata do player (sobrevive). */
fun Player.queueLabel(): String = playlistMetadata.title?.toString().orEmpty()

fun labelMetadata(label: String): MediaMetadata = MediaMetadata.Builder().setTitle(label).build()

/** Foto da fila p/ gravar. Fila vazia = null (não sobrescreve a última salva: RETOMAR ÚLTIMA FILA). PURO sobre o Player. */
fun Player.snapshotQueue(now: Long): SavedQueue? {
    val n = mediaItemCount
    if (n == 0) return null
    val items = List(n) { i ->
        val m = getMediaItemAt(i)
        SavedEntry(id = m.mediaId.toLongOrNull() ?: -1L, ord = m.ord(), lap = m.lap())
    }
    return SavedQueue(
        items = items,
        index = currentMediaItemIndex.coerceIn(0, n - 1),
        positionMs = currentPosition.coerceAtLeast(0),
        shuffle = shuffleModeEnabled,
        repeat = repeatMode,
        label = queueLabel(),
        savedAt = now,
    )
}

/** MediaItem de uma faixa local (mesmo formato do PlayerController). */
fun trackMediaItem(id: Long, uri: Uri, title: String, artist: String, album: String, albumId: Long): MediaItem =
    MediaItem.Builder()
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

private val ALBUM_ART: Uri = Uri.parse("content://media/external/audio/albumart")

/** Fila pronta p/ o player: ids sumidos descartados (pruneMissing) e itens com URI e chaves. */
data class RestoredQueue(
    val items: List<MediaItem>,
    val index: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeat: Int,
    val label: String,
    /** S-M2-2: o arquivo como estava (com as faixas que não foram achadas agora). */
    val source: SavedQueue? = null,
    /** S-M2-2: índice em [source] de cada item restaurado. */
    val keptIdx: IntArray = IntArray(0),
) {
    val pruned: Boolean get() = source != null && keptIdx.size < source.items.size
}

fun restoreQueue(saved: SavedQueue, tracks: Map<Long, QueueTrackInfo>): RestoredQueue? {
    val q = pruneMissing(saved) { it in tracks } ?: return null
    val items = q.items.map { e ->
        val t = tracks.getValue(e.id)
        trackMediaItem(t.id, t.uri, t.title, t.artist, t.album, t.albumId).withKeys(e.ord, e.lap)
    }
    val kept = saved.items.indices.filter { saved.items[it].id in tracks }.toIntArray()
    return RestoredQueue(items, q.index.coerceIn(0, items.lastIndex), q.positionMs, q.shuffle, q.repeat, q.label, saved, kept)
}

/**
 * S-M2-2: enquanto a fila do player é exatamente a restaurada (podada), grava o arquivo ORIGINAL
 * (com as faixas ausentes - SD desmontado, MediaStore incompleto no boot, permissão) só com
 * índice/posição/modos atualizados. Na 1ª mudança da fila, vale a fila real. PURO.
 */
fun keepMissing(snap: SavedQueue, restored: RestoredQueue): SavedQueue? {
    val src = restored.source ?: return null
    if (!restored.pruned) return null
    val now = snap.items.map { it.id to it.ord }
    val was = restored.keptIdx.map { src.items[it].id to src.items[it].ord }
    if (now.size != was.size || now.indices.any { i -> now[i].first != was[i].first || !sameOrd(now[i].second, was[i].second) }) return null
    return snap.copy(items = src.items, index = restored.keptIdx[snap.index.coerceIn(0, restored.keptIdx.lastIndex)])
}

private fun sameOrd(a: Double, b: Double) = (a.isNaN() && b.isNaN()) || a == b

/**
 * S-M2-3: a gravação periódica (só posição) pode ser pulada: mesma fila/índice/modos e a posição
 * andou menos que [minDeltaMs] desde a última gravação. PURO.
 */
fun onlySmallPositionChange(prev: SavedQueue?, next: SavedQueue, minDeltaMs: Long): Boolean {
    if (prev == null) return false
    val a = prev.copy(positionMs = 0, savedAt = 0)
    val b = next.copy(positionMs = 0, savedAt = 0)
    return a == b && kotlin.math.abs(next.positionMs - prev.positionMs) < minDeltaMs
}

/**
 * Grava a fila quando ela muda (com debounce) e a cada [periodMs] tocando (posição). Tudo na
 * thread do player; o I/O é do [save] (QueueStore: atômico, nunca lança).
 */
class QueueSaver(
    private val player: Player,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val save: suspend (SavedQueue) -> Unit,
    private val debounceMs: Long = 500,
    private val periodMs: Long = 10_000,
    /** S-M2-3: no tique periódico, só grava se a posição andou pelo menos isto. */
    private val minPositionDeltaMs: Long = 30_000,
) : Player.Listener {
    /** S-M2-2: fila restaurada podada (ver [keepMissing]); null depois da 1ª mudança real. */
    private var restored: RestoredQueue? = null
    private var lastSaved: SavedQueue? = null

    fun keepMissingFrom(r: RestoredQueue) { restored = r.takeIf { it.pruned } }
    private var pending: Job? = null
    private var ticker: Job? = null
    /** Desligado enquanto a fila salva é restaurada (não grava o estado vazio/intermediário). */
    var enabled = true

    fun attach() = player.addListener(this)
    fun detach() { player.removeListener(this); pending?.cancel(); ticker?.cancel() }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(
                Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                Player.EVENT_PLAYLIST_METADATA_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
            )
        ) {
            schedule()
        }
        if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
            // N-1: pausar e logo dar force-stop perdia a gravação com debounce (o arquivo ficava
            // com a fila anterior). Ao parar de tocar, grava JÁ.
            if (!player.isPlaying) { pending?.cancel(); pending = scope.launch { saveNow() } }
            ticker?.cancel()
            if (player.isPlaying) ticker = scope.launch {
                while (isActive) { delay(periodMs); saveNow(periodic = true) }
            }
        }
    }

    private fun schedule() {
        pending?.cancel()
        pending = scope.launch { delay(debounceMs); saveNow() }
    }

    /** Grava já (ex.: onTaskRemoved/onDestroy). A foto é tirada aqui, na thread do player. */
    suspend fun saveNow(periodic: Boolean = false) {
        if (!enabled) return
        val snap = player.snapshotQueue(now()) ?: return
        if (periodic && onlySmallPositionChange(lastSaved, snap, minPositionDeltaMs)) return
        lastSaved = snap
        save(toFile(snap))
    }

    /**
     * S-M2-5: foto final (onTaskRemoved/onDestroy), na thread do player, pelo MESMO caminho das
     * gravações normais (keepMissing): fechar o app com a fila restaurada podada não apaga do arquivo
     * as faixas ausentes. null = não gravar (desligado ou fila vazia).
     */
    fun finalSnapshot(): SavedQueue? {
        if (!enabled) return null
        val snap = player.snapshotQueue(now()) ?: return null
        return toFile(snap)
    }

    private fun toFile(snap: SavedQueue): SavedQueue {
        val r = restored ?: return snap
        return keepMissing(snap, r) ?: snap.also { restored = null }
    }
}
