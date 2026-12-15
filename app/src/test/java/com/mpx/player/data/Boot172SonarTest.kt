package com.mpx.player.data

import android.app.Application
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
import com.mpx.player.model.UserSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Sonar (bloqueio do PR final): o ARRANQUE REAL (MpxApp.onCreate) sobre dados da 1.7.2, deterministico:
 * chama as MESMAS duas funcoes (purgeLegacyDesktop e dropUngrantedLrcTree, nessa ordem) sobre a fixture
 * 1.7.2 com o DataStore REAL (config_sys, chaves literais da 1.7.2), com a pasta de letras (SAF) concedida e
 * nao concedida, e confere que o resto fica IDENTICO. Application simples: nenhuma coroutine paralela.
 * ESCRITO sob a regra de build: ainda nao executado.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class Boot172SonarTest {

    @get:Rule val dataStore = DataStoreSingletonRule()

    private val tree = "content://com.android.externalstorage.documents/tree/primary%3ALetras"
    private val levels = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
    private val custom = listOf(12, 11, 10, 9, 8, 7, 6, 5, 4, 3)
    private val dsFile = "datastore/config_sys.preferences_pb"
    private val legacyFiles = setOf("datastore/ds_pairing.preferences_pb", "sync_index.json")

    private val expected = UserSettings(
        theme = 2, customColor = 0xFF112233.toInt(), oled = true, font = 1, cover = 2,
        scanlines = false, glow = false, cursor = false, monoCovers = true, crossfade = true,
        lrcTreeUri = tree, lastScan = 1_700_000_000_000L, playlistsImported = 4,
        eq = EqSettings(
            enabled = false, preset = "CUSTOM", levels = levels, custom = custom, preamp = 15,
            bassBoost = true, surround = true, loudness = true,
        ),
        shuffle = true, repeatMode = 1,
    )

    /** DataStore como a 1.7.2 deixou (+ chaves ds_* do desktop-sync se [withLegacy], como um backup da 1.7.0). */
    private suspend fun writeDataStore(filesDir: File, withLegacy: Boolean) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ds = PreferenceDataStoreFactory.create(scope = scope) {
            File(filesDir, dsFile).also { it.parentFile?.mkdirs() }
        }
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
            if (withLegacy) {
                it[stringPreferencesKey("ds_host")] = "192.168.0.10:8099"
                it[stringPreferencesKey("ds_token")] = "tok_1234567890abcdef"
            }
        }
        scope.coroutineContext[Job]!!.cancelAndJoin()
    }

    private fun writeFiles(dir: File, withLegacy: Boolean) {
        File(dir, "playlists.json").writeText("[{\"id\":\"fav\",\"name\":\"FAVORITAS\",\"trackKeys\":[\"music/a/01.mp3\"],\"locked\":true}]")
        File(dir, "overrides.json").writeText("{\"music/a/01.mp3\":{\"title\":\"Novo titulo\"}}")
        File(dir, "ytdlp_archive.txt").writeText("youtube abc123\nyoutube def456\n")
        File(dir, "lyrics").mkdirs(); File(dir, "lyrics/01.lrc").writeText("[00:01.00]oi")
        if (withLegacy) {
            File(dir, "datastore/ds_pairing.preferences_pb").apply { parentFile?.mkdirs() }.writeText("host+token")
            File(dir, "sync_index.json").writeText("[{\"r\":\"abc\",\"k\":\"music/mpx/a.mp3\",\"m\":42}]")
        }
    }

    private fun snapshot(root: File, except: Set<String>): Map<String, List<Byte>> =
        root.walkTopDown().filter { it.isFile }
            .associate { it.relativeTo(root).path.replace('\\', '/') to it.readBytes().toList() }
            .filterKeys { it !in except }

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    /** Os dois passos do MpxApp.onCreate, na mesma ordem. */
    private suspend fun boot(granted: List<String>): Pair<LegacyDesktopCleanup.Result, Boolean> {
        val repo = SettingsRepository(ctx)
        val purge = repo.purgeLegacyDesktop { throw AssertionError("onError nao deve ser chamado: $it") }
        val dropped = repo.dropUngrantedLrcTree(granted)
        return purge to dropped
    }

    private suspend fun setup(withLegacy: Boolean): File {
        DataStoreSingletonRule.release()
        writeDataStore(ctx.filesDir, withLegacy); writeFiles(ctx.filesDir, withLegacy)
        return ctx.filesDir
    }

    private suspend fun settings() = SettingsRepository(ctx).settings.first()

    @Test fun `1_7_2 pura com a pasta de letras CONCEDIDA - nada muda, lrc_tree preservado, 2a abertura tambem`() = runBlocking {
        val dir = setup(withLegacy = false)
        val before = snapshot(dir, setOf(dsFile))
        val (purge, dropped) = boot(listOf("content://x", tree))
        assertFalse("1.7.2 nao tem legado: nada removido", purge.changed); assertFalse(dropped)
        assertEquals(expected, settings())
        assertEquals("arquivos (fora o datastore) identicos", before, snapshot(dir, setOf(dsFile)))
        val (p2, d2) = boot(listOf(tree))
        assertFalse(p2.changed); assertFalse(d2)
        assertEquals(expected, settings())
    }

    @Test fun `1_7_2 pura com a pasta NAO concedida - so o lrc_tree vira sem pasta, o resto identico`() = runBlocking {
        val dir = setup(withLegacy = false)
        val before = snapshot(dir, setOf(dsFile))
        val (purge, dropped) = boot(emptyList())
        assertFalse(purge.changed); assertTrue("pasta sem permissao e descartada", dropped)
        val s = settings()
        assertNull(s.lrcTreeUri)
        assertEquals("o resto das configuracoes identico", expected.copy(lrcTreeUri = null), s)
        assertEquals(before, snapshot(dir, setOf(dsFile)))
        val (_, again) = boot(emptyList())
        assertFalse("2a abertura nao faz nada", again)
    }

    @Test fun `permissao de OUTRA pasta nao conta - lrc_tree descartado`() = runBlocking {
        setup(withLegacy = false)
        val (_, dropped) = boot(listOf("content://com.android.externalstorage.documents/tree/primary%3AOutra"))
        assertTrue(dropped)
        assertNull(settings().lrcTreeUri)
    }

    @Test fun `backup da 1_7_0 com token do desktop - purge remove SO o legado e o resto fica identico (SAF concedida e nao)`() = runBlocking {
        for (granted in listOf(listOf(tree), emptyList<String>())) {
            val dir = setup(withLegacy = true)
            val skip = setOf(dsFile) + legacyFiles
            val keep = snapshot(dir, skip)
            val (purge, dropped) = boot(granted)
            assertTrue(purge.changed)
            assertEquals(legacyFiles, purge.removedFiles.toSet())
            assertEquals("chaves ds_host e ds_token", 2, purge.removedKeys)
            assertFalse(File(dir, "datastore/ds_pairing.preferences_pb").exists()); assertFalse(File(dir, "sync_index.json").exists())
            assertEquals(granted.isEmpty(), dropped)
            assertEquals(if (granted.isEmpty()) expected.copy(lrcTreeUri = null) else expected, settings())
            assertEquals("musicas/playlists/overrides/historico/letras intactos", keep, snapshot(dir, skip))
            val (again, _) = boot(granted)
            assertFalse("idempotente", again.changed)
        }
    }
}
