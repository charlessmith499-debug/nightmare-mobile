package com.abrah.nightmare.bridge

/** Process-local authorization. Worker stop, unpairing or explicit revoke
 * clears all consent. Only the bounded session can survive leaving the UI. */
internal object AndroidGenerationApproval {
    val queue=BridgeApprovalQueue()
    val permit=BridgeGenerationPermit()
    private val session=BridgeGenerationSession()
    private var individual=false
    private var epoch=0L
    val armed:Boolean
        @Synchronized get()=individual || session.active()
    @Synchronized fun arm(){
        disarm()
        queue.enable()
        individual=true
    }
    @Synchronized fun armSession(peer:ByteArray){
        disarm()
        session.arm(peer)
    }
    @Synchronized fun disarm(){
        epoch++
        individual=false
        session.revoke()
        queue.disable()
        permit.revoke()
    }
    @Synchronized fun leaveScreen(){
        if(individual)disarm()
    }
    fun approveExact(peer:ByteArray,request:BridgeGenerateJob.Request):Boolean {
        val stamp=synchronized(this) {
            if(session.active()) {
                if(!session.consume(peer,request))return false
                permit.approve(peer,request,60)
                return true
            }
            if(!individual)return false
            epoch
        }
        if(!queue.await(peer,request))return false
        synchronized(this) {
            if(!individual || stamp!=epoch)return false
            permit.approve(peer,request,60)
            return true
        }
    }
}
