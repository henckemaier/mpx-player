package com.mpx.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.rules.ExternalResource

/**
 * Isola o DataStore REAL do app (`Context.dataStore`, preferencesDataStore("config_sys")) entre
 * testes Robolectric. Esse delegate é um singleton por processo e o sandbox/fork é compartilhado:
 * a instância de uma classe que rodou antes fica ATIVA no mesmo arquivo de filesDir, e criar outro
 * DataStore p/ ele falha ("There are multiple DataStores active for the same file",
 * OkioStorage.kt:65) - de forma intermitente, conforme a ordem das classes no fork.
 *
 * Antes E depois de cada teste: CANCELA o scope do delegate e espera o job (isso fecha a conexão e
 * libera o registro do arquivo), troca por um scope novo e zera a instância em cache. Só zerar a
 * instância (como antes) NÃO bastava: a antiga continuava viva e registrada.
 *
 * Use em todo teste que toque SettingsRepository(context):  @get:Rule val ds = DataStoreSingletonRule()
 */
class DataStoreSingletonRule : ExternalResource() {
    override fun before() = release()
    override fun after() = release()

    companion object {
        fun release() {
            val delegate = Class.forName("com.mpx.player.data.SettingsRepositoryKt")
                .getDeclaredField("dataStore\$delegate").apply { isAccessible = true }.get(null)
            val cls = delegate.javaClass
            val scopeField = cls.getDeclaredField("scope").apply { isAccessible = true }
            val old = scopeField.get(delegate) as CoroutineScope
            old.coroutineContext[Job]?.let { job -> runBlocking { job.cancelAndJoin() } }
            scopeField.set(delegate, CoroutineScope(Dispatchers.IO + SupervisorJob()))
            cls.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(delegate, null)
            forgetActiveFile()
        }

        /** Garantia extra: tira o config_sys do registro estático de arquivos ativos do OkioStorage. */
        private fun forgetActiveFile() {
            val companion = Class.forName("androidx.datastore.core.okio.OkioStorage").getDeclaredField("Companion").get(null)
            @Suppress("UNCHECKED_CAST")
            val active = companion.javaClass.getMethod("getActiveFiles\$datastore_core_okio").invoke(companion) as MutableSet<String>
            synchronized(active) { active.removeAll { it.endsWith("config_sys.preferences_pb") } }
        }
    }
}
