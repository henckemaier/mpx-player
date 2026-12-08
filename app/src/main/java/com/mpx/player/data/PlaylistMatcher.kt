package com.mpx.player.data

/**
 * Casamento PURO entre entradas de uma playlist (.m3u/.pls) e a biblioteca.
 *
 * Cada entrada é comparada pelo SUFIXO de segmentos de caminho: vence a faixa com o maior sufixo
 * em comum (ex.: `Disco A/01.mp3` distingue de `Disco B/01.mp3`). Quando só o nome do arquivo
 * bate (sufixo = 1), a entrada só é aceita se existir UMA faixa com esse nome na biblioteca;
 * empate no maior sufixo = ambíguo = não casa (melhor faltar do que tocar a faixa errada).
 */
object PlaylistMatcher {

    /** Segmentos normalizados (minúsculos), sem vazios, "." e "..", e sem "C:" / "file:". */
    fun segments(path: String): List<String> =
        // NFC: m3u gerado no macOS vem em NFD (e + acento combinante) e não casava com o MediaStore (B7b).
        java.text.Normalizer.normalize(path, java.text.Normalizer.Form.NFC).replace('\\', '/').split('/')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it != "." && it != ".." && !it.endsWith(":") }

    /**
     * @param entries caminhos como aparecem na playlist (já decodificados de %xx).
     * @param libraryPaths caminho completo de cada faixa (`relativePath + displayName`).
     * @return para cada entrada, o índice da faixa em [libraryPaths] ou null.
     */
    fun match(entries: List<String>, libraryPaths: List<String>): List<Int?> {
        val lib = libraryPaths.map { segments(it) }
        val byName = HashMap<String, MutableList<Int>>()
        lib.forEachIndexed { i, segs -> segs.lastOrNull()?.let { byName.getOrPut(it) { mutableListOf() }.add(i) } }
        return entries.map { entry ->
            val segs = segments(entry)
            val name = segs.lastOrNull() ?: return@map null
            val cands = byName[name] ?: return@map null
            if (cands.size == 1) return@map cands[0]
            val scored = cands.map { it to LrcMatcher.commonSuffix(segs, lib[it]) }
            val best = scored.maxOf { it.second }
            val top = scored.filter { it.second == best }
            if (best >= 2 && top.size == 1) top[0].first else null
        }
    }
}
