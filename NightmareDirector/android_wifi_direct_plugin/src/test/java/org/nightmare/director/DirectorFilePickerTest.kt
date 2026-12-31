package org.nightmare.director

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class DirectorFilePickerTest {
    @Test fun photoRolesUseGalleryAndProjectRolesUseDocuments() {
        assertTrue(DirectorFileRole.fromRole("character")!!.gallery)
        assertTrue(DirectorFileRole.fromRole("background")!!.gallery)
        assertTrue(DirectorFileRole.fromRole("object_image")!!.gallery)
        assertEquals("image/*", DirectorFileRole.OBJECT_IMAGE.mime)
        assertEquals(4, DirectorFileRole.OBJECT_IMAGE.maxPhotos)
        assertEquals(5, DirectorFileRole.CHARACTER.maxPhotos)
        assertEquals(1, DirectorFileRole.BACKGROUND.maxPhotos)
        assertEquals("png", DirectorFileRole.OBJECT_IMAGE.extension("chair.PNG", ""))
        assertEquals("heic", DirectorFileRole.OBJECT_IMAGE.extension("", "image/heic"))
        assertNull(DirectorFileRole.OBJECT_IMAGE.extension("chair.glb", "model/gltf-binary"))
        for (role in listOf("project", "result", "object", "soundtrack")) {
            assertFalse(DirectorFileRole.fromRole(role)!!.gallery)
        }
        assertNull(DirectorFileRole.fromRole("unrecognized"))
        assertEquals("image/*", DirectorFileRole.CHARACTER.mime)
        assertTrue(DirectorFileRole.PROJECT.filters.contains("application/zip"))
        assertTrue(DirectorFileRole.PROJECT.filters.contains("application/json"))
    }

    @Test fun documentProviderDisplayNameAndMimeSupportProjectAndMediaTypes() {
        assertEquals("zip", DirectorFileRole.PROJECT.extension("project.ZIP", "application/octet-stream"))
        assertEquals("json", DirectorFileRole.PROJECT.extension("", "application/json; charset=utf-8"))
        assertEquals("json", DirectorFileRole.RESULT.extension("result.json", "text/plain"))
        assertEquals("heic", DirectorFileRole.CHARACTER.extension("DCIM.HEIC", ""))
        assertEquals("heif", DirectorFileRole.BACKGROUND.extension("", "image/heif"))
        assertEquals("glb", DirectorFileRole.OBJECT.extension("chair.GLB", "application/octet-stream"))
        assertEquals("wav", DirectorFileRole.SOUNDTRACK.extension("", "audio/x-wav"))
        assertNull(DirectorFileRole.PROJECT.extension("photo.jpg", "image/jpeg"))
        assertNull(DirectorFileRole.CHARACTER.extension("project.zip", "application/zip"))
        assertNull(DirectorFileRole.OBJECT.extension("chair.png", "image/png"))
        assertEquals(603_979_776L, DirectorFileRole.PROJECT.byteLimit("zip"))
        assertEquals(33_554_432L, DirectorFileRole.PROJECT.byteLimit("json"))
    }

    @Test fun simultaneousSaveAndPickCannotCancelOrStealActiveSelection() {
        val gate = DirectorFileRequestGate()
        val first = requireNotNull(gate.begin(DirectorFileRequestGate.Operation.Import(DirectorFileRole.CHARACTER)))
        val save = DirectorFileRequestGate.Operation.Save(File("project.json"), "project.json")
        assertNull(gate.begin(save))
        assertNull(gate.claim(first.code + 1))
        assertSame(first, gate.claim(first.code))
        assertNull(gate.claim(first.code)) // duplicate Android result
        assertNull(gate.begin(save)) // user URI still being copied
        assertTrue(gate.finish(first))
        val second = requireNotNull(gate.begin(save))
        assertNotEquals(first.code, second.code)
        assertFalse(gate.finish(first))
        assertNull(gate.claim(first.code))
        assertSame(second, gate.claim(second.code))
        assertTrue(gate.finish(second))
        assertFalse(gate.busy)
    }

    @Test fun cancelledOrDestroyedRequestReleasesSlotAndRejectsStaleResult() {
        val gate = DirectorFileRequestGate()
        val first = requireNotNull(gate.begin(DirectorFileRequestGate.Operation.Import(DirectorFileRole.PROJECT)))
        assertSame(first, gate.claim(first.code))
        assertTrue(gate.finish(first)) // cancelled result
        val next = requireNotNull(gate.begin(DirectorFileRequestGate.Operation.Import(DirectorFileRole.BACKGROUND)))
        gate.clear() // activity destroyed during deferred operation
        assertNull(gate.claim(next.code))
        assertFalse(gate.finish(next))
        assertFalse(gate.busy)
    }

    @Test fun contentStreamsAreCopiedExactlyAndRejectEmptyOrOversizedFiles() {
        val bytes = ByteArray(140_000) { (it % 251).toByte() }
        val output = ByteArrayOutputStream()
        assertEquals(bytes.size.toLong(), copyDirectorFile(ByteArrayInputStream(bytes), output, bytes.size.toLong()))
        assertArrayEquals(bytes, output.toByteArray())
        assertThrows(IllegalArgumentException::class.java) {
            copyDirectorFile(ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream(), 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            copyDirectorFile(ByteArrayInputStream(bytes), ByteArrayOutputStream(), bytes.size.toLong() - 1)
        }
    }
}
