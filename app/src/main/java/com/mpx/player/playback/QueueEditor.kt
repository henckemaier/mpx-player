package com.mpx.player.playback

import android.os.Bundle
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

    /**
     * Resultado de uma edição: [text] p/ o CMD.LOG/aviso e [undo] p/ o DESFAZER (null = sem desfazer).
     * [undo] devolve false quando não conseguiu desfazer (a fila mudou demais): o app avisa.
     */
    data class Edit(val text: String, val undo: (() -> Boolean)?)

    private fun ords() = List(p.mediaItemCount) { p.getMediaItemAt(it).ord() }
    private fun laps() = List(p.mediaItemCount) { p.getMediaItemAt(it).lap() }
    private fun title(m: MediaItem) = m.mediaMetadata.title?.toString()?.uppercase().orEmpty()

    /** TOCAR A SEGUIR: logo depois da atual (na fila real e na ordem original). */
    fun playNext(items: List<MediaItem>): Edit? {
        if (items.isEmpty()) return null
        if (p.mediaItemCount == 0) return startWith(items)
        var cur = p.currentMediaItemIndex
        // M3-2: TOCAR A SEGUIR repetido no mesmo ponto divide a lacuna ao meio a cada vez; antes de
        // a precisão do Double acabar (chaves iguais = faixa some ao desligar o shuffle), renumera.
        if (gapAfter(ords(), cur) / (items.size + 1) < MIN_GAP) { renumberAround(cur); cur = p.currentMediaItemIndex }
        val keys = ordsAfter(ords(), cur, items.size)
        val lap = p.getMediaItemAt(cur).lap()
        val tag = random.nextLong()
        val keyed = items.mapIndexed { j, m -> m.withKeys(keys[j], lap).withEditTag(tag) }
        p.addMediaItems(cur + 1, keyed)
        val text = if (items.size == 1) "> TOCA A SEGUIR: ${title(items[0])}" else "> TOCAM A SEGUIR: ${items.size} FAIXAS"
        return Edit(text) { removeTagged(tag, lap) }
    }

    /** ADICIONAR À FILA: fim do ciclo atual (antes da próxima volta anexada, se houver). */
    fun addToQueue(items: List<MediaItem>): Edit? {
        if (items.isEmpty()) return null
        if (p.mediaItemCount == 0) return startWith(items)
        val cur = p.currentMediaItemIndex
        val base = ordAtEnd(ords())
        val lap = p.getMediaItemAt(cur).lap()
        val tag = random.nextLong()
        val keyed = items.mapIndexed { j, m -> m.withKeys(base + j, lap).withEditTag(tag) }
        val at = cycleEndOf(laps(), cur)
        p.addMediaItems(at, keyed)
        val text = if (items.size == 1) "> ADICIONADA À FILA (POS %02d)".format(at + 1) else "> ADICIONADAS À FILA: ${items.size} FAIXAS"
        return Edit(text) { removeTagged(tag, lap) }
    }

    /** Fila vazia: as faixas viram a fila (sem tocar sozinho). */
    private fun startWith(items: List<MediaItem>): Edit {
        val keyed = items.mapIndexed { j, m -> m.withKeys(j.toDouble(), 0) }
        p.setMediaItems(keyed)
        p.prepare()
        val text = if (items.size == 1) "> ADICIONADA À FILA (POS 01)" else "> ADICIONADAS À FILA: ${items.size} FAIXAS"
        return Edit(text) { p.clearMediaItems(); true }
    }

    /**
     * M3-1: desfaz uma inserção pela MARCA da edição (extra próprio), não pela chave de ordem: ligar/
     * desligar o shuffle renumera as chaves, mas a marca sobrevive (os extras são copiados). Tira as
     * entradas marcadas que ainda estão na fila (exceto a atual). false = nada encontrado.
     */
    private fun removeTagged(tag: Long, lap: Int): Boolean {
        var removed = 0
        for (i in p.mediaItemCount - 1 downTo 0) {
            if (i == p.currentMediaItemIndex) continue
            val m = p.getMediaItemAt(i)
            // M3-9: só entradas da volta em que foram inseridas (nunca cópias de outra volta).
            if (m.editTag() == tag && m.lap() == lap) { p.removeMediaItem(i); removed++ }
        }
        return removed > 0
    }

    /** Remover ([×], deslizar, menu). A atual não sai por aqui. */
    fun removeAt(index: Int): Edit? {
        if (index !in 0 until p.mediaItemCount || index == p.currentMediaItemIndex) return null
        val item = p.getMediaItemAt(index)
        // M3-6/M3-7: âncora pelos VIZINHOS da faixa removida (não pela atual, que anda): volta entre
        // as mesmas duas entradas; se elas sumiram, ao lado da que restou; senão, no índice antigo.
        val prev = if (index > 0) entryKey(p.getMediaItemAt(index - 1)) else null
        val next = if (index + 1 < p.mediaItemCount) entryKey(p.getMediaItemAt(index + 1)) else null
        p.removeMediaItem(index)
        return Edit("> REMOVIDA: ${title(item)}") {
            val n = p.mediaItemCount
            if (n == 0) return@Edit false
            p.addMediaItem(reinsertIndex(index, prev, next), item)
            true
        }
    }

    /** Identidade de uma entrada na fila (a mesma faixa pode aparecer em voltas diferentes). */
    private fun entryKey(m: MediaItem) = Triple(m.mediaId, m.ord(), m.lap())

    private fun keyAt(i: Int) = entryKey(p.getMediaItemAt(i))

    /** Onde recolocar uma entrada que estava entre [prev] e [next] (no índice [old]). */
    private fun reinsertIndex(old: Int, prev: Triple<String, Double, Int>?, next: Triple<String, Double, Int>?): Int {
        val n = p.mediaItemCount
        fun same(a: Triple<String, Double, Int>, b: Triple<String, Double, Int>) =
            a.first == b.first && a.third == b.third && (a.second == b.second || (a.second.isNaN() && b.second.isNaN()))
        // 1) nada mudou em volta: o índice antigo continua certo.
        val prevOk = prev == null || (old - 1 in 0 until n && same(keyAt(old - 1), prev))
        val nextOk = next == null || (old in 0 until n && same(keyAt(old), next))
        if (old in 0..n && prevOk && nextOk) return old
        // 2) a fila mudou: logo depois do vizinho de antes, ou logo antes do de depois.
        if (prev != null) (0 until n).firstOrNull { same(keyAt(it), prev) }?.let { return it + 1 }
        if (next != null) (0 until n).firstOrNull { same(keyAt(it), next) }?.let { return it }
        // 3) sem referência: índice antigo, dentro da fila.
        return old.coerceIn(0, n)
    }

    /** M3-3: arrastar, com aviso e DESFAZER. Índices da lista exibida = índices do player. */
    fun move(from: Int, to: Int): Edit? {
        val n = p.mediaItemCount
        if (from !in 0 until n || to !in 0 until n || from == to) return null
        if (from == p.currentMediaItemIndex) return null
        val item = p.getMediaItemAt(from)
        p.moveMediaItem(from, to)
        return Edit("> MOVIDA: ${title(item)}") {
            if (to !in 0 until p.mediaItemCount || p.getMediaItemAt(to).mediaId != item.mediaId || to == p.currentMediaItemIndex) {
                return@Edit false
            }
            p.moveMediaItem(to, from.coerceAtMost(p.mediaItemCount - 1))
            true
        }
    }

    /** "TOCAR A SEGUIR" na QUEUE: a faixa vira a próxima. Só dentro do ciclo atual (M3-5). */
    fun moveToNext(index: Int): Edit? {
        val cur = p.currentMediaItemIndex
        if (index !in 0 until p.mediaItemCount || index == cur) return null
        // M3-5: entrada da PRÓXIMA VOLTA (lap maior) não vem para o ciclo atual por aqui.
        if (p.getMediaItemAt(index).lap() != p.getMediaItemAt(cur).lap()) return null
        val target = if (index < cur) cur else cur + 1
        val item = p.getMediaItemAt(index)
        if (index == target) return Edit("> TOCA A SEGUIR: ${title(item)}", null)
        p.moveMediaItem(index, target)
        return Edit("> TOCA A SEGUIR: ${title(item)}") {
            val now = target.takeIf { it < p.mediaItemCount && p.getMediaItemAt(it).mediaId == item.mediaId }
                ?: return@Edit false
            if (now == p.currentMediaItemIndex) return@Edit false
            p.moveMediaItem(now, index.coerceAtMost(p.mediaItemCount - 1))
            true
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
            if (p.mediaItemCount == 0) return@Edit false
            val c = p.currentMediaItemIndex
            if (after.isNotEmpty()) p.addMediaItems(c + 1, after)
            if (before.isNotEmpty()) p.addMediaItems(0, before)
            true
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
            if (e - c - 1 != old.size) return@Edit false
            p.replaceMediaItems(c + 1, e, old)
            true
        }
    }

    /** Lacuna entre a chave da atual e a próxima chave maior (infinita se não há maior). */
    private fun gapAfter(ords: List<Double>, cur: Int): Double {
        if (cur !in ords.indices) return Double.POSITIVE_INFINITY
        val eff = effectiveOrds(ords)
        val next = eff.filter { it > eff[cur] }.minOrNull() ?: return Double.POSITIVE_INFINITY
        return next - eff[cur]
    }

    /**
     * M3-2: renumera as chaves da ordem original em inteiros espaçados, mantendo a ordem e a chave da
     * ATUAL (ela não é substituída). Só as outras entradas são trocadas (mesma URI: sem recarregar).
     */
    private fun renumberAround(cur: Int) {
        val n = p.mediaItemCount
        if (cur !in 0 until n) return
        val eff = effectiveOrds(ords())
        val c = eff[cur]
        // M3-8: rank por VALOR de chave distinta (não por índice): as cópias da volta anexada têm a
        // mesma chave do original e continuam iguais depois (o desligar do shuffle deduplica por chave).
        val distinct = eff.distinct().sorted()
        val rank = IntArray(n) { distinct.binarySearch(eff[it]) }
        val curRank = rank[cur]
        fun keyed(i: Int) = p.getMediaItemAt(i).let { it.withKeys(c + (rank[i] - curRank), it.lap()) }
        val after = (cur + 1 until n).map { keyed(it) }
        val before = (0 until cur).map { keyed(it) }
        if (after.isNotEmpty()) p.replaceMediaItems(cur + 1, n, after)
        if (before.isNotEmpty()) p.replaceMediaItems(0, cur, before)
    }

    private companion object {
        const val MIN_GAP = 1e-6
        const val EDIT_TAG = QueueKeys.EDIT
    }

    private fun MediaItem.withEditTag(tag: Long): MediaItem {
        val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply { putLong(EDIT_TAG, tag) }
        return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }

    private fun MediaItem.editTag(): Long? =
        mediaMetadata.extras?.takeIf { it.containsKey(EDIT_TAG) }?.getLong(EDIT_TAG)
}
