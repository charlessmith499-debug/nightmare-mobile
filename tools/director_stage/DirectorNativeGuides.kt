package com.abrah.nightmare.npu

import android.graphics.BitmapFactory
import com.abrah.nightmare.Ops
import java.io.File

/**
 * Staged ABI114 only. One current part's images are decoded, never all project images.
 * Keep frame offsets in decoded-video coordinates exactly as H3Guides.pixels expects.
 * The legacy global four guide ports remain unchanged for regular workflows.
 */
internal class DirectorNativeGuides(
    private val bundle: DirectorShotBundle,
    private val root: File,
    private val width: Int,
    private val height: Int,
    private val motion: Boolean,
) {
    init {
        require(width in 32..1024 && height in 32..1024)
        require(bundle.missingGuides.isEmpty()) { "Director missing guide images: ${bundle.missingGuides}" }
        require(bundle.shots.none { it.handoff == DirectorShotBundle.Handoff.NEW_SCENE }) {
            "This H3 part loop only supports continuous scenes; import separate scene groups pending cut orchestration."
        }
        for (shot in bundle.shots) {
            val history = if (motion && shot.number > 1) 2 else 0
            require(count(shot.number) + history <= 4) {
                "Director shot ${shot.number} exceeds four ABI114 guides including $history motion history frames. Split or edit the shot in Director."
            }
        }
    }

    private fun cues(number: Int): List<DirectorShotBundle.Pose> {
        val shot = bundle.shots[number - 1]
        // The shared opening boundary is retained in the project and validated,
        // but a delivered previous frame already occupies index zero in ABI114.
        return if (shot.handoff == DirectorShotBundle.Handoff.PREVIOUS_END) shot.poses.drop(1) else shot.poses
    }
    fun count(number: Int): Int = cues(number).size
    fun address(): String = "director-guides-abi114/${bundle.fingerprint}/${width}x$height/$motion"
    fun shot(number: Int): List<Ops.AvReference> = cues(number).map { cue ->
        val path = File(root, cue.image).canonicalFile
        require(path.path.startsWith(root.canonicalPath + File.separator) && path.isFile) {
            "Director guide not present in private imported project."
        }
        // Bound decode size before allocating pixels. Preserve geometry/aspect with existing helper.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path.absolutePath, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth <= 8192 && bounds.outHeight <= 8192) {
            "Invalid Director pose PNG."
        }
        var sample = 1
        val target = maxOf(width, height) * 2
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > target) sample *= 2
        val bmp = requireNotNull(BitmapFactory.decodeFile(path.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample })) { "Unable to decode Director pose." }
        try {
            H3Guides.pixels(bmp, width, height).copy(frameIndex = cue.localFrame)
        } finally {
            bmp.recycle()
        }
    }
}
