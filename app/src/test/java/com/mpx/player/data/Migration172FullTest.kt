package com.mpx.player.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mpx.player.model.EqSettings
import com.mpx.player.model.Playlist
import com.mpx.player.model.TrackOverride
import com.mpx.player.model.UserSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.robolectric.annotation.Config
import android.app.Application
import org.junit.runner.RunWith
import java.io.File

/**
 * MIGRAÇÃO 1.7.2 -> 1.8 com DataStore REAL: monta o disco como a 1.7.2 deixou (arquivo
 * `datastore/config_sys.preferences_pb` escrito com as chaves LITERAIS da 1.7.2, não pelo código da
 * 1.8) e confere que os repositórios da 1.8 leem tudo IDÊNTICO. Depois repete com um
 * `queue_state.json` corrompido (lixo, truncado, v=99) presente: nada do resto pode mudar.
 */
@RunWith(AndroidJUnit4::class)
// Sem o MpxApp: o onCreate dele dispara uma coroutine de IO (purgeLegacyDesktop/dropUngrantedLrcTree)
// que abre e EDITA o config_sys pelo singleton em paralelo com este teste -> corrida intermitente
// ("multiple DataStores active", e o dropUngrantedLrcTree poderia apagar o lrc_tree montado). O teste
// só precisa de um Context; os repositórios são criados aqui.
@Config(application = Application::class)
class Migration172FullTest {

    /** Ao fim: tira o registro/singleton deste teste (não vaza p/ a próxima classe do mesmo sandbox). */
    @After fun releaseDataStore() = resetSettingsDataStoreSingleton()

    /**
     * `Context.dataStore` (preferencesDataStore) é um singleton por processo; no Robolectric o
     * sandbox é compartilhado entre testes e o singleton ficaria preso ao filesDir do teste anterior.
     * Zera a instância em cache (por reflexão) para este teste abrir o arquivo recém-montado.
     */
    private fun resetSettingsDataStoreSingleton() {
        val delegate = Class.forName("com.mpx.player.data.SettingsRepositoryKt")
            .getDeclaredField("dataStore\$delegate").apply { isAccessible = true }.get(null)
        val inst = delegate.javaClass.getDeclaredField("INSTANCE").apply { isAccessible = true }
        inst.set(delegate, null)
        forgetActiveSettingsFile()
    }

    /**
     * O DataStore (OkioStorage) guarda num conjunto ESTÁTICO os arquivos com instância ativa e falha
     * ("There are multiple DataStores active for the same file", OkioStorage.kt:65) se outra for
     * criada p/ o mesmo arquivo. Outros testes Robolectric do mesmo sandbox (ex.: os que sobem o
     * PlaybackService/AppContainer) abrem o config_sys pelo singleton e nunca o fecham; com o
     * singleton zerado acima, a instância antiga não é mais usada, então tiramos o registro dela.
     * Só teste (o app real tem uma instância por processo).
     */
    private fun forgetActiveSettingsFile() {
        val companion = Class.forName("androidx.datastore.core.okio.OkioStorage").getDeclaredField("Companion").get(null)
        @Suppress("UNCHECKED_CAST")
        val active = companion.javaClass.getMethod("getActiveFiles\$datastore_core_okio").invoke(companion) as MutableSet<String>
        synchronized(active) { active.removeAll { it.endsWith("config_sys.preferences_pb") } }
    }

    private val tree = "content://com.android.externalstorage.documents/tree/primary%3ALetras"
    private val levels = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
    private val custom = listOf(12, 11, 10, 9, 8, 7, 6, 5, 4, 3)

    private val expectedSettings = UserSettings(
        theme = 2, customColor = 0xFF112233.toInt(), oled = true, font = 1, cover = 2,
        scanlines = false, glow = false, cursor = false, monoCovers = true, crossfade = true,
        lrcTreeUri = tree, lastScan = 1_700_000_000_000L, playlistsImported = 4,
        eq = EqSettings(
            enabled = false, preset = "CUSTOM", levels = levels, custom = custom, preamp = 15,
            bassBoost = true, surround = true, loudness = true,
        ),
        shuffle = true, repeatMode = 1,
    )

    private val playlists = listOf(
        Playlist(Playlist.FAVORITES_ID, Playlist.FAVORITES_NAME, trackKeys = listOf("music/a/01.mp3", "music/a/02.mp3", "music/z/ç.flac"), locked = true),
        Playlist("p1", "Treino", photo = "/data/user/0/com.mpx.player/files/playlist_covers/p1.jpg", trackKeys = listOf("music/b/x.mp3", "music/b/y.mp3")),
        Playlist("p2", "Calma ☾", photo = "/data/user/0/com.mpx.player/files/playlist_covers/p2.jpg", trackKeys = emptyList()),
        Playlist("p3", "Sem foto", photo = null, trackKeys = listOf("music/c/1.mp3")),
    )
    private val overrides = mapOf(
        "music/a/01.mp3" to TrackOverride(title = "Novo titulo", cover = null),
        "music/a/02.mp3" to TrackOverride(title = null, cover = "/data/user/0/com.mpx.player/files/covers/2.jpg"),
        "music/b/x.mp3" to TrackOverride(title = "Outro", cover = "/data/user/0/com.mpx.player/files/covers/x.jpg"),
    )
    private val archive = "youtube abc123\nyoutube def456\nyoutube ghi789\n"

    /** Escreve o DataStore como a 1.7.2: instância própria, chaves literais, fechada antes de a 1.8 abrir. */
    private suspend fun write172DataStore(filesDir: File) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ds = PreferenceDataStoreFactory.create(scope = scope) { File(filesDir, "datastore/config_sys.preferences_pb").also { it.parentFile?.mkdirs() } }
        ds.edit {
            it[intPreferencesKey("theme")] = 2
            it[intPreferencesKey("custom_color")] = 0xFF112233.toInt()
            it[booleanPreferencesKey("oled")] = true
            it[intPreferencesKey("font")] = 1
            it[intPreferencesKey("cover")] = 2
            it[booleanPreferencesKey("scanlines")] = false
            it[booleanPreferencesKey("glow")] = false
            it[booleanPreferencesKey("cursor")] = false
            it[booleanPreferencesKey("mono_covers")] = true
            it[booleanPreferencesKey("crossfade")] = true
            it[stringPreferencesKey("lrc_tree")] = tree
            it[longPreferencesKey("last_scan")] = 1_700_000_000_000L
            it[intPreferencesKey("playlists_imported")] = 4
            it[booleanPreferencesKey("eq_on")] = false
            it[stringPreferencesKey("eq_preset")] = "CUSTOM"
            it[stringPreferencesKey("eq_levels")] = levels.joinToString(",")
            it[stringPreferencesKey("eq_custom")] = custom.joinToString(",")
            it[intPreferencesKey("eq_preamp")] = 15
            it[booleanPreferencesKey("fx_bass")] = true
            it[booleanPreferencesKey("fx_surround")] = true
            it[booleanPreferencesKey("fx_loud")] = true
            it[booleanPreferencesKey("player_shuffle")] = true
            it[intPreferencesKey("player_repeat")] = 1
        }
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancelAndJoin()
    }

    private fun write172Files(dir: File) {
        File(dir, "playlists.json").writeText(PlaylistLogic.toJson(playlists))
        File(dir, "overrides.json").writeText(OverrideLogic.toJson(overrides))
        File(dir, "ytdlp_archive.txt").writeText(archive)
    }

    /** arquivo -> bytes, TUDO em filesDir (inclusive o DataStore), exceto o que for [except]. */
    private fun snapshot(root: File, except: Set<String> = emptySet()): Map<String, List<Byte>> =
        root.walkTopDown().filter { it.isFile }
            .associate { it.relativeTo(root).path.replace('\\', '/') to it.readBytes().toList() }
            .filterKeys { it !in except }

    private suspend fun assertEverythingIdentical(ctx: Context, label: String) {
        val s = SettingsRepository(ctx).settings.first()
        assertEquals("$label: settings", expectedSettings, s)
        assertEquals("$label: playlists/favoritos", playlists, PlaylistRepository(ctx).playlists.value)
        assertEquals("$label: overrides", overrides, OverrideRepository(ctx).overrides.value)
        assertEquals("$label: historico yt-dlp", archive, File(ctx.filesDir, "ytdlp_archive.txt").readText())
        assertEquals("$label: entradas do historico", 3, ArchiveLogic.entries(archive))
    }

    @Test fun instalacao172Completa_leIdenticaNa18_eFilaCorrompidaNaoAfetaNada() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = ctx.filesDir
        resetSettingsDataStoreSingleton()
        write172DataStore(dir)
        write172Files(dir)
        val queueFile = File(dir, "queue_state.json")
        assertFalse(queueFile.exists())

        // 1) sem fila (instalação 1.7.2 pura): tudo idêntico e load() == null, sem criar arquivo
        val base = snapshot(dir)
        assertNull(QueueStore(queueFile).load())
        assertEverythingIdentical(ctx, "sem fila")
        assertFalse(queueFile.exists())
        assertEquals("nada em filesDir foi tocado", base, snapshot(dir))

        // pasta de letras: com permissão persistida a chave fica; sem ela é descartada (e só ela)
        assertFalse(SettingsRepository(ctx).dropUngrantedLrcTree(listOf(tree)))
        assertEquals(tree, SettingsRepository(ctx).settings.first().lrcTreeUri)

        // 2) fila corrompida de 3 jeitos, na presença de todos esses dados
        val valid = QueueCodec.toJson(
            SavedQueue(
                items = (1..20).map { SavedEntry(it.toLong(), it * 1.5, it % 2) },
                index = 3, positionMs = 1000, shuffle = true, repeat = 1, label = "X", savedAt = 1,
            ),
        )
        val corruptions = mapOf(
            "lixo" to "\u0000\u0001 isso nao e json {{{",
            "truncado" to valid.substring(0, valid.length / 2),
            "v=99" to valid.replace("\"v\":1", "\"v\":99"),
        )
        for ((name, content) in corruptions) {
            queueFile.writeText(content)
            val before = snapshot(dir, except = setOf("queue_state.json"))
            val errors = mutableListOf<Throwable>()
            assertNull("$name: load deve ser null", QueueStore(queueFile) { errors += it }.load())
            if (name != "v=99") assertTrue("$name: erro de parse reportado", errors.isNotEmpty())
            assertEverythingIdentical(ctx, name)
            assertEquals("$name: o resto de filesDir intacto", before, snapshot(dir, except = setOf("queue_state.json")))
            assertEquals("$name: arquivo corrompido nao foi alterado pelo load", content, queueFile.readText())
        }

        // 3) um save válido por cima da corrupção recupera a fila e continua sem afetar o resto
        val store = QueueStore(queueFile)
        val q = QueueCodec.fromJson(valid)!!
        store.save(q)
        assertEquals(q, store.load())
        assertEverythingIdentical(ctx, "apos save sobre corrupcao")
        assertFalse(File(dir, "queue_state.json.tmp").exists())
    }

    @Test fun backupDe172_semPlaylistsNemOverrides_usaPadroesDaVersaoNova() = runBlocking {
        // instalação 1.7.2 mínima (só DataStore parcial): ausentes viram padrão, sem exceção
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = ctx.filesDir
        assertTrue(PlaylistRepository(ctx).playlists.value.single().id == Playlist.FAVORITES_ID)
        assertTrue(OverrideRepository(ctx).overrides.value.isEmpty())
        assertNull(QueueStore(File(dir, "queue_state.json")).load())
    }
}
