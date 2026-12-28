package com.abrah.nightmare

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Verified staging of the paired Director native ABI 113 runtime.
 *
 * The phone backend is an ELF executable: Android only permits launching the
 * APK-installed copy in nativeLibraryDir. Never execute a downloaded file from
 * app-private storage. Staging verifies the candidate, but does not activate it.
 * Activation requires a matching phone APK with the ABI 113 backend installed.
 */
internal object DirectorAbi113Bundle {
    private const val ABI = 113
    private val expected = setOf(
        "libstable_diffusion_core.so",
        "dit-engine-abi113.zip",
        "libdit_engine.so",
        "libggml-htp-v79.so",
        "libggml-htp-v81.so"
    )

    private fun sha(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun requireArm64Elf(file: File) {
        file.inputStream().use { input ->
            val header = ByteArray(20)
            if (java.io.DataInputStream(input).runCatching { readFully(header) }.isFailure ||
                header[0] != 0x7f.toByte() || header[1] != 'E'.code.toByte() ||
                header[2] != 'L'.code.toByte() || header[3] != 'F'.code.toByte() ||
                header[4] != 2.toByte() || // ELFCLASS64
                header[5] != 1.toByte() || // ELFDATA2LSB: Android ARM64 is little-endian
                header[6] != 1.toByte() || // EV_CURRENT
                // Android native shared objects must be ET_DYN, not ET_EXEC.
                header[16] != 3.toByte() || header[17] != 0.toByte() ||
                header[18] != 183.toByte() || header[19] != 0.toByte()
            ) throw IOException("Not an ARM64 ELF: ${file.name}")
        }
    }

    /**
     * Recover an interrupted multi-library activation before starting a new
     * one. Never discard an existing rollback directory without restoring it.
     */
    @Synchronized
    fun recoverInterruptedActivation(context: Context): Boolean {
        val recovered = recoverInterruptedFiles(BackendProcess.runtimeDir(context))
        BackendProcess.forgetRuntime()
        return recovered
    }

    /** File-only recovery entry point also exercised by JVM crash regressions. */
    internal fun recoverInterruptedFiles(runtime: File): Boolean {
        val rollback = File(runtime, ".director-abi113-rollback")
        if (!rollback.exists()) return true
        // A successful activation removes its backup directory only after
        // publishing the marker. Never treat an orphaned directory as proof
        // of a completed installation.
        File(runtime, ".director-abi113-active").delete()
        var restored = true
        for (name in listOf("libdit_engine.so", "libggml-htp-v79.so", "libggml-htp-v81.so")) {
            val backup = File(rollback, name)
            val orphan = File(runtime, name + ".interrupted")
            // A prior power loss may have moved the only surviving original
            // to the temporary path. Do not accept an empty rollback directory
            // as recovery success while that displaced original still exists.
            if (!backup.exists()) {
                // An absent original must be recorded before any replacement
                // is installed. Otherwise a crash leaves the new library
                // looking like an ordinary pre-existing runtime file.
                val absent = File(rollback, name + ".original-absent")
                val target = File(runtime, name)
                if (!absent.isFile || orphan.exists()) {
                    // Missing backup and missing absence record are ambiguous:
                    // never claim a fully recovered ordinary runtime.
                    restored = false
                } else if (target.exists() && !target.delete()) {
                    restored = false
                } else if (!absent.delete()) {
                    restored = false
                }
                continue
            }
            val target = File(runtime, name)
            val temporary = File(runtime, name + ".interrupted")
            // A prior recovery attempt may have left the displaced file.
            // Do not destroy it unless the original backup is still present.
            if (temporary.exists() && !temporary.delete()) {
                restored = false
                continue
            }
            if (target.exists() && !target.renameTo(temporary)) {
                restored = false
                continue
            }
            if (backup.renameTo(target)) {
                temporary.delete()
            } else {
                if (temporary.exists()) temporary.renameTo(target)
                restored = false
            }
        }
        if (restored && rollback.listFiles().orEmpty().isEmpty()) rollback.deleteRecursively()
        return restored
    }

    /** Validate every installed native library against the paired manifest.
     * A marker alone is not proof that an interrupted or damaged runtime is usable.
     */
    fun activeRuntimeVerified(context: Context): Boolean = runCatching {
        val runtime = BackendProcess.runtimeDir(context)
        val candidate = File(context.noBackupFilesDir, "director-abi113-candidates/verified")
        val manifest = JSONObject(File(candidate, "director-abi113-manifest.json").readText())
        if (manifest.getInt("native_abi") != ABI ||
            !matchingApkBackend(context) ||
            File(runtime, ".director-abi113-rollback").exists()) return@runCatching false
        val marker = File(runtime, ".director-abi113-active")
        if (!marker.isFile || marker.readText() !=
            manifest.getString("engine_run") + ":" + manifest.getString("backend_run")) {
            return@runCatching false
        }
        val entries = manifest.getJSONArray("files")
        for (name in listOf("libdit_engine.so", "libggml-htp-v79.so", "libggml-htp-v81.so")) {
            val record = (0 until entries.length()).map { entries.getJSONObject(it) }
                .single { it.getString("name") == name }
            val installed = File(runtime, name)
            if (!installed.isFile || installed.length() != record.getLong("bytes") ||
                !sha(installed).equals(record.getString("sha256"), true)) {
                return@runCatching false
            }
        }
        true
    }.getOrDefault(false)

    /** A candidate is usable only with the exact backend executable installed
     * by the APK. This prevents ABI 113 engine / ABI 111 backend mixing.
     * No downloaded ELF is ever executed from writable storage.
     */
    fun matchingApkBackend(context: Context): Boolean {
        val candidate = File(context.noBackupFilesDir, "director-abi113-candidates/verified")
        val manifest = runCatching {
            JSONObject(File(candidate, "director-abi113-manifest.json").readText())
        }.getOrNull() ?: return false
        if (manifest.optInt("native_abi") != ABI) return false
        val records = manifest.optJSONArray("files") ?: return false
        var record: JSONObject? = null
        for (i in 0 until records.length()) {
            val item = records.optJSONObject(i) ?: return false
            if (item.optString("name") == BackendProcess.EXECUTABLE) record = item
        }
        val entry = record ?: return false
        val installed = File(context.applicationInfo.nativeLibraryDir, BackendProcess.EXECUTABLE)
        return installed.isFile && installed.length() == entry.optLong("bytes") &&
            runCatching { sha(installed).equals(entry.getString("sha256"), true) }.getOrDefault(false)
    }

    /**
     * Install the verified Director engine only after the APK's native backend
     * matches the same signed-build manifest. Caller must stop the backend
     * process before activation; no in-place truncation of dlopen'ed libraries.
     * Ordinary ABI 111 engine is preserved for rollback.
     */
    @Synchronized
    fun activateEngine(context: Context, backendStopped: Boolean): Boolean {
        if (!backendStopped || !matchingApkBackend(context)) return false
        if (!recoverInterruptedActivation(context)) return false
        // Reinstalling an already verified pair must be idempotent. Replacing
        // the same live libraries would unnecessarily risk a partial swap.
        if (activeRuntimeVerified(context)) return true
        val candidate = File(context.noBackupFilesDir, "director-abi113-candidates/verified")
        val manifest = JSONObject(File(candidate, "director-abi113-manifest.json").readText())
        val records = manifest.getJSONArray("files")
        val required = listOf("libdit_engine.so", "libggml-htp-v79.so", "libggml-htp-v81.so")
        for (name in required) {
            val record = (0 until records.length()).map { records.getJSONObject(it) }
                .single { it.getString("name") == name }
            val file = File(candidate, name)
            require(file.isFile && file.length() == record.getLong("bytes") &&
                sha(file).equals(record.getString("sha256"), true))
        }
        val runtime = BackendProcess.runtimeDir(context).apply { mkdirs() }
        val staging = File(runtime, ".director-abi113-staging")
        staging.deleteRecursively()
        check(staging.mkdirs())
        try {
            for (name in required) {
                val file = File(staging, name)
                File(candidate, name).copyTo(file)
                file.setReadable(true, false)
                file.setExecutable(true, false)
            }
            // A multi-file install is not a single rename. Back up all three
            // destinations before swapping any of them; on failure restore
            // every original and leave the activation marker absent.
            val rollback = File(runtime, ".director-abi113-rollback")
            require(!rollback.exists()) { "Unrecovered Director runtime backup" }
            check(rollback.mkdirs())
            val marker = File(runtime, ".director-abi113-active")
            marker.delete()
            val moved = mutableListOf<String>()
            try {
                for (name in required) {
                    val original = File(runtime, name)
                    if (original.exists()) {
                        if (!original.renameTo(File(rollback, name))) {
                            throw IOException("Cannot preserve existing runtime $name")
                        }
                    } else {
                        // Durable absence record distinguishes a new ABI 113
                        // library from an original that must be restored.
                        val absent = File(rollback, name + ".original-absent")
                        absent.outputStream().use { it.fd.sync() }
                    }
                    moved.add(name)
                }
                for (name in required) {
                    if (!File(staging, name).renameTo(File(runtime, name))) {
                        throw IOException("Cannot activate Director ABI 113 $name")
                    }
                }
                // Verify the actual installed bytes after the three renames,
                // not only the source candidate. A truncated or mismatched
                // destination must roll back before the active marker exists.
                for (name in required) {
                    val record = (0 until records.length()).map { records.getJSONObject(it) }
                        .single { it.getString("name") == name }
                    val installed = File(runtime, name)
                    if (!installed.isFile || installed.length() != record.getLong("bytes") ||
                        !sha(installed).equals(record.getString("sha256"), true)) {
                        throw IOException("Installed ABI 113 native library verification failed: $name")
                    }
                }
                // Preserve the ordinary engine for explicit ABI 111 rollback.
                val ordinary = File(rollback, "libdit_engine.so")
                val spare = File(runtime, "libdit_engine.so.abi111-spare")
                if (ordinary.exists() && !spare.exists()) {
                    if (!ordinary.copyTo(spare).isFile) throw IOException("Cannot preserve ABI 111 engine")
                }
                marker.writeText(manifest.getString("engine_run") + ":" +
                    manifest.getString("backend_run"))
                // The transaction is committed. These are obsolete rollback
                // files, not a pending interrupted install. Keeping them would
                // cause the next activation to restore old DSP libraries.
                rollback.deleteRecursively()
                BackendProcess.forgetRuntime()
                return true
            } catch (failure: Exception) {
                marker.delete()
                // Only delete destinations whose originals were already
                // moved into rollback. An untouched original must survive
                // a failure while backing up a later library.
                for (name in moved) File(runtime, name).delete()
                for (name in moved) {
                    val old = File(rollback, name)
                    val absent = File(rollback, name + ".original-absent")
                    if (old.exists() && !old.renameTo(File(runtime, name))) {
                        failure.addSuppressed(IOException("Failed restoring $name"))
                    } else if (absent.exists() && !absent.delete()) {
                        failure.addSuppressed(IOException("Failed clearing absent-original record for $name"))
                    }
                }
                BackendProcess.forgetRuntime()
                throw failure
            } finally {
                // If a restore rename failed, keep the original files on
                // disk for recovery instead of deleting the only backups.
                if (rollback.listFiles().orEmpty().isEmpty()) rollback.deleteRecursively()
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Import the exact CI artifact ZIP through Android's document picker.
     * All entries are flat, allowlisted, size bounded and independently
     * verified by stage() before they can become a candidate runtime.
     * The ZIP never supplies executable paths or arbitrary filenames.
     */
    @Synchronized
    fun importArtifactZip(context: Context, uri: android.net.Uri): File {
        val root = File(context.cacheDir, "director-abi113-import")
        if (root.exists()) check(root.deleteRecursively())
        check(root.mkdirs())
        val allowed = expected + "director-abi113-manifest.json"
        val seen = mutableSetOf<String>()
        var total = 0L
        try {
            val source = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open paired runtime document")
            java.util.zip.ZipInputStream(source.buffered()).use { archive ->
                while (true) {
                    val entry = archive.nextEntry ?: break
                    val name = entry.name
                    require(!entry.isDirectory && name in allowed && seen.add(name)) {
                        "Unexpected or duplicate paired runtime entry"
                    }
                    val destination = File(root, name)
                    destination.outputStream().buffered().use { output ->
                        val buffer = ByteArray(65536)
                        var entryBytes = 0L
                        while (true) {
                            val count = archive.read(buffer)
                            if (count < 0) break
                            entryBytes += count
                            total += count
                            require(entryBytes <= 128L * 1024 * 1024 &&
                                total <= 192L * 1024 * 1024) { "Paired runtime exceeds size limit" }
                            output.write(buffer, 0, count)
                        }
                    }
                    archive.closeEntry()
                }
            }
            require(seen == allowed) { "Incomplete paired ABI 113 artifact" }
            return stage(context, root)
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * Source is an extracted CI pairing artifact directory. All files must be
     * direct children; manifest names cannot escape the source directory.
     * No runtime executable or ordinary ABI 111 installation is overwritten.
     */
    @Synchronized
    fun stage(context: Context, source: File): File {
        val manifestFile = File(source, "director-abi113-manifest.json")
        val manifest = JSONObject(manifestFile.readText())
        require(manifest.getInt("schema") == 1 && manifest.getInt("native_abi") == ABI &&
            manifest.getString("architecture") == "arm64-v8a")
        require(manifest.getString("engine_run").isNotBlank() &&
            manifest.getString("backend_run").isNotBlank())
        val entries = manifest.getJSONArray("files")
        require(entries.length() == expected.size)
        val actual = mutableSetOf<String>()
        for (i in 0 until entries.length()) {
            val record = entries.getJSONObject(i)
            val name = record.getString("name")
            require(name in expected && actual.add(name))
            val file = File(source, name)
            require(file.isFile && file.canonicalFile.parentFile == source.canonicalFile)
            require(file.length() == record.getLong("bytes") && file.length() > 1024)
            require(sha(file).equals(record.getString("sha256"), ignoreCase = true))
        }
        require(actual == expected)
        requireArm64Elf(File(source, "libdit_engine.so"))
        requireArm64Elf(File(source, "libstable_diffusion_core.so"))
        ZipFile(File(source, "dit-engine-abi113.zip")).use { archive ->
            val entriesInZip = archive.entries().asSequence().toList()
            require(entriesInZip.size == 1 && entriesInZip[0].name == "libdit_engine.so")
            val digest = MessageDigest.getInstance("SHA-256")
            archive.getInputStream(entriesInZip[0]).use { stream ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            val extractedSha = digest.digest().joinToString("") { "%02x".format(it) }
            require(extractedSha == sha(File(source, "libdit_engine.so")))
        }
        val parent = File(context.noBackupFilesDir, "director-abi113-candidates").apply { mkdirs() }
        val destination = File(parent, "verified")
        val pending = File(parent, "pending")
        pending.deleteRecursively()
        check(pending.mkdirs())
        try {
            for (name in expected) File(source, name).copyTo(File(pending, name))
            manifestFile.copyTo(File(pending, manifestFile.name))
            // Reverify after copying; source may be modified concurrently.
            for (i in 0 until entries.length()) {
                val record = entries.getJSONObject(i)
                val file = File(pending, record.getString("name"))
                require(file.length() == record.getLong("bytes") &&
                    sha(file).equals(record.getString("sha256"), ignoreCase = true))
            }
            val old = File(parent, "previous")
            old.deleteRecursively()
            if (destination.exists() && !destination.renameTo(old)) throw IOException("Cannot preserve old candidate")
            if (!pending.renameTo(destination)) {
                old.renameTo(destination)
                throw IOException("Cannot commit verified candidate")
            }
            old.deleteRecursively()
            return destination
        } finally {
            pending.deleteRecursively()
        }
    }
}
