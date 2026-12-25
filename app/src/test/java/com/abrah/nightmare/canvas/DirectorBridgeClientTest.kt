package com.abrah.nightmare.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DirectorBridgeClientTest {
    @Test fun rejectsMalformedPairingBeforeOpeningSocket() {
        assertThrows(IllegalArgumentException::class.java) {
            DirectorBridgeClient.connect(
                """{"transport":"bluetooth","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            )
        }
    }

    @Test fun rejectsInvalidPortAndShortToken() {
        assertThrows(IllegalArgumentException::class.java) {
            DirectorBridgeClient.connect(
                """{"transport":"wifi_direct","host":"127.0.0.1","port":9999,"token":"1234567890123456"}"""
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            DirectorBridgeClient.connect(
                """{"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"short"}"""
            )
        }
    }

    @Test fun pairingPortMatchesTabletProtocol() {
        assertEquals(47651, DirectorBridgeClient.PORT)
    }
}
