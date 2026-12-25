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

    @Test fun sessionRejectsUnpairedOwnerAndDoesNotReconnectAfterLoss() {
        val states = mutableListOf<String>()
        val session = DirectorBridgeSession { states.add(it) }
        session.setPairing(
            """{"transport":"wifi_direct","host":"192.168.49.1","port":47651,"token":"1234567890123456"}"""
        )
        session.onGroupOwner("192.168.49.2")
        assertEquals("owner_mismatch", states.last())
        session.onGroupLost()
        session.retryConnection()
        assertEquals("disconnected", states.last())
        assertThrows(IllegalStateException::class.java) { session.pull() }
        session.close()
    }

    @Test fun pairingPortMatchesTabletProtocol() {
        assertEquals(47651, DirectorBridgeClient.PORT)
    }
}
