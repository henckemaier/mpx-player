package com.mpx.player.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.rules.ExternalResource
import java.lang.reflect.Field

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
 * REFLEXÃO EM INTERNOS DO DATASTORE - conferido por javap em androidx.datastore 1.1.1:
 *  - com.mpx.player.data.SettingsRepositoryKt.dataStore$delegate (o `by preferencesDataStore`)
 *  - PreferenceDataStoreSingletonDelegate.scope (CoroutineScope) e .INSTANCE (DataStore volátil)
 *  - OkioStorage.Companion.getActiveFiles$datastore_core_okio() (Set estático de arquivos ativos)
 * Se um upgrade do DataStore mudar algum deles, a Rule FALHA com mensagem dizendo qual (não passa
 * em silêncio). Só teste: nada disso existe no app.
 *
 * Use em todo teste que toque SettingsRepository(context):  @get:Rule val ds = DataStoreSingletonRule()
 */
class DataStoreSingletonRule : ExternalResource() {
    override fun before() = release()
    override fun after() = release()

    companion object {
        private const val CHECKED = "datastore 1.1.1"

        private fun field(owner: Class<*>, name: String): Field = runCatching {
            owner.getDeclaredField(name).apply { isAccessible = true }
        }.getOrElse { error("DataStoreSingletonRule: campo '$name' não encontrado em ${owner.name} (conferido em $CHECKED); atualize a Rule") }

        fun release() {
            val holder = runCatching { Class.forName("com.mpx.player.data.SettingsRepositoryKt") }
                .getOrElse { error("DataStoreSingletonRule: SettingsRepositoryKt não encontrado; atualize a Rule") }
            val delegate = field(holder, "dataStore\$delegate").get(null)
                ?: error("DataStoreSingletonRule: delegate Context.dataStore nulo; atualize a Rule")
            val cls = delegate.javaClass
            val scopeField = field(cls, "scope")
            val instanceField = field(cls, "INSTANCE")
            val old = scopeField.get(delegate) as? CoroutineScope
                ?: error("DataStoreSingletonRule: '${cls.name}.scope' não é CoroutineScope (conferido em $CHECKED); atualize a Rule")
            old.coroutineContext[Job]?.let { job -> runBlocking { job.cancelAndJoin() } }
            scopeField.set(delegate, CoroutineScope(Dispatchers.IO + SupervisorJob()))
            instanceField.set(delegate, null)
            forgetActiveFile()
        }

        /** Garantia extra: tira o config_sys do registro estático de arquivos ativos do OkioStorage. */
        private fun forgetActiveFile() {
            val storage = runCatching { Class.forName("androidx.datastore.core.okio.OkioStorage") }
                .getOrElse { error("DataStoreSingletonRule: OkioStorage não encontrado (conferido em $CHECKED); atualize a Rule") }
            val companion = field(storage, "Companion").get(null)
            val getter = runCatching { companion.javaClass.getMethod("getActiveFiles\$datastore_core_okio") }
                .getOrElse { error("DataStoreSingletonRule: OkioStorage.activeFiles não encontrado (conferido em $CHECKED); atualize a Rule") }
            @Suppress("UNCHECKED_CAST")
            val active = getter.invoke(companion) as MutableSet<String>
            synchronized(active) { active.removeAll { it.endsWith("config_sys.preferences_pb") } }
        }
    }
}
