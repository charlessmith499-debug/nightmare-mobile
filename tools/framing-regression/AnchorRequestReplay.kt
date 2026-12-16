package com.abrah.nightmare.npu
fun main() {
    var count=0
    for (bits in 0 until 64) {
        val requested=bits and 1 != 0
        val ref=bits and 2 != 0
        val multi=bits and 4 != 0
        val euler=bits and 8 != 0
        val four=bits and 16 != 0
        val override=bits and 32 != 0
        val enabled=H3AnchorRequest.enabled(if(requested)"true" else null, ref,
            if(multi)2 else 1, if(euler)"euler" else "heun", if(four)4 else 5, override)
        check(enabled==(bits==31)) { "admission $bits" }
        check((H3AnchorRequest.cacheTag(enabled)!=null)==enabled)
        count+=2
    }
    for(bits in 0 until 16) {
        val enabled=bits and 1 != 0
        val later=bits and 2 != 0
        val start=bits and 4 != 0
        val track=bits and 8 != 0
        check(H3AnchorRequest.sampler("euler",enabled,if(later)1 else 0,start,track)==
            if(bits==15)H3AnchorRequest.ALIAS else "euler")
        count++
    }
    check(H3AnchorRequest.isEuler(H3AnchorRequest.ALIAS))
    check(H3AnchorRequest.isEuler("euler"))
    check(!H3AnchorRequest.isEuler("heun"))
    println("${count+3}/${count+3} request admission, cache tag, continuation and schedule checks passed")
}
