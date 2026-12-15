package com.mpx.player.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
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
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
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
import com.mpx.player.ui.queueNumber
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
    val resume: (() -> Unit)? = null,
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
fun QueueScreen(ui: PlayerUi, actions: QueueActions, undo: UndoUi, playlists: List<PlaylistUi>, position: State<Long>) {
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
                QueueTotals(ui, position)
                QueueButtons(ui, actions)
            }
            list(Modifier.weight(0.6f).fillMaxHeight())
        }
    } else {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            QueueHeaderCompact(ui)
            list(Modifier.weight(1f))
            UndoBar(undo)
            QueueTotals(ui, position)
            QueueButtons(ui, actions)
        }
    }
    menu?.let { t ->
        val entry = ui.queue.getOrNull(t.index)
        if (entry == null || entry.id != t.id) menu = null
        else QueueMenu(t.index, entry, t.index == ui.index, t.index == ui.index + 1, t.index >= ui.cycleSize, playlists, actions) { menu = null }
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
private fun QueueEmpty(onOpenLibrary: () -> Unit, onResume: (() -> Unit)?) {
    val c = Mpx.colors
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        InvertedBar("> DIR /QUEUE", "0 FILES", glow = false)
        Column(Modifier.fillMaxWidth().frame().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Txt("> FILA VAZIA.", size = 13.sp, lineHeight = 19.sp)
            Txt("ESCOLHA ÁLBUM, ARTISTA OU FAIXA EM LIB.", size = 11.sp, color = c.dim, maxLines = 2, lineHeight = 17.sp)
            TextButton("[ > IR PARA BIBLIOTECA ]", Modifier.fillMaxWidth().height(48.dp), onClick = onOpenLibrary)
            // M4-3: só quando existe fila salva válida.
            if (onResume != null) TextButton("[ > RETOMAR ÚLTIMA FILA ]", Modifier.fillMaxWidth().height(48.dp), onClick = onResume)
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
    /** Deslize para remover em curso: chave da linha e deslocamento (<= 0). Lido só na camada gráfica da linha. */
    var swipeKey by mutableStateOf<String?>(null)
    var swipeDx by mutableFloatStateOf(0f)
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
    val removeNow = rememberUpdatedState(actions.remove)
    val scope = rememberCoroutineScope()
    val grip = rememberVectorPainter(MpxIcons.Grip)
    val close = rememberVectorPainter(MpxIcons.Close)
    val tint = remember(c.accent) { ColorFilter.tint(c.accent) }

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
            // Arraste pela alça ⠿ e deslize para remover tratados AQUI, num só detector do contêiner (passe
            // Initial): as linhas não carregam detectores próprios. A linha pode sair da composição ao rolar
            // durante o arraste, então o que se vê arrastando é uma cópia desenhada por cima.
            .pointerInput(Unit) {
                val handle = 48.dp.toPx()
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val w = size.width.toFloat()
                    if (down.position.x > w - handle) return@awaitEachGesture // [×]: toque normal
                    val info = listState.layoutInfo.visibleItemsInfo
                        .firstOrNull { down.position.y >= it.offset && down.position.y < it.offset + it.size }
                        ?: return@awaitEachGesture
                    val row = rowsNow.value.getOrNull(info.index) as? QueueRow.Track ?: return@awaitEachGesture
                    val u = uiNow.value
                    val range = dragRange(row.index, u.index, u.queue.size, u.cycleSize)
                    if (range.isEmpty()) return@awaitEachGesture
                    val key = queueRowKey(row, keysNow.value)
                    if (down.position.x >= w - 2 * handle) {
                        // ---- alça: arrastar
                        down.consume()
                        drag.begin(row.index, key, info.offset.toFloat(), down.position.y, range, rowPx)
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
                    } else {
                        // ---- corpo da linha: deslizar para a esquerda remove; vertical deixa a lista rolar
                        var dx = 0f
                        var dy = 0f
                        var started = false
                        var commit = false
                        try {
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) {
                                    commit = started
                                    break
                                }
                                dx += ch.position.x - ch.previousPosition.x
                                dy += ch.position.y - ch.previousPosition.y
                                if (!started) {
                                    if (kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) > kotlin.math.abs(dx)) break
                                    if (dx < -slop && kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                                        started = true
                                        drag.swipeKey = key
                                    }
                                }
                                if (started) {
                                    drag.swipeDx = dx.coerceIn(-w, 0f)
                                    ch.consume()
                                }
                            }
                        } finally {
                            if (started && commit && drag.swipeDx < -w * 0.4f) {
                                drag.swipeDx = -w
                                removeNow.value(row.index)
                                scope.launch {
                                    delay(350)
                                    drag.swipeKey = null; drag.swipeDx = 0f
                                }
                            } else if (started) {
                                drag.swipeKey = null; drag.swipeDx = 0f
                            }
                        }
                    }
                }
            },
    ) {
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            items(rows, key = { queueRowKey(it, keys) }, contentType = { r -> if (r is QueueRow.Track) r.kind else r::class }) { row ->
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
                            number = queueNumber(row.kind, i, u.cycleSize),
                            // No REPEAT ONE não há "próxima" (L1).
                            isNext = u.repeat != RepeatMode.ONE && i == u.nextIndex && i != u.index,
                            key = queueRowKey(row, keys), drag = drag,
                            pick = { actions.pick(i) }, menu = { onMenu(i) }, remove = { actions.remove(i) },
                            moveUp = up, moveDown = down, grip = grip, close = close, tint = tint,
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
                        number = queueNumber(if (i >= u.cycleSize) QueueKind.NEXT_LAP else QueueKind.UP_NEXT, i, u.cycleSize),
                        isNext = false, key = "", drag = drag,
                        pick = {}, menu = {}, remove = {}, moveUp = null, moveDown = null, inert = true,
                        grip = grip, close = close, tint = tint,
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
            .wrapContentHeight(Alignment.CenterVertically),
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueTrackRow(
    i: Int,
    kind: QueueKind,
    entry: QueueEntry,
    number: Int,
    isNext: Boolean,
    key: String,
    drag: DragState,
    pick: () -> Unit,
    menu: () -> Unit,
    remove: () -> Unit,
    moveUp: (() -> Unit)?,
    moveDown: (() -> Unit)?,
    grip: Painter,
    close: Painter,
    tint: ColorFilter,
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
    val title = remember(tr) { tr?.title?.uppercase() ?: "<ARQUIVO AUSENTE>" }
    val mark = when {
        now -> "▶ "
        isNext -> "▸ "
        kind == QueueKind.PLAYED -> "✓ "
        else -> ""
    }
    val titleLine = remember(mark, title) { mark + title }
    val sub = remember(tr) { tr?.let { "${it.artist.uppercase()} · ${it.album.uppercase()}" } }
    val numText = remember(number) { "%02d".format(number) }
    val timeText = remember(tr) { if (tr == null) "--:--" else formatTime(tr.durationMs) }

    Row(
        Modifier
            .fillMaxWidth()
            .height(RowH)
            .graphicsLayer {
                translationX = if (drag.swipeKey == key) drag.swipeDx else 0f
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
            if (inert) textArea.padding(start = 10.dp) else textArea
                .combinedClickable(
                    role = Role.Button, onClick = pick, onLongClick = menu, onLongClickLabel = "Abrir menu da faixa",
                )
                .padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Txt(numText, Modifier.width(34.dp), size = 12.sp, color = fg)
            Column(Modifier.weight(1f)) {
                Txt(titleLine, size = 12.sp, color = if (tr == null && !now) c.dim else fg, lineHeight = 17.sp)
                if (sub != null) Txt(sub, size = 10.sp, color = if (now) c.onAccent else c.dim, lineHeight = 15.sp)
            }
            if (!editable) {
                Txt(timeText, Modifier.width(52.dp).padding(end = 10.dp), size = 12.sp, color = fg, align = TextAlign.End)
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
                    }
                    .padding(12.dp)
                    .paint(grip, colorFilter = tint),
            )
            Box(
                (if (inert) Modifier else Modifier.tap(onClick = remove))
                    .size(48.dp)
                    .semantics { contentDescription = "Remover: $title" }
                    .padding(15.dp)
                    .paint(close, colorFilter = tint),
            )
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
    isNextLap: Boolean,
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
            // M3-4: uma ação só (antes havia "IR PARA O TOPO" com o mesmo efeito); M3-5: não nas
            // linhas da PRÓXIMA VOLTA (elas não entram no ciclo atual por aqui).
            if (!isNow && !isNextUp && !isNextLap) {
                MenuItem("TOCAR A SEGUIR") { actions.moveToNext(index); onDismiss() }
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
private fun QueueTotals(ui: PlayerUi, position: State<Long>) {
    val c = Mpx.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        val total = remember(ui.queue, ui.cycleSize) { ui.totalMs }
        Txt("TOTAL ${formatTime(total)}", size = 11.sp, color = c.dim)
        Txt("RESTANTE ${formatTime(ui.remainingAt(position.value).coerceAtLeast(0))}", size = 11.sp, color = c.dim)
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
    // Lupa (M3): REEMBARALHAR/CLEAR/PLAY com 48 dp REAIS em paisagem/telas pequenas.
    Row(Modifier.fillMaxWidth().height(Mpx.touchDp(48.dp)), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
