package com.abrah.nightmare.npu

import com.abrah.nightmare.Ops
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files

/** Actual production phaser and staged ABI114 guide plan, synthetic shapes/audio only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35], application=android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DirectorAbi114CutTest {
    @Test fun threeShotCutUsesOwnOpeningAndContinuousScore() {
        val dir=Files.createTempDirectory("director-cut-android-test").toFile()
        try {
            val zip=File(dir,"test.zip")
            requireNotNull(javaClass.getResourceAsStream("/director/director-cut-test.zip")).use { input ->
                zip.outputStream().use { input.copyTo(it) }
            }
            val bundle=DirectorShotBundle.read(zip)
            val root=bundle.materialize(dir)
            val native=DirectorNativeGuides(bundle,root,64,64,true)
            assertEquals(listOf(3),native.cuts)
            assertEquals(110,native.sceneStartFrame(3))
            assertEquals(listOf(0,2,0),(1..3).map(native::historyCount))
            val phaser=requireNotNull(H3ShotPlan.compile(bundle.masterPrompt,56,24))
            assertEquals(3,phaser.count)
            for(i in 1..3) {
                assertTrue(phaser.prompts[i-1].contains("Distinct motion segment $i."))
                for(j in (1..3).filter { it!=i }) assertFalse(phaser.prompts[i-1].contains("Distinct motion segment $j."))
            }
            val roles=setOf(H3ReferenceSheet.CHARACTER_1,H3ReferenceSheet.CHARACTER_2)
            val refs=listOf(Ops.AvReference(32,32,ByteArray(3072){1}),Ops.AvReference(32,32,ByteArray(3072){2}))
            val plan=H3Guides.Plan(emptyList(),emptyMap(),true,native)
            val history=listOf(Ops.AvReference(64,64,ByteArray(12288),-2),Ops.AvReference(64,64,ByteArray(12288),-1))
            val a=plan.request(refs,1,emptyList())
            val b=plan.request(refs,2,history)
            val c=plan.request(refs,3,emptyList())
            assertEquals(listOf(0,10,44,55),a.drop(3).map { it.frameIndex })
            assertEquals(listOf(-2,-1,27,55),b.drop(3).map { it.frameIndex })
            assertEquals(listOf(0,10,44,55),c.drop(3).map { it.frameIndex })
            assertTrue((1..3).all { native.roles(roles,it)==roles+H3ReferenceSheet.ENVIRONMENT })
            assertSame(a[0],c[0]); assertSame(a[1],c[1]); assertSame(a[2],b[2])
            assertFalse(a[2].rgb.contentEquals(c[2].rgb))
            assertThrows(IllegalArgumentException::class.java){plan.request(refs,3,history)}
            H3Soundtrack(File(root,bundle.soundtrack)).use { score ->
                score.requireCoverage(3,56,24)
                for(i in 0..2) {
                    val window=score.window(i,56,24)
                    val start=H3Soundtrack.sampleAt(i*55L,24,score.rate)
                    val end=H3Soundtrack.sampleAt(i*55L+56,24,score.rate)
                    assertEquals((end-start)*2L,window.pcmS16le.size.toLong())
                    assertEquals((start%256).toInt(),window.pcmS16le[0].toInt() and 255)
                }
                assertEquals(166,bundle.frames)
            }
        } finally { dir.deleteRecursively() }
    }
}
