package com.abrah.nightmare.npu

import org.junit.Assert.*
import org.junit.Test

class H3FramingCheckTest {
    @Test fun samplingIncludesEndsWithoutFullRateInference() {
        assertEquals(listOf(0,6,12,18,21), H3FramingCheck.sampleIndices(22,24))
        assertEquals(11, H3FramingCheck.sampleIndices(56,24).size)
        assertEquals(listOf(0), H3FramingCheck.sampleIndices(1,24))
    }
    @Test fun flagsMissingPartnerAndEdge() {
        val c = H3FramingCheck.Counter(2, 640, 384)
        val left = floatArrayOf(100f,40f,260f,340f)
        val right = floatArrayOf(280f,40f,460f,340f)
        c.add(listOf(left,right))
        c.add(listOf(left))
        c.add(emptyList())
        c.add(listOf(left,floatArrayOf(500f,30f,639f,340f)))
        assertEquals(H3FramingCheck.Report(4,2,1,2), c.report())
    }
}
