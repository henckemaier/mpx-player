package com.mpx.player.playback

import android.os.Bundle
import android.os.Handler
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
 * mudanças) e as reações rodam num post: cada uma é idempotente e relê o estado.
 */
class QueueEngine(
    private val player: Player,
    private val random: Random = Random.Default,
) : Player.Listener {

    /** setMediaItems chegou pela sessão: no próximo PLAYLIST_CHANGED aplica a regra de fila nova. */
    var newPlaylistPending = false

    /**
     * S-M1-2: último estado de shuffle APLICADO à lista. As reações comparam com o flag atual, então
     * on-off-on antes de rodarem vira uma mudança só (ou nenhuma), nunca dois sorteios.
     */
    private var applied = player.shuffleModeEnabled

    /**
     * S-M1-1: chave da faixa ATUAL quando ela chegou sem chave (fila montada por outro controller).
     * A atual nunca é substituída (cortaria o áudio); a chave fica aqui (por mediaId) até ela deixar
     * de ser a atual e ser gravada nela de verdade.
     */
    private var currentKey: Pair<String, Double>? = null

    @OptIn(UnstableApi::class)
    fun attach() {
        (player as? ExoPlayer)?.setShuffleOrder(ShuffleOrder.UnshuffledShuffleOrder(player.mediaItemCount))
        applied = player.shuffleModeEnabled
        player.addListener(this)
    }

    fun detach() {
        player.removeListener(this)
        handler.removeCallbacksAndMessages(null)
    }

    /*
     * As reações rodam num post p/ DEPOIS do evento: mexer no player dentro do callback faz os
     * outros listeners (a MediaSession!) receberem eventos com estado já desatualizado, e a
     * sessão derruba o app (checkState em PlayerInfo.Builder; visto no QueueViaControllerTest).
     */
    private val handler = Handler(player.applicationLooper)
    private fun later(block: () -> Unit) { handler.post(block) }

    /** Muda o flag sem reordenar (fila restaurada já vem na ordem real salva). */
    fun setShuffleQuietly(enabled: Boolean) {
        if (player.shuffleModeEnabled == enabled) return
        player.shuffleModeEnabled = enabled
        applied = enabled
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) later { react() }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = later { react() }
    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = later { react() }
    override fun onRepeatModeChanged(repeatMode: Int) = later { react() }

    /** Única reação (idempotente): chaves, borda do shuffle, fila nova e voltas. */
    private fun react() {
        val shuffle = player.shuffleModeEnabled
        if (shuffle) ensureKeys()
        // newPlaylistPending é ligado no onSetMediaItems da sessão e o setMediaItems roda em seguida,
        // na mesma mensagem do looper; esta reação é postada depois, então já vê a fila nova.
        val fresh = newPlaylistPending && player.mediaItemCount > 0
        if (fresh) newPlaylistPending = false
        when {
            shuffle != applied -> {
                applied = shuffle
                if (shuffle) {
                    if (fresh) shuffleNewPlaylist() else shuffleOn()
                } else {
                    shuffleOff()
                }
            }
            fresh && shuffle -> shuffleNewPlaylist()
        }
        maintain()
    }

    // ------------------------------------------------------------------ leitura

    private fun ords(): List<Double> {
        val ck = currentKey
        return List(player.mediaItemCount) {
            val m = player.getMediaItemAt(it)
            val o = m.ord()
            if (o.isNaN() && ck != null && m.mediaId == ck.first) ck.second else o
        }
    }
    private fun laps(): List<Int> = List(player.mediaItemCount) { player.getMediaItemAt(it).lap() }

    /**
     * S-M1-1: toda entrada sem chave ganha uma ANTES de qualquer ordenação (a efetiva, pela posição:
     * crescente e sem colisão). As outras são gravadas no item; a atual vai p/ [currentKey].
     */
    private fun ensureKeys() {
        val n = player.mediaItemCount
        val cur = player.currentMediaItemIndex
        val raw = List(n) { player.getMediaItemAt(it).ord() } // sem a chave guardada da atual
        if (raw.none { it.isNaN() }) { currentKey = null; return }
        val eff = effectiveOrds(ords()) // a ex-atual sem chave usa a guardada em currentKey
        var keepCurrent = false
        for (i in 0 until n) {
            if (!raw[i].isNaN()) continue
            if (i == cur) {
                currentKey = player.getMediaItemAt(i).mediaId to eff[i]
                keepCurrent = true
            } else {
                player.replaceMediaItem(i, player.getMediaItemAt(i).let { it.withKeys(eff[i], it.lap()) })
            }
        }
        if (!keepCurrent) currentKey = null
    }

    // ------------------------------------------------------------------ regras

    /** Ligar o shuffle: chaves = ordem atual; as depois da atual são sorteadas. */
    fun shuffleOn() {
        val n = player.mediaItemCount
        val cur = player.currentMediaItemIndex
        if (n < 2 || cur !in 0 until n) return
        rekeyAround(cur, upcomingShuffled(n, cur, random), physicalIsOriginal = true)
    }

    /** Fila nova com shuffle: a escolhida primeiro, TODAS as outras sorteadas depois. */
    private fun shuffleNewPlaylist() {
        val n = player.mediaItemCount
        val cur = player.currentMediaItemIndex
        if (n < 2 || cur !in 0 until n) return
        // A fila nova já chega com chaves (do app, ou de ensureKeys pela posição): mantém.
        rekeyAround(cur, startFirstShuffled(n, cur, random), physicalIsOriginal = false)
    }

    /**
     * Aplica [perm] (posição nova -> índice antigo) sem tocar na atual, todas na volta da atual.
     * [physicalIsOriginal] (ligar o shuffle: até aqui a lista ERA a ordem original): chaves novas
     * relativas à da atual; senão (fila nova) mantém as chaves que vieram.
     */
    private fun rekeyAround(cur: Int, perm: IntArray, physicalIsOriginal: Boolean) {
        val eff = effectiveOrds(ords())
        val c = eff[cur]
        val lap = player.getMediaItemAt(cur).lap()
        val k = perm.indexOf(cur)
        fun keyed(old: Int) = player.getMediaItemAt(old).withKeys(if (physicalIsOriginal) c + (old - cur) else eff[old], lap)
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
        val ords = ords()
        val eff = effectiveOrds(ords)
        val order = originalOrder(ords, cur)
        val k = order.indexOf(cur)
        val lap = player.getMediaItemAt(cur).lap()
        fun item(old: Int) = player.getMediaItemAt(old).withKeys(eff[old], lap)
        val before = (0 until k).map { item(order[it]) }
        val after = (k + 1 until order.size).map { item(order[it]) }
        player.replaceMediaItems(cur + 1, n, after)
        player.replaceMediaItems(0, cur, before)
    }

    /** Estado das voltas do REPEAT ALL com shuffle. Idempotente. */
    fun maintain() {
        val n = player.mediaItemCount
        val cur = player.currentMediaItemIndex
        if (n == 0 || cur !in 0 until n) return
        if (player.shuffleModeEnabled) ensureKeys()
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
                // M3-9: as cópias da volta não levam a marca de edição (DESFAZER só da original).
                player.addMediaItems(n, src.map { player.getMediaItemAt(it).withKeys(eff[it], lap).withoutEditTag() })
            }
        }
    }
}

// ---------------------------------------------------------------------- chaves no MediaItem

fun MediaItem.ord(): Double = mediaMetadata.extras?.takeIf { it.containsKey(QueueKeys.ORD) }
    ?.getDouble(QueueKeys.ORD) ?: Double.NaN

fun MediaItem.lap(): Int = mediaMetadata.extras?.getInt(QueueKeys.LAP, 0) ?: 0

/** Cópia sem a marca de edição (QueueKeys.EDIT). */
fun MediaItem.withoutEditTag(): MediaItem {
    val ex = mediaMetadata.extras ?: return this
    if (!ex.containsKey(QueueKeys.EDIT)) return this
    val extras = Bundle(ex).apply { remove(QueueKeys.EDIT) }
    return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
}

/** Cópia com as chaves de fila; preserva os outros extras (ex.: albumId) e a URI. */
fun MediaItem.withKeys(ord: Double, lap: Int): MediaItem {
    val extras = Bundle(mediaMetadata.extras ?: Bundle()).apply {
        if (ord.isNaN()) remove(QueueKeys.ORD) else putDouble(QueueKeys.ORD, ord)
        putInt(QueueKeys.LAP, lap)
    }
    return buildUpon().setMediaMetadata(mediaMetadata.buildUpon().setExtras(extras).build()).build()
}

/**
 * O MediaController remove a URI local ao enviar itens à sessão (add/replace/set); ela volta pelo
 * requestMetadata.mediaUri. Os extras (chaves da fila) vêm intactos.
 */
fun resolveLocalUris(items: List<MediaItem>): MutableList<MediaItem> = items.map { item ->
    item.requestMetadata.mediaUri?.let { item.buildUpon().setUri(it).build() } ?: item
}.toMutableList()
