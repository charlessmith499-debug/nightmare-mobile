package com.abrah.nightmare.bridge

/** Counts accepted payload and empty polling independently. Durations include
 * local queueing and peer processing; never describe these as CPU utilization. */
internal class StudioRpcMetrics {
    data class Sample(val sent:Long,val received:Long,val writeNs:Long,
                      val readNs:Long,val waits:Long,val waitNs:Long,val writes:Long)
    private var writes=0L
    private var sent=0L
    private var received=0L
    private var writeNs=0L
    private var readNs=0L
    private var waits=0L
    private var waitNs=0L
    @Synchronized fun record(op:Int,payload:Int,result:ByteArray,nanos:Long) {
        if(nanos<0 || result.isEmpty())return
        if(op==StudioRpcWire.WRITE && payload>0 &&
            result.size==1 && result[0].toInt()==StudioRpcWire.WAIT) {
            writes++
            sent+=payload.toLong()
            writeNs+=nanos
        } else if(op==StudioRpcWire.READ && payload==0) {
            when(result[0].toInt()) {
                StudioRpcWire.DATA -> if(result.size in 2..StudioRpcWire.LIMIT+1) {
                    received+=result.size-1L
                    readNs+=nanos
                }
                StudioRpcWire.WAIT -> if(result.size==1) {
                    waits++
                    waitNs+=nanos
                }
            }
        }
    }
    @Synchronized fun snapshot()=Sample(sent,received,writeNs,readNs,waits,waitNs,writes)
    fun summary():String {
        val s=snapshot()
        fun rate(bytes:Long,ns:Long)=if(ns>0)bytes/1048576.0*1e9/ns else 0.0
        return String.format(java.util.Locale.ROOT,
            "RPC payload: up %.1f MiB / %.2f s (%.2f MiB/s, %.2f ms mean call), down %.1f MiB / %.2f s (%.2f MiB/s), idle polls %d / %.2f s",
            s.sent/1048576.0,s.writeNs/1e9,rate(s.sent,s.writeNs),s.writeNs/1e6/s.writes.coerceAtLeast(1),
            s.received/1048576.0,s.readNs/1e9,rate(s.received,s.readNs),s.waits,s.waitNs/1e9)
    }
}
