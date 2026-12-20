package com.abrah.nightmare.npu

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class H3YuNetDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun dynamicCpuSession() {
        val bytes = app.assets.open("yunet/face_detection_yunet_2026may.onnx").use { it.readBytes() }
        H3YuNet.verify(bytes)
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            env.createSession(bytes,options).use { session ->
                val runner = H3YuNet.Engine(env,session,241,135)
                for (scale in listOf(1,2,1)) {
                    assertTrue(runner.detect(ByteArray(241*135*3),scale).isEmpty())
                }
            }
        }
    }

    private fun verifyResume(raw: File, w: Int, h: Int) {
        val saved = raw.readBytes()
        val last = saved.copyOfRange(saved.size - w*h*3, saved.size)
        val original = last.copyOf()
        fun scratch() = app.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("h3-join-") }.toSet()
        val before = scratch()
        val check = H3FramingCheck
        assertEquals(H3FramingCheck.Endpoint.CLEAR, check.resumeEndpoint(app,last,w,h,false) { false })
        assertNotEquals(H3FramingCheck.Endpoint.CLEAR,
            check.resumeEndpoint(app,ByteArray(last.size),w,h,false) { false })
        try {
            check.resumeEndpoint(app,last,w,h,false) { (scratch() - before).isNotEmpty() }
            fail("Resume continued after cancellation")
        } catch (_: java.util.concurrent.CancellationException) {
            // The scratch frame existed when the cancellation was requested.
        }
        assertEquals(before,scratch())
        assertArrayEquals(original,last)
        assertArrayEquals(saved,raw.readBytes())
    }

    @Test fun privateContactSheets() {
        val sheets = listOf("H3-rejected-1797725725304-shot1-attempt1.jpg",
            "H3-rejected-1797726798703-shot1-attempt2.jpg").map { File(app.noBackupFilesDir,it) }
        assumeTrue("Private 706 sheets required",sheets.all { it.isFile })
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        fun resources() = "pssKiB=${Debug.getPss()} thermal=" +
            if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else "unknown"
        var passes = 0
        for (sheet in sheets) {
            val image = requireNotNull(BitmapFactory.decodeFile(sheet.path))
            val raw = File.createTempFile("private-replay",".nmv",app.cacheDir)
            try {
                val w = 240
                val h = (image.height-44)/4-22
                require(image.width == 3*w && h in 1..240 && image.height == 44+4*(h+22))
                raw.outputStream().buffered().use { out ->
                    out.write(ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                        .put("NMV1".toByteArray()).putInt(w).putInt(h).putInt(12).putInt(4).array())
                    val pixels = IntArray(w*h)
                    for (i in 0..11) {
                        image.getPixels(pixels,0,w,i%3*w,44+i/3*(h+22),w,h)
                        for (pixel in pixels) {
                            out.write(pixel shr 16)
                            out.write(pixel shr 8)
                            out.write(pixel)
                        }
                    }
                }
                val before = resources()
                val start = System.nanoTime()
                val scan = checkNotNull(H3FramingCheck.scan(app,raw,2,{ false },continuation=true)) {
                    "Install the app's MoveNet model before replay"
                }
                val ms = (System.nanoTime()-start)/1e6
                val c = scan.composition
                Log.i("H3Replay","ms=$ms before=$before after=${resources()} $scan")
                assertEquals(12,c.fullBodySamples)
                passes += c.fullBodySamples-c.missingFullBody-c.unsafeFullBody
                assertFalse(scan.sustainedLoss)
                assertFalse(scan.unresolved)
                assertEquals(H3FramingCheck.Endpoint.CLEAR,scan.endpoint)
                verifyResume(raw,w,h)
            } finally {
                image.recycle()
                raw.delete()
            }
        }
        assertTrue("Only $passes/24 supported",passes >= 22)
    }
}
