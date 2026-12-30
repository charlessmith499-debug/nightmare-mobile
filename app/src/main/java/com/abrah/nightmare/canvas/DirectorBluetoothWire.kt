package com.abrah.nightmare.canvas

internal object DirectorBluetoothWire {
    const val SERVICE = "Nightmare Director"
    val UUID: java.util.UUID = java.util.UUID.fromString("b371f33b-e65b-4f58-801b-1c1222c6ec09")
    private const val PREFIX = "NIGHTMARE_DIRECTOR_BT_1 "
    fun validToken(token: String) = token.length == 48 && token.all { it in '0'..'9' || it in 'a'..'f' }
    fun writeToken(output: java.io.OutputStream, token: String) {
        require(validToken(token))
        output.write((PREFIX + token + "\n").toByteArray(Charsets.US_ASCII))
        output.flush()
    }
    fun readToken(input: java.io.InputStream): String {
        val line = java.io.ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) throw java.io.EOFException("Bluetooth pairing header missing")
            if (c == 10) break
            require(c in 32..126 && line.size() < PREFIX.length + 48) { "Invalid Bluetooth pairing header" }
            line.write(c)
        }
        val value = line.toString("US-ASCII")
        require(value.startsWith(PREFIX))
        return value.removePrefix(PREFIX).also { require(validToken(it)) }
    }
    fun copy(input: java.io.InputStream, output: java.io.OutputStream) {
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return
            if (n > 0) {
                output.write(buffer, 0, n)
                output.flush()
            }
        }
    }
}
