package com.mpx.player.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Persistência da fila de reprodução em `filesDir/queue_state.json` (fora do backup).
 * Gravação atômica (tmp + rename), chamadas serializadas por Mutex; load/save/clear nunca lançam.
 * [onError] recebe falhas de parse/IO (ligar ao `CrashLog.record("QUEUE", e)`).
 */
class QueueStore(
    private val file: File,
    private val onError: (Throwable) -> Unit = {},
) {
    private val mutex = Mutex()
    private val tmp: File get() = File(file.parentFile, file.name + ".tmp")

    suspend fun save(queue: SavedQueue) = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                file.parentFile?.mkdirs()
                // S-M2-3: fsync antes do rename (queda de energia não deixa o arquivo novo vazio).
                java.io.FileOutputStream(tmp).use { out ->
                    out.write(QueueCodec.toJson(queue).toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                try {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (t: Throwable) {
                runCatching { tmp.delete() }
                report(t)
            }
        }
    }

    /** Fila salva, ou null (ausente, vazia, truncada, inválida, versão desconhecida). */
    suspend fun load(): SavedQueue? = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                if (!file.isFile) return@withContext null
                val text = file.readText(Charsets.UTF_8)
                if (text.isBlank()) null else QueueCodec.fromJson(text)
            } catch (t: Throwable) {
                report(t)
                null
            }
        }
    }

    suspend fun clear() = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                file.delete()
                tmp.delete()
            } catch (t: Throwable) {
                report(t)
            }
            Unit
        }
    }

    private fun report(t: Throwable) {
        if (t is CancellationException) throw t
        runCatching { onError(t) }
    }
}
