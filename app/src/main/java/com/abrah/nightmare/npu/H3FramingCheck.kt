package com.abrah.nightmare.npu

import android.content.Context
import android.graphics.Bitmap
import com.abrah.nightmare.pose.PoseModel
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException

/** Low-overhead quality check of generated frames, after diffusion and before encoding.
 * Sampling cannot guarantee visibility between checks or recover missing pixels.
 */
object H3FramingCheck {
    fun sampleIndices(count: Int, fps: Int): List<Int> {
        if (count <= 0) return emptyList()
        val step = (fps / 4).coerceAtLeast(1)
        return ((0 until count step step).toList() + (count - 1)).distinct()
    }

    data class Report(val samples: Int, val missing: Int, val edge: Int, val longestMissingRun: Int)

    data class Sample(val index: Int, val group: FloatArray?)
    data class Crop(val left: Float, val top: Float, val right: Float, val bottom: Float)
    data class Scan(val report: Report, val crop: Plan?, val sustainedLoss: Boolean = false)

    /** Reject repeated evidence of lost framing, not a single uncertain detection.
     * Samples are about 250 ms apart. A bad ending is especially important because
     * Shot Phaser uses that exact last frame to start the next shot.
     */
    private fun farOffCentre(b: FloatArray, w: Int): Boolean {
        val centreX = (b[0] + b[2]) * .5f
        return centreX < .22f * w || centreX > .78f * w
    }

    fun sustainedLoss(samples: List<Sample>, w: Int, h: Int, closeUp: Boolean = false): Boolean {
        var run = 0
        for (sample in samples) {
            val b = sample.group
            val bad = b == null || (!closeUp && (farOffCentre(b, w) || b[0] <= .025f * w || b[1] <= .025f * h ||
                b[2] >= .975f * w || b[3] >= .975f * h))
            run = if (bad) run + 1 else 0
            if (run >= 3) return true
        }
        return run >= 2
    }

    /** At most 8% digital zoom. Keep the original shot if any sample is uncertain.
     * Endpoints remain untouched for continuation between independently rendered clips.
     */
    class Plan internal constructor(private val w: Int, private val h: Int,
        private val count: Int, private val step: Int, private val samples: List<Sample>) {
        fun at(frame: Float): Crop {
            val i = (frame / step).toInt().coerceIn(0, samples.lastIndex)
            val j = (i + 1).coerceAtMost(samples.lastIndex)
            val a = samples[i]
            val b = samples[j]
            val t = if (a.index == b.index) 0f else ((frame - a.index) / (b.index - a.index)).coerceIn(0f, 1f)
            val ga = a.group!!
            val gb = b.group!!
            val cx = ((ga[0] + ga[2]) * (1f - t) + (gb[0] + gb[2]) * t) / 2f
            val cy = ((ga[1] + ga[3]) * (1f - t) + (gb[1] + gb[3]) * t) / 2f
            val fade = minOf(1f, frame / step, (count - 1 - frame) / step).coerceIn(0f, 1f)
            val cw = w * (1f - .08f * fade)
            val ch = h * (1f - .08f * fade)
            val x = (cx - cw / 2f).coerceIn(0f, w - cw)
            val y = (cy - ch / 2f).coerceIn(0f, h - ch)
            return Crop(x, y, x + cw, y + ch)
        }
    }

    fun plan(w: Int, h: Int, count: Int, fps: Int, samples: List<Sample>): Plan? {
        if (count < 3 || samples.size < 2 || samples.any { it.group == null }) return null
        // Any crop at 8% must retain a safety margin; otherwise do not crop the clip.
        val groups = samples.map { it.group!! }
        if (groups.any { it[0] < .10f * w || it[1] < .10f * h || it[2] > .90f * w || it[3] > .90f * h }) return null
        // Do not rescale when the people are already well centred.
        if (groups.none { kotlin.math.abs((it[0] + it[2]) / 2f - w / 2f) > .08f * w ||
                kotlin.math.abs((it[1] + it[3]) / 2f - h / 2f) > .08f * h }) return null
        return Plan(w, h, count, (fps / 4).coerceAtLeast(1), samples)
    }

    fun group(boxes: List<FloatArray>, expected: Int): FloatArray? {
        // Extra people or missing people are ambiguous: do not guess their identity.
        if (boxes.size != expected || expected < 1) return null
        return floatArrayOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] })
    }

    class Counter(private val expected: Int, private val w: Int, private val h: Int) {
        private var samples = 0
        private var missing = 0
        private var edge = 0
        private var run = 0
        private var longest = 0
        fun add(boxes: List<FloatArray>) {
            samples++
            val selected = boxes.take(expected)
            if (selected.size < expected) {
                missing++
                run++
                longest = maxOf(longest, run)
            } else run = 0
            if (selected.any { it[0] <= w * .025f || it[1] <= h * .025f ||
                    it[2] >= w * .975f || it[3] >= h * .975f }) edge++
        }
        fun report() = Report(samples, missing, edge, longest)
    }

    /** One reusable RGB buffer and bitmap; no second inference model, no frame list. */
    fun scan(context: Context, raw: File, expected: Int, cancelled: () -> Boolean, closeUp: Boolean = false): Scan? {
        val detector = PoseModel.open(context) ?: return null
        detector.use { model ->
            RandomAccessFile(raw, "r").use { file ->
                val head = ByteArray(20).also { file.readFully(it) }
                check(String(head, 0, 4, Charsets.US_ASCII) == "NMV1")
                val ints = ByteBuffer.wrap(head, 4, 16).order(ByteOrder.LITTLE_ENDIAN)
                val w = ints.int
                val h = ints.int
                val count = ints.int
                val fps = ints.int
                check(w in 1..4096 && h in 1..4096 && count > 0 && fps > 0)
                val rgb = ByteArray(w * h * 3)
                check(file.length() >= 20L + count.toLong() * rgb.size)
                val px = IntArray(w * h)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    val counter = Counter(expected, w, h)
                    val samples = ArrayList<Sample>()
                    for (k in sampleIndices(count, fps)) {
                        if (cancelled()) throw CancellationException("H3 framing check cancelled")
                        file.seek(20L + k.toLong() * rgb.size)
                        file.readFully(rgb)
                        for (i in px.indices) {
                            val j = i * 3
                            px[i] = 0xff000000.toInt() or ((rgb[j].toInt() and 255) shl 16) or
                                ((rgb[j + 1].toInt() and 255) shl 8) or (rgb[j + 2].toInt() and 255)
                        }
                        bitmap.setPixels(px, 0, w, 0, 0, w, h)
                        val boxes = model.personBoxes(bitmap)
                        counter.add(boxes)
                        samples.add(Sample(k, group(boxes, expected)))
                    }
                    return Scan(counter.report(), if (closeUp) null else plan(w, h, count, fps, samples), sustainedLoss(samples, w, h, closeUp))
                } finally { bitmap.recycle() }
            }
        }
    }
}
