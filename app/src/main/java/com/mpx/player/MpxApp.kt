package com.mpx.player

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.annotation.VisibleForTesting
import com.mpx.player.data.CoverArtLoader
import com.mpx.player.data.CrashLog
import com.mpx.player.data.Downloader
import com.mpx.player.data.LibraryRepository
import com.mpx.player.data.LyricsRepository
import com.mpx.player.data.MediaStoreLookup
import com.mpx.player.data.OverrideRepository
import com.mpx.player.data.PlaylistImporter
import com.mpx.player.data.PlaylistRepository
import com.mpx.player.data.QueueStore
import com.mpx.player.data.SettingsRepository
import com.mpx.player.data.UpdateRepository
import com.mpx.player.playback.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Injeção manual de dependências: um container por processo. */
class AppContainer(val context: Context, val crashLog: CrashLog) {
    val settings = SettingsRepository(context)
    val overrides = OverrideRepository(context)
    val library = LibraryRepository(context, overrides) { e -> crashLog.record("SCAN", e) }
    val lyrics = LyricsRepository(context)
    val playlistImporter = PlaylistImporter(context)
    val playlists = PlaylistRepository(context)
    val covers = CoverArtLoader(context)
    val player = PlayerController(context, crashLog)
    /** 1.8 M2 (A11): fila salva entre sessões (fora do backup). */
    val queueStore = QueueStore(File(context.filesDir, "queue_state.json")) { e -> crashLog.record("QUEUE", e) }
    val mediaLookup = MediaStoreLookup(context)
    val downloader = Downloader(context, library, lyrics, settings, crashLog)
    val updater = UpdateRepository(context)
}

class MpxApp : Application() {
    lateinit var container: AppContainer
        private set

    /** Job da coroutine de migração do onCreate, exposto SÓ para os testes esperarem por ela. */
    @VisibleForTesting
    internal var bootJob: Job? = null
        private set

    companion object {
        /**
         * Contexto do processo para o MpxMediaButtonReceiver (checagem síncrona da fila salva no
         * onReceive). Setado no onCreate; null antes disso (o receiver trata null sem crash).
         */
        @Volatile var appContext: Context? = null
            internal set
    }

    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
        val crashLog = CrashLog(
            dir = File(filesDir, "logs"),
            header = "MPX v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        )
        installCrashHandler(crashLog)
        container = AppContainer(this, crashLog)
        // Migração 1.7.0 -> 1.7.1 (desktop-sync removido): apaga token/pareamento e o índice do sync.
        // Fora da main thread; falha só vai p/ o log local (sem valores) e o app segue normalmente.
        bootJob = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                val r = container.settings.purgeLegacyDesktop { e -> crashLog.record("MIGRACAO", e) }
                // Só contagens/caminhos fixos (nunca valores): confirmação p/ QA via logcat.
                if (r.changed) android.util.Log.i("MPX", "desktop-sync legado removido: arquivos=${r.removedFiles} chaves=${r.removedKeys}")
            }.onFailure { e -> runCatching { crashLog.record("MIGRACAO", e) } }
            // Restauração de backup em outro aparelho: pasta .lrc sem permissão SAF vira "sem pasta".
            runCatching {
                val granted = contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }
                container.settings.dropUngrantedLrcTree(granted)
            }.onFailure { e -> runCatching { crashLog.record("MIGRACAO", e) } }
        }
    }

    /**
     * PREVENTIVO (crash do downloader, causa raiz NÃO confirmada): grava o stack de qualquer exceção
     * não capturada no log local ANTES de o app fechar e depois repassa ao handler anterior (o do
     * sistema continua mostrando/encerrando o app normalmente). Nada sai do aparelho.
     */
    private fun installCrashHandler(crashLog: CrashLog) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { crashLog.record("FATAL", error, thread.name) }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }
}
