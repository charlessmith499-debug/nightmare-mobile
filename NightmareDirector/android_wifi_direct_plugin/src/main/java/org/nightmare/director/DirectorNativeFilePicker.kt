package org.nightmare.director

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Native Android Gallery / Documents UI, independent of Wi-Fi Direct. */
internal class DirectorNativeFilePicker(
    private val activity: () -> Activity?,
    private val selected: (String) -> Unit,
    private val selectedPhotos: (List<String>) -> Unit,
    private val cancelled: () -> Unit,
    private val saved: () -> Unit,
    private val onError: (String, Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val requests = DirectorFileRequestGate()
    private val worker = Executors.newSingleThreadExecutor()
    private var destroyed = false

    companion object {
        const val SAMSUNG_GALLERY = "com.sec.android.gallery3d"
        private const val MAX_PHOTO_EDGE = 2048
    }

    fun pick(roleName: String) {
        main.post {
            if (destroyed) return@post
            if (requests.busy) {
                onError("Finish or cancel the active native file picker first.", false)
                return@post
            }
            val role = DirectorFileRole.fromRole(roleName)
            if (role == null) {
                onError("Unsupported file selection: $roleName", true)
                return@post
            }
            val ticket = checkNotNull(requests.begin(DirectorFileRequestGate.Operation.Import(role)))
            try {
                val host = activity() ?: error("Android activity unavailable")
                if (role.gallery) launchGallery(host, ticket.code, role.maxPhotos)
                else host.startActivityForResult(documentIntent(role), ticket.code)
            } catch (failure: Exception) {
                fail(ticket, "Could not open native picker", failure)
            }
        }
    }

    private fun documentIntent(role: DirectorFileRole) = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = role.mime
        if (role.filters.isNotEmpty()) putExtra(Intent.EXTRA_MIME_TYPES, role.filters.toTypedArray())
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun launchGallery(host: Activity, code: Int, maxPhotos: Int) {
        val multiple = maxPhotos > 1
        // On Samsung, ACTION_PICK addressed to Gallery opens its album/photo UI,
        // rather than DocumentsUI or the generic Android Photo Picker.
        val samsung = listOf(
            Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                .setPackage(SAMSUNG_GALLERY),
            Intent(Intent.ACTION_PICK).setType("image/*").setPackage(SAMSUNG_GALLERY)
        )
        val candidates = mutableListOf<Intent>()
        // The platform Photo Picker has an explicit multi-pick contract.
        // Samsung Gallery remains the first choice for all single-photo
        // operations, and a fallback for multi-pick on older devices.
        val platform = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*").apply {
            if (multiple) putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, maxPhotos)
        } else null
        if (multiple && platform != null) candidates.add(platform)
        candidates.addAll(samsung)
        if (!multiple && platform != null) candidates.add(platform)
        candidates.add(Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI))
        for (intent in candidates) {
            try {
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (multiple && intent.action != MediaStore.ACTION_PICK_IMAGES) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                host.startActivityForResult(intent, code)
                return
            } catch (_: ActivityNotFoundException) {
                // Try the next native photo selector.
            } catch (_: SecurityException) {
                // Some vendor versions disallow one of the two Gallery intents.
            }
        }
        throw ActivityNotFoundException("Samsung Gallery or a native photo picker is unavailable")
    }

    fun save(path: String, name: String) {
        main.post {
            if (destroyed) return@post
            if (requests.busy) {
                onError("Finish or cancel the active native file picker first.", false)
                return@post
            }
            val source = File(path)
            if (!source.isFile || source.length() <= 0) {
                onError("Export file missing or empty; local project recovery is retained.", true)
                return@post
            }
            if (!name.endsWith(".json", true) && !name.endsWith(".zip", true)) {
                onError("Unsupported export type.", true)
                return@post
            }
            val ticket = checkNotNull(requests.begin(DirectorFileRequestGate.Operation.Save(source, File(name).name)))
            try {
                val host = activity() ?: error("Android activity unavailable")
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = if (name.endsWith(".json", true)) "application/json" else "application/zip"
                    putExtra(Intent.EXTRA_TITLE, File(name).name)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                host.startActivityForResult(intent, ticket.code)
            } catch (failure: Exception) {
                fail(ticket, "Could not open native save picker", failure)
            }
        }
    }

    fun activityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        main.post {
            val ticket = requests.claim(requestCode) ?: return@post
            val clip = data?.clipData
            val uris = if (clip != null) {
                (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.distinct()
            } else listOfNotNull(data?.data)
            if (resultCode != Activity.RESULT_OK) {
                if (requests.finish(ticket)) cancelled()
                return@post
            }
            val maxPhotos = (ticket.operation as? DirectorFileRequestGate.Operation.Import)?.role?.maxPhotos ?: 1
            if (uris.isEmpty() || uris.size > maxPhotos) {
                fail(ticket, if (maxPhotos > 1) "Choose up to $maxPhotos photographs" else "Choose exactly one file", null)
                return@post
            }
            val host = activity()
            if (host == null) {
                fail(ticket, "Android activity unavailable after selection", null)
                return@post
            }
            val resolver = host.contentResolver
            val cacheDir = File(host.cacheDir, "director_imports")
            worker.execute {
                val imported = mutableListOf<File>()
                try {
                    when (val operation = ticket.operation) {
                        is DirectorFileRequestGate.Operation.Import -> for (uri in uris) imported.add(stageImport(resolver, cacheDir, uri, operation.role))
                        is DirectorFileRequestGate.Operation.Save -> {
                            // Storage Access Framework owns the user-selected location, not a guessed storage path.
                            resolver.openOutputStream(uris.single(), "wt").use { output ->
                                requireNotNull(output) { "Cannot open selected destination" }
                                operation.source.inputStream().use { input ->
                                    copyDirectorFile(input, output, Long.MAX_VALUE)
                                    output.flush()
                                }
                            }
                        }
                    }
                    val result = imported.toList()
                    main.post {
                        if (!requests.finish(ticket)) {
                            result.forEach { it.delete() }
                        } else if (result.size > 1) selectedPhotos(result.map { it.absolutePath })
                        else if (result.size == 1) selected(result.single().absolutePath)
                        else saved()
                    }
                } catch (failure: Exception) {
                    imported.forEach { it.delete() }
                    main.post { fail(ticket, "Native file operation failed", failure) }
                }
            }
        }
    }

    private fun fail(ticket: DirectorFileRequestGate.Ticket, message: String, failure: Exception?) {
        if (requests.finish(ticket)) onError(message + (failure?.message?.let { ": $it" } ?: "."), true)
    }

    private fun stageImport(resolver: ContentResolver, dir: File, uri: Uri, role: DirectorFileRole): File {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT || uri.scheme == ContentResolver.SCHEME_FILE) {
            "Unsupported file provider"
        }
        require(dir.isDirectory || dir.mkdirs()) { "Cannot prepare private import storage" }
        if (role.gallery && Build.VERSION.SDK_INT >= 28) {
            // Android decodes HEIC/HEIF and honors EXIF orientation. Bound the
            // bitmap before allocation, matching Director's existing 2048px importer.
            val destination = File.createTempFile("photo_", ".png", dir)
            try {
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width
                    val h = info.size.height
                    require(w > 0 && h > 0) { "Invalid image dimensions" }
                    val scale = minOf(1.0, MAX_PHOTO_EDGE.toDouble() / maxOf(w, h))
                    decoder.setTargetSize(maxOf(1, (w * scale).roundToInt()), maxOf(1, (h * scale).roundToInt()))
                }
                try {
                    FileOutputStream(destination).use { output ->
                        require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "Could not encode selected photograph" }
                        output.fd.sync()
                    }
                } finally { bitmap.recycle() }
                require(destination.length() in 1L..role.byteLimit("png")) { "Selected image is empty or too large" }
                return destination
            } catch (failure: Exception) {
                destination.delete()
                throw failure
            }
        }

        val displayName = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
            }.orEmpty()
        }.getOrDefault("")
        val contentType = runCatching { resolver.getType(uri).orEmpty() }.getOrDefault("")
        val extension = role.extension(displayName, contentType) ?: error("Unsupported selected file type")
        if (role.gallery) require(extension !in setOf("heic", "heif")) { "HEIF images require Android 9 or newer" }
        val destination = File.createTempFile("selected_", ".$extension", dir)
        try {
            resolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Cannot read selected file" }
                FileOutputStream(destination).use { output ->
                    copyDirectorFile(input, output, role.byteLimit(extension))
                    output.fd.sync()
                }
            }
            return destination
        } catch (failure: Exception) {
            destination.delete()
            throw failure
        }
    }

    fun destroy() {
        main.post {
            destroyed = true
            requests.clear()
            worker.shutdown()
        }
    }
}
