package com.mpx.player.playback

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import kotlin.random.Random

/**
 * 1.8 - motor do MODELO ÚNICO DE SHUFFLE, na thread do player (listener do ExoPlayer).
 *
 * A lista do player é sempre a ordem REAL de reprodução: o ShuffleOrder do Media3 é identidade
 * ([attach]) e o flag shuffleModeEnabled continua sendo o estado oficial (notificação, Bluetooth e
 * o app usam o mesmo). Quando o flag muda, este motor reordena a lista FISICAMENTE:
 *  - ligar: histórico e atual ficam, as próximas são sorteadas (todas tocam, A5; ordem nova, A6);
 *  - desligar: volta à ordem original (chave [QueueKeys.ORD]) mantendo a atual tocando (A7);
 *  - fila nova com shuffle ligado: a escolhida primeiro, o resto sorteado (decisão 1);
 *  - REPEAT ALL + shuffle: ao entrar na última, anexa a próxima volta sorteada; ao entrar nela,
 *    remove o histórico da volta velha deixando só a última tocada (PREV certo, N4).
 * Nada aqui mexe na faixa ATUAL (só nas outras): reordenar nunca corta o áudio.
 *
 * Os eventos do ExoPlayer chegam DEPOIS do método que os gerou (inclusive os das nossas próprias
 * mudanças), então cada reação é idempotente em vez de usar flag de "estou mexendo".
 */
class QueueEngine(
    private val player: Player,
    private val random: Random = Random.Default,
) : Player.Listener {

    /** setMediaItems chegou pela sessão: no próximo PLAYLIST_CHANGED aplica a regra de fila nova. */
    var newPlaylistPending = false

    @OptIn(UnstableApi::class)
    fun attach() {
        (player as? ExoPlayer)?.setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(player.mediaItemCount))
        player.addListener(this)
    }

    fun detach() = player.removeListener(this)

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
        if (newPlaylistPending) {
            newPlaylistPending = false
            if (player.shuffleModeEnabled) shuffleNewPlaylist()
        }
        maintain()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = maintain()

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        if (shuffleModeEnabled) shuffleOn() else shuffleOff()
        maintain()
    }

    override fun onRepeatModeChanged(repeatMode: Int) = maintain()

    // ------------------------------------------------------------------ leitura

    private fun ords(): List<Double> = List(player.mediaItemCount) { player.getMediaItemAt(it).ord() }
    private fun laps(): List<Int> = List(player.mediaItemCount) { player.getMediaItemAt(it).lap() }

    // ------------------------------------------------------------------ regras

    /** Ligar o shuffle: chaves = ordem atual; as depois da atual são sorteadas. */
    fun shuffleOn() {
        val n = player.mediaItemCount
        val cur = player.currentMediaItemIndex
        if (n < 2 || cur !in 0 until n) return
        val perm = upcomingShuffled(n, cur, random)
        rekeyAround(cur, perm)
    }

    /** Fila nova com shuffle: a escolhida primeiro, TODAS as outras sorteadas depois. */
    private fun shuffleNewPlaylist() {
        val n = player.mediaItemCount
        val cur = player.currentMediaItemIndex
        if (n < 2 || cur !in 0 until n) return
        rekeyAround(cur, startFirstShuffled(n, cur, random))
    }

    /**
     * Aplica [perm] (posição nova -> índice antigo) sem tocar na atual: chaves de ordem original
     * relativas à da atual (a ordem física ANTES do sorteio vira a ordem original) e mesma volta.
     */
    private fun rekeyAround(cur: Int, perm: IntArray) {
        val c = effectiveOrds(ords())[cur]
        val lap = player.getMediaItemAt(cur).lap()
        val k = perm.indexOf(cur)
        fun keyed(old: Int) = player.getMediaItemAt(old).withKeys(c + (old - cur), lap)
        val before = (0 until k).map { keyed(perm[it]) }
        val after = (k + 1 until perm.size).map { keyed(perm[it]) }
        val n = player.mediaItemCount
        // Primeiro o trecho depois da atual (os índices antes dela não mudam), depois o de antes.
        if (cur + 1 < n || after.isNotEmpty()) player.replaceMediaItems(cur + 1, n, after)
        if (cur > 0 || before.isNotEmpty()) player.replaceMediaItems(0, cur, before)
    }

    /** Desligar: ordem original (uma entrada por chave), a atual continua tocando no lugar dela. */
    fun shuffleOff() {
        val n = player.mediaItemCount
        val cur = player.currentMediaItemIndex
        if (n < 2 || cur !in 0 until n) return
        val eff = effectiveOrds(ords())
        val order = originalOrder(ords(), cur)
        val k = order.indexOf(cur)
        val lap = player.getMediaItemAt(cur).lap()
        fun item(old: Int) = player.getMediaItemAt(old).withKeys(eff[old], lap)
        val before = (0 until k).map { item(order[it]) }
        val after = (k + 1 until order.size).map { item(order[it]) }
        player.replaceMediaItems(cur + 1, n, after)
        player.replaceMediaItems(0, cur, before)
    }

    /**
     * Entrada sem chave de ordem original que NÃO é a atual (ex.: a que tocava sem chave quando o
     * shuffle ligou) recebe a chave efetiva dela. A atual nunca é substituída (cortaria o áudio).
     */
    private fun keyMissing(cur: Int) {
        val ords = ords()
        if (ords.withIndex().none { (i, o) -> i != cur && o.isNaN() }) return
        val eff = effectiveOrds(ords)
        for (i in ords.indices) {
            if (i != cur && ords[i].isNaN()) player.replaceMediaItem(i, player.getMediaItemAt(i).let { it.withKeys(eff[i], it.lap()) })
        }
    }

    /** Estado das voltas do REPEAT ALL com shuffle. Idempotente. */
    fun maintain() {
        val n = player.mediaItemCount
        val cur = player.currentMediaItemIndex
        if (n == 0 || cur !in 0 until n) return
        if (player.shuffleModeEnabled) keyMissing(cur)
        val laps = laps()
        val lapsMode = player.shuffleModeEnabled && player.repeatMode == Player.REPEAT_MODE_ALL
        if (!lapsMode) {
            val start = appendedLapStart(laps, cur)
            if (start >= 0) player.removeMediaItems(start, n)
            return
        }
        val stale = staleHistoryCount(laps, cur)
        if (stale > 0) {
            player.removeMediaItems(0, stale)
            return maintain()
        }
        if (cur == n - 1) {
            val ords = ords()
            val src = lapToAppend(ords, laps, cur, random)
            if (src.isNotEmpty()) {
                val eff = effectiveOrds(ords)
                val lap = laps[cur] + 1
                player.addMediaItems(n, src.map { player.getMediaItemAt(it).withKeys(eff[it], lap) })
            }
        }
    }
}

// ---------------------------------------------------------------------- chaves no MediaItem

fun MediaItem.ord(): Double = mediaMetadata.extras?.takeIf { it.containsKey(QueueKeys.ORD) }
    ?.getDouble(QueueKeys.ORD) ?: Double.NaN

fun MediaItem.lap(): Int = mediaMetadata.extras?.getInt(QueueKeys.LAP, 0) ?: 0

/** Cópia com as chaves de fila; preserva os outros extras (ex.: albumId) e a URI. */
fun MediaItem.withKeys(ord: Double, lap: Int): MediaItem {
    val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply {
        if (ord.isNaN()) remove(QueueKeys.ORD) else putDouble(QueueKeys.ORD, ord)
        putInt(QueueKeys.LAP, lap)
    }
    return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
}
