package com.abrah.nightmare.bridge
internal object BridgeCapabilitySmoke {
    @JvmStatic fun main(args: Array<String>) {
        val adapter=PipelinePlanner.Adapter("vae","sha256-example",PipelinePlanner.Backend.NPU)
        val s=BridgeCapabilities.Snapshot(4200,6000,true,9000,setOf(adapter))
        val bytes=BridgeCapabilities.encode(s)
        check(BridgeCapabilities.decode(bytes)==s)
        check(BridgeCapabilities.plannerDevice("tablet",s).adapters==setOf(adapter))
        check(runCatching { BridgeCapabilities.decode(bytes+byteArrayOf(0)) }.isFailure)
        check(runCatching { BridgeCapabilities.decode(bytes.copyOf(8)) }.isFailure)
        check(runCatching { BridgeCapabilities.encode(s.copy(availableMiB=7000)) }.isFailure)
        check(runCatching { BridgeCapabilities.adapter { s }.execute(byteArrayOf(1)) }.isFailure)
        check(BridgeCapabilities.decode(BridgeCapabilities.adapter { s }.execute(byteArrayOf()))==s)
        println("Bridge capability smoke tests passed")
    }
}
