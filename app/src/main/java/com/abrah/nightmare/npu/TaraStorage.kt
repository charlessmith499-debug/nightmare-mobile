package com.abrah.nightmare.npu

import android.content.Context
import com.abrah.nightmare.BackendProcess
import com.abrah.nightmare.BuildConfig
import android.util.Log
import java.io.File
import java.io.RandomAccessFile

internal object TaraStorage {
    enum class Mode(val label: String) {
        AUTOMATIC("Automatic"),
        PERFORMANCE("Performance"),
        CONSERVE("Memory conservation"),
        STORAGE("Storage-backed expansion"),
    }

    val capsMiB = listOf(128, 256, 512, 1024)
    private const val RESERVE = 2L shl 30
    private val locked = mutableSetOf<String>()

    private fun prefs(context: Context) = context.getSharedPreferences("tara_storage", Context.MODE_PRIVATE)
    fun mode(context: Context) =
        Mode.entries.firstOrNull { it.name == prefs(context).getString("mode", null) } ?: Mode.AUTOMATIC
    fun setMode(context: Context, mode: Mode) { prefs(context).edit().putString("mode", mode.name).apply() }
    fun capMiB(context: Context) = prefs(context).getInt("cap", 512).takeIf { it in capsMiB } ?: 512
    fun setCap(context: Context, mib: Int) { prefs(context).edit().putInt("cap", mib).apply() }

    fun checkpointDir(context: Context) = File(context.filesDir, "tara-checkpoints").apply { mkdirs() }
    private fun cacheDir(context: Context) = File(context.cacheDir, "tara-guide")
    private fun bytesIn(dir: File) = dir.listFiles().orEmpty().filter(File::isFile).sumOf(File::length)
    fun cacheBytes(context: Context) = bytesIn(cacheDir(context))
    fun checkpointBytes(context: Context) = bytesIn(checkpointDir(context))

    private const val TAEH3_BYTES = 22_709_752L
    private const val TAEH3_SHA256 = "4fd022bfcab08772fe0536b17ea1a3bbb5625be11e397868d1c5d891863d4c13"

    @Synchronized
    fun tinyDecoder(context: Context): File? = runCatching {
        val dir = File(context.filesDir, "tara-assets").apply { mkdirs() }
        val target = File(dir, "taeh3-${TAEH3_SHA256.take(12)}.safetensors")
        if (target.length() == TAEH3_BYTES && TaraCheckpoint.digest(target) == TAEH3_SHA256) {
            return target
        }
        val temp = File.createTempFile("taeh3-", ".part", dir)
        try {
            context.assets.open("tara/taeh3.safetensors").use { source ->
                temp.outputStream().use { destination ->
                    source.copyTo(destination)
                    destination.fd.sync()
                }
            }
            check(temp.length() == TAEH3_BYTES && TaraCheckpoint.digest(temp) == TAEH3_SHA256)
            check(temp.renameTo(target))
            target
        } finally {
            temp.delete()
        }
    }.getOrNull()

    private fun diagnosticDir(context: Context) = File(context.filesDir, "tara-diagnostics")
    private fun archiveName(output: File) = output.name.takeIf {
        it.matches(Regex("""[A-Za-z0-9_-]{1,100}\.mp4"""))
    }?.plus(".txt")

    private fun readReport(file: File): String? = runCatching {
        file.takeIf { it.isFile && it.length() in 1..131_072 }?.readText()
    }.getOrNull()

    @Synchronized fun diagnostics(context: Context): String {
        if (!TaraTelemetry.isRunning()) {
            readReport(File(diagnosticDir(context), "latest.txt"))?.let {
                return if ("In progress at last snapshot" in it) "Previous job interrupted · last saved snapshot\n\n$it" else it
            }
        }
        return snapshot(context)
    }

    @Synchronized fun outputDiagnostics(context: Context, output: File): String? {
        val name = archiveName(output) ?: return null
        return readReport(File(diagnosticDir(context), name))
    }

    @Synchronized fun persistDiagnostics(context: Context, output: File? = null) {
        runCatching {
            val dir = diagnosticDir(context).apply { mkdirs() }
            val text = snapshot(context) + (output?.let { "Output ${it.name}\n" } ?: "")
            TaraCheckpoint.writeAtomically(File(dir, "latest.txt"), text)
            output?.let(::archiveName)?.let { name ->
                TaraCheckpoint.writeAtomically(File(dir, name), text)
                dir.listFiles().orEmpty().filter { it.name.endsWith(".mp4.txt") }
                    .sortedByDescending(File::lastModified).drop(8).forEach(File::delete)
            }
        }.onFailure { Log.w("TaraDiagnostics", "Unable to save diagnostics", it) }
    }

    private fun snapshot(context: Context): String {
        val keys = setOf("MemTotal", "MemAvailable", "SwapTotal", "SwapFree")
        val memory = readFields("/proc/meminfo", ':', keys)
        val paging = readFields("/proc/vmstat", ' ', setOf("pswpin", "pswpout"))
        val swap = runCatching {
            File("/proc/swaps").useLines { lines ->
                lines.drop(1).map { line ->
                    when {
                        "zram" in line -> "zram"
                        line.isNotBlank() -> "other system swap"
                        else -> null
                    }
                }.filterNotNull().distinct().toList().joinToString(", ").ifBlank { "none listed" }
            }
        }.getOrDefault("unavailable")
        val tail = BackendProcess.newestLaunch()
        val segment = Regex("""\[tara-segment] (\d+/\d+ [\w.-]+, available \d+ MiB, cut cache [\d.]+ MiB)""")
        val buffers = Regex("""(?:compute buffer size: [\d.]+ MB\((?:RAM|VRAM)\)|prepared params backend buffers \([\d.]+ MB, \d+ tensors, \d+ blocks, (?:RAM|VRAM)\)) on [\w.-]+""")
        return buildString {
            appendLine("Nightmare TARA diagnostics")
            appendLine("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Physical RAM ${memory["MemTotal"] ?: "unavailable"}")
            appendLine("Available RAM ${memory["MemAvailable"] ?: "unavailable"}")
            appendLine("System swap total ${memory["SwapTotal"] ?: "unavailable"}, free ${memory["SwapFree"] ?: "unavailable"}")
            appendLine("Kernel swap backing $swap")
            appendLine("System swap pages read ${paging["pswpin"] ?: "unavailable"}, written ${paging["pswpout"] ?: "unavailable"}")
            appendLine("Guide disk cache ${cacheBytes(context) shr 20} MiB, cap ${capMiB(context)} MiB")
            appendLine("Checkpoint storage ${checkpointBytes(context) shr 20} MiB")
            appendLine("Free working storage ${context.filesDir.usableSpace shr 20} MiB")
            appendLine("Chip temperatures are kernel zones selected by name and scaled from millidegrees. Firmware calibration is unavailable.")
            val chip = com.abrah.nightmare.ChipTemps.read()?.description().orEmpty()
            appendLine("Current kernel zones ${chip.ifBlank { "unavailable" }}")
            appendLine("Current battery ${com.abrah.nightmare.BatteryHeat.celsius(context)?.let { "$it °C" } ?: "unavailable"}")
            appendLine("CPU, GPU and NPU utilization counters unavailable in this report")
            append(TaraTelemetry.report())
            segment.findAll(tail.joinToString("\n")).lastOrNull()?.groupValues?.get(1)?.let {
                appendLine("Last diffusion segment $it")
            }
            tail.asReversed().asSequence().mapNotNull { buffers.find(it) }.map { it.value }.distinct().take(12).forEach {
                appendLine(it)
            }
        }
    }

    private fun readFields(path: String, separator: Char, keys: Set<String>): Map<String, String> = runCatching {
        File(path).useLines { lines ->
            lines.mapNotNull { line ->
                val name = line.substringBefore(separator)
                if (name in keys) name to line.substringAfter(separator).trim() else null
            }.toMap()
        }
    }.getOrDefault(emptyMap())

    fun checkStorage(dir: File, needed: Long) {
        val free = dir.usableSpace
        check(free > 0 && free - RESERVE >= needed) {
            "TARA needs about ${needed shr 20} MiB of working storage with 2 GiB reserved. ${free shr 20} MiB is free."
        }
    }

    @Synchronized
    fun clearGuideCache(context: Context) {
        cacheDir(context).listFiles().orEmpty().forEach {
            if (it.nameWithoutExtension !in locked) it.delete()
        }
    }

    /** A serialized, immutable NMV stream. A lease protects it while a job slices guide frames. */
    class Guide internal constructor(val file: File, private val key: String) : AutoCloseable {
        override fun close() = release(key)
    }

    @Synchronized
    private fun release(key: String) { locked.remove(key) }

    fun guide(context: Context, key: String, bytes: Long, write: (File) -> Unit): Guide? {
        val dir = cacheDir(context).apply { mkdirs() }
        val cap = capMiB(context).toLong() shl 20
        if (bytes > cap || dir.usableSpace - RESERVE < bytes) return null
        val file = File(dir, "$key.nmv")
        val checksum = File(dir, "$key.sha")
        synchronized(this) {
            if (!locked.add(key)) return null
            val stale = dir.listFiles().orEmpty()
                .filter { it.extension == "nmv" && it.nameWithoutExtension !in locked }
                .sortedBy(File::lastModified)
            var space = bytesIn(dir) - file.length() + bytes
            for (candidate in stale) {
                if (space <= cap) break
                val size = candidate.length()
                if (candidate.delete()) {
                    space -= size
                    File(dir, "${candidate.nameWithoutExtension}.sha").delete()
                }
            }
            if (space > cap) { release(key); return null }
        }
        try {
            val stored = checksum.takeIf { it.isFile && it.length() <= 80 }?.readText()?.trim()
            if (file.length() != bytes || stored == null || TaraCheckpoint.digest(file) != stored) {
                val temp = File(dir, "$key.tmp")
                try {
                    write(temp)
                    check(temp.length() == bytes) { "TARA guide cache has an invalid frame length." }
                    RandomAccessFile(temp, "rw").use { it.fd.sync() }
                    val digest = TaraCheckpoint.digest(temp)
                    check(temp.renameTo(file)) { "Could not publish the prepared TARA guide." }
                    TaraCheckpoint.writeAtomically(checksum, digest)
                } finally {
                    temp.delete()
                }
            }
            file.setLastModified(System.currentTimeMillis())
            return Guide(file, key)
        } catch (e: Exception) {
            release(key)
            throw e
        }
    }
}
