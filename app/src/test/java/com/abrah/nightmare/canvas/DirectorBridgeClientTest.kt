package com.abrah.nightmare.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.json.JSONObject
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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

    @Test fun authenticatedPullSettingsAndStatusExchange() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val received = executor.submit<List<JSONObject>> {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val reader = socket.getInputStream().bufferedReader()
                    val writer = socket.getOutputStream().bufferedWriter()
                    val requests = mutableListOf<JSONObject>()
                    for (reply in listOf("EMPTY", "ACK", "ACK")) {
                        val request = JSONObject(reader.readLine())
                        requests.add(request)
                        writer.write(JSONObject().put("type", reply).toString())
                        writer.newLine()
                        writer.flush()
                    }
                    requests
                }
            }
            val pairing = """{"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use { client ->
                assertEquals("EMPTY", client.pull().getString("type"))
                assertEquals("ACK", client.sendSettings(640, 384, 37, 24.0).getString("type"))
                assertEquals("ACK", client.sendRenderStatus("project1", "idle", "shot1", 0).getString("type"))
            }
            val requests = received.get(8, TimeUnit.SECONDS)
            assertEquals(listOf("PULL", "H3_SETTINGS", "RENDER_STATUS"),
                requests.map { it.getString("type") })
            requests.forEach { assertEquals("1234567890123456", it.getString("token")) }
            assertEquals(640, requests[1].getJSONObject("payload").getInt("width"))
            assertEquals("project1", requests[2].getJSONObject("payload").getString("project_id"))
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun pairingPortMatchesTabletProtocol() {
        assertEquals(47651, DirectorBridgeClient.PORT)
    }
}
