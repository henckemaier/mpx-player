package com.mpx.player.data

/**
 * Comparação PURA de versões no estilo SemVer tolerante ("1.7.2", "v1.8.0-rc1", "V1.10").
 * - prefixo "v"/"V" e espaços são ignorados; metadados após "+" também;
 * - o núcleo é comparado numericamente campo a campo (1.10 > 1.9; 1.7 == 1.7.0);
 * - pre-release ("-rc1", "-beta") é MENOR que a mesma versão final; entre pre-releases compara
 *   token a token (números como número, texto como texto; número < texto);
 * - sufixo "-hotfix"/"-hotfixN" (também "-patch"/"-hf") NÃO é pre-release: é pós-release, MAIOR que a
 *   final (1.7.1-hotfix > 1.7.1) e crescente com o número (hotfix2 > hotfix1), mas menor que 1.7.2;
 * - o qualificador "qa" (builds de QA, versionName "1.7.0-qa") NÃO é pre-release: equivale à final.
 */
object VersionCompare {

    fun isNewer(latest: String, current: String): Boolean = compare(latest, current) > 0

    fun compare(a: String, b: String): Int {
        val pa = parse(a)
        val pb = parse(b)
        for (i in 0 until maxOf(pa.core.size, pb.core.size)) {
            val x = pa.core.getOrElse(i) { 0L }
            val y = pb.core.getOrElse(i) { 0L }
            if (x != y) return x.compareTo(y)
        }
        if (pa.post != pb.post) return pa.post.compareTo(pb.post)
        return when {
            pa.pre.isEmpty() && pb.pre.isEmpty() -> 0
            pa.pre.isEmpty() -> 1 // final > pre-release
            pb.pre.isEmpty() -> -1
            else -> comparePre(pa.pre, pb.pre)
        }
    }

    private class Parsed(val core: List<Long>, val pre: List<String>, val post: Long = 0L)

    private fun parse(raw: String): Parsed {
        var s = raw.trim().removePrefix("v").removePrefix("V").trim()
        s = s.substringBefore('+')
        val core = s.substringBefore('-')
        val pre = s.substringAfter('-', "")
        val nums = core.split('.', ' ', '_').mapNotNull { seg -> seg.takeWhile(Char::isDigit).toLongOrNull() }
        val tokens = TOKEN.findAll(pre.lowercase()).map { it.value }.toList()
        if (tokens.firstOrNull() in POST_TAGS) {
            return Parsed(nums, emptyList(), post = tokens.getOrNull(1)?.toLongOrNull() ?: 1L)
        }
        return Parsed(nums, if (tokens == listOf("qa")) emptyList() else tokens)
    }

    private fun comparePre(a: List<String>, b: List<String>): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val x = a[i]
            val y = b[i]
            val xn = x.toLongOrNull()
            val yn = y.toLongOrNull()
            val c = when {
                xn != null && yn != null -> xn.compareTo(yn)
                xn != null -> -1
                yn != null -> 1
                else -> x.compareTo(y)
            }
            if (c != 0) return c
        }
        return a.size.compareTo(b.size)
    }

    private val POST_TAGS = setOf("hotfix", "patch", "hf")
    private val TOKEN = Regex("""\d+|[a-z]+""")
}
