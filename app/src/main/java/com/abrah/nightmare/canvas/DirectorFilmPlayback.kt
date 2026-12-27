package com.abrah.nightmare.canvas

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File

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
        val uri = requireNotNull(resolver.insert(collection, values)) {
            "Unable to create Director film in MediaStore"
        }
        try {
            resolver.openOutputStream(uri, "w")!!.use { out ->
                film.inputStream().use { input -> input.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= 29) {
                resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }, null, null)
            }
        } catch (failure: Exception) {
            resolver.delete(uri, null, null)
            throw failure
        }
        return uri
    }
    /** Launch only from a foreground UI callback, never the IO export worker. */
    fun play(context: Context, uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            // The completed MP4 remains in Movies for later playback.
        }
    }

}
