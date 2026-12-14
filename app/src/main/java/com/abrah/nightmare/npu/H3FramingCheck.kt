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
    fun scan(context: Context, raw: File, expected: Int, cancelled: () -> Boolean): Report? {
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
                        counter.add(model.personBoxes(bitmap))
                    }
                    return counter.report()
                } finally { bitmap.recycle() }
            }
        }
    }
}
