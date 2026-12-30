package org.nightmare.director

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class DirectorBluetoothWireTest {
    @Test fun preambleNeverConsumesProtocolBytes() {
        val token = "b".repeat(48)
        val output = ByteArrayOutputStream()
        DirectorBluetoothWire.writeToken(output, token)
        output.write("PAIR\n".toByteArray())
        val input = ByteArrayInputStream(output.toByteArray())
        assertEquals(token, DirectorBluetoothWire.readToken(input))
        assertEquals("PAIR\n", input.readBytes().toString(Charsets.US_ASCII))
        assertThrows(IllegalArgumentException::class.java) {
            DirectorBluetoothWire.writeToken(output, "bad")
        }
        val data = ByteArray(70_000) { (it % 251).toByte() }
        val copy = ByteArrayOutputStream()
        DirectorBluetoothWire.copy(ByteArrayInputStream(data), copy)
        assertArrayEquals(data, copy.toByteArray())
    }
}
