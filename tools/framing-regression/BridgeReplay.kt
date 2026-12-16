package com.abrah.nightmare.npu
fun main() {
    var count=0
    for (bits in 0 until 32) {
        val paired=bits and 16 != 0
        val rpc=bits and 8 != 0
        val preview=bits and 4 != 0
        val paused=bits and 2 != 0
        val cooling=bits and 1 != 0
        val expected=bits<16 || bits==16
        check(H3HeadGuard.bridgeIdle(paired,rpc,preview,paused,cooling)==expected) { "bridge state $bits" }
        count++
    }
    println("$count/$count bridge admission checks passed")
}
