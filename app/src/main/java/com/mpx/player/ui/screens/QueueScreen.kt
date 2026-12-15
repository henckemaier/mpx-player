package com.mpx.player.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mpx.player.playback.RepeatMode
import com.mpx.player.ui.PlayerUi
import com.mpx.player.ui.PlaylistUi
import com.mpx.player.ui.QueueEntry
import com.mpx.player.ui.QueueKind
import com.mpx.player.ui.QueueRow
import com.mpx.player.ui.buildQueueRows
import com.mpx.player.ui.components.DashedDivider
import com.mpx.player.ui.components.InvertedBar
import com.mpx.player.ui.components.MpxIcons
import com.mpx.player.ui.components.TextButton
import com.mpx.player.ui.components.Txt
import com.mpx.player.ui.components.UndoBar
import com.mpx.player.ui.components.UndoUi
import com.mpx.player.ui.components.formatTime
import com.mpx.player.ui.components.frame
import com.mpx.player.ui.components.tap
import com.mpx.player.ui.dragRange
import com.mpx.player.ui.dragTarget
import com.mpx.player.ui.queueHeaderLine
import com.mpx.player.ui.queueKeys
import com.mpx.player.ui.queueRowKey
import com.mpx.player.ui.stepTarget
import com.mpx.player.ui.theme.Mpx
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.compose.runtime.withFrameNanos
import kotlin.math.roundToInt

data class QueueActions(
    val pick: (Int) -> Unit,
    val shuffle: () -> Unit,
    val clear: () -> Unit,
    val play: () -> Unit,
    val openLibrary: () -> Unit,
    /** A11 (proto 5): retoma a última fila salva. */
    val resume: () -> Unit = {},
    /** M3: [×], deslizar p/ esquerda e menu REMOVER (índice = índice do player). */
    val remove: (Int) -> Unit = {},
    /** M3: soltar o arraste / "mover para cima/baixo" (índices do player). */
    val move: (from: Int, to: Int) -> Unit = { _, _ -> },
    /** M3: menu TOCAR A SEGUIR / IR PARA O TOPO. */
    val moveToNext: (Int) -> Unit = {},
    /** M3: ADICIONAR A PLAYLIST do menu da faixa. */
    val addToPlaylist: (playlistId: String, trackKey: String) -> Unit = { _, _ -> },
)

private val RowH = 56.dp

@Composable
fun QueueScreen(ui: PlayerUi, actions: QueueActions, undo: UndoUi, playlists: List<PlaylistUi>) {
    val listState = rememberLazyListState()
    var playedExpanded by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf<MenuTarget?>(null) }
    val rows = remember(ui.index, ui.queue.size, ui.cycleSize, playedExpanded) {
        buildQueueRows(ui.index, ui.queue.size, ui.cycleSize, playedExpanded)
    }
    LaunchedEffect(ui.index) {
        // Deixa a faixa AGORA (e o cabeçalho de JÁ TOCADAS acima dela) visível.
        val pos = rows.indexOfFirst { it is QueueRow.Track && it.kind == QueueKind.NOW }
        if (pos > 0) listState.animateScrollToItem((pos - 1).coerceAtLeast(0))
    }
    if (ui.queue.isEmpty()) {
        QueueEmpty(actions.openLibrary, actions.resume)
        return
    }
    val list: @Composable (Modifier) -> Unit = { m ->
        QueueList(m, ui, rows, listState, actions, playedExpanded, { playedExpanded = !playedExpanded }) { i ->
            ui.queue.getOrNull(i)?.let { menu = MenuTarget(i, it.id) }
        }
    }
    if (Mpx.landscape) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(0.4f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                QueueHeaderCompact(ui)
                Spacer(Modifier.weight(1f))
                UndoBar(undo)
                QueueTotals(ui)
                QueueButtons(ui, actions)
            }
            list(Modifier.weight(0.6f).fillMaxHeight())
        }
    } else {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            QueueHeaderCompact(ui)
            list(Modifier.weight(1f))
            UndoBar(undo)
            QueueTotals(ui)
            QueueButtons(ui, actions)
        }
    }
    menu?.let { t ->
        val entry = ui.queue.getOrNull(t.index)
        if (entry == null || entry.id != t.id) menu = null
        else QueueMenu(t.index, entry, t.index == ui.index, t.index == ui.index + 1, playlists, actions) { menu = null }
    }
}

private data class MenuTarget(val index: Int, val id: Long)

/** Cabeçalho do proto 3: "AGORA: TÍTULO" + "FILA: n FAIXAS · SHUFFLE ON · REPEAT ALL" (estados reais). */
@Composable
private fun QueueHeaderCompact(ui: PlayerUi) {
    val c = Mpx.colors
    Column(Modifier.fillMaxWidth().frame().padding(horizontal = 10.dp, vertical = 8.dp)) {
        Txt("AGORA: ${ui.current?.title?.uppercase() ?: "---"}", size = 12.sp, lineHeight = 17.sp)
        Txt(queueHeaderLine(ui.cycleSize, ui.shuffle, ui.repeat), size = 11.sp, color = c.dim, lineHeight = 17.sp)
    }
}

/** Fila vazia: aponta o caminho para a biblioteca em vez de um beco sem saída. */
@Composable
private fun QueueEmpty(onOpenLibrary: () -> Unit, onResume: () -> Unit) {
    val c = Mpx.colors
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        InvertedBar("> DIR /QUEUE", "0 FILES", glow = false)
        Column(Modifier.fillMaxWidth().frame().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Txt("> FILA VAZIA.", size = 13.sp, lineHeight = 19.sp)
            Txt("ESCOLHA ÁLBUM, ARTISTA OU FAIXA EM LIB.", size = 11.sp, color = c.dim, maxLines = 2, lineHeight = 17.sp)
            TextButton("[ > IR PARA BIBLIOTECA ]", Modifier.fillMaxWidth().height(48.dp), onClick = onOpenLibrary)
            TextButton("[ > RETOMAR ÚLTIMA FILA ]", Modifier.fillMaxWidth().height(48.dp), onClick = onResume)
        }
    }
}

// ---------------------------------------------------------------- arraste

/** Estado do arraste em curso. Só o que muda por frame é lido em fases de layout/desenho (sem recompor a lista). */
@Stable
private class DragState {
    var active by mutableStateOf(false)
    var from by mutableIntStateOf(-1)
    var key by mutableStateOf<String?>(null)
    var startTop by mutableFloatStateOf(0f)
    var fingerDy by mutableFloatStateOf(0f)
    var fingerY by mutableFloatStateOf(0f)
    var scrolled by mutableFloatStateOf(0f)
    var rowPx = 1f
    var range: IntRange = IntRange.EMPTY

    /** Destino atual (índice do player) enquanto arrasta; -1 fora do arraste. */
    val target: Int
        get() = if (!active) -1 else dragTarget(from, ((fingerDy + scrolled) / rowPx).roundToInt(), range)

    fun begin(from: Int, key: String, top: Float, y: Float, range: IntRange, rowPx: Float) {
        this.from = from; this.key = key; startTop = top; fingerY = y; fingerDy = 0f; scrolled = 0f
        this.range = range; this.rowPx = rowPx; active = true
    }

    fun end() {
        active = false; key = null; from = -1
    }
}

@Composable
private fun QueueList(
    modifier: Modifier,
    ui: PlayerUi,
    rows: List<QueueRow>,
    listState: LazyListState,
    actions: QueueActions,
    playedExpanded: Boolean,
    onTogglePlayed: () -> Unit,
    onMenu: (Int) -> Unit,
) {
    val c = Mpx.colors
    val density = LocalDensity.current
    val rowPx = with(density) { RowH.toPx() }
    val edgePx = with(density) { 56.dp.toPx() }
    val drag = remember { DragState() }
    var viewportH by remember { mutableIntStateOf(0) }
    val keys = remember(ui.queue) { queueKeys(ui.queue.map { it.id }) }
    val rowsNow = rememberUpdatedState(rows)
    val uiNow = rememberUpdatedState(ui)
    val keysNow = rememberUpdatedState(keys)
    val moveNow = rememberUpdatedState(actions.move)

    // Rolagem automática enquanto a alça está perto da borda da lista.
    LaunchedEffect(drag.active) {
        if (!drag.active) return@LaunchedEffect
        while (isActive) {
            withFrameNanos { }
            val y = drag.fingerY
            val h = viewportH.toFloat()
            val v = when {
                y < edgePx -> -((edgePx - y) / edgePx).coerceIn(0f, 1f) * 24f
                y > h - edgePx -> ((y - (h - edgePx)) / edgePx).coerceIn(0f, 1f) * 24f
                else -> 0f
            }
            if (v != 0f) drag.scrolled += listState.scrollBy(v)
        }
    }

    Box(
        modifier
            .fillMaxWidth()
            .frame()
            .onSizeChanged { viewportH = it.height }
            // Arraste pela alça ⠿ tratado aqui, no contêiner (passe Initial), porque a linha pode sair da
            // composição ao rolar durante o arraste; o que se vê arrastando é uma cópia desenhada por cima.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val handle = 48.dp.toPx()
                    if (down.position.x < size.width - 2 * handle || down.position.x > size.width - handle) return@awaitEachGesture
                    val info = listState.layoutInfo.visibleItemsInfo
                        .firstOrNull { down.position.y >= it.offset && down.position.y < it.offset + it.size }
                        ?: return@awaitEachGesture
                    val row = rowsNow.value.getOrNull(info.index) as? QueueRow.Track ?: return@awaitEachGesture
                    val u = uiNow.value
                    val range = dragRange(row.index, u.index, u.queue.size, u.cycleSize)
                    if (range.isEmpty()) return@awaitEachGesture
                    down.consume()
                    drag.begin(row.index, queueRowKey(row, keysNow.value), info.offset.toFloat(), down.position.y, range, rowPx)
                    var commit = false
                    try {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            drag.fingerDy += ch.position.y - ch.previousPosition.y
                            drag.fingerY = ch.position.y
                            ch.consume()
                            if (!ch.pressed) {
                                commit = true
                                break
                            }
                        }
                    } finally {
                        val from = drag.from
                        val to = drag.target
                        drag.end()
                        if (commit && to >= 0 && to != from) moveNow.value(from, to)
                    }
                }
            },
    ) {
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            items(rows, key = { queueRowKey(it, keys) }, contentType = { it::class }) { row ->
                when (row) {
                    is QueueRow.PlayedHeader -> PlayedHeader(row, onTogglePlayed)
                    is QueueRow.Divider -> SectionDivider(row)
                    is QueueRow.Track -> {
                        val u = uiNow.value
                        val i = row.index
                        val entry = u.queue.getOrNull(i) ?: return@items
                        val range = dragRange(i, u.index, u.queue.size, u.cycleSize)
                        val up = stepTarget(i, -1, range)?.let { to -> { actions.move(i, to) } }
                        val down = stepTarget(i, 1, range)?.let { to -> { actions.move(i, to) } }
                        QueueTrackRow(
                            i = i, kind = row.kind, entry = entry,
                            ordinal = when (row.kind) {
                                QueueKind.PLAYED -> i + 1
                                QueueKind.UP_NEXT -> i - u.index
                                QueueKind.NEXT_LAP -> i - u.cycleSize + 1
                                QueueKind.NOW -> 0
                            },
                            // No REPEAT ONE não há "próxima" (L1).
                            isNext = u.repeat != RepeatMode.ONE && i == u.nextIndex && i != u.index,
                            key = queueRowKey(row, keys), drag = drag,
                            pick = { actions.pick(i) }, menu = { onMenu(i) }, remove = { actions.remove(i) },
                            moveUp = up, moveDown = down,
                        )
                        DashedDivider()
                    }
                }
            }
        }
        if (drag.active) {
            val i = drag.from
            val u = ui
            val entry = u.queue.getOrNull(i)
            if (entry != null) {
                Box(
                    Modifier
                        .offset {
                            val maxY = (viewportH - rowPx).coerceAtLeast(0f)
                            IntOffset(0, (drag.startTop + drag.fingerDy).coerceIn(0f, maxY).roundToInt())
                        }
                        .fillMaxWidth()
                        .height(RowH)
                        .background(c.bg)
                        .frame(c.accent),
                ) {
                    QueueTrackRow(
                        i = i, kind = if (i >= u.cycleSize) QueueKind.NEXT_LAP else QueueKind.UP_NEXT, entry = entry,
                        ordinal = if (i >= u.cycleSize) i - u.cycleSize + 1 else i - u.index,
                        isNext = false, key = "", drag = drag,
                        pick = {}, menu = {}, remove = {}, moveUp = null, moveDown = null, inert = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayedHeader(row: QueueRow.PlayedHeader, onToggle: () -> Unit) {
    Txt(
        "${if (row.expanded) "▾" else "▸"} JÁ TOCADAS (${row.count})",
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .tap(onClick = onToggle)
            .semantics { stateDescription = if (row.expanded) "Expandido" else "Recolhido" }
            .padding(horizontal = 10.dp)
            .wrapCenter(),
        size = 12.sp, color = Mpx.colors.dim,
    )
    DashedDivider()
}

@Composable
private fun SectionDivider(row: QueueRow.Divider) {
    Txt(
        "── ${row.label} (${row.count}) ──", Modifier.fillMaxWidth().padding(vertical = 6.dp),
        size = 10.sp, color = Mpx.colors.dim, align = TextAlign.Center,
    )
}

/** Centraliza o texto na vertical dentro de uma altura fixa maior que ele. */
private fun Modifier.wrapCenter(): Modifier = this.then(Modifier.wrapContentHeightCenter())

private fun Modifier.wrapContentHeightCenter(): Modifier =
    this.then(androidx.compose.foundation.layout.wrapContentHeight(Alignment.CenterVertically))

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueTrackRow(
    i: Int,
    kind: QueueKind,
    entry: QueueEntry,
    ordinal: Int,
    isNext: Boolean,
    key: String,
    drag: DragState,
    pick: () -> Unit,
    menu: () -> Unit,
    remove: () -> Unit,
    moveUp: (() -> Unit)?,
    moveDown: (() -> Unit)?,
    inert: Boolean = false,
) {
    val c = Mpx.colors
    val tr = entry.track
    val now = kind == QueueKind.NOW
    val editable = kind == QueueKind.UP_NEXT || kind == QueueKind.NEXT_LAP
    val fg = when (kind) {
        QueueKind.NOW -> c.onAccent
        QueueKind.PLAYED -> c.dim
        else -> c.accent
    }
    val title = tr?.title?.uppercase() ?: "<ARQUIVO AUSENTE>"
    val scope = rememberCoroutineScope()
    val swipe = remember(key) { Animatable(0f) }
    var widthPx by remember { mutableFloatStateOf(1f) }
    val removeNow = rememberUpdatedState(remove)

    Row(
        Modifier
            .fillMaxWidth()
            .height(RowH)
            .onSizeChanged { widthPx = it.width.toFloat() }
            .graphicsLayer {
                translationX = swipe.value
                alpha = if (!inert && drag.key == key) 0.3f else 1f
            }
            .background(if (now) c.accent else c.bg)
            .drawBehind {
                if (!inert && drag.active && drag.target == i && drag.from != i) {
                    drawRect(c.accent.copy(alpha = 0.22f))
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val textArea = Modifier.weight(1f).fillMaxHeight()
        Row(
            if (inert) textArea else textArea
                .combinedClickable(
                    role = Role.Button, onClick = pick, onLongClick = menu, onLongClickLabel = "Abrir menu da faixa",
                )
                .then(
                    if (!editable) Modifier else Modifier.pointerInput(key) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (swipe.value < -widthPx * 0.4f) {
                                    scope.launch {
                                        swipe.animateTo(-widthPx)
                                        removeNow.value()
                                        delay(350)
                                        swipe.snapTo(0f)
                                    }
                                } else {
                                    scope.launch { swipe.animateTo(0f) }
                                }
                            },
                            onDragCancel = { scope.launch { swipe.animateTo(0f) } },
                        ) { change, dx ->
                            change.consume()
                            scope.launch { swipe.snapTo((swipe.value + dx).coerceIn(-widthPx, 0f)) }
                        }
                    },
                )
                .padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Txt(
                when {
                    now -> "▶"
                    isNext -> "▸"
                    kind == QueueKind.PLAYED -> "✓"
                    else -> "%02d".format(ordinal)
                },
                Modifier.width(34.dp), size = 12.sp, color = fg,
            )
            Column(Modifier.weight(1f)) {
                Txt(title, size = 12.sp, color = if (tr == null && !now) c.dim else fg, lineHeight = 17.sp)
                if (tr != null) {
                    Txt("${tr.artist.uppercase()} · ${tr.album.uppercase()}", size = 10.sp, color = if (now) c.onAccent else c.dim, lineHeight = 15.sp)
                }
            }
            if (!editable) {
                Txt(
                    if (tr == null) "--:--" else formatTime(tr.durationMs),
                    Modifier.width(52.dp).padding(end = 10.dp), size = 12.sp, color = fg, align = TextAlign.End,
                )
            }
        }
        if (editable) {
            Box(
                Modifier
                    .size(48.dp)
                    .semantics {
                        contentDescription = "Reordenar: $title"
                        customActions = buildList {
                            moveUp?.let { f -> add(CustomAccessibilityAction("Mover para cima") { f(); true }) }
                            moveDown?.let { f -> add(CustomAccessibilityAction("Mover para baixo") { f(); true }) }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Image(MpxIcons.Grip, null, Modifier.size(24.dp), colorFilter = ColorFilter.tint(c.accent))
            }
            Box(
                (if (inert) Modifier else Modifier.tap(onClick = remove))
                    .size(48.dp)
                    .semantics { contentDescription = "Remover: $title" },
                contentAlignment = Alignment.Center,
            ) {
                Image(MpxIcons.Close, null, Modifier.size(18.dp), colorFilter = ColorFilter.tint(c.accent))
            }
        }
    }
}

// ---------------------------------------------------------------- menu da faixa

@Composable
private fun QueueMenu(
    index: Int,
    entry: QueueEntry,
    isNow: Boolean,
    isNextUp: Boolean,
    playlists: List<PlaylistUi>,
    actions: QueueActions,
    onDismiss: () -> Unit,
) {
    val tr = entry.track
    var showPlaylists by remember { mutableStateOf(false) }
    RetroDialog(onDismiss) {
        Txt("> " + (tr?.title?.uppercase() ?: "<ARQUIVO AUSENTE>"), size = 12.sp, maxLines = 2)
        DashedDivider()
        if (!showPlaylists) {
            if (!isNow && !isNextUp) {
                MenuItem("TOCAR A SEGUIR") { actions.moveToNext(index); onDismiss() }
                MenuItem("IR PARA O TOPO") { actions.moveToNext(index); onDismiss() }
            }
            if (tr != null) MenuItem("ADICIONAR A PLAYLIST") { showPlaylists = true }
            if (!isNow) MenuItem("REMOVER") { actions.remove(index); onDismiss() }
            DashedDivider()
            MenuItem("[ FECHAR ]", onClick = onDismiss)
        } else if (tr != null) {
            PlaylistChoices(playlists, { id -> actions.addToPlaylist(id, tr.key); onDismiss() }) { showPlaylists = false }
        }
    }
}

// ---------------------------------------------------------------- rodapé

@Composable
private fun QueueTotals(ui: PlayerUi) {
    val c = Mpx.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Txt("TOTAL ${formatTime(ui.totalMs)}", size = 11.sp, color = c.dim)
        Txt("RESTANTE ${formatTime(ui.remainingMs.coerceAtLeast(0))}", size = 11.sp, color = c.dim)
    }
}

@Composable
private fun QueueButtons(ui: PlayerUi, actions: QueueActions) {
    // CLEAR pede confirmação: 1º toque arma por 3 s, 2º toque dentro do prazo limpa.
    var confirming by remember { mutableStateOf(false) }
    LaunchedEffect(confirming) {
        if (confirming) {
            delay(3_000)
            confirming = false
        }
    }
    Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val m = Modifier.weight(1f).fillMaxHeight()
        // A7: um shuffle só (o do player). Aqui só REEMBARALHAR, e só com ele ligado.
        if (ui.shuffle) TextButton("REEMBARALHAR", m, onClick = actions.shuffle)
        TextButton(if (confirming) "CONFIRMAR?" else "CLEAR", m, filled = confirming) {
            if (confirming) {
                confirming = false
                actions.clear()
            } else {
                confirming = true
            }
        }
        TextButton(if (ui.isPlaying) "▶ PLAYING" else "▶ PLAY", m, filled = true, onClick = actions.play)
    }
}
