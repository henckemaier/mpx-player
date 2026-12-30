package com.mpx.player.ui.screens

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mpx.player.model.Album
import com.mpx.player.model.Artist
import com.mpx.player.model.Track
import com.mpx.player.ui.LibFilter
import com.mpx.player.ui.LibraryUi
import com.mpx.player.ui.LibraryViewModel
import com.mpx.player.ui.albumMeta
import com.mpx.player.ui.albumSubtitle
import com.mpx.player.ui.albumYear
import com.mpx.player.ui.OpenedPlaylist
import com.mpx.player.ui.PlayerUi
import com.mpx.player.ui.PlaylistUi
import com.mpx.player.ui.components.Cover
import com.mpx.player.ui.components.DashedDivider
import com.mpx.player.ui.components.IconButton
import com.mpx.player.ui.components.MpxIcons
import com.mpx.player.ui.components.PlaylistCover
import com.mpx.player.ui.components.TextButton
import com.mpx.player.ui.components.TouchBox
import com.mpx.player.ui.components.UndoBar
import com.mpx.player.ui.components.UndoUi
import com.mpx.player.ui.components.minTouch
import com.mpx.player.ui.components.Txt
import com.mpx.player.ui.components.formatTime
import com.mpx.player.ui.components.frame
import com.mpx.player.ui.components.tap
import com.mpx.player.ui.theme.Mpx

@Composable
fun LibraryScreen(
    ui: LibraryUi,
    player: PlayerUi,
    vm: LibraryViewModel,
    mini: MiniPlayerActions,
    undo: UndoUi,
    onOpenPlayer: () -> Unit,
) {
    val c = Mpx.colors
    var dialog by remember { mutableStateOf<LibDialog?>(null) }

    // Lança o diálogo do sistema para excluir o arquivo (Android 11+).
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) vm.onDeleteConfirmed() else vm.cancelDelete()
    }
    LaunchedEffect(Unit) {
        vm.deleteRequests.collect { deleteLauncher.launch(IntentSenderRequest.Builder(it).build()) }
    }

    // Voltar com uma playlist aberta fecha a playlist (antes de sair da aba LIB).
    BackHandler(enabled = ui.filter == LibFilter.PLAYLISTS && ui.opened != null) { vm.closePlaylist() }

    // Voltar com um álbum aberto fecha o detalhe do álbum.
    BackHandler(enabled = ui.filter == LibFilter.ALBUNS && ui.openedAlbum != null) { vm.closeAlbum() }

    // M4-1: em paisagem, com um detalhe (álbum/playlist) aberto, busca e filtros saem para a lista caber.
    val detailOpen = (ui.filter == LibFilter.ALBUNS && ui.openedAlbum != null) ||
        (ui.filter == LibFilter.PLAYLISTS && ui.opened != null)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!(Mpx.landscape && detailOpen)) {
            SearchRow(ui, vm)
            FilterRow(ui.filter, vm::setFilter)
        }

        Box(Modifier.weight(1f)) {
            when {
                !ui.scanned -> Txt("> INDEXANDO /music ...", size = 12.sp, color = c.dim)
                ui.filter == LibFilter.ALBUNS && ui.openedAlbum != null ->
                    AlbumDetail(
                        ui.openedAlbum, player.current?.id,
                        onBack = vm::closeAlbum,
                        onPlayInOrder = { vm.playAlbumInOrder(ui.openedAlbum); onOpenPlayer() },
                        onPlayShuffled = { vm.playAlbumShuffled(ui.openedAlbum); onOpenPlayer() },
                        onPlayTrack = { i -> vm.playTrack(ui.openedAlbum.tracks, i, ui.openedAlbum.title); onOpenPlayer() },
                        onLong = { dialog = LibDialog.TrackMenu(it) },
                    )
                ui.filter == LibFilter.PLAYLISTS && ui.opened != null ->
                    PlaylistDetail(
                        ui.opened, player.current?.id,
                        onBack = vm::closePlaylist,
                        onPlayInOrder = { vm.playPlaylistInOrder(ui.opened.id); onOpenPlayer() },
                        onPlayShuffled = { vm.playPlaylistShuffled(ui.opened.id); onOpenPlayer() },
                        onPlayTrack = { list, i -> vm.playTrack(list, i, "/" + ui.opened.name.lowercase()); onOpenPlayer() },
                        onRemove = { key -> vm.removeFromPlaylist(ui.opened.id, key) },
                        onLong = { dialog = LibDialog.TrackMenu(it) },
                        onEditPhoto = { dialog = LibDialog.EditPlaylist(ui.opened.id, ui.opened.name, ui.opened.photo, ui.opened.locked) },
                    )
                ui.filter == LibFilter.PLAYLISTS -> {
                    val shown = ui.playlists.filter { ui.query.isBlank() || it.name.contains(ui.query.trim(), true) }
                        .let { if (ui.ascending) it else it.reversed() }
                    if (shown.isEmpty() && ui.query.isNotBlank()) NoResults(ui.query) { vm.setQuery("") }
                    else PlaylistGrid(shown, onOpen = vm::openPlaylist, onNew = { dialog = LibDialog.CreatePlaylist })
                }
                ui.scanFailed && ui.totalFiles == 0 -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Txt("> ERRO NO SCAN", size = 12.sp)
                    Txt("NÃO FOI POSSÍVEL LER A BIBLIOTECA.", size = 11.sp, color = c.dim, maxLines = 2)
                    TextButton("[ > ESCANEAR DE NOVO ]", Modifier.fillMaxWidth().height(48.dp), onClick = vm::rescan)
                }
                ui.totalFiles == 0 -> Column {
                    Txt("> 0 FILES", size = 12.sp)
                    Txt("NENHUM ÁUDIO ENCONTRADO NO APARELHO.", size = 11.sp, color = c.dim, maxLines = 2)
                }
                ui.query.isNotBlank() && when (ui.filter) {
                    LibFilter.ALBUNS -> ui.albums.isEmpty()
                    LibFilter.ARTISTAS -> ui.artists.isEmpty()
                    else -> ui.tracks.isEmpty()
                } -> NoResults(ui.query) { vm.setQuery("") }
                ui.filter == LibFilter.ALBUNS -> AlbumGrid(ui.albums, player.current?.albumId, onLong = { dialog = LibDialog.TracksMenu(it.title, it.tracks) }) { vm.openAlbum(it) }
                ui.filter == LibFilter.ARTISTAS -> ArtistList(ui.artists, onLong = { dialog = LibDialog.TracksMenu(it.name, it.tracks) }) { vm.playArtist(it); onOpenPlayer() }
                else -> TrackList(
                    ui.tracks, player.current?.id, ui.favoriteKeys,
                    onPlay = { i -> vm.playTrack(ui.tracks, i); onOpenPlayer() },
                    onLong = { dialog = LibDialog.TrackMenu(it) },
                )
            }
        }

        UndoBar(undo)
        if (player.queue.isNotEmpty()) player.current?.let { t -> MiniPlayer(t, player.isPlaying, mini, onOpenPlayer) }
    }

    LibraryDialogs(dialog, ui.playlists, vm, onDismiss = { dialog = null }, onEditTrack = { dialog = LibDialog.EditTrack(it) })
}

/** Ações do mini-player do rodapé da LIB (vêm do PlayerViewModel). */
data class MiniPlayerActions(val previous: () -> Unit, val toggle: () -> Unit, val next: () -> Unit)

/** Mini-player: "▶ TÍTULO — ARTISTA" (toque abre PLAY) + anterior / tocar-pausar / próxima, 48dp cada. */
@Composable
private fun MiniPlayer(t: Track, playing: Boolean, a: MiniPlayerActions, onOpenPlayer: () -> Unit) {
    val c = Mpx.colors
    // N-7: 48 dp REAIS (a UI é escalada em paisagem/telas pequenas).
    val t48 = Mpx.touchDp(48.dp)
    Row(Modifier.fillMaxWidth().height(t48).background(c.accent), verticalAlignment = Alignment.CenterVertically) {
        Txt(
            "${if (playing) "▶" else "‖"} ${t.title.uppercase()} — ${t.artist.uppercase()}",
            Modifier.weight(1f).fillMaxHeight().tap(onClick = onOpenPlayer).padding(horizontal = 10.dp).wrapContentHeight(Alignment.CenterVertically),
            size = 12.sp, color = c.onAccent,
        )
        val b = Modifier.width(t48).fillMaxHeight()
        IconButton(MpxIcons.Prev, "Anterior", b, filled = true, border = c.accent, iconSize = 20.dp, onClick = a.previous)
        IconButton(
            if (playing) MpxIcons.Pause else MpxIcons.Play, if (playing) "Pausar" else "Tocar", b,
            filled = true, border = c.accent, iconSize = 20.dp, onClick = a.toggle,
        )
        IconButton(MpxIcons.Next, "Próxima", b, filled = true, border = c.accent, iconSize = 20.dp, onClick = a.next)
    }
}

/** Par de botões TOCAR (ordem, shuffle desligado) / ALEATÓRIO (shuffle ligado), 48dp. */
@Composable
private fun PlayModeButtons(onInOrder: () -> Unit, onShuffled: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        // N-2: 48 dp REAIS mesmo com a UI encolhida (paisagem/telas pequenas).
        val h = Mpx.touchDp(48.dp)
        TextButton("▶ TOCAR", Modifier.weight(1f).height(h), filled = true, onClick = onInOrder)
        TextButton("⤮ ALEATÓRIO", Modifier.weight(1f).height(h), onClick = onShuffled)
    }
}

/**
 * Moldura dos detalhes de álbum e playlist. Retrato: VOLTAR, cabeçalho, botões e a lista embaixo
 * (proto 6). Paisagem (M4-1): cabeçalho e botões numa coluna rolável à esquerda e a lista à direita,
 * para a lista nunca sumir e os botões manterem 48 dp.
 */
@Composable
private fun DetailScaffold(
    onBack: () -> Unit,
    header: @Composable () -> Unit,
    buttons: (@Composable () -> Unit)?,
    list: @Composable (Modifier) -> Unit,
) {
    // N-7: VOLTAR com 48 dp REAIS.
    val back = @Composable { TextButton("< VOLTAR", Modifier.height(Mpx.touchDp(48.dp)), size = 11.sp, onClick = onBack) }
    if (Mpx.landscape) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(
                Modifier.weight(0.42f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                back()
                header()
                buttons?.invoke()
            }
            list(Modifier.weight(0.58f).fillMaxHeight())
        }
    } else {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            back()
            header()
            buttons?.invoke()
            list(Modifier.weight(1f).fillMaxWidth())
        }
    }
}

/** Detalhe do álbum (LIB > ÁLBUNS): cabeçalho, TOCAR/ALEATÓRIO e a lista numerada de faixas. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumDetail(
    a: Album,
    playingId: Long?,
    onBack: () -> Unit,
    onPlayInOrder: () -> Unit,
    onPlayShuffled: () -> Unit,
    onPlayTrack: (Int) -> Unit,
    onLong: (Track) -> Unit,
) {
    val c = Mpx.colors
    DetailScaffold(
        onBack = onBack,
        header = {
            Row(Modifier.fillMaxWidth().frame().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(a.tracks.firstOrNull(), Modifier.size(92.dp).frame(c.accent))
                Column(Modifier.heightIn(min = 92.dp).weight(1f), verticalArrangement = Arrangement.SpaceBetween) {
                    Txt(a.title.uppercase(), size = 26.sp, display = true, lineHeight = 26.sp, maxLines = 2)
                    Column {
                        Txt(albumSubtitle(a.artist, albumYear(a.tracks)), size = 11.sp, color = c.dim, lineHeight = 16.sp)
                        Txt(albumMeta(a.tracks.size, a.durationMs), size = 11.sp, color = c.dim, lineHeight = 16.sp)
                    }
                }
            }
        },
        buttons = { PlayModeButtons(onPlayInOrder, onPlayShuffled) },
    ) { listModifier ->
        LazyColumn(listModifier.frame()) {
            itemsIndexed(a.tracks, key = { i, t -> "$i:${t.id}" }) { i, t ->
                val playing = t.id == playingId
                val fg = if (playing) c.onAccent else c.accent
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .background(if (playing) c.accent else c.bg)
                        .combinedClickable(role = Role.Button, onClick = { onPlayTrack(i) }, onLongClickLabel = "Abrir menu da faixa", onLongClick = { onLong(t) })
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Txt("%02d".format(i + 1), Modifier.width(34.dp), size = 12.sp, color = fg)
                    Txt((if (playing) "▶ " else "") + t.title.uppercase(), Modifier.weight(1f), size = 12.sp, color = fg)
                    Txt(formatTime(t.durationMs), Modifier.width(52.dp), size = 12.sp, color = fg, align = TextAlign.End)
                }
                DashedDivider()
            }
        }
    }
}

/** Busca sem resultado: diz o que foi procurado e oferece sair do beco sem saída. */
@Composable
private fun NoResults(query: String, onClear: () -> Unit) {
    val c = Mpx.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Txt("> NENHUM RESULTADO PARA \"${query.trim()}\"", size = 12.sp, color = c.dim, maxLines = 3, lineHeight = 18.sp)
        TextButton("[ > LIMPAR BUSCA ]", Modifier.fillMaxWidth().height(48.dp), onClick = onClear)
    }
}

@Composable
private fun SearchRow(ui: LibraryUi, vm: LibraryViewModel) {
    val c = Mpx.colors
    Row(
        Modifier.fillMaxWidth().height(48.dp).frame(c.accent).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Txt("C:\\>", size = 13.sp)
        Box(Modifier.weight(1f)) {
            if (ui.query.isEmpty()) Txt("grep -i \"nome\"", size = 13.sp, color = c.dim)
            BasicTextField(
                value = ui.query,
                onValueChange = vm::setQuery,
                singleLine = true,
                textStyle = TextStyle(color = c.accent, fontSize = 13.sp, fontFamily = Mpx.style.mono),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (ui.query.isNotEmpty()) Txt("[X]", Modifier.tap { vm.setQuery("") }.minTouch(), size = 13.sp)
        Txt(if (ui.ascending) "A-Z" else "Z-A", Modifier.tap(onClick = vm::toggleSort).minTouch(), size = 12.sp, color = c.dim)
    }
}

@Composable
private fun FilterRow(current: LibFilter, onPick: (LibFilter) -> Unit) {
    val c = Mpx.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        LibFilter.entries.forEach { f ->
            TouchBox({ onPick(f) }, Modifier.weight(1f)) {
                TextButton(
                    f.label(), Modifier.fillMaxWidth().height(32.dp), filled = current == f, size = 10.sp,
                    border = if (current == f) c.accent else c.line,
                ) { onPick(f) }
            }
        }
    }
}

private fun LibFilter.label() = when (this) {
    LibFilter.PLAYLISTS -> "PLAYLISTS"
    LibFilter.ALBUNS -> "ÁLBUNS"
    LibFilter.ARTISTAS -> "ARTISTAS"
    LibFilter.FAIXAS -> "FAIXAS"
}

// ---------------------------------------------------------------- PLAYLISTS

@Composable
private fun PlaylistGrid(playlists: List<PlaylistUi>, onOpen: (String) -> Unit, onNew: () -> Unit) {
    val c = Mpx.colors
    LazyVerticalGrid(
        columns = GridCells.Fixed(if (Mpx.landscape) 4 else 2),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 4.dp),
    ) {
        item {
            Column(
                Modifier.frame(c.line).tap(onClick = onNew).padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(Modifier.fillMaxWidth().height(112.dp).frame(c.line), contentAlignment = Alignment.Center) {
                    Image(MpxIcons.Plus, null, Modifier.size(40.dp), colorFilter = ColorFilter.tint(c.accent))
                }
                Txt("NOVA PLAYLIST", size = 20.sp, display = true, lineHeight = 20.sp)
                Txt("CRIAR", size = 10.sp, color = c.dim)
            }
        }
        items(playlists, key = { it.id }) { p ->
            Column(
                Modifier.frame(c.line).tap { onOpen(p.id) }.padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PlaylistCover(p.photo, p.name, Modifier.fillMaxWidth().height(112.dp))
                Txt((if (p.locked) "♥ " else "") + p.name.uppercase(), size = 20.sp, display = true, lineHeight = 20.sp)
                Txt("${p.count} TRK" + if (p.readOnly) " · AUTO" else "", size = 10.sp, color = c.dim)
            }
        }
    }
}

@Composable
private fun PlaylistDetail(
    pl: OpenedPlaylist,
    playingId: Long?,
    onBack: () -> Unit,
    onPlayInOrder: () -> Unit,
    onPlayShuffled: () -> Unit,
    onPlayTrack: (List<Track>, Int) -> Unit,
    onRemove: (String) -> Unit,
    onLong: (Track) -> Unit,
    onEditPhoto: () -> Unit,
) {
    val c = Mpx.colors
    DetailScaffold(
        onBack = onBack,
        header = {
            Row(Modifier.fillMaxWidth().frame().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // N-3: a arte não pode vazar sobre o texto ao lado.
                // Só-leitura (recente): capa não editável.
                val coverMod = Modifier.size(92.dp).clipToBounds().frame(c.accent).let { if (pl.readOnly) it else it.tap(onClick = onEditPhoto) }
                PlaylistCover(pl.photo, pl.name, coverMod)
                Column(Modifier.heightIn(min = 92.dp).weight(1f), verticalArrangement = Arrangement.SpaceBetween) {
                    Txt((if (pl.locked) "♥ " else "") + pl.name.uppercase(), size = 26.sp, display = true, lineHeight = 26.sp, maxLines = 2)
                    Txt("${pl.tracks.size} FAIXAS" + if (pl.readOnly) " · AUTO" else "", size = 11.sp, color = c.dim)
                }
            }
        },
        buttons = if (pl.tracks.isNotEmpty()) ({ PlayModeButtons(onPlayInOrder, onPlayShuffled) }) else null,
    ) { listModifier ->
        if (pl.tracks.isEmpty()) {
            val emptyMsg = if (pl.readOnly) "> NENHUMA FAIXA ADICIONADA RECENTEMENTE."
            else "> PLAYLIST VAZIA. USE O TOQUE LONGO EM FAIXAS PARA ADICIONAR."
            Txt(emptyMsg, listModifier, size = 11.sp, color = c.dim, maxLines = 3)
        } else {
            LazyColumn(listModifier.frame()) {
                itemsIndexed(pl.tracks, key = { _, t -> t.key }) { i, t ->
                    TrackRow(
                        t, t.id == playingId, favorite = false,
                        onPlay = { onPlayTrack(pl.tracks, i) },
                        onLong = { onLong(t) },
                        // Só-leitura (recente): sem remover; mostra a duração padrão.
                        trailing = if (pl.readOnly) null
                        else ({ Txt("[—]", Modifier.tap { onRemove(t.key) }.minTouch().padding(start = 8.dp), size = 12.sp, color = c.dim) }),
                    )
                    DashedDivider()
                }
            }
        }
    }
}

// ---------------------------------------------------------------- ÁLBUNS / ARTISTAS

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumGrid(albums: List<Album>, playingAlbum: Long?, onLong: (Album) -> Unit, onPlay: (Album) -> Unit) {
    val c = Mpx.colors
    LazyVerticalGrid(
        columns = GridCells.Fixed(if (Mpx.landscape) 4 else 2),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 4.dp),
    ) {
        items(albums, key = { it.id }) { a ->
            val playing = a.id == playingAlbum
            Column(
                Modifier.frame(if (playing) c.accent else c.line).combinedClickable(role = Role.Button, onClick = { onPlay(a) }, onLongClickLabel = "Abrir menu", onLongClick = { onLong(a) }).padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box {
                    Cover(a.tracks.firstOrNull(), Modifier.fillMaxWidth().height(112.dp))
                    if (playing) Txt("▶ PLAY", Modifier.padding(4.dp).background(c.accent).padding(horizontal = 4.dp), size = 10.sp, color = c.onAccent)
                }
                Txt(a.title.uppercase(), size = 20.sp, display = true, lineHeight = 20.sp)
                Txt("${a.artist.uppercase()} · ${a.tracks.size} TRK", size = 10.sp, color = c.dim)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ArtistList(artists: List<Artist>, onLong: (Artist) -> Unit, onPlay: (Artist) -> Unit) {
    val c = Mpx.colors
    LazyColumn(Modifier.fillMaxSize().frame()) {
        items(artists, key = { it.name }) { a ->
            Row(
                Modifier.fillMaxWidth().height(52.dp).combinedClickable(role = Role.Button, onClick = { onPlay(a) }, onLongClickLabel = "Abrir menu", onLongClick = { onLong(a) }).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Txt(a.name.uppercase(), size = 20.sp, display = true)
                    Txt("${a.albumCount} ALB · ${a.tracks.size} TRK", size = 10.sp, color = c.dim)
                }
                Txt("▶", size = 14.sp)
            }
            DashedDivider()
        }
    }
}

// ---------------------------------------------------------------- FAIXAS

@Composable
private fun TrackList(
    tracks: List<Track>,
    playingId: Long?,
    favoriteKeys: Set<String>,
    onPlay: (Int) -> Unit,
    onLong: (Track) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize().frame()) {
        itemsIndexed(tracks, key = { _, t -> t.id }) { i, t ->
            TrackRow(t, t.id == playingId, favorite = t.key in favoriteKeys, onPlay = { onPlay(i) }, onLong = { onLong(t) })
            DashedDivider()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackRow(
    t: Track,
    playing: Boolean,
    favorite: Boolean,
    onPlay: () -> Unit,
    onLong: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Mpx.colors
    val fg = if (playing) c.onAccent else c.accent
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(if (playing) c.accent else c.bg)
            .combinedClickable(role = Role.Button, onClick = onPlay, onLongClickLabel = "Abrir menu da faixa", onLongClick = onLong)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Txt((if (playing) "▶ " else "") + t.title.uppercase(), size = 12.sp, color = fg)
            Txt("${t.artist.uppercase()} · ${t.album.uppercase()}", size = 10.sp, color = if (playing) c.onAccent else c.dim)
        }
        if (favorite) Image(MpxIcons.BookmarkOn, null, Modifier.size(12.dp).padding(start = 4.dp), colorFilter = ColorFilter.tint(fg))
        if (trailing != null) trailing()
        else Txt(formatTime(t.durationMs), Modifier.width(52.dp), size = 12.sp, color = fg, align = TextAlign.End)
    }
}
