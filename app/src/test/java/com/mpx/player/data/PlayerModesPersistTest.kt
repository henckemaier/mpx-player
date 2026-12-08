package com.mpx.player.data

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.mpx.player.model.UserSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A4: shuffle e repeat persistidos em "config_sys" (chaves player_shuffle / player_repeat).
 * `SettingsRepository.toSettings` e privado e a classe exige Context: mesma convencao do
 * UpdateVersionTest (Unsafe.allocateInstance + reflexao; o metodo nao usa estado da instancia).
 */
class PlayerModesPersistTest {

    private val repo: Any = run {
        val unsafeCls = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeCls.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        unsafeCls.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SettingsRepository::class.java)!!
    }
    private val toSettings = SettingsRepository::class.java
        .getDeclaredMethod("toSettings", Preferences::class.java).apply { isAccessible = true }

    private fun read(p: Preferences) = toSettings.invoke(repo, p) as UserSettings

    private val shuffleKey = booleanPreferencesKey("player_shuffle")
    private val repeatKey = intPreferencesKey("player_repeat")

    @Test fun `padrao sem nada salvo e shuffle desligado e repeat OFF`() {
        val s = read(emptyPreferences())
        assertFalse(s.shuffle); assertEquals(0, s.repeatMode)
    }

    @Test fun `valores salvos voltam como foram (todas as combinacoes)`() {
        for (sh in listOf(false, true)) for (rp in 0..2) {
            val s = read(mutablePreferencesOf(shuffleKey to sh, repeatKey to rp))
            assertEquals(sh, s.shuffle); assertEquals(rp, s.repeatMode)
        }
    }

    @Test fun `repeat invalido no arquivo vira OFF (nao crasha o player)`() {
        for (bad in listOf(-1, 3, 99, Int.MAX_VALUE, Int.MIN_VALUE))
            assertEquals("bad=$bad", 0, read(mutablePreferencesOf(repeatKey to bad)).repeatMode)
    }

    @Test fun `as chaves novas nao colidem com as legadas ds_ da migracao 1_7_1`() {
        assertFalse(LegacyDesktopCleanup.isLegacyDesktopKey("player_shuffle"))
        assertFalse(LegacyDesktopCleanup.isLegacyDesktopKey("player_repeat"))
    }

    @Test fun `o padrao do UserSettings e coerente`() {
        val d = UserSettings()
        assertFalse(d.shuffle); assertEquals(0, d.repeatMode); assertTrue(d.repeatMode in 0..2)
    }
}
