package com.abrah.nightmare.canvas

import android.content.ContentValues
import android.content.Context
import android.content.ContentUris
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.security.MessageDigest

/**
 * Publish only a verified, finalized Director MP4. Keep the durable private
 * assembly untouched so interrupted gallery export can be retried.
 */
internal object DirectorFilmPlayback {
    fun publish(context: Context, film: File): Uri {
        require(film.isFile && film.length() > 0 && film.extension.equals("mp4", true))
        require(Regex("film-[a-f0-9]{64}\\.mp4").matches(film.name)) {
            "Unverified Director assembly filename"
        }
        val checksum = File(film.parentFile, film.name.removeSuffix(".mp4") + ".sha256")
        require(checksum.isFile && checksum.readText().trim() == DirectorMediaTransfer.hash(film)) {
            "Director assembly checksum mismatch"
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(film.absolutePath)
            require((retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L) > 0L) { "Director film has no playable duration" }
            require(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes" &&
                (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0) > 0 &&
                (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0) > 0) {
                "Director film has no valid video track"
            }
        } finally {
            retriever.release()
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Nightmare-Director-" + film.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Nightmare Director")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val collection = if (Build.VERSION.SDK_INT >= 29)
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        // A completed assembly can be retried after an interrupted UI launch.
        // Reuse only an existing *byte-identical* published film; a matching
        // display name or file size alone is not sufficient.
        val publishedName = "Nightmare-Director-" + film.name
        val existing = resolver.query(
            collection,
            arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.SIZE),
            "${MediaStore.Video.Media.DISPLAY_NAME} = ?",
            arrayOf(publishedName),
            null
        )
        existing?.use { cursor ->
            val digest = checksum.readText().trim()
            while (cursor.moveToNext()) {
                if (cursor.getLong(1) != film.length()) continue
                val candidate = ContentUris.withAppendedId(collection, cursor.getLong(0))
                val actual = runCatching {
                    val hash = MessageDigest.getInstance("SHA-256")
                    resolver.openInputStream(candidate)?.use { stream ->
                        val bytes = ByteArray(65536)
                        while (true) {
                            val count = stream.read(bytes)
                            if (count < 0) break
                            hash.update(bytes, 0, count)
                        }
                        hash.digest().joinToString("") { "%02x".format(it) }
                    }
                }.getOrNull()
                if (actual == digest) {
                    // A crash can leave an otherwise byte-identical gallery
                    // export hidden with IS_PENDING=1. Finalize it before
                    // returning the reused URI to the phone playback UI.
                    if (Build.VERSION.SDK_INT >= 29) {
                        check(resolver.update(candidate, ContentValues().apply {
                            put(MediaStore.Video.Media.IS_PENDING, 0)
                        }, null, null) == 1) {
                            "Director gallery recovery could not finalize existing film"
                        }
                    }
                    return candidate
                }
            }
        }
        val uri = requireNotNull(resolver.insert(collection, values)) {
            "Unable to create Director film in MediaStore"
        }
        try {
            resolver.openOutputStream(uri, "w")!!.use { out ->
                film.inputStream().use { input -> input.copyTo(out) }
            }
            // A successful output stream close does not guarantee that the
            // provider persisted every byte. Verify the published object
            // before making it visible to the gallery or playback UI.
            val publishedHash = resolver.openInputStream(uri)?.use { stream ->
                val digest = MessageDigest.getInstance("SHA-256")
                val bytes = ByteArray(65536)
                while (true) {
                    val count = stream.read(bytes)
                    if (count < 0) break
                    digest.update(bytes, 0, count)
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
            check(publishedHash == checksum.readText().trim()) {
                "Director gallery export differs from verified assembled film"
            }
            if (Build.VERSION.SDK_INT >= 29) {
                check(resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }, null, null) == 1) {
                    "Director gallery export could not be finalized"
                }
            }
        } catch (failure: Exception) {
            resolver.delete(uri, null, null)
            throw failure
        }
        return uri
    }
    /**
     * Android 10+ restricts activity launches from an Application context even
     * on the main thread. Keep only a weak reference to the visible activity;
     * do not retain it across rotation or when the phone is backgrounded.
     */
    @Volatile private var foreground: java.lang.ref.WeakReference<android.app.Activity>? = null
    @Volatile private var deferredPlayback: Uri? = null

    fun foregroundActivity(activity: android.app.Activity?) {
        foreground = activity?.let { java.lang.ref.WeakReference(it) }
        if (activity != null) {
            // Assembly can complete while the user is in another app.
            // Android prohibits background launches; open the completed
            // film on return rather than silently losing auto-playback.
            deferredPlayback?.let { uri ->
                deferredPlayback = null
                play(activity, uri)
            }
        }
    }

    /** Open the published movie from the actual foreground phone activity. */
    fun play(context: Context, uri: Uri) {
        val activity = foreground?.get()?.takeIf {
            !it.isFinishing && !it.isDestroyed
        }
        if (activity == null) {
            deferredPlayback = uri
            return // Published film remains in Movies.
        }
        val launchContext: Context = activity
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            launchContext.startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            // The completed MP4 remains in Movies for later playback.
        }
    }

}
