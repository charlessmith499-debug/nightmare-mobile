package com.abrah.nightmare.npu
import com.abrah.nightmare.npu.H3HeadGuard.Reason
fun main() {
    val min=H3HeadGuard.MIN_FREE_BYTES
    fun c(cancel:Boolean=false,backend:Boolean=true,bridge:Boolean=true,ram:Long=min,low:Boolean=false,temp:Double?=40.0)=H3HeadGuard.check(cancel,backend,bridge,ram,low,temp)
    val cases=listOf(
        c() to Reason.READY,
        c(cancel=true) to Reason.CANCELLED,
        c(backend=false) to Reason.BACKEND_RESIDENT,
        c(bridge=false) to Reason.BRIDGE_UNVERIFIED,
        c(ram=min-1) to Reason.LOW_MEMORY,
        c(ram=(1.6*1024*1024*1024).toLong()) to Reason.LOW_MEMORY,
        c(low=true) to Reason.LOW_MEMORY,
        c(temp=null) to Reason.TEMPERATURE_UNKNOWN,
        c(temp=Double.NaN) to Reason.TEMPERATURE_UNKNOWN,
        c(temp=40.1) to Reason.WARM,
        c(temp=45.0) to Reason.WARM,
        c(temp=39.9,ram=min*2) to Reason.READY
    )
    cases.forEachIndexed { i,(actual,expected)-> check(actual==expected) {"case $i: $actual != $expected"} }
    println("${cases.size}/${cases.size} resource guard tests passed")
}
