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
)

fun restoreQueue(saved: SavedQueue, tracks: Map<Long, QueueTrackInfo>): RestoredQueue? {
    val q = pruneMissing(saved) { it in tracks } ?: return null
    val items = q.items.map { e ->
        val t = tracks.getValue(e.id)
        trackMediaItem(t.id, t.uri, t.title, t.artist, t.album, t.albumId).withKeys(e.ord, e.lap)
    }
    return RestoredQueue(items, q.index.coerceIn(0, items.lastIndex), q.positionMs, q.shuffle, q.repeat, q.label)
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
) : Player.Listener {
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
            ticker?.cancel()
            if (player.isPlaying) ticker = scope.launch {
                while (isActive) { delay(periodMs); saveNow() }
            }
        }
    }

    private fun schedule() {
        pending?.cancel()
        pending = scope.launch { delay(debounceMs); saveNow() }
    }

    /** Grava já (ex.: onTaskRemoved/onDestroy). A foto é tirada aqui, na thread do player. */
    suspend fun saveNow() {
        if (!enabled) return
        val snap = player.snapshotQueue(now()) ?: return
        save(snap)
    }
}
