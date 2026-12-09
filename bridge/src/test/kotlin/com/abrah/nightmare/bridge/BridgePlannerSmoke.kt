package com.abrah.nightmare.bridge

/** Standalone smoke tests: compile with BridgePlanner.kt and execute main. */
fun main() {
    val p = BridgePlanner
    val stage = setOf(BridgePlanner.Stage.FRAME_DETECTION)
    val host = BridgePlanner.Device("phone", p.PROTOCOL, "model-hash", 4000, 4.0, true, stage)
    val tablet = host.copy(id = "tablet", framesPerSecond = 2.0)
    val plan = p.plan(101, 8, host, listOf(tablet), 2000, .01)
    check(plan.batches.flatMap { (it.first until it.endExclusive).toList() } == (0 until 101).toList())
    check(plan.batches.map { it.deviceId }.toSet() == setOf("phone", "tablet"))
    check(plan.coordinator == "phone")
    for (bad in listOf(tablet.copy(thermalOk=false), tablet.copy(freeMiB=100),
        tablet.copy(modelFingerprint="different"), tablet.copy(protocol=999),
        tablet.copy(stages=setOf(BridgePlanner.Stage.WAN_RENDER)))) {
        check(p.plan(101, 8, host, listOf(bad), 2000, .01).batches.all { it.deviceId == "phone" })
    }
    check(p.plan(101, 8, host, listOf(tablet), 2000, 10.0).batches.all { it.deviceId == "phone" })
    check(p.plan(0, 8, host, listOf(tablet), 2000, .01).batches.isEmpty())
    val failed = plan.batches.first { it.deviceId == "tablet" }
    check(p.retry(failed, host, "model-hash", 2000) == failed.copy(deviceId="phone"))
    check(runCatching { p.retry(failed, host.copy(thermalOk=false), "model-hash", 2000) }.isFailure)
    println("Bridge planner smoke tests passed")
}
