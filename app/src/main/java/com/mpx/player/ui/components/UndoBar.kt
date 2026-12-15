package com.mpx.player.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mpx.player.playback.UndoNotice
import com.mpx.player.ui.theme.Mpx
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/** Aviso desfazível visível agora (null = nada) + a ação DESFAZER. */
data class UndoUi(val notice: UndoNotice?, val onUndo: () -> Unit)

/** Tempo que o aviso "> REMOVIDA: X [DESFAZER]" fica na tela. */
const val UNDO_VISIBLE_MS = 4_000L

/**
 * Mantém o aviso do player visível por [UNDO_VISIBLE_MS]; um aviso novo (id diferente) reinicia o timer.
 * Chamado no shell, então vale para QUEUE e LIB.
 */
@Composable
fun rememberUndoUi(source: StateFlow<UndoNotice?>, onExpire: () -> Unit, onUndo: () -> Unit): UndoUi {
    val latest by source.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf<UndoNotice?>(null) }
    LaunchedEffect(latest?.id) {
        shown = latest
        if (latest != null) {
            delay(UNDO_VISIBLE_MS)
            shown = null
            onExpire()
        }
    }
    return UndoUi(shown) {
        shown = null
        onUndo()
    }
}

/** Linha "> TEXTO  [DESFAZER]"; some sozinha (ver [rememberUndoUi]). Alvos de 48dp. */
@Composable
fun UndoBar(undo: UndoUi, modifier: Modifier = Modifier) {
    val n = undo.notice ?: return
    val c = Mpx.colors
    Row(
        modifier.fillMaxWidth().height(48.dp).frame(c.accent),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Txt(
            n.text, Modifier.weight(1f).padding(start = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
            size = 11.sp, maxLines = 2, lineHeight = 15.sp,
        )
        TextButton(
            "[DESFAZER]", Modifier.width(112.dp).height(48.dp).semantics { contentDescription = "Desfazer: ${n.text}" },
            size = 11.sp, filled = true, onClick = undo.onUndo,
        )
    }
}
