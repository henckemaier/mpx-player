package com.mpx.player.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlin.random.Random

/**
 * 1.8 M3 - EDIÇÃO DA FILA (L1/L2/L3, protótipos 3 e 4) sobre qualquer [Player] (o MediaController no
 * app; o ExoPlayer nos testes). Só comandos PADRÃO do Player: o QueueEngine do service continua
 * cuidando de shuffle/voltas. Cada edição devolve um [Edit] com o texto do aviso e o DESFAZER.
 *
 * Chaves da ordem original (mpx.ord): TOCAR A SEGUIR entra logo depois da atual também na ordem
 * original; ADICIONAR À FILA entra no fim. Assim desligar o shuffle depois mantém o que o usuário
 * pediu. A faixa ATUAL nunca é removida nem movida por aqui (cortaria o áudio).
 */
class QueueEditor(private val p: Player, private val random: Random = Random.Default) {

    /** Resultado de uma edição: [text] p/ o CMD.LOG/aviso e [undo] p/ o DESFAZER (null = sem desfazer). */
    data class Edit(val text: String, val undo: (() -> Unit)?)

    private fun ords() = List(p.mediaItemCount) { p.getMediaItemAt(it).ord() }
    private fun laps() = List(p.mediaItemCount) { p.getMediaItemAt(it).lap() }
    private fun title(m: MediaItem) = m.mediaMetadata.title?.toString()?.uppercase().orEmpty()

    /** TOCAR A SEGUIR: logo depois da atual (na fila real e na ordem original). */
    fun playNext(items: List<MediaItem>): Edit? {
        if (items.isEmpty()) return null
        if (p.mediaItemCount == 0) return startWith(items)
        val cur = p.currentMediaItemIndex
        val keys = ordsAfter(ords(), cur, items.size)
        val lap = p.getMediaItemAt(cur).lap()
        val keyed = items.mapIndexed { j, m -> m.withKeys(keys[j], lap) }
        p.addMediaItems(cur + 1, keyed)
        val text = if (items.size == 1) "> TOCA A SEGUIR: ${title(items[0])}" else "> TOCAM A SEGUIR: ${items.size} FAIXAS"
        return Edit(text) { removeInserted(keyed) }
    }

    /** ADICIONAR À FILA: fim do ciclo atual (antes da próxima volta anexada, se houver). */
    fun addToQueue(items: List<MediaItem>): Edit? {
        if (items.isEmpty()) return null
        if (p.mediaItemCount == 0) return startWith(items)
        val cur = p.currentMediaItemIndex
        val base = ordAtEnd(ords())
        val lap = p.getMediaItemAt(cur).lap()
        val keyed = items.mapIndexed { j, m -> m.withKeys(base + j, lap) }
        val at = cycleEndOf(laps(), cur)
        p.addMediaItems(at, keyed)
        val text = if (items.size == 1) "> ADICIONADA À FILA (POS %02d)".format(at + 1) else "> ADICIONADAS À FILA: ${items.size} FAIXAS"
        return Edit(text) { removeInserted(keyed) }
    }

    /** Fila vazia: as faixas viram a fila (sem tocar sozinho). */
    private fun startWith(items: List<MediaItem>): Edit {
        val keyed = items.mapIndexed { j, m -> m.withKeys(j.toDouble(), 0) }
        p.setMediaItems(keyed)
        p.prepare()
        val text = if (items.size == 1) "> ADICIONADA À FILA (POS 01)" else "> ADICIONADAS À FILA: ${items.size} FAIXAS"
        return Edit(text) { p.clearMediaItems() }
    }

    /** Desfaz uma inserção: tira as entradas inseridas que ainda estão na fila (exceto a atual). */
    private fun removeInserted(keyed: List<MediaItem>) {
        val want = keyed.map { it.mediaId to it.ord() }.toMutableList()
        for (i in p.mediaItemCount - 1 downTo 0) {
            if (i == p.currentMediaItemIndex) continue
            val m = p.getMediaItemAt(i)
            if (want.remove(m.mediaId to m.ord())) p.removeMediaItem(i)
        }
    }

    /** Remover ([×], deslizar, menu). A atual não sai por aqui. */
    fun removeAt(index: Int): Edit? {
        if (index !in 0 until p.mediaItemCount || index == p.currentMediaItemIndex) return null
        val item = p.getMediaItemAt(index)
        p.removeMediaItem(index)
        return Edit("> REMOVIDA: ${title(item)}") {
            p.addMediaItem(index.coerceAtMost(p.mediaItemCount), item)
        }
    }

    /** Arrastar. Índices da lista exibida = índices do player (a QUEUE mostra a fila real). */
    fun move(from: Int, to: Int) {
        val n = p.mediaItemCount
        if (from !in 0 until n || to !in 0 until n || from == to) return
        if (from == p.currentMediaItemIndex) return
        p.moveMediaItem(from, to)
    }

    /** "TOCAR A SEGUIR"/"IR PARA O TOPO" na QUEUE: a faixa vira a próxima. */
    fun moveToNext(index: Int): Edit? {
        val cur = p.currentMediaItemIndex
        if (index !in 0 until p.mediaItemCount || index == cur) return null
        val target = if (index < cur) cur else cur + 1
        if (index == target) return Edit("> TOCA A SEGUIR: ${title(p.getMediaItemAt(index))}", null)
        val item = p.getMediaItemAt(index)
        p.moveMediaItem(index, target)
        return Edit("> TOCA A SEGUIR: ${title(item)}") {
            val now = (0 until p.mediaItemCount).firstOrNull { p.getMediaItemAt(it) == item }
            if (now != null && now != p.currentMediaItemIndex) p.moveMediaItem(now, index.coerceAtMost(p.mediaItemCount - 1))
        }
    }

    /** CLEAR (com CONFIRMAR? na UI): tudo menos a atual, com DESFAZER. */
    fun clear(): Edit? {
        val n = p.mediaItemCount
        val cur = p.currentMediaItemIndex
        if (n <= 1 || cur !in 0 until n) return null
        val before = (0 until cur).map { p.getMediaItemAt(it) }
        val after = (cur + 1 until n).map { p.getMediaItemAt(it) }
        if (after.isNotEmpty()) p.removeMediaItems(cur + 1, n)
        if (before.isNotEmpty()) p.removeMediaItems(0, cur)
        return Edit("> FILA LIMPA") {
            if (p.mediaItemCount == 0) return@Edit
            val c = p.currentMediaItemIndex
            if (after.isNotEmpty()) p.addMediaItems(c + 1, after)
            if (before.isNotEmpty()) p.addMediaItems(0, before)
        }
    }

    /** REEMBARALHAR (só com shuffle): as próximas da volta atual, numa troca só, com DESFAZER. */
    fun reshuffle(): Edit? {
        if (!p.shuffleModeEnabled) return null
        val cur = p.currentMediaItemIndex
        val n = p.mediaItemCount
        if (cur !in 0 until n) return null
        val end = cycleEndOf(laps(), cur)
        if (end - cur - 1 < 2) return null
        val old = (cur + 1 until end).map { p.getMediaItemAt(it) }
        p.replaceMediaItems(cur + 1, end, old.shuffled(random))
        return Edit("> FILA REEMBARALHADA") {
            val c = p.currentMediaItemIndex
            val e = cycleEndOf(laps(), c)
            if (e - c - 1 == old.size) p.replaceMediaItems(c + 1, e, old)
        }
    }
}
