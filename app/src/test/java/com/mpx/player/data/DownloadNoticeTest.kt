package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadNoticeTest {
    private fun s(st: DownloadStatus, overall: String = "", progress: Float = 0f, line: String = "") =
        DownloadState(status = st, overall = overall, progress = progress, line = line)

    @Test fun titulos() {
        assertEquals("MPX · BAIXANDO 3/12", DownloadNotice.title(s(DownloadStatus.DOWNLOADING, "BAIXANDO 3/12")))
        assertEquals("MPX · BAIXANDO...", DownloadNotice.title(s(DownloadStatus.DOWNLOADING, "  ")))
        assertEquals("MPX · INICIANDO...", DownloadNotice.title(s(DownloadStatus.INIT, "INICIALIZANDO ENGINE...")))
        assertEquals("MPX · SALVANDO...", DownloadNotice.title(s(DownloadStatus.PUBLISHING)))
        assertEquals("MPX · CONCLUÍDO", DownloadNotice.title(s(DownloadStatus.DONE)))
        assertEquals("MPX · CANCELADO", DownloadNotice.title(s(DownloadStatus.CANCELED)))
    }

    @Test fun percentual() {
        assertEquals(42, DownloadNotice.percent(s(DownloadStatus.DOWNLOADING, progress = 0.426f)))
        assertEquals(100, DownloadNotice.percent(s(DownloadStatus.DOWNLOADING, progress = 7f)))
        assertNull(DownloadNotice.percent(s(DownloadStatus.INIT)))
        assertNull(DownloadNotice.percent(s(DownloadStatus.PUBLISHING)))
    }

    @Test fun texto() {
        assertEquals("x".repeat(80), DownloadNotice.text(s(DownloadStatus.DOWNLOADING, line = "x".repeat(200))))
        assertEquals("2 NOVAS · 1 COM LETRA · 3 JÁ EXISTIAM",
            DownloadNotice.text(DownloadState(status = DownloadStatus.DONE, tracks = 2, lyrics = 1, skipped = 3)))
        assertEquals("falhou", DownloadNotice.text(DownloadState(status = DownloadStatus.ERROR, error = "falhou")))
    }
}
