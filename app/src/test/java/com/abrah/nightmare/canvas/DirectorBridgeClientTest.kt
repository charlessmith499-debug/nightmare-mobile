package com.abrah.nightmare.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.json.JSONObject
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
class DirectorBridgeClientTest {
    private fun answerPair(reader: java.io.BufferedReader, writer: java.io.BufferedWriter,
                           token: String = "1234567890123456") {
        val pair = JSONObject(reader.readLine())
        assertEquals("PAIR", pair.getString("type"))
        assertEquals(false, pair.has("token"))
        val nonce = pair.getString("nonce")
        assertEquals(64, nonce.length)
        assertEquals(DirectorBridgeClient.pairingProof(token, "phone", nonce), pair.getString("proof"))
        writer.write(JSONObject().put("type", "ACK").put("for", "PAIR").put("nonce", nonce)
            .put("proof", DirectorBridgeClient.pairingProof(token, "tablet", nonce)).toString())
        writer.newLine()
        writer.flush()
    }

    @Test fun rendezvousRequestAndResponseHaveBoundedIndependentMarkers() {
        val request = java.io.ByteArrayOutputStream()
        DirectorBluetoothWire.requestConnection(request)
        request.write(42)
        val input = java.io.ByteArrayInputStream(request.toByteArray())
        DirectorBluetoothWire.readConnectionRequest(input)
        assertEquals(42, input.read())
        val ack = java.io.ByteArrayOutputStream()
        DirectorBluetoothWire.acknowledgeConnection(ack)
        DirectorBluetoothWire.readConnectionAcknowledgement(java.io.ByteArrayInputStream(ack.toByteArray()))
        assertThrows(java.io.IOException::class.java) {
            DirectorBluetoothWire.readConnectionRequest(java.io.ByteArrayInputStream(ack.toByteArray()))
        }
        assertThrows(java.io.IOException::class.java) {
            DirectorBluetoothWire.readConnectionAcknowledgement(java.io.ByteArrayInputStream(ByteArray(0)))
        }
    }

    @Test fun rejectsMalformedPairingBeforeOpeningSocket() {
        assertThrows(IllegalArgumentException::class.java) {
            DirectorBridgeClient.connect(
                """{"bridge_version":1,"transport":"bluetooth","host":"192.168.1.5","port":47651,"token":"1234567890123456"}"""
            )
        }
    }

    @Test fun bluetoothRelayAuthenticatesAndExchangesOnPrivateEphemeralPort() {
        val token = "a".repeat(48)
        val header = java.io.ByteArrayOutputStream()
        DirectorBluetoothWire.writeToken(header, token)
        header.write("trailing-protocol".toByteArray())
        val stream = java.io.ByteArrayInputStream(header.toByteArray())
        assertEquals(token, DirectorBluetoothWire.readToken(stream))
        assertEquals("trailing-protocol", stream.readBytes().toString(Charsets.US_ASCII))
        assertThrows(IllegalArgumentException::class.java) {
            DirectorBluetoothWire.readToken(java.io.ByteArrayInputStream("NIGHTMARE_DIRECTOR_BT_1 bad\n".toByteArray()))
        }
        val bytes = ByteArray(150_000) { (it % 251).toByte() }
        val copied = java.io.ByteArrayOutputStream()
        DirectorBluetoothWire.copy(java.io.ByteArrayInputStream(bytes), copied)
        org.junit.Assert.assertArrayEquals(bytes, copied.toByteArray())
        ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val executor = Executors.newSingleThreadExecutor()
            try {
                val handled = executor.submit<Boolean> {
                    // A retry re-authenticates a second private connection,
                    // without changing the selected device/token.
                    repeat(2) {
                        server.accept().use { socket ->
                            socket.soTimeout = 5000
                            val reader = socket.getInputStream().bufferedReader()
                            val writer = socket.getOutputStream().bufferedWriter()
                            answerPair(reader, writer, token)
                            assertEquals("PULL", JSONObject(reader.readLine()).getString("type"))
                            writer.write("{\"type\":\"EMPTY\"}\n")
                            writer.flush()
                        }
                    }
                    true
                }
                DirectorBridgeSession {}.use { session ->
                    val config = JSONObject().put("bridge_version", 1).put("transport", "bluetooth")
                        .put("host", "127.0.0.1").put("port", server.localPort).put("token", token)
                    session.setPairing(config.toString())
                    session.onGroupOwner("127.0.0.1")
                    assertEquals("EMPTY", session.pull().getString("type"))
                    session.retryConnection()
                    assertEquals("EMPTY", session.pull().getString("type"))
                }
                assertEquals(true, handled.get(10, TimeUnit.SECONDS))
            } finally { executor.shutdownNow() }
        }
    }

    @Test fun authenticatedWorkflowTransferDoesNotPullOrRender() {
        val token = "b".repeat(48)
        ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val executor = Executors.newSingleThreadExecutor()
            try {
                val handled = executor.submit<Boolean> {
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val reader = socket.getInputStream().bufferedReader()
                        val writer = socket.getOutputStream().bufferedWriter()
                        answerPair(reader, writer, token)
                        val request = JSONObject(reader.readLine())
                        assertEquals(token, request.getString("token"))
                        assertEquals("PHONE_WORKFLOW", request.getString("type"))
                        val payload = request.getJSONObject("payload")
                        assertEquals("Saved Flow", payload.getString("name"))
                        assertEquals(2, payload.getJSONObject("graph").getInt("format"))
                        writer.write(JSONObject().put("type", "ACK").put("for", "PHONE_WORKFLOW")
                            .put("id", payload.getString("id")).toString())
                        writer.newLine()
                        writer.flush()
                    }
                    true
                }
                val config = JSONObject().put("bridge_version", 1).put("transport", "bluetooth")
                    .put("host", "127.0.0.1").put("port", server.localPort).put("token", token)
                DirectorBridgeClient.connect(config.toString()).use { client ->
                    client.authenticate()
                    val payload = JSONObject().put("id", "0123456789abcdef0123456789abcdef")
                        .put("name", "Saved Flow").put("graph", JSONObject().put("format", 2))
                    val reply = client.exchange("PHONE_WORKFLOW", payload)
                    assertEquals("PHONE_WORKFLOW", reply.getString("for"))
                    assertEquals(payload.getString("id"), reply.getString("id"))
                }
                assertEquals(true, handled.get(10, TimeUnit.SECONDS))
            } finally { executor.shutdownNow() }
        }
    }

    @Test fun rejectsInvalidPortAndShortToken() {
        assertThrows(IllegalArgumentException::class.java) {
            DirectorBridgeClient.connect(
                """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":9999,"token":"1234567890123456"}"""
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            DirectorBridgeClient.connect(
                """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"short"}"""
            )
        }
    }

    @Test fun pairingRejectsDnsAndInvalidIpv4BeforeOpeningSocket() {
        for (host in listOf("example.com", "localhost", "127.0.0.999",
            "127.0.0", "127.0.0.1.evil", "127.0.0.-1")) {
            val pairing = JSONObject().put("bridge_version", 1)
                .put("transport", "wifi_direct").put("host", host)
                .put("port", DirectorBridgeClient.PORT)
                .put("token", "1234567890123456")
            assertThrows(IllegalArgumentException::class.java) {
                DirectorBridgeClient.connect(pairing.toString())
            }
        }
    }

    @Test fun sessionRejectsUnpairedOwnerAndDoesNotReconnectAfterLoss() {
        val states = mutableListOf<String>()
        val session = DirectorBridgeSession { states.add(it) }
        session.setPairing(
            """{"bridge_version":1,"transport":"wifi_direct","host":"192.168.49.1","port":47651,"token":"1234567890123456"}"""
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
                    answerPair(reader, writer)
                    val requests = mutableListOf<JSONObject>()
                    for (reply in listOf("EMPTY", "ACK", "ACK", "ACK")) {
                        val request = JSONObject(reader.readLine())
                        requests.add(request)
                        val response = JSONObject().put("type", reply)
                        if (request.getString("type") == "H3_SETTINGS") {
                            response.put("for", "H3_SETTINGS")
                        }
                        if (request.getString("type") == "RENDER_STATUS") {
                            val payload = request.getJSONObject("payload")
                            response.put("for", "RENDER_STATUS")
                                .put("project_id", payload.getString("project_id"))
                                .put("shot_id", payload.getString("shot_id"))
                                .put("revision", payload.getInt("revision"))
                        }
                        writer.write(response.toString())
                        writer.newLine()
                        writer.flush()
                    }
                    requests
                }
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeSession {}.use { session ->
                session.setPairing(pairing)
                session.onGroupOwner("127.0.0.1")
                assertEquals("EMPTY", session.pull().getString("type"))
                assertEquals("ACK", session.sendSettings(640, 384, 37, 24.0).getString("type"))
                assertEquals("ACK", session.sendRenderStatus("project1", "idle", "shot1", 0, 2).getString("type"))
                assertEquals("ACK", session.sendSettingsUnavailable().getString("type"))
                session.onGroupLost()
                assertThrows(IllegalStateException::class.java) { session.sendSettings(640, 384, 37, 24.0) }
                assertThrows(IllegalStateException::class.java) { session.sendRenderStatus("project1", "idle", "shot1", 0, 2) }
            }
            val requests = received.get(8, TimeUnit.SECONDS)
            assertEquals(listOf("PULL", "H3_SETTINGS", "RENDER_STATUS", "H3_SETTINGS"),
                requests.map { it.getString("type") })
            requests.forEach { assertEquals("1234567890123456", it.getString("token")) }
            assertEquals(640, requests[1].getJSONObject("payload").getInt("width"))
            val status = requests[2].getJSONObject("payload")
            assertEquals("project1", status.getString("project_id"))
            assertEquals("shot1", status.getString("shot_id"))
            assertEquals(2, status.getInt("revision"))
            assertEquals(0, status.getInt("progress_percent"))
            assertEquals(false, requests[3].getJSONObject("payload").getBoolean("available"))
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun settingsErrorDoesNotMasqueradeAsSuccessfulDelivery() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val handled = executor.submit<Int> {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val reader = socket.getInputStream().bufferedReader()
                    val writer = socket.getOutputStream().bufferedWriter()
                    repeat(3) { index ->
                        reader.readLine()
                        val response = if (index == 0) JSONObject().put("type", "ERROR")
                            else JSONObject().put("type", "ACK")
                                .put("for", if (index == 1) "RENDER_STATUS" else "H3_SETTINGS")
                        writer.write(response.toString())
                        writer.newLine()
                        writer.flush()
                    }
                    3
                }
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use { client ->
                assertThrows(IllegalArgumentException::class.java) {
                    client.sendSettings(640, 384, 37, 24.0)
                }
                assertThrows(IllegalArgumentException::class.java) {
                    client.sendSettingsUnavailable()
                }
                assertEquals("ACK", client.sendSettings(640, 384, 37, 24.0).getString("type"))
            }
            assertEquals(3, handled.get(8, TimeUnit.SECONDS))
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun rejectsWrongRevisionStatusAcknowledgements() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val handled = executor.submit<Int> {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val reader = socket.getInputStream().bufferedReader()
                    val writer = socket.getOutputStream().bufferedWriter()
                    repeat(4) { index ->
                        val request = JSONObject(reader.readLine()).getJSONObject("payload")
                        val reply = JSONObject().put("type", "ACK").put("for", "RENDER_STATUS")
                            .put("project_id", if (index == 0) "other" else request.getString("project_id"))
                            .put("shot_id", if (index == 1) "other" else request.getString("shot_id"))
                            .put("revision", if (index == 2) 999 else request.getInt("revision"))
                        writer.write(reply.toString())
                        writer.newLine()
                        writer.flush()
                    }
                    4
                }
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use { client ->
                repeat(3) {
                    assertThrows(IllegalArgumentException::class.java) {
                        client.sendRenderStatus("project1", "generating", "shot_0001", 25, 2)
                    }
                }
                assertEquals("ACK", client.sendRenderStatus("project1", "generating", "shot_0001", 25, 2).getString("type"))
            }
            assertEquals(4, handled.get(8, TimeUnit.SECONDS))
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun malformedRenderTelemetryIsRejectedBeforeWireWrite() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1, java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        try {
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use { client ->
                server.accept().use { remote ->
                    remote.soTimeout = 250
                    assertThrows(IllegalArgumentException::class.java) { client.sendRenderStatus("project1", "rendering", "shot1", 50, 0) }
                    assertThrows(IllegalArgumentException::class.java) { client.sendRenderStatus("project1", "rendering", "../shot1", 50, 1) }
                    assertThrows(IllegalArgumentException::class.java) { client.sendRenderStatus("project1", "rendering\\n", "shot1", 50, 1) }
                    assertThrows(IllegalArgumentException::class.java) { client.sendRenderStatus("project1", "rendering", "shot1", 101, 1) }
                    assertThrows(java.net.SocketTimeoutException::class.java) { remote.getInputStream().read() }
                }
            }
        } finally {
            server.close()
        }
    }

    @Test fun unsafeShotCompletionIdsAreRejectedWithoutWritingToSocket() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        try {
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use { client ->
                server.accept().use { remote ->
                    remote.soTimeout = 250
                    val images = org.json.JSONArray().put(JSONObject()
                        .put("name", "end.png").put("base64", "aGVsbG8="))
                    for (invalidId in listOf("../other", "shot/other", "shot\\nother", "", "a".repeat(129))) {
                        val result = JSONObject().put("type", "SHOT_COMPLETE")
                            .put("version", 1).put("clip_uri", "phone://clip")
                            .put("project_id", "project1").put("shot_id", invalidId)
                            .put("revision", 1)
                        assertThrows(IllegalArgumentException::class.java) {
                            client.submitShotResult(result, images)
                        }
                    }
                    for (invalidId in listOf("../project", "project/other", "project\\nother", "", "p".repeat(129))) {
                        val result = JSONObject().put("type", "SHOT_COMPLETE")
                            .put("version", 1).put("clip_uri", "phone://clip")
                            .put("project_id", invalidId).put("shot_id", "shot1")
                            .put("revision", 1)
                        assertThrows(IllegalArgumentException::class.java) {
                            client.submitShotResult(result, images)
                        }
                    }
                    assertThrows(java.net.SocketTimeoutException::class.java) {
                        remote.getInputStream().read()
                    }
                }
            }
        } finally {
            server.close()
        }
    }

    @Test fun authenticatedShotResultUsesTopLevelFieldsAndRejectsStaleResult() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val requestFuture = executor.submit<JSONObject> {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val request = JSONObject(socket.getInputStream().bufferedReader().readLine())
                    val writer = socket.getOutputStream().bufferedWriter()
                    writer.write(JSONObject().put("type", "ERROR")
                        .put("reason", "shot not queued or revision is stale").toString())
                    writer.newLine()
                    writer.flush()
                    request
                }
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use { client ->
                val result = JSONObject().put("type", "SHOT_COMPLETE").put("version", 1).put("clip_uri", "phone://clip")
                    .put("project_id", "project1").put("shot_id", "shot1")
                    .put("revision", 1)
                    .put("ending_frames", org.json.JSONArray().put("frame.png"))
                val images = org.json.JSONArray().put(JSONObject()
                    .put("name", "frame.png").put("base64", "aGVsbG8="))
                assertEquals("ERROR", client.submitShotResult(result, images).getString("type"))
            }
            val request = requestFuture.get(8, TimeUnit.SECONDS)
            assertEquals("SHOT_COMPLETE", request.getString("type"))
            assertEquals("1234567890123456", request.getString("token"))
            assertEquals("shot1", request.getJSONObject("result").getString("shot_id"))
            assertEquals("frame.png", request.getJSONArray("images")
                .getJSONObject(0).getString("name"))
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }


    @Test fun unsupportedBridgeVersionRevokesPendingConnection() {
        val session = DirectorBridgeSession {}
        val pairing = JSONObject("""{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}""")
        for (version in listOf(2, "1", null)) {
            session.setPairing(pairing.put("bridge_version", 1).toString())
            assertThrows(IllegalArgumentException::class.java) {
                session.setPairing(pairing.put("bridge_version", version).toString())
            }
            assertEquals(null, session.reserveGroupOwner("127.0.0.1"))
        }
    }

    @Test fun duplicateShotCompletionReceivesIdempotentAcknowledgement() {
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
                    repeat(3) { index ->
                        requests.add(JSONObject(reader.readLine()))
                        writer.write(JSONObject().put("type", "RECEIVED").put("project_id", "project1")
                            .put("shot_id", "shot1").put("revision", if (index == 2) 1 else 2)
                            .put("duplicate", index == 1).toString())
                        writer.newLine()
                        writer.flush()
                    }
                    requests
                }
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            val result = JSONObject().put("type", "SHOT_COMPLETE").put("version", 1).put("clip_uri", "phone://clip")
                .put("project_id", "project1").put("shot_id", "shot1")
                .put("revision", 2).put("ending_frames", org.json.JSONArray().put("end.png"))
            val images = org.json.JSONArray().put(JSONObject()
                .put("name", "end.png").put("base64", "aGVsbG8="))
            DirectorBridgeClient.connect(pairing).use { client ->
                assertEquals(false, client.submitShotResult(result, images).getBoolean("duplicate"))
                assertEquals(true, client.submitShotResult(result, images).getBoolean("duplicate"))
                assertThrows(IllegalArgumentException::class.java) { client.submitShotResult(result, images) }
            }
            val requests = received.get(8, TimeUnit.SECONDS)
            assertEquals(3, requests.size)
            assertEquals(requests[0].toString(), requests[1].toString())
            requests.forEach {
                assertEquals("SHOT_COMPLETE", it.getString("type"))
                assertEquals("1234567890123456", it.getString("token"))
            }
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun tcpLossRetriesWithPreviouslyConfirmedOwnerAndFreshAuthentication() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 2,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val received = executor.submit<List<JSONObject>> {
                val requests = mutableListOf<JSONObject>()
                repeat(2) { index ->
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val reader = socket.getInputStream().bufferedReader()
                        val writer = socket.getOutputStream().bufferedWriter()
                        answerPair(reader, writer)
                        requests.add(JSONObject(reader.readLine()))
                        if (index == 1) {
                            writer.write(JSONObject().put("type", "EMPTY").toString())
                            writer.newLine()
                            writer.flush()
                        }
                    }
                }
                requests
            }
            val states = mutableListOf<String>()
            val session = DirectorBridgeSession { states.add(it) }
            try {
                session.setPairing("""{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}""")
                session.onGroupOwner("127.0.0.1")
                assertEquals("connected", states.last())
                assertThrows(java.io.EOFException::class.java) { session.pull() }
                assertEquals("disconnected", states.last())
                // No Wi-Fi Direct group-loss callback occurred. Reuse its
                // confirmed owner, but perform a fresh authenticated handshake.
                session.retryConnection()
                assertEquals("connected", states.last())
                assertEquals("EMPTY", session.pull().getString("type"))
                val requests = received.get(8, TimeUnit.SECONDS)
                assertEquals(listOf("PULL", "PULL"), requests.map { it.getString("type") })
                requests.forEach { assertEquals("1234567890123456", it.getString("token")) }
            } finally {
                session.close()
            }
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }


    @Test fun repeatedGroupOwnerBroadcastDoesNotDropAuthenticatedSession() {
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
                    answerPair(reader, writer)
                    val requests = mutableListOf<JSONObject>()
                    repeat(2) {
                        requests.add(JSONObject(reader.readLine()))
                        writer.write(JSONObject().put("type", "EMPTY").toString())
                        writer.newLine()
                        writer.flush()
                    }
                    requests
                }
            }
            val states = mutableListOf<String>()
            val session = DirectorBridgeSession { states.add(it) }
            try {
                session.setPairing("""{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}""")
                session.onGroupOwner("127.0.0.1")
                assertEquals("EMPTY", session.pull().getString("type"))
                session.onGroupOwner("127.0.0.1")
                assertEquals("EMPTY", session.pull().getString("type"))
                assertEquals(1, states.count { it == "connected" })
                val requests = received.get(8, TimeUnit.SECONDS)
                assertEquals(listOf("PULL", "PULL"), requests.map { it.getString("type") })
                requests.forEach { assertEquals("1234567890123456", it.getString("token")) }
            } finally {
                session.close()
            }
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }


    @Test fun oversizedReplyIsRejectedBeforeNewlineAndConnectionCanClose() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val served = executor.submit<Unit> {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    socket.getInputStream().bufferedReader().readLine()
                    val writer = socket.getOutputStream().bufferedWriter()
                    writer.write("x".repeat(65_537))
                    writer.flush()
                }
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use { client ->
                val error = assertThrows(IllegalArgumentException::class.java) { client.exchange("H3_SETTINGS") }
                assertEquals("Director reply exceeds control limit", error.message)
            }
            served.get(8, TimeUnit.SECONDS)
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }


    @Test fun rejectsMalformedShotRevisionsBeforeSending() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
        try {
            DirectorBridgeClient.connect(pairing).use { client ->
                val images = org.json.JSONArray().put(JSONObject()
                    .put("name", "end.png").put("base64", "aGVsbG8="))
                for (revision in listOf("2", 1.5, 0, -1, 2147483648L)) {
                    val result = JSONObject().put("type", "SHOT_COMPLETE").put("version", 1).put("clip_uri", "phone://clip")
                        .put("project_id", "project1").put("shot_id", "shot1")
                        .put("revision", revision)
                    assertThrows(IllegalArgumentException::class.java) {
                        client.submitShotResult(result, images)
                    }
                }
            }
        } finally {
            server.close()
        }
    }


    @Test fun queuedShotLargerThanControlLimitIsAcceptedWithinBound() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val served = executor.submit<Unit> {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    socket.getInputStream().bufferedReader().readLine()
                    val reply = JSONObject().put("type", "QUEUED")
                        .put("filename", "shot.json")
                        .put("payload", JSONObject().put("shot", "a".repeat(90_000)))
                    val writer = socket.getOutputStream().bufferedWriter()
                    writer.write(reply.toString())
                    writer.newLine()
                    writer.flush()
                }
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use { client ->
                assertEquals(90_000, client.pull().getJSONObject("payload").getString("shot").length)
            }
            served.get(8, TimeUnit.SECONDS)
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun queuedShotAboveOneMiBIsRejectedWithoutNewline() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val served = executor.submit<Unit> {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    socket.getInputStream().bufferedReader().readLine()
                    val writer = socket.getOutputStream().bufferedWriter()
                    writer.write("x".repeat(1_048_577))
                    writer.flush()
                }
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use { client ->
                val error = assertThrows(IllegalArgumentException::class.java) { client.pull() }
                assertEquals("Director reply exceeds control limit", error.message)
            }
            served.get(8, TimeUnit.SECONDS)
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }


    @Test fun queuedUnicodeReplyIsBoundedByUtf8BytesNotCharacters() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val served = executor.submit<Unit> {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    socket.getInputStream().bufferedReader().readLine()
                    val writer = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)
                    val reply = JSONObject().put("type", "QUEUED")
                        .put("payload", JSONObject().put("dialogue", "雪".repeat(400_000)))
                    writer.write(reply.toString())
                    writer.newLine()
                    writer.flush()
                }
            }
            val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
            DirectorBridgeClient.connect(pairing).use { client ->
                val error = assertThrows(IllegalArgumentException::class.java) { client.pull() }
                assertEquals("Director reply exceeds control limit", error.message)
            }
            served.get(8, TimeUnit.SECONDS)
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }


    @Test fun explicitCloseRevokesPairingAndBlocksLateOwnerCallbacks() {
        val states = mutableListOf<String>()
        val session = DirectorBridgeSession { states.add(it) }
        session.setPairing(
            """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
        )
        session.close()
        session.onGroupOwner("127.0.0.1")
        session.retryConnection()
        assertEquals(listOf("waiting_for_group"), states)
        assertThrows(IllegalStateException::class.java) { session.pull() }
    }


    @Test fun pairingReplacementInvalidatesPendingBroadcastOwnerCallback() {
        val gate = DirectorWifiDirectCallbackGate()
        val firstAttempt = gate.begin()
        val pendingBroadcast = gate.nextRefresh()!!
        gate.end() // configurePairing closes the old peer before replacing token.
        assertEquals(false, gate.accept(firstAttempt))
        assertEquals(false, gate.acceptRefresh(pendingBroadcast))
        val replacement = gate.begin()
        assertEquals(false, gate.acceptRefresh(pendingBroadcast))
        assertEquals(true, gate.accept(replacement))
    }

    @Test fun wifiDirectBroadcastPolicyRoutesConnectedDisconnectedAndMissingState() {
        val policy = DirectorWifiDirectBroadcastPolicy
        assertEquals(DirectorWifiDirectBroadcastPolicy.Action.IGNORE, policy.decide(false, true))
        assertEquals(DirectorWifiDirectBroadcastPolicy.Action.IGNORE, policy.decide(false, false))
        assertEquals(DirectorWifiDirectBroadcastPolicy.Action.REFRESH, policy.decide(true, true))
        assertEquals(DirectorWifiDirectBroadcastPolicy.Action.DISCONNECT, policy.decide(true, false))
        assertEquals(DirectorWifiDirectBroadcastPolicy.Action.DISCONNECT, policy.decide(true, null))
    }

    @Test fun disconnectedBroadcastInvalidatesPendingOwnerBeforeAsyncRefresh() {
        val gate = DirectorWifiDirectCallbackGate()
        val oldAttempt = gate.begin()
        val pendingInfo = gate.nextRefresh()!!
        // DirectorPhoneConnection.groupDisconnected delegates immediately to
        // peer.disconnect; it does not wait for requestConnectionInfo.
        gate.end()
        assertEquals(false, gate.accept(oldAttempt))
        assertEquals(false, gate.acceptRefresh(pendingInfo))
        assertEquals(null, gate.nextRefresh())
        val newAttempt = gate.begin()
        assertEquals(false, gate.acceptRefresh(pendingInfo))
        assertEquals(true, gate.accept(newAttempt))
    }

    @Test fun wifiDirectRecoveryRetriesBusyAndTimedOutInvitationsThenStops() {
        val recovery = DirectorWifiDirectRecovery()
        val address = "02:11:22:33:44:55"
        recovery.select(address)
        assertEquals(null, recovery.inviteFailed()) // no retry before a confirmed group
        recovery.confirmed()
        val first = requireNotNull(recovery.groupLost())
        assertEquals(1800L, first.delayMillis)
        assertEquals(address, recovery.take(first))
        val second = requireNotNull(recovery.inviteFailed()) // Android BUSY
        assertEquals(3600L, second.delayMillis)
        assertEquals(address, recovery.take(second))
        val third = requireNotNull(recovery.inviteFailed()) // group formation timeout
        assertEquals(7200L, third.delayMillis)
        assertEquals(address, recovery.take(third))
        assertEquals(null, recovery.inviteFailed())
        assertEquals(null, recovery.take(first))
    }

    @Test fun wifiDirectRecoveryCancelsStaleRetryOnDisconnectOrPairingReplacement() {
        val recovery = DirectorWifiDirectRecovery()
        val address = "02:11:22:33:44:55"
        recovery.select(address)
        recovery.confirmed()
        val removed = requireNotNull(recovery.groupLost())
        recovery.cancel()
        assertEquals(null, recovery.take(removed))
        assertEquals(null, recovery.inviteFailed())

        recovery.select(address)
        recovery.confirmed()
        val stale = requireNotNull(recovery.groupLost())
        recovery.select(address) // even replacement with identical MAC invalidates old ticket
        recovery.confirmed()
        val current = requireNotNull(recovery.groupLost())
        assertEquals(null, recovery.take(stale))
        assertEquals(address, recovery.take(current))
        recovery.confirmed()
        val nextLoss = requireNotNull(recovery.groupLost())
        assertEquals(1800L, nextLoss.delayMillis)
        assertEquals(address, recovery.take(nextLoss))
    }

    @Test fun confirmedGroupLossRequiresFreshConnectBeforeOwnerCanReturn() {
        val gate = DirectorWifiDirectCallbackGate()
        val attempt = gate.begin()
        val lostGroup = gate.nextRefresh()!!
        assertEquals(true, gate.acceptRefresh(lostGroup))
        gate.end() // Android reported groupFormed=false: socket is closed.
        assertEquals(false, gate.active)
        assertEquals(null, gate.nextRefresh()) // Later broadcast cannot revive.
        assertEquals(false, gate.accept(attempt))
        assertEquals(false, gate.acceptRefresh(lostGroup))
        val recovery = DirectorWifiDirectRecovery()
        val address = "02:11:22:33:44:55"
        recovery.select(address)
        recovery.confirmed()
        val scheduled = requireNotNull(recovery.groupLost())
        assertEquals(address, recovery.take(scheduled))
        val newAttempt = gate.begin() // Automatic recovery starts a fresh Android attempt.
        assertEquals(true, gate.accept(newAttempt))
        assertEquals(true, gate.acceptRefresh(gate.nextRefresh()!!))
    }

    @Test fun delayedConnectionFailureCannotRevokeReplacementGeneration() {
        val gate = DirectorWifiDirectCallbackGate()
        val oldAttempt = gate.begin()
        val oldInfo = gate.nextRefresh()!!
        gate.end() // Serialized replacement disconnects authenticated socket.
        val newAttempt = gate.begin()
        val newInfo = gate.nextRefresh()!!
        assertEquals(false, gate.revokeIfCurrent(oldAttempt))
        assertEquals(false, gate.acceptRefresh(oldInfo))
        assertEquals(true, gate.accept(newAttempt))
        assertEquals(true, gate.acceptRefresh(newInfo))
    }

    @Test fun securityExceptionRevokesOnlyCurrentConnectionAttempt() {
        val gate = DirectorWifiDirectCallbackGate()
        val old = gate.begin()
        val pending = gate.nextRefresh()!!
        assertEquals(true, gate.revokeIfCurrent(old))
        assertEquals(false, gate.active)
        assertEquals(false, gate.acceptRefresh(pending))
        val replacement = gate.begin()
        assertEquals(false, gate.revokeIfCurrent(old))
        assertEquals(true, gate.accept(replacement))
        assertEquals(true, gate.revokeIfCurrent(replacement))
        assertEquals(false, gate.active)
    }

    @Test fun staleRefreshSecurityExceptionCannotCloseNewerAttempt() {
        val gate = DirectorWifiDirectCallbackGate()
        gate.begin()
        val stale = gate.nextRefresh()!!
        val latest = gate.nextRefresh()!!
        assertEquals(false, gate.revokeIfRefreshCurrent(stale))
        assertEquals(true, gate.acceptRefresh(latest))
        assertEquals(true, gate.revokeIfRefreshCurrent(latest))
        assertEquals(false, gate.active)
        val replacement = gate.begin()
        assertEquals(false, gate.revokeIfRefreshCurrent(latest))
        assertEquals(true, gate.accept(replacement))
    }

    @Test fun pairingReplacementInvalidatesOldWifiDirectCallbackGeneration() {
        val gate = DirectorWifiDirectCallbackGate()
        val previous = gate.begin()
        val pendingOwner = gate.nextRefresh()!!
        // DirectorPhoneConnection.configurePairing calls peer.disconnect first.
        gate.end()
        assertEquals(false, gate.accept(previous))
        assertEquals(false, gate.acceptRefresh(pendingOwner))
        assertEquals(false, gate.active)
        val next = gate.begin()
        assertEquals(false, gate.accept(previous))
        assertEquals(true, gate.accept(next))
    }

    @Test fun invalidReplacementAddressCannotKeepPreviousAttemptActive() {
        val gate = DirectorWifiDirectCallbackGate()
        val previousAttempt = gate.begin()
        val pendingOwner = gate.nextRefresh()!!
        // Replacement revocation precedes address validation, including a
        // malformed address that would cause connectToDirector to throw.
        gate.end()
        assertEquals(false, gate.accept(previousAttempt))
        assertEquals(false, gate.acceptRefresh(pendingOwner))
        assertEquals(false, gate.active)
    }

    @Test fun deniedReplacementPermissionLeavesOldCallbacksRevoked() {
        val gate = DirectorWifiDirectCallbackGate()
        val oldAttempt = gate.begin()
        val oldRefresh = gate.nextRefresh()!!
        // connectToDirector revokes before checking permission; denied permission
        // must never revive the old connection or leave a pending refresh valid.
        gate.end()
        assertEquals(false, gate.active)
        assertEquals(false, gate.accept(oldAttempt))
        assertEquals(false, gate.acceptRefresh(oldRefresh))
        assertEquals(null, gate.nextRefresh())
    }

    @Test fun replacementGroupRevokesAuthenticatedSocketUntilOwnerIsReconfirmed() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 2,
            java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val served = executor.submit<Boolean> {
                server.accept().use { first ->
                    first.soTimeout = 5000
                    val firstReader = first.getInputStream().bufferedReader()
                    answerPair(firstReader, first.getOutputStream().bufferedWriter())
                    val closedByReplacement = firstReader.read() == -1
                    server.accept().use { second ->
                        second.soTimeout = 5000
                        val reader = second.getInputStream().bufferedReader()
                        val writer = second.getOutputStream().bufferedWriter()
                        answerPair(reader, writer)
                        val request = JSONObject(reader.readLine())
                        writer.apply {
                            write(JSONObject().put("type", "EMPTY").toString())
                            newLine()
                            flush()
                        }
                        closedByReplacement && request.getString("type") == "PULL" &&
                            request.getString("token") == "1234567890123456"
                    }
                }
            }
            val session = DirectorBridgeSession {}
            try {
                session.setPairing("""{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}""")
                session.onGroupOwner("127.0.0.1")
                session.onGroupLost() // Called before starting a replacement Wi-Fi Direct attempt.
                session.retryConnection()
                assertThrows(IllegalStateException::class.java) { session.pull() }
                session.onGroupOwner("127.0.0.1")
                assertEquals("EMPTY", session.pull().getString("type"))
                assertEquals(true, served.get(8, TimeUnit.SECONDS))
            } finally {
                session.close()
            }
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun permissionRevocationInvalidatesPendingWifiDirectOwnerResponse() {
        val gate = DirectorWifiDirectCallbackGate()
        val attempt = gate.begin()
        val pending = gate.nextRefresh()!!
        gate.end() // Permission-revocation path disconnects and revokes the attempt.
        assertEquals(false, gate.acceptRefresh(pending))
        assertEquals(false, gate.accept(attempt))
        assertEquals(false, gate.active)
    }

    @Test fun failedWifiDirectAttemptRevokesPendingRefreshAndCannotRevive() {
        val gate = DirectorWifiDirectCallbackGate()
        val failedAttempt = gate.begin()
        val pendingInfo = gate.nextRefresh()!!
        assertEquals(true, gate.accept(failedAttempt))
        gate.end() // Android connect ActionListener.onFailure revokes the attempt.
        assertEquals(false, gate.accept(failedAttempt))
        assertEquals(false, gate.acceptRefresh(pendingInfo))
        assertEquals(false, gate.active)
        val replacement = gate.begin()
        assertEquals(false, gate.accept(failedAttempt))
        assertEquals(true, gate.accept(replacement))
    }

    @Test fun latestWifiDirectRefreshWinsWithinSameConnectionAttempt() {
        val gate = DirectorWifiDirectCallbackGate()
        gate.begin()
        val old = gate.nextRefresh()!!
        val latest = gate.nextRefresh()!!
        assertEquals(false, gate.acceptRefresh(old))
        assertEquals(true, gate.acceptRefresh(latest))
        gate.end()
        assertEquals(false, gate.acceptRefresh(latest))
        gate.begin()
        assertEquals(false, gate.acceptRefresh(latest))
        val newTicket = gate.nextRefresh()!!
        assertEquals(true, gate.acceptRefresh(newTicket))
    }

    @Test fun staleWifiDirectCallbacksAreRejectedAfterDisconnectAndNewAttempt() {
        val gate = DirectorWifiDirectCallbackGate()
        val first = gate.begin()
        assertEquals(true, gate.accept(first))
        gate.end()
        assertEquals(false, gate.accept(first))
        val second = gate.begin()
        assertEquals(false, gate.accept(first))
        assertEquals(true, gate.accept(second))
        assertEquals(true, gate.accept(gate.current()))
        gate.end()
        assertEquals(false, gate.accept(second))
    }

    @Test fun retryAfterGroupLossOrSessionCloseCannotReviveAuthenticatedSocket() {
        val states = mutableListOf<String>()
        val session = DirectorBridgeSession { states.add(it) }
        val pairing = """{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}"""
        session.setPairing(pairing)
        session.onGroupLost()
        session.retryConnection()
        assertThrows(IllegalStateException::class.java) { session.pull() }
        session.close()
        session.retryConnection()
        assertThrows(IllegalStateException::class.java) { session.pull() }
        assertEquals("disconnected", states.last())
    }

    @Test fun pairingReplacementClearsConfirmedOwnerBeforeRetry() {
        val session = DirectorBridgeSession {}
        val old = """{"bridge_version":1,"transport":"wifi_direct","host":"192.168.49.1","port":47651,"token":"1234567890123456"}"""
        val replacement = """{"bridge_version":1,"transport":"wifi_direct","host":"192.168.49.2","port":47651,"token":"abcdefghijklmnop"}"""
        session.setPairing(old)
        session.setPairing(replacement)
        session.retryConnection()
        assertThrows(IllegalStateException::class.java) { session.pull() }
        session.close()
    }

    @Test fun earlyConnectProbeCanWaitButGroupLossAndInvalidOwnerRevoke() {
        val policy = DirectorWifiDirectBroadcastPolicy
        val wait = DirectorWifiDirectBroadcastPolicy.GroupInfo.WAIT_FOR_GROUP
        val revoke = DirectorWifiDirectBroadcastPolicy.GroupInfo.REVOKE
        val connect = DirectorWifiDirectBroadcastPolicy.GroupInfo.CONNECT
        assertEquals(wait, policy.groupInfo(false, false, false, true, false))
        assertEquals(connect, policy.groupInfo(true, false, true, true, false))
        assertEquals(connect, policy.groupInfo(true, false, true, false, false))
        assertEquals(revoke, policy.groupInfo(false, false, false, true, true))
        assertEquals(revoke, policy.groupInfo(false, false, false, false, false))
        assertEquals(revoke, policy.groupInfo(true, true, true, true, false))
        assertEquals(revoke, policy.groupInfo(true, false, false, true, false))
    }

    @Test fun queuedOwnerSocketReservationCannotReviveAfterGroupLoss() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1, java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 300
        val states = mutableListOf<String>()
        val session = DirectorBridgeSession { states.add(it) }
        try {
            session.setPairing("""{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}""")
            val pending = session.reserveGroupOwner("127.0.0.1")!!
            assertEquals(null, session.reserveGroupOwner("127.0.0.1"))
            session.onGroupLost()
            session.openReservedOwner(pending)
            assertEquals("disconnected", states.last())
            assertThrows(java.net.SocketTimeoutException::class.java) { server.accept() }
            assertThrows(IllegalStateException::class.java) { session.pull() }
        } finally {
            session.close()
            server.close()
        }
    }

    @Test fun replacementPairingRevokesQueuedOwnerReservationEvenWhenMalformed() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1, java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 300
        val session = DirectorBridgeSession {}
        try {
            session.setPairing("""{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}""")
            val pending = session.reserveGroupOwner("127.0.0.1")!!
            assertThrows(IllegalArgumentException::class.java) {
                session.setPairing("""{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"short"}""")
            }
            session.openReservedOwner(pending)
            assertEquals(null, session.reserveGroupOwner("127.0.0.1"))
            assertThrows(java.net.SocketTimeoutException::class.java) { server.accept() }
        } finally {
            session.close()
            server.close()
        }
    }

    @Test fun groupLossClosesSocketWithoutWaitingForBlockedReply() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1, java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newFixedThreadPool(3)
        val requestStarted = java.util.concurrent.CountDownLatch(1)
        val session = DirectorBridgeSession {}
        try {
            val remote = executor.submit<Boolean> {
                server.accept().use { sock ->
                    sock.soTimeout = 4000
                    val reader = sock.getInputStream().bufferedReader()
                    answerPair(reader, sock.getOutputStream().bufferedWriter())
                    val request = JSONObject(reader.readLine())
                    requestStarted.countDown()
                    // Deliberately never reply. Revocation must close the socket.
                    request.getString("type") == "PULL" && reader.read() == -1
                }
            }
            session.setPairing("""{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}""")
            session.onGroupOwner("127.0.0.1")
            val pull = executor.submit<Boolean> { runCatching { session.pull() }.isFailure }
            assertEquals(true, requestStarted.await(3, TimeUnit.SECONDS))
            executor.submit<Unit> { session.onGroupLost() }.get(2, TimeUnit.SECONDS)
            assertEquals(true, remote.get(2, TimeUnit.SECONDS))
            assertEquals(true, pull.get(2, TimeUnit.SECONDS))
            assertThrows(IllegalStateException::class.java) { session.pull() }
        } finally {
            session.close()
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun sessionRejectsTabletWithWrongPairingProof() {
        val server = ServerSocket(DirectorBridgeClient.PORT, 1, java.net.InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        try {
            val served = executor.submit<Boolean> {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val reader = socket.getInputStream().bufferedReader()
                    val pair = JSONObject(reader.readLine())
                    val nonce = pair.getString("nonce")
                    val writer = socket.getOutputStream().bufferedWriter()
                    writer.write(JSONObject().put("type","ACK").put("for","PAIR").put("nonce",nonce)
                        .put("proof",DirectorBridgeClient.pairingProof("wrong-secret-123456","tablet",nonce)).toString())
                    writer.newLine()
                    writer.flush()
                    !pair.has("token") && reader.read() == -1
                }
            }
            val states = mutableListOf<String>()
            DirectorBridgeSession { states.add(it) }.use { session ->
                session.setPairing("""{"bridge_version":1,"transport":"wifi_direct","host":"127.0.0.1","port":47651,"token":"1234567890123456"}""")
                session.onGroupOwner("127.0.0.1")
                assertEquals(false, states.contains("connected"))
                assertEquals("disconnected", states.last())
                assertThrows(IllegalStateException::class.java) { session.pull() }
                assertEquals(true, served.get(8, TimeUnit.SECONDS))
            }
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun pairingPortMatchesTabletProtocol() {
        assertEquals(47651, DirectorBridgeClient.PORT)
    }
}
