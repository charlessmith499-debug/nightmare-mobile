package com.abrah.nightmare.npu

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Private diagnostic evidence only. Never read by resume, generation or framing checks. */
internal object H3RejectedEnding {
    private const val MAX_FRAMES = 14
    private const val MAX_BYTES = 16L * 1024 * 1024
    private const val RESERVE = 256L * 1024 * 1024
    private const val HEADER = 20L
    private val archive = Regex("H3-ending-[0-9]+-shot[0-9]+-attempt[12][.]zip")
    private fun home(noBackup: File) = File(noBackup, "h3-rejected-endings")

    fun available(noBackup: File): List<File> = home(noBackup).listFiles().orEmpty()
        .filter { it.isFile && archive.matches(it.name) }
        .sortedByDescending { it.lastModified() }

    // Serialize writers only. Readers never see a partial ZIP, even after process death.
    @Synchronized
    fun capture(
        noBackup: File, raw: File, width: Int, height: Int, count: Int, shot: Int, attempt: Int,
        evidence: Map<Int, H3FramingCheck.Evidence>, cancelled: () -> Boolean,
        usableSpace: (File) -> Long = { it.usableSpace }
    ): File {
        fun checkActive() {
            if (cancelled()) throw CancellationException("Rejected ending capture cancelled")
        }
        checkActive()
        require(width in 1..4096 && height in 1..4096 && count > 0 && shot > 0 && attempt in 1..2)
        val stride = width.toLong() * height * 3
        // Reserve space for PPM headers, ZIP metadata and level-zero DEFLATE overhead.
        val keep = minOf(count, MAX_FRAMES, ((MAX_BYTES - 64 * 1024) / stride).toInt())
        check(keep > 0) { "Frame exceeds diagnostic limit" }
        val first = count - keep
        val dir = home(noBackup)
        check(dir.isDirectory || dir.mkdirs())
        val temp = File(dir, "writing.tmp")
        if (temp.exists()) check(temp.delete())
        check(usableSpace(dir) >= RESERVE + MAX_BYTES) { "Insufficient diagnostic space" }
        val previous = available(noBackup)
        // A process can die just after the rename and before pruning. Bound that
        // extra archive before another write, even if storage cleanup fails.
        previous.drop(2).forEach { check(it.delete()) }
        val now = System.currentTimeMillis()
        var stamp = now
        fun destination() = File(dir, "H3-ending-$stamp-shot$shot-attempt$attempt.zip")
        while (destination().exists()) stamp++
        val target = destination()
        try {
            RandomAccessFile(raw, "r").use { input ->
                fun littleInt() = Integer.reverseBytes(input.readInt())
                check(input.readInt() == 0x4e4d5631 && littleInt() == width &&
                    littleInt() == height && littleInt() == count) { "Inconsistent NMV1 header" }
                val fps = littleInt()
                check(fps > 0 && input.length() == HEADER + count * stride) { "Incomplete NMV1" }
                input.seek(HEADER + first * stride)
                val buffer = ByteArray(64 * 1024)
                ZipOutputStream(temp.outputStream().buffered(64 * 1024)).use { zip ->
                    zip.setLevel(0)
                    zip.putNextEntry(ZipEntry("manifest.txt"))
                    zip.write(buildString {
                        appendLine("rejected=true shot=$shot attempt=$attempt utc_ms=$now")
                        appendLine("width=$width height=$height fps=$fps format=RGB888")
                        appendLine("source_frames=$count first=$first endpoint=${count - 1}")
                        for (i in first until count) appendLine("frame-$i.ppm ${evidence[i]?.name ?: "unsampled"}")
                    }.toByteArray())
                    zip.closeEntry()
                    // Binary PPM keeps the exact validator pixels without bitmap conversion.
                    val header = "P6\n$width $height\n255\n".toByteArray()
                    for (i in first until count) {
                        zip.putNextEntry(ZipEntry("frame-$i.ppm"))
                        zip.write(header)
                        var remaining = stride.toInt()
                        while (remaining > 0) {
                            checkActive()
                            val n = minOf(remaining, buffer.size)
                            input.readFully(buffer, 0, n)
                            zip.write(buffer, 0, n)
                            remaining -= n
                        }
                        zip.closeEntry()
                    }
                }
            }
            checkActive()
            check(temp.length() in 1L..MAX_BYTES && temp.renameTo(target))
            previous.getOrNull(1)?.delete()
            return target
        } finally {
            temp.delete()
        }
    }
}
