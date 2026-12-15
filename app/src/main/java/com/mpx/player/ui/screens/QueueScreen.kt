package com.mpx.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mpx.player.playback.RepeatMode
import com.mpx.player.ui.PlayerUi
import com.mpx.player.ui.components.Cover
import com.mpx.player.ui.components.DashedDivider
import com.mpx.player.ui.components.InvertedBar
import com.mpx.player.ui.components.TextButton
import com.mpx.player.ui.components.Txt
import com.mpx.player.ui.components.formatTime
import com.mpx.player.ui.components.frame
import com.mpx.player.ui.components.tap
import com.mpx.player.ui.theme.Mpx
import kotlinx.coroutines.delay

data class QueueActions(
    val pick: (Int) -> Unit,
    val shuffle: () -> Unit,
    val clear: () -> Unit,
    val play: () -> Unit,
    val openLibrary: () -> Unit,
    /** A11 (proto 5): retoma a última fila salva. */
    val resume: (() -> Unit)? = null,
)

@Composable
fun QueueScreen(ui: PlayerUi, actions: QueueActions) {
    val listState = rememberLazyListState()
    LaunchedEffect(ui.index) {
        if (ui.index > 2) listState.animateScrollToItem(ui.index - 2)
    }
    if (ui.queue.isEmpty()) {
        QueueEmpty(actions.openLibrary, actions.resume)
        return
    }
    if (Mpx.landscape) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(0.4f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                QueueHeader(ui)
                Spacer(Modifier.weight(1f))
                QueueTotals(ui)
                QueueButtons(ui, actions)
            }
            Column(Modifier.weight(0.6f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                InvertedBar("> DIR /QUEUE", "${ui.cycleSize} FILES", glow = false)
                QueueColumnHeaders()
                QueueList(Modifier.weight(1f), ui, listState, actions)
            }
        }
    } else {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            QueueHeaderCompact(ui)
            InvertedBar("> DIR /QUEUE", "${ui.cycleSize} FILES", glow = false)
            QueueColumnHeaders()
            QueueList(Modifier.weight(1f), ui, listState, actions)
            QueueTotals(ui)
            QueueButtons(ui, actions)
        }
    }
}

@Composable
private fun QueueHeader(ui: PlayerUi) {
    val c = Mpx.colors
    val t = ui.current
    Row(Modifier.fillMaxWidth().frame().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Cover(t, Modifier.size(92.dp).frame(c.accent), disc = true)
        Column(Modifier.height(92.dp).weight(1f), verticalArrangement = Arrangement.SpaceBetween) {
            Txt(t?.album?.uppercase() ?: "FILA VAZIA", size = 26.sp, display = true, lineHeight = 26.sp)
            Column {
                Txt(t?.artist?.uppercase() ?: "---", size = 11.sp, color = c.dim, lineHeight = 16.sp)
                Txt(
                    "${ui.cycleSize} TRK · ${formatTime(ui.totalMs)} · ${t?.format ?: "---"}",
                    size = 11.sp, color = c.dim, lineHeight = 16.sp,
                )
            }
            Txt("PLAYLIST: ${ui.sourceLabel.ifEmpty { "/queue.m3u" }.lowercase()}", size = 11.sp, lineHeight = 16.sp)
        }
    }
}

/** Cabeçalho do retrato: 3 linhas, sem capa grande, para sobrar altura à lista. */
@Composable
private fun QueueHeaderCompact(ui: PlayerUi) {
    val c = Mpx.colors
    Column(Modifier.fillMaxWidth().frame().padding(horizontal = 10.dp, vertical = 8.dp)) {
        Txt("AGORA: ${ui.current?.title?.uppercase() ?: "---"}", size = 12.sp, lineHeight = 17.sp)
        Txt("FILA: ${ui.cycleSize} FAIXAS · ${formatTime(ui.totalMs)}", size = 11.sp, color = c.dim, lineHeight = 17.sp)
        Txt("ORIGEM: ${ui.sourceLabel.ifEmpty { "/queue.m3u" }}", size = 11.sp, color = c.dim, lineHeight = 17.sp)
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

@Composable
private fun QueueColumnHeaders() {
    val c = Mpx.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
        Txt("NR", Modifier.width(34.dp), size = 10.sp, color = c.dim)
        Txt("FILENAME", Modifier.weight(1f), size = 10.sp, color = c.dim)
        Txt("TIME", Modifier.width(52.dp), size = 10.sp, color = c.dim, align = TextAlign.End)
    }
}

@Composable
private fun QueueList(modifier: Modifier, ui: PlayerUi, listState: LazyListState, actions: QueueActions) {
    val c = Mpx.colors
    LazyColumn(modifier.fillMaxWidth().frame(), state = listState) {
        itemsIndexed(ui.queue, key = { i, entry -> "$i:${entry.id}" }) { i, entry ->
            val tr = entry.track
            val cur = i == ui.index
            // 1.8: a lista é a ordem real, então a marca vale com shuffle; no REPEAT ONE não há "próxima" (L1).
            val isNext = ui.repeat != RepeatMode.ONE && i == ui.nextIndex && i != ui.index
            val fg = when {
                cur -> c.onAccent
                i < ui.index -> c.dim
                else -> c.accent
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .background(if (cur) c.accent else c.bg)
                    .tap { actions.pick(i) }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Txt("%02d".format(i + 1), Modifier.width(34.dp), size = 12.sp, color = fg)
                val mark = when {
                    cur -> "▶ "
                    isNext -> "▸ "
                    i < ui.index -> "✓ "
                    else -> ""
                }
                Txt(
                    mark + (tr?.displayName?.uppercase() ?: "<ARQUIVO AUSENTE>"), Modifier.weight(1f), size = 12.sp,
                    color = if (tr == null && !cur) c.dim else fg,
                )
                Txt(if (tr == null) "--:--" else formatTime(tr.durationMs), Modifier.width(52.dp), size = 12.sp, color = fg, align = TextAlign.End)
            }
            DashedDivider()
            // S-M1-3: a volta seguinte (REPEAT ALL + shuffle) já sorteada aparece separada.
            if (i == ui.cycleSize - 1 && ui.cycleSize < ui.queue.size) {
                Txt("── PRÓXIMA VOLTA ──", Modifier.fillMaxWidth().padding(vertical = 4.dp), size = 10.sp, color = c.dim, align = TextAlign.Center)
            }
            if (cur && i < ui.cycleSize - 1) {
                Txt("── A SEGUIR ──", Modifier.fillMaxWidth().padding(vertical = 4.dp), size = 10.sp, color = c.dim, align = TextAlign.Center)
            }
        }
    }
}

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
    Row(Modifier.fillMaxWidth().height(44.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
