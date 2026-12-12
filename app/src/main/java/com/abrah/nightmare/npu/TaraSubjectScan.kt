package com.abrah.nightmare.npu

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.abrah.nightmare.pose.OpenPoseRender
import com.abrah.nightmare.pose.PoseModel

/** Decodes only sparse guide frames and closes the detector before H3 starts. */
internal object TaraSubjectScan {
    fun read(
        context: Context, uri: Uri, frames: Int, fps: Int, width: Int, height: Int,
        beforeSample: () -> Unit, onSample: (Int, Int) -> Unit,
    ): TaraSubjects? {
        val detector = PoseModel.openForTara(context) ?: return null
        detector.use { model ->
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(context, uri)
                val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val driver = DriverFrames(reader, duration, batch = 2, manageSeekFrames = true)
                try {
                    val tracks = TaraSubjects()
                    val sampleFrames = (0 until frames step TaraSubjects.STRIDE).toMutableList()
                    if (sampleFrames.last() != frames - 1) sampleFrames.add(frames - 1)
                    sampleFrames.forEachIndexed { i, frame ->
                        beforeSample()
                        val image = driver.at(frame * 1000L / fps)
                        val boxes = if (image == null) emptyList() else {
                            val (spanWidth, spanHeight) = TaraParts.guideSpan(image.width, image.height, width, height)
                            model.detect(image, instThreshold = 0.35f).mapNotNull { pose ->
                                box(pose, image.width, image.height, spanWidth, spanHeight)
                            }
                        }
                        tracks.sample(frame, boxes)
                        onSample(i + 1, sampleFrames.size)
                    }
                    return tracks
                } finally {
                    driver.releaseFrames()
                }
            } finally {
                reader.release()
            }
        }
    }

    private fun box(pose: OpenPoseRender.Pose, width: Int, height: Int, spanW: Float, spanH: Float): TaraSubjects.Box? {
        val joints = pose.present.indices.filter { pose.present[it] }
        if (joints.size < 7) return null
        fun x(value: Float) = (0.5f + (value - 0.5f) * width / spanW).coerceIn(0f, 1f)
        fun y(value: Float) = (0.5f + (value - 0.5f) * height / spanH).coerceIn(0f, 1f)
        return TaraSubjects.Box(
            x(joints.minOf { pose.x[it] } - 0.025f), y(joints.minOf { pose.y[it] } - 0.055f),
            x(joints.maxOf { pose.x[it] } + 0.025f), y(joints.maxOf { pose.y[it] } + 0.025f),
        )
    }
}
