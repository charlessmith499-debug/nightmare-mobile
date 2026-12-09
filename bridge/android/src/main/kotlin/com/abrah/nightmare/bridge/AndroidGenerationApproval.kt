package com.abrah.nightmare.bridge

/** Process-local, reset on worker stop. Never grants a persistent permission. */
internal object AndroidGenerationApproval {
    val queue=BridgeApprovalQueue()
    val permit=BridgeGenerationPermit()
    @Volatile var armed=false
        private set
    @Synchronized fun arm(){queue.enable();armed=true}
    @Synchronized fun disarm(){armed=false;queue.disable();permit.revoke()}
    fun approveExact(peer:ByteArray,request:BridgeGenerateJob.Request):Boolean {
        if(!armed || !queue.await(peer,request))return false
        synchronized(this) {
            if(!armed)return false
            permit.approve(peer,request,60)
            return true
        }
    }
}
