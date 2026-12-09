package com.abrah.nightmare.bridge

import java.nio.file.Files
import java.io.File

internal object BridgeManifestSmoke {
    @JvmStatic fun main(args:Array<String>) {
        val root=Files.createTempDirectory("duo-model").toFile()
        val other=Files.createTempDirectory("duo-other").toFile()
        try {
            val a=File(root,"weights.bin").apply{writeBytes(byteArrayOf(1,2,3))}
            File(other,"weights.bin").writeBytes(byteArrayOf(1,2,3))
            File(root,"encoder.bin").writeBytes(byteArrayOf(4,5))
            File(other,"encoder.bin").writeBytes(byteArrayOf(4,5))
            val meta=listOf("model","runtime-v1")
            val entries=BridgeModelManifest.files(root,"model")
            val hash=BridgeModelManifest.fingerprint(meta,entries)
            check(hash==BridgeModelManifest.fingerprint(meta,entries.reversed()))
            check(hash==BridgeModelManifest.fingerprint(meta,BridgeModelManifest.files(other,"model")))
            check(hash!=BridgeModelManifest.fingerprint(listOf("model","runtime-v2"),entries))
            a.writeBytes(byteArrayOf(3,2,1))
            check(hash!=BridgeModelManifest.fingerprint(meta,entries))
            check(runCatching{BridgeModelManifest.fingerprint(meta,entries+entries.first())}.isFailure)
            check(runCatching{BridgeModelManifest.fingerprint(meta,listOf(BridgeModelManifest.Entry("../weights",a)))}.isFailure)
            File(root,"incomplete.part").writeBytes(byteArrayOf(1))
            check(runCatching{BridgeModelManifest.files(root,"model")}.isFailure)
        } finally {root.deleteRecursively();other.deleteRecursively()}
        println("Model/runtime content manifest safeguards passed")
    }
}
