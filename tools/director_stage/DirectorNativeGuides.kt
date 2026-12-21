package com.abrah.nightmare.npu

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.abrah.nightmare.Ops
import java.io.File

/**
 * Staged ABI114 only. One current part's images are decoded, never all project images.
 * Identity references stay in the ordinary H3 ports; environment belongs to the scene.
 * A cut sends its own frame zero and has no previous-frame/motion-history conditioning.
 */
internal class DirectorNativeGuides(
    private val bundle: DirectorShotBundle,
    private val root: File,
    private val width: Int,
    private val height: Int,
    private val motion: Boolean,
) {
    val cuts = bundle.shots.filter { it.handoff == DirectorShotBundle.Handoff.NEW_SCENE }.map { it.number }
    val hasCuts get() = cuts.isNotEmpty()
    private val environments = bundle.shots.map { it.poses.first().environment }
    // Fixed upper budget for an extra independent environment. Preserve the existing identity allocations.
    private val envW = minOf(width,256) / 32 * 32
    private val envH = minOf(height,256) / 32 * 32
    private var cachedPath: String? = null
    private var cachedEnvironment: Ops.AvReference? = null
    init {
        require(width in 32..1024 && height in 32..1024)
        require(bundle.missingGuides.isEmpty()) { "Director missing guide images: ${bundle.missingGuides}" }
        for (shot in bundle.shots) {
            require(shot.poses.all { it.environment == environments[shot.number-1] }) {
                "Director shot ${shot.number} changes its background mid-shot. Start a new scene for a new location."
            }
            require(shot.number==1 || isCut(shot.number) || environments[shot.number-1]==environments[shot.number-2]) {
                "Director shot ${shot.number} changes its background without a scene cut."
            }
            val history = historyCount(shot.number)
            require(count(shot.number) + history <= 4) {
                "Director shot ${shot.number} exceeds four ABI114 guides including $history motion history frames. Split or edit the shot in Director."
            }
        }
    }
    fun isCut(number: Int) = number in cuts
    fun sceneStartFrame(number: Int): Int =
        ((cuts.lastOrNull { it <= number } ?: 1)-1)*(DirectorShotBundle.PART_FRAMES-1)
    fun historyCount(number: Int) = if (motion && number>1 && !isCut(number)) 2 else 0
    fun overlay(raw: File) = if (hasCuts) DirectorCutOverlay(raw,width*height*3,DirectorShotBundle.PART_FRAMES,cuts) else null
    private fun cues(number: Int): List<DirectorShotBundle.Pose> {
        val shot = bundle.shots[number - 1]
        return if (shot.handoff == DirectorShotBundle.Handoff.PREVIOUS_END) shot.poses.drop(1) else shot.poses
    }
    fun count(number: Int): Int = cues(number).size
    fun address(): String = "director-guides-abi114-scenes-v2/${bundle.fingerprint}/${width}x$height/$motion"
    fun roles(base: Set<String>, number: Int): Set<String> =
        if (environments[number-1].isNotEmpty()) base + H3ReferenceSheet.ENVIRONMENT else base
    fun environmentPixels(number: Int): Long =
        if(environments[number-1].isEmpty()) 0 else envW.toLong()*envH
    fun referenceInputs(base: List<Ops.AvReference>, number: Int): List<Ops.AvReference> {
        val path=environments[number-1]
        if (path.isEmpty()) {
            cachedPath=null
            cachedEnvironment=null
            return base
        }
        if (cachedPath!=path) {
            val bitmap=decode(path,maxOf(envW,envH))
            cachedEnvironment=try { H3Guides.pixels(bitmap,envW,envH) } finally { bitmap.recycle() }
            cachedPath=path
        }
        return base+requireNotNull(cachedEnvironment)
    }
    fun shot(number: Int): List<Ops.AvReference> = cues(number).map { cue ->
        val bitmap = decode(cue.image,maxOf(width,height))
        try { H3Guides.pixels(bitmap,width,height).copy(frameIndex=cue.localFrame) } finally { bitmap.recycle() }
    }
    private fun decode(relative: String,target: Int): Bitmap {
        val path = File(root, relative).canonicalFile
        require(path.path.startsWith(root.canonicalPath + File.separator) && path.isFile) {
            "Director image not present in private imported project."
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path.absolutePath, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth <= 8192 && bounds.outHeight <= 8192) {
            "Invalid Director PNG."
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > target*2) sample *= 2
        return requireNotNull(BitmapFactory.decodeFile(path.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample })) { "Unable to decode Director image." }
    }
}
