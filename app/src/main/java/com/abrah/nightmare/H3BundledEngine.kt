package com.abrah.nightmare

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** Test APK's own ABI 112 engine. Only the signed APK can provide this asset.
 * Verify before publishing to internal runtime storage; never use ABI 111 downloads.
 */
internal object H3BundledEngine {
    private const val ROOT = "h3-av-engine"
    private const val NAME = "libdit_engine.so"
    private data class Manifest(val bytes: Long, val digest: String)
    private fun manifest(context: Context): Manifest {
        val words = context.assets.open("$ROOT/manifest.txt").bufferedReader().use { it.readText() }.trim().split(Regex("\\s+"))
        require(words.size == 3 && words[0] == "112") { "H3 AV requires ABI 112" }
        val bytes = words[1].toLong()
        require(bytes in 1..(128L shl 20) && words[2].matches(Regex("[0-9a-f]{64}"))) { "Invalid bundled engine manifest" }
        return Manifest(bytes, words[2])
    }
    fun available(context: Context): Boolean = runCatching { manifest(context); true }.getOrDefault(false)
    private fun hex(md: MessageDigest): String = md.digest().joinToString("") { "%02x".format(it) }
    private fun hash(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return hex(md)
    }
    @Synchronized fun ensure(context: Context, dir: File) {
        val expected = manifest(context)
        check(dir.isDirectory || dir.mkdirs())
        val target = File(dir, NAME)
        if (target.length() == expected.bytes && hash(target) == expected.digest) return
        val part = File(dir, "$NAME.av112.part")
        try {
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            context.assets.open("$ROOT/$NAME").use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        check(total <= expected.bytes) { "Bundled ABI 112 engine exceeds manifest" }
                        md.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                    }
                    output.fd.sync()
                }
            }
            check(total == expected.bytes && hex(md) == expected.digest) { "Bundled ABI 112 engine checksum failed" }
            part.setReadable(true, false)
            part.setExecutable(true, false)
            check(part.renameTo(target)) { "Cannot install bundled ABI 112 engine" }
        } finally { part.delete() }
    }
}
