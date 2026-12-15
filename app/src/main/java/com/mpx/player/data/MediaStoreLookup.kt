package com.mpx.player.data

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Dados mínimos para montar um MediaItem a partir de um id do MediaStore. */
data class QueueTrackInfo(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
)

/**
 * Consulta direta ao MediaStore (independe do scan da LibraryRepository) para restaurar a fila.
 * Sem permissão de áudio (SecurityException) ou com qualquer falha: resultado vazio, sem lançar.
 */
class MediaStoreLookup(private val context: Context) {

    suspend fun existingIds(ids: Collection<Long>): Set<Long> = withContext(Dispatchers.IO) {
        val out = HashSet<Long>()
        query(ids, arrayOf(MediaStore.Audio.Media._ID)) { c -> out += c.getLong(0) }
        out
    }

    /** Faixas existentes entre [ids], indexadas por id (a ordem fica a cargo de quem chama). */
    suspend fun tracksFor(ids: Collection<Long>): Map<Long, QueueTrackInfo> = withContext(Dispatchers.IO) {
        val out = HashMap<Long, QueueTrackInfo>()
        val proj = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID,
        )
        query(ids, proj) { c ->
            val id = c.getLong(0)
            out[id] = QueueTrackInfo(
                id = id,
                uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                title = c.getString(1).orEmpty(),
                artist = c.getString(2).orEmpty(),
                album = c.getString(3).orEmpty(),
                albumId = c.getLong(4),
            )
        }
        out
    }

    private fun query(ids: Collection<Long>, projection: Array<String>, row: (Cursor) -> Unit) {
        for (batch in ids.distinct().chunked(BATCH)) {
            runCatching {
                // ids são Long (sem risco de injeção); literais evitam o limite de argumentos.
                val sel = "${MediaStore.Audio.Media._ID} IN (${batch.joinToString(",")})"
                context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection, sel, null, null)
                    ?.use { c -> while (c.moveToNext()) row(c) }
            }
        }
    }

    companion object { const val BATCH = 500 }
}
