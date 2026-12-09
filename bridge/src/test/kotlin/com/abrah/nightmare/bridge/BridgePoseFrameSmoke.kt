package com.abrah.nightmare.bridge
internal object BridgePoseFrameSmoke {
    @JvmStatic fun main(args:Array<String>) {
        val signature=byteArrayOf(137.toByte(),80,78,71,13,10,26,10)
        val hash="ab".repeat(32)
        val request=BridgePoseFrame.Request(6,hash,signature)
        val decoded=BridgePoseFrame.decodeRequest(BridgePoseFrame.encodeRequest(request))
        check(decoded.limit==6 && decoded.fingerprint==hash && decoded.png.contentEquals(signature))
        check(runCatching { BridgePoseFrame.encodeRequest(request.copy(fingerprint="bad")) }.isFailure)
        val p=BridgePoseFrame.Person(floatArrayOf(2f,3f,10f,14f,.9f),FloatArray(399){.5f})
        val r=BridgePoseFrame.Result(16,16,listOf(p,p.copy(points=null)))
        val received=BridgePoseFrame.decodeResult(BridgePoseFrame.encodeResult(r))
        check(received.people.size==2 && received.people[0].points!!.contentEquals(p.points!!) && received.people[1].points==null)
        check(BridgePoseFrame.decodeResult(BridgePoseFrame.encodeResult(r.copy(people=emptyList()))).people.isEmpty())
        check(runCatching { BridgePoseFrame.encodeResult(r.copy(people=listOf(p.copy(box=floatArrayOf(0f,0f,17f,14f,.9f))))) }.isFailure)
        check(runCatching { BridgePoseFrame.decodeResult(BridgePoseFrame.encodeResult(r)+byteArrayOf(0)) }.isFailure)
        println("Pose frame protocol passed; actual installed-model inference requires app/device verification")
    }
}
