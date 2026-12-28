package com.abrah.nightmare

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Real filesystem crash-recovery tests; no Android device or native ELF required. */
class DirectorAbi113RecoveryTest {
    private val names = listOf("libdit_engine.so", "libggml-htp-v79.so", "libggml-htp-v81.so")

    @Test fun restoresOriginalLibrariesAfterInterruptedSwap() {
        val root = kotlin.io.path.createTempDirectory("abi113-rollback").toFile()
        try {
            val backup = File(root, ".director-abi113-rollback").apply { mkdirs() }
            names.forEach { name ->
                File(backup, name).writeText("ordinary-$name")
                File(root, name).writeText("director-$name")
            }
            File(root, ".director-abi113-active").writeText("stale")
            assertTrue(DirectorAbi113Bundle.recoverInterruptedFiles(root))
            names.forEach { name -> assertEquals("ordinary-$name", File(root, name).readText()) }
            assertFalse(backup.exists())
            assertFalse(File(root, ".director-abi113-active").exists())
            assertTrue(DirectorAbi113Bundle.recoverInterruptedFiles(root))
        } finally { root.deleteRecursively() }
    }

    @Test fun removesNewLibrariesWhenOriginalWasAbsent() {
        val root = kotlin.io.path.createTempDirectory("abi113-absent").toFile()
        try {
            val backup = File(root, ".director-abi113-rollback").apply { mkdirs() }
            names.forEach { name ->
                File(backup, "$name.original-absent").writeText("")
                File(root, name).writeText("new-$name")
            }
            assertTrue(DirectorAbi113Bundle.recoverInterruptedFiles(root))
            names.forEach { name -> assertFalse(File(root, name).exists()) }
            assertFalse(backup.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun unknownMissingBackupFailsClosedWithoutDeletingUnverifiedLibrary() {
        val root = kotlin.io.path.createTempDirectory("abi113-unknown").toFile()
        try {
            File(root, ".director-abi113-rollback").mkdirs()
            File(root, names.first()).writeText("unknown")
            assertFalse(DirectorAbi113Bundle.recoverInterruptedFiles(root))
            assertEquals("unknown", File(root, names.first()).readText())
            assertTrue(File(root, ".director-abi113-rollback").exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun mixedPresentAndAbsentOriginalsRestoreIndependently() {
        val root = kotlin.io.path.createTempDirectory("abi113-mixed").toFile()
        try {
            val backup = File(root, ".director-abi113-rollback").apply { mkdirs() }
            File(backup, names[0]).writeText("ordinary-engine")
            File(root, names[0]).writeText("new-engine")
            names.drop(1).forEach { name ->
                File(backup, "$name.original-absent").writeText("")
                File(root, name).writeText("new-dsp")
            }
            assertTrue(DirectorAbi113Bundle.recoverInterruptedFiles(root))
            assertEquals("ordinary-engine", File(root, names[0]).readText())
            names.drop(1).forEach { assertFalse(File(root, it).exists()) }
        } finally { root.deleteRecursively() }
    }
}
