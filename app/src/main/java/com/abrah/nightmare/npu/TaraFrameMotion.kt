package com.abrah.nightmare.npu

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/** Samples the raw RGB grid to detect held frames before and after conditioning. */
internal object TaraFrameMotion {
    data class Sample(val pairs: Int, val identicalPairs: Int, val meanChange: Double)

    fun measure(file: File, width: Int, height: Int, frames: Int): Sample? {
        if (width < 1 || height < 1 || frames < 2) return null
        val cols = minOf(width, 16)
        val rows = minOf(height, 16)
        val sampleSize = cols * rows * 3
        val stride = width * 3
        val frameBytes = stride.toLong() * height
        if (file.length() < 20L + frameBytes * frames) return null
        val row = ByteArray(stride)
        var current = ByteArray(sampleSize)
        var previous = ByteArray(sampleSize)
        var identical = 0
        var total = 0L

        RandomAccessFile(file, "r").use { input ->
            for (frame in 0 until frames) {
                var index = 0
                for (y in 0 until rows) {
                    input.seek(20L + frameBytes * frame + (2L * y + 1) * height / (2 * rows) * stride)
                    input.readFully(row)
                    for (x in 0 until cols) {
                        val at = ((2 * x + 1) * width / (2 * cols)) * 3
                        row.copyInto(current, index, at, at + 3)
                        index += 3
                    }
                }
                if (frame > 0) {
                    var difference = 0
                    for (i in 0 until sampleSize) {
                        difference += abs((current[i].toInt() and 255) - (previous[i].toInt() and 255))
                    }
                    if (difference == 0) identical++
                    total += difference
                }
                val swap = previous
                previous = current
                current = swap
            }
        }
        return Sample(frames - 1, identical, total.toDouble() / ((frames - 1L) * sampleSize))
    }
}
