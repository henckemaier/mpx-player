package com.mpx.player.data

/** Um `.lrc` encontrado na pasta escolhida: [id] opaco (uri), nome sem extensão e pastas relativas à raiz. */
data class LrcCandidate(val id: String, val base: String, val dirs: List<String>)

/** Tags de cabeçalho do `.lrc` ([ar:], [al:], [ti:]); null quando ausentes. */
data class LrcTags(val artist: String? = null, val album: String? = null, val title: String? = null)

/**
 * Escolha PURA do `.lrc` de uma faixa. Regra: melhor sem letra do que com a letra errada.
 *
 * 1. Só considera candidatos cujo nome bate com [names] (na ordem; o 1º nome com candidatos vence).
 * 2. Um único candidato: aceito, a menos que as tags contradigam álbum/artista da faixa.
 * 3. Vários: (a) maior sufixo de pastas em comum com [audioDirs], se o vencedor for único;
 *    (b) tags [al:]/[ar:] iguais às da faixa, se restar um único; (c) senão null (ambíguo).
 */
object LrcMatcher {

    fun pick(
        candidates: List<LrcCandidate>,
        names: List<String>,
        audioDirs: List<String>,
        artist: String?,
        album: String?,
        tagsOf: (LrcCandidate) -> LrcTags = { LrcTags() },
    ): LrcCandidate? {
        val wanted = names.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val pool = wanted.firstNotNullOfOrNull { n -> candidates.filter { it.base.lowercase() == n }.takeIf { it.isNotEmpty() } }
            ?: return null
        val dirs = audioDirs.map { it.lowercase() }

        if (pool.size == 1) {
            val c = pool[0]
            return if (contradicts(tagsOf(c), artist, album)) null else c
        }

        // (a) pastas: maior sufixo em comum, vencedor único e com ao menos 1 pasta em comum.
        val scored = pool.map { it to commonSuffix(it.dirs.map { d -> d.lowercase() }, dirs) }
        val best = scored.maxOf { it.second }
        if (best >= 1) {
            val top = scored.filter { it.second == best }
            if (top.size == 1) return top[0].first.takeUnless { contradicts(tagsOf(it), artist, album) }
        }

        // (b) tags: álbum (e artista, se a tag existir) iguais aos da faixa.
        val alb = norm(album)
        if (alb.isNotEmpty()) {
            val byTag = pool.filter { c ->
                val t = tagsOf(c)
                norm(t.album) == alb && (norm(t.artist).isEmpty() || norm(artist).isEmpty() || norm(t.artist) == norm(artist))
            }
            if (byTag.size == 1) return byTag[0]
        }
        return null
    }

    internal fun commonSuffix(a: List<String>, b: List<String>): Int {
        var n = 0
        while (n < a.size && n < b.size && a[a.size - 1 - n] == b[b.size - 1 - n]) n++
        return n
    }

    private fun contradicts(t: LrcTags, artist: String?, album: String?): Boolean {
        val ta = norm(t.album)
        if (ta.isNotEmpty() && norm(album).isNotEmpty() && ta != norm(album)) return true
        val tr = norm(t.artist)
        return tr.isNotEmpty() && norm(artist).isNotEmpty() && tr != norm(artist)
    }

    private fun norm(s: String?): String = s.orEmpty().trim().lowercase()

    /** Extrai [ar:]/[al:]/[ti:] das primeiras linhas de um `.lrc`. */
    fun parseTags(text: String): LrcTags {
        var ar: String? = null
        var al: String? = null
        var ti: String? = null
        for (line in text.lineSequence().take(30)) {
            val m = TAG.matchEntire(line.trim()) ?: continue
            val v = m.groupValues[2].trim().ifEmpty { null }
            when (m.groupValues[1].lowercase()) {
                "ar" -> ar = v
                "al" -> al = v
                "ti" -> ti = v
            }
        }
        return LrcTags(ar, al, ti)
    }

    private val TAG = Regex("""\[(ar|al|ti):(.*)]""", RegexOption.IGNORE_CASE)
}
