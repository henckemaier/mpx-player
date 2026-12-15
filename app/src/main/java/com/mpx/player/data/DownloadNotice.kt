package com.mpx.player.data

/** Textos e progresso PUROS da notificação do download (testáveis em JVM). */
object DownloadNotice {

    /** Título no estilo do app: "MPX · BAIXANDO 3/12". */
    fun title(s: DownloadState): String = "MPX · " + when (s.status) {
        DownloadStatus.INIT -> "INICIANDO..."
        DownloadStatus.DOWNLOADING -> s.overall.trim().ifEmpty { "BAIXANDO..." }.uppercase()
        DownloadStatus.PUBLISHING -> "SALVANDO..."
        DownloadStatus.DONE -> "CONCLUÍDO"
        DownloadStatus.ERROR -> "ERRO"
        DownloadStatus.CANCELED -> "CANCELADO"
        DownloadStatus.IDLE -> "PRONTO"
    }

    /** Linha de detalhe: última linha do yt-dlp (limitada) ou o resultado final. */
    fun text(s: DownloadState): String = when (s.status) {
        DownloadStatus.DONE -> "${s.tracks} NOVAS · ${s.lyrics} COM LETRA" + if (s.skipped > 0) " · ${s.skipped} JÁ EXISTIAM" else ""
        DownloadStatus.ERROR -> s.error.orEmpty().take(MAX)
        else -> s.line.trim().take(MAX)
    }

    /** 0..100; null = indeterminado (iniciando/salvando). */
    fun percent(s: DownloadState): Int? =
        if (s.status == DownloadStatus.DOWNLOADING) (s.progress * 100).toInt().coerceIn(0, 100) else null

    private const val MAX = 80
}

/**
 * POST_NOTIFICATIONS (Android 13+) ao tocar BAIXAR: pede no MÁXIMO uma vez por processo. Negar não
 * bloqueia nada (o download roda sem notificação) e o app nunca espera uma resposta que o sistema
 * pode não mostrar (depois de 2 negativas o Android nem exibe o diálogo). PURO.
 */
object NotificationPermissionGate {
    @Volatile var askedThisProcess = false

    fun shouldAsk(sdkInt: Int, granted: Boolean, alreadyAsked: Boolean = askedThisProcess): Boolean =
        sdkInt >= 33 && !granted && !alreadyAsked
}
