package com.abrah.nightmare.npu

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class H3FramingResumeTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun interruptedSecondShotRestoresAudioAndExactJoinBeforeRetry() {
        val raw = folder.newFile("clip.nmv")
        val marker = File(folder.root,"clip.parts")
        val audio = File(folder.root,"clip.audio")
        val fmt = File(folder.root,"clip.audio.fmt")
        val part = folder.newFile("shot.pcm")
        // Three frames per shot at 25 fps, 320 mono samples per frame.
        fun samples(start: Int, count: Int) = ByteBuffer.allocate(count*4)
            .order(ByteOrder.LITTLE_ENDIAN).apply {
                repeat(count) { putFloat((start+it)/2048f) }
            }.array()
        fun append(start: Int, drop: Int) {
            val header = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .put("NMA1".toByteArray()).putInt(8000).putInt(1).putLong(960L).array()
            part.writeBytes(header + samples(start,960))
            AudioMux.appendPart(part,audio,fmt,drop,25)
        }
        fun restore() = RenderCheckpoint.restore(marker,raw,audio,fmt,2,3,12L,20,17L,2,2,25,false)
        val saved = ByteArray(20) + ByteArray(36) { it.toByte() }
        raw.writeBytes(saved)
        append(0,0)
        RenderCheckpoint.save(marker,raw,1,3,audio,fmt,17L,3,12L)
        val journal = marker.readText()
        // Interrupt once during RGB writes and once after audio, before commit.
        for (afterAudio in listOf(false,true)) {
            raw.appendBytes(ByteArray(if (afterAudio) 24 else 7) { 99 })
            if (afterAudio) append(1024,1)
            assertArrayEquals(intArrayOf(1,3),restore())
            assertArrayEquals(saved,raw.readBytes())
            assertArrayEquals(samples(0,960),audio.readBytes())
            assertEquals("8000 1 960",fmt.readText().trim())
            assertEquals(journal,marker.readText())
        }
        val tail = ByteArray(24) { (36+it).toByte() }
        raw.appendBytes(tail)
        append(640,1)
        RenderCheckpoint.save(marker,raw,2,5,audio,fmt,17L,3,12L)
        assertArrayEquals(intArrayOf(2,5),restore())
        assertArrayEquals(saved + tail,raw.readBytes())
        assertArrayEquals(samples(0,1600),audio.readBytes())
    }

    @Test fun restoredFrameMustBeTheCommittedEndpointEvenWhenOnlyEncodingRemains() {
        val file = folder.newFile("restored.nmv")
        val original = ByteArray(20) + ByteArray(18) { it.toByte() }
        file.writeBytes(original)
        java.io.RandomAccessFile(file,"r").use { raw ->
            for (total in listOf(3,5)) {
                for (status in H3FramingCheck.Endpoint.values()) {
                    var calls = 0
                    try {
                        H3FramingCheck.checkRestoredFrame(raw,total,ByteArray(3)) { frame ->
                            calls++
                            val offset = 20 + (total-1)*3
                            assertArrayEquals(original.copyOfRange(offset,offset+3),frame)
                            status
                        }
                        assertEquals(H3FramingCheck.Endpoint.CLEAR,status)
                    } catch (e: IllegalStateException) {
                        assertNotEquals(H3FramingCheck.Endpoint.CLEAR,status)
                    }
                    assertEquals(1,calls)
                }
            }
            try {
                H3FramingCheck.checkRestoredFrame(raw,7,ByteArray(3)) { error("Missing frame verified") }
                fail("Truncated endpoint accepted")
            } catch (_: java.io.EOFException) {
                // No earlier frame may be substituted.
            }
        }
        assertArrayEquals(original,file.readBytes())
    }
}
