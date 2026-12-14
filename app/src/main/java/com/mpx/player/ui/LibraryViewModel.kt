package com.mpx.player.ui

import android.app.RecoverableSecurityException
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mpx.player.AppContainer
import com.mpx.player.data.LibraryState
import com.mpx.player.data.PlaylistLogic
import com.mpx.player.model.Album
import com.mpx.player.model.Artist
import com.mpx.player.model.Playlist
import com.mpx.player.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// ============================================================ BIBLIOTECA

/** Rótulo de origem da fila ao tocar da lista de faixas (B11). PURO (testável em JVM). */
fun trackSourceLabel(query: String): String {
    val q = query.trim().lowercase()
    return if (q.isEmpty()) "/all_tracks" else "/busca:$q"
}

enum class LibFilter { PLAYLISTS, ALBUNS, ARTISTAS, FAIXAS }

data class PlaylistUi(val id: String, val name: String, val photo: String?, val count: Int, val locked: Boolean)

data class OpenedPlaylist(
    val id: String,
    val name: String,
    val photo: String?,
    val locked: Boolean,
    val tracks: List<Track>,
)

data class LibraryUi(
    val filter: LibFilter = LibFilter.ALBUNS,
    val query: String = "",
    val ascending: Boolean = true,
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val tracks: List<Track> = emptyList(),
    val totalFiles: Int = 0,
    val scanned: Boolean = false,
    val playlists: List<PlaylistUi> = emptyList(),
    val opened: OpenedPlaylist? = null,
    val favoriteKeys: Set<String> = emptySet(),
    /** Último scan falhou (N2): a LIB mostra erro + ESCANEAR DE NOVO em vez de "0 FILES". */
    val scanFailed: Boolean = false,
)

class LibraryViewModel(private val app: AppContainer) : ViewModel() {
    private val filter = MutableStateFlow(LibFilter.ALBUNS)
    private val query = MutableStateFlow("")
    private val ascending = MutableStateFlow(true)
    private val openedId = MutableStateFlow<String?>(null)

    private data class Inputs(val lib: LibraryState, val f: LibFilter, val q: String, val asc: Boolean)

    val ui: StateFlow<LibraryUi> = combine(
        combine(app.library.state, filter, query, ascending) { lib, f, q, asc -> Inputs(lib, f, q, asc) },
        app.playlists.playlists,
        openedId,
    ) { inp, pls, opened ->
        val (lib, f, q, asc) = inp
        val needle = q.trim().lowercase()
        fun ok(vararg s: String) = needle.isEmpty() || s.any { it.lowercase().contains(needle) }
        val albums = lib.albums.filter { ok(it.title, it.artist) }.let { if (asc) it else it.reversed() }
        val artists = lib.artists.filter { ok(it.name) }.let { if (asc) it else it.reversed() }
        val tracks = lib.tracks.filter { ok(it.title, it.artist, it.album, it.displayName) }
            .sortedBy { it.title.uppercase() }.let { if (asc) it else it.reversed() }
        val playlistUis = pls.map { PlaylistUi(it.id, it.name, it.photo, PlaylistLogic.visibleCount(it.trackKeys, lib.scanned && !lib.scanFailed) { k -> lib.trackByKey(k) != null }, it.locked) }
        val openedPl = opened?.let { id ->
            pls.firstOrNull { it.id == id }?.let { p ->
                OpenedPlaylist(p.id, p.name, p.photo, p.locked, lib.tracksForKeys(p.trackKeys))
            }
        }
        val favKeys = pls.firstOrNull { it.id == Playlist.FAVORITES_ID }?.trackKeys?.toSet() ?: emptySet()
        LibraryUi(f, q, asc, albums, artists, tracks, lib.tracks.size, lib.scanned, playlistUis, openedPl, favKeys, scanFailed = lib.scanFailed)
    }.state(this, LibraryUi())

    fun setFilter(f: LibFilter) {
        filter.value = f
        if (f != LibFilter.PLAYLISTS) openedId.value = null
    }
    fun setQuery(q: String) { query.value = q }
    fun toggleSort() = ascending.update { !it }

    fun rescan() { app.library.rescan() }
    fun playAlbum(a: Album) = app.player.play(a.tracks, 0, a.title)
    fun playArtist(a: Artist) = app.player.play(a.tracks, 0, a.name)
    /** Rótulo de origem: "/busca:<query>" com busca ativa; "/all_tracks" sem busca; [label] força outro (ex.: playlist). */
    fun playTrack(list: List<Track>, i: Int, label: String? = null) =
        app.player.play(list, i, label ?: trackSourceLabel(query.value))

    // ---- playlists
    fun createPlaylist(name: String, photo: Uri?) = viewModelScope.launch {
        app.playlists.create(name, photo?.let { app.overrides.savePlaylistPhoto(it) })
    }
    fun renamePlaylist(id: String, name: String) = app.playlists.rename(id, name)
    fun deletePlaylist(id: String) {
        app.playlists.delete(id)
        if (openedId.value == id) openedId.value = null
    }
    fun setPlaylistPhoto(id: String, photo: Uri) = viewModelScope.launch {
        app.playlists.setPhoto(id, app.overrides.savePlaylistPhoto(photo))
    }
    fun openPlaylist(id: String) { openedId.value = id }
    fun closePlaylist() { openedId.value = null }
    fun playPlaylist(id: String) {
        val p = app.playlists.playlists.value.firstOrNull { it.id == id } ?: return
        val tracks = app.library.state.value.tracksForKeys(p.trackKeys)
        if (tracks.isNotEmpty()) app.player.play(tracks, 0, "/" + p.name.lowercase())
    }
    fun addToPlaylist(playlistId: String, key: String) = app.playlists.addTrack(playlistId, key)
    fun removeFromPlaylist(playlistId: String, key: String) = app.playlists.removeTrack(playlistId, key)
    fun toggleFavorite(key: String) = app.playlists.toggleFavorite(key)

    // ---- editar faixa (overrides só do MPX)
    fun editTitle(key: String, title: String?) = app.overrides.setTitle(key, title)
    fun editCover(key: String, photo: Uri) = viewModelScope.launch { app.overrides.setCover(key, photo) }
    fun clearCover(key: String) = app.overrides.clearCover(key)
    fun editLyrics(track: Track, text: String) = viewModelScope.launch {
        app.lyrics.save(track, text)
        app.lyrics.invalidate()
    }

    // ---- excluir faixa (apaga o arquivo; UI lança o IntentSender)
    private val _deleteRequests = MutableSharedFlow<IntentSender>(extraBufferCapacity = 1)
    val deleteRequests: SharedFlow<IntentSender> = _deleteRequests.asSharedFlow()
    private var pendingDeleteKey: String? = null
    private var pendingDeleteId: Long? = null

    fun requestDeleteTrack(track: Track) {
        pendingDeleteKey = track.key
        pendingDeleteId = track.id
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = app.context.contentResolver
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { MediaStore.createDeleteRequest(resolver, listOf(track.uri)).intentSender }
                    .onSuccess { _deleteRequests.emit(it) }
                    .onFailure { cancelDelete() }
            } else {
                try {
                    resolver.delete(track.uri, null, null)
                    onDeleteConfirmed()
                } catch (e: RecoverableSecurityException) {
                    _deleteRequests.emit(e.userAction.actionIntent.intentSender)
                } catch (_: Exception) {
                    cancelDelete()
                }
            }
        }
    }

    fun onDeleteConfirmed() {
        val key = pendingDeleteKey ?: return
        pendingDeleteKey = null
        // A1/A2: a faixa apagada sai também da fila do player (antes ficava e desalinhava/travava).
        pendingDeleteId?.let { id -> viewModelScope.launch(Dispatchers.Main) { app.player.removeIds(setOf(id)) } }
        pendingDeleteId = null
        app.playlists.purgeKey(key)
        app.library.rescan()
    }

    fun cancelDelete() { pendingDeleteKey = null; pendingDeleteId = null }
}
