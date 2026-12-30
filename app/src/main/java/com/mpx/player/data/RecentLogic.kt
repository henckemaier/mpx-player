package com.mpx.player.data

/**
 * Lógica pura da playlist padrão "Adicionadas Recentemente" (sem Android/Uri, 100% testável).
 * Opera sobre pares (key, dateAdded) para não depender de [com.mpx.player.model.Track], cuja
 * `Uri` não instancia em JVM puro (mesma razão de [PlaylistLogic]/[SyncLogic] serem puras).
 */
object RecentLogic {

    /** Quantas faixas a lista mostra: as N adicionadas mais recentemente. */
    const val LIMIT = 50

    /**
     * Seleciona as chaves das faixas adicionadas mais recentemente, da mais nova para a mais antiga.
     * Ignora `dateAdded <= 0` (faixas sem data conhecida, ex.: REMOTE em streaming). Desempate
     * estável e determinístico por chave. Corta em [limit].
     *
     * @param items pares (track.key, track.dateAdded em segundos).
     */
    fun recentKeys(items: List<Pair<String, Long>>, limit: Int = LIMIT): List<String> {
        if (limit <= 0) return emptyList()
        return items.asSequence()
            .filter { it.second > 0L }
            .sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first })
            .take(limit)
            .map { it.first }
            .toList()
    }
}
