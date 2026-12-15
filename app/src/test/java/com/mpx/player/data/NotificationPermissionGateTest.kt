package com.mpx.player.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** POST_NOTIFICATIONS: pede no máximo 1x por processo; nunca abaixo da API 33 nem se já concedida. */
class NotificationPermissionGateTest {
    @Test fun `API 33+ sem permissao pede so na primeira vez`() {
        assertTrue(NotificationPermissionGate.shouldAsk(33, granted = false, alreadyAsked = false))
        assertFalse(NotificationPermissionGate.shouldAsk(33, granted = false, alreadyAsked = true))
        assertFalse(NotificationPermissionGate.shouldAsk(35, granted = false, alreadyAsked = true))
    }

    @Test fun `concedida ou API menor que 33 nunca pede`() {
        assertFalse(NotificationPermissionGate.shouldAsk(33, granted = true, alreadyAsked = false))
        assertFalse(NotificationPermissionGate.shouldAsk(32, granted = false, alreadyAsked = false))
        assertFalse(NotificationPermissionGate.shouldAsk(29, granted = false, alreadyAsked = false))
    }
}
