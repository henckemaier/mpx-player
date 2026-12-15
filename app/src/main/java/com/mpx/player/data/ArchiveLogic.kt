package com.mpx.player.data

/** Lógica PURA do histórico `--download-archive` do yt-dlp (uma entrada "extractor id" por linha). */
object ArchiveLogic {

    /** União sem duplicatas, preservando a ordem (persistente primeiro, depois as novas da execução). */
    fun merge(persistent: String, run: String): String {
        val seen = LinkedHashSet<String>()
        (persistent.lineSequence() + run.lineSequence()).map { it.trim() }.filter { it.isNotEmpty() }.forEach { seen += it }
        return if (seen.isEmpty()) "" else seen.joinToString("\n", postfix = "\n")
    }

    /**
     * O histórico só existe para evitar re-baixar o que já está na pasta de downloads do app. Se a
     * biblioteca já foi escaneada e NÃO há nenhuma faixa lá, o histórico está obsoleto (arquivos
     * apagados): zera, senão nada daquilo poderia ser baixado de novo.
     */
    fun shouldReset(archiveEntries: Int, downloadedTracksInLibrary: Int, libraryScanned: Boolean): Boolean =
        libraryScanned && archiveEntries > 0 && downloadedTracksInLibrary == 0

    /** Apaga o histórico persistente e o da execução. Retorna true se não sobrou nenhum. */
    fun clearFiles(filesDir: java.io.File): Boolean {
        val files = listOf(java.io.File(filesDir, "ytdlp_archive.txt"), java.io.File(filesDir, "ytdlp_archive.run.txt"))
        files.forEach { runCatching { it.delete() } }
        return files.none { it.exists() }
    }

    enum class ClearResult(val message: String) {
        OK("> HISTÓRICO LIMPO"),
        BUSY("> BAIXANDO: TENTE DEPOIS"),
        FAILED("> FALHA AO LIMPAR"),
    }

    /** Limpa o histórico se não houver download ([busy]); informa o resultado para a UI. */
    fun clear(filesDir: java.io.File, busy: Boolean): ClearResult = when {
        busy -> ClearResult.BUSY
        clearFiles(filesDir) -> ClearResult.OK
        else -> ClearResult.FAILED
    }

    fun entries(text: String): Int = text.lineSequence().count { it.isNotBlank() }
}
