package com.mpx.player.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mpx.player.model.Playlist
import com.mpx.player.model.TrackOverride
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * MIGRAÇÃO 1.7.2 -> 1.8: um aparelho com o estado da 1.7.2 (sem queue_state.json) abre na 1.8 com
 * load() == null e NADA mais é tocado: configurações (shuffle/repeat), playlists/favoritos,
 * overrides e histórico do yt-dlp continuam lidos com os mesmos valores.
 */
@RunWith(AndroidJUnit4::class)
class QueueMigration172Test {

    /** Isola o DataStore real (singleton config_sys): este teste usa SettingsRepository(ctx). */
    @get:Rule val dataStore = DataStoreSingletonRule()

    @Test fun instalacao172_semFila_naoTocaNadaDoResto() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = ctx.filesDir

        // --- monta o estado "1.7.2" ---
        val fav = Playlist(Playlist.FAVORITES_ID, Playlist.FAVORITES_NAME, trackKeys = listOf("music/a/01.mp3", "music/a/02.mp3"), locked = true)
        val mine = Playlist("p1", "Treino", trackKeys = listOf("music/b/x.mp3"))
        val playlistsJson = PlaylistLogic.toJson(listOf(fav, mine))
        File(dir, "playlists.json").writeText(playlistsJson)
        val overridesJson = OverrideLogic.toJson(mapOf("music/a/01.mp3" to TrackOverride(title = "Novo titulo", cover = null)))
        File(dir, "overrides.json").writeText(overridesJson)
        val archive = "youtube abc123\nyoutube def456\n"
        File(dir, "ytdlp_archive.txt").writeText(archive)
        File(dir, "lyrics").mkdirs()
        File(dir, "lyrics/01.lrc").writeText("[00:01.00]oi")
        val settings177 = SettingsRepository(ctx)
        settings177.setShuffle(true)
        settings177.setRepeatMode(2)
        settings177.setTheme(3)

        val before = snapshot(dir)
        assertFalse(File(dir, "queue_state.json").exists())

        // --- "abre a 1.8": repositórios novos sobre os mesmos arquivos + QueueStore ---
        val queue = QueueStore(File(dir, "queue_state.json"))
        assertNull(queue.load())
        val s = SettingsRepository(ctx).settings.first()
        val playlists = PlaylistRepository(ctx).playlists.value

        assertEquals(true, s.shuffle)
        assertEquals(2, s.repeatMode)
        assertEquals(3, s.theme)
        assertEquals(listOf(Playlist.FAVORITES_ID, "p1"), playlists.map { it.id })
        assertEquals(fav.trackKeys, playlists[0].trackKeys)
        assertEquals(mine.trackKeys, playlists[1].trackKeys)
        assertEquals("Novo titulo", OverrideLogic.fromJson(File(dir, "overrides.json").readText())["music/a/01.mp3"]?.title)

        // load() não criou nem alterou nada
        assertFalse(File(dir, "queue_state.json").exists())
        assertFalse(File(dir, "queue_state.json.tmp").exists())
        assertEquals(before, snapshot(dir))
        assertEquals(archive, File(dir, "ytdlp_archive.txt").readText())
        assertEquals("[00:01.00]oi", File(dir, "lyrics/01.lrc").readText())
        assertTrue(playlistsJson.isNotEmpty())
    }

    /** caminho relativo -> conteúdo, só de arquivos de filesDir (ignora o datastore, que o DataStore reescreve). */
    private fun snapshot(root: File): Map<String, String> =
        root.walkTopDown().filter { it.isFile && !it.relativeTo(root).path.replace('\\', '/').startsWith("datastore/") }
            .associate { it.relativeTo(root).path.replace('\\', '/') to it.readText() }
}
