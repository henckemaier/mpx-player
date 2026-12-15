package com.mpx.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionCompareTest {
    private fun newer(a: String, b: String) = VersionCompare.isNewer(a, b)

    @Test fun numericoPorComponente() {
        assertTrue(newer("1.10", "1.9"))
        assertFalse(newer("1.9", "1.10"))
        assertTrue(newer("1.7.2", "1.7"))
        assertFalse(newer("1.7", "1.7.0"))
        assertFalse(newer("1.7.0", "1.7"))
        assertEquals(0, VersionCompare.compare("1.7", "1.7.0"))
    }

    @Test fun prefixoV() {
        assertFalse(newer("V1.7.1", "1.7.1"))
        assertFalse(newer("v1.7.1", "1.7.1"))
        assertTrue(newer("v1.8", "V1.7.9"))
    }

    @Test fun preReleaseMenorQueFinal() {
        assertTrue(newer("1.8.0", "1.8.0-rc1"))   // quem esta no RC recebe a final
        assertFalse(newer("1.8.0-rc1", "1.8.0"))
        assertFalse(newer("1.8.0-rc.2", "1.8.0"))
        assertTrue(newer("1.8.1-rc1", "1.8.0"))   // núcleo maior vence mesmo em pre-release
    }

    @Test fun entrePreReleases() {
        assertTrue(newer("1.8.0-rc2", "1.8.0-rc1"))
        assertTrue(newer("1.8.0-rc1", "1.8.0-beta3"))
        assertTrue(newer("1.8.0-rc.2", "1.8.0-rc.1"))
        assertTrue(newer("1.8.0-rc.10", "1.8.0-rc.9"))
        assertFalse(newer("1.8.0-rc1", "1.8.0-rc1"))
    }

    @Test fun qaNaoEhPreRelease() {
        assertFalse(newer("1.7.0", "1.7.0-qa"))
        assertFalse(newer("1.7.0-qa", "1.7.0"))
        assertTrue(newer("1.7.1", "1.7.0-qa"))
    }

    @Test fun metadadosEVazio() {
        assertFalse(newer("1.7.0+build5", "1.7.0"))
        assertFalse(newer("", "1.0.0"))
        assertTrue(newer("1.0.0", ""))
    }

    @Test fun hotfixNaoEhPreRelease() {
        assertTrue(newer("1.7.1-hotfix", "1.7.1"))      // quem esta na final recebe o hotfix
        assertFalse(newer("1.7.1", "1.7.1-hotfix"))
        assertTrue(newer("1.7.1-hotfix2", "1.7.1-hotfix1"))
        assertTrue(newer("1.7.1-hotfix2", "1.7.1-hotfix"))
        assertTrue(newer("1.7.2", "1.7.1-hotfix9"))     // proxima versao ainda vence
        assertFalse(newer("1.7.1-hotfix", "1.7.2"))
        assertFalse(newer("1.7.1-hotfix", "1.7.1-hotfix"))
        assertTrue(newer("1.7.1-hotfix", "1.7.1-rc1"))
        assertTrue(newer("v1.7.1-HOTFIX1", "1.7.1"))
    }
}
