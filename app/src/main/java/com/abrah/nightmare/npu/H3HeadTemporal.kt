package com.abrah.nightmare.npu

/** Normalized full-frame geometry. Evidence only, never permission to ignore clipping. */
internal object H3HeadTemporal {
    data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
        val x get() = (l+r)/2
        val y get() = (t+b)/2
        val w get() = r-l
        val h get() = b-t
        fun valid() = listOf(l,t,r,b).all { it.isFinite() } && w > 0 && h > 0
        fun horizontalSafe() = valid() && l > .05f && r < .95f
    }
    data class Frame(val index: Int, val people: Int, val body: Box?, val heads: List<Box>? = null)
    enum class State { POSE_PAIR, HEAD_PAIR, POSSIBLE_OCCLUSION, UNKNOWN, EDGE_RISK }
    fun needsHeads(frame: Frame): Boolean = frame.people == 1 && frame.body?.horizontalSafe() == true
    private fun associated(head: Box, body: Box): Boolean = head.valid() && head.horizontalSafe() &&
        head.t >= 0 && head.b <= 1 && head.x in body.l..body.r &&
        head.y >= body.t-.06f && head.y <= body.t+.4f*body.h
    private fun distinct(a: Box,b: Box): Boolean = kotlin.math.abs(a.x-b.x) >= .35f*minOf(a.w,b.w) ||
        kotlin.math.abs(a.y-b.y) >= .35f*minOf(a.h,b.h)
    fun assess(frames: List<Frame>, fps: Int): List<State> {
        require(fps>0)
        var lastPair: Frame? = null
        var lastIndex = -1
        var previousBody: Box? = null
        return frames.map { f ->
            val b=f.body
            if (lastIndex>=0 && (f.index<=lastIndex || (f.index-lastIndex).toFloat()/fps>.4f)) {
                lastPair=null; previousBody=null
            }
            lastIndex=f.index
            val candidates=if (b!=null) f.heads?.filter { associated(it,b) } else null
            val prior=lastPair
            val prev=previousBody
            val result=when {
                b==null || !b.valid() || f.people !in 1..2 -> State.UNKNOWN
                !b.horizontalSafe() -> State.EDGE_RISK
                f.people==2 -> State.POSE_PAIR
                candidates?.size==2 && distinct(candidates[0],candidates[1]) -> State.HEAD_PAIR
                candidates?.size==1 && prior!=null && prev!=null &&
                    (f.index-prior.index).toFloat()/fps in 0f.. .65f &&
                    kotlin.math.abs(b.x-prev.x)<=.06f && kotlin.math.abs(b.y-prev.y)<=.08f &&
                    b.w in (.5f*prior.body!!.w)..(1.5f*prior.body.w) &&
                    b.h in (.8f*prior.body.h)..(1.2f*prior.body.h) -> State.POSSIBLE_OCCLUSION
                else -> State.UNKNOWN
            }
            if(result==State.POSE_PAIR || result==State.HEAD_PAIR) lastPair=f
            else if(result!=State.POSSIBLE_OCCLUSION) lastPair=null
            previousBody=if(result==State.EDGE_RISK || result==State.UNKNOWN) null else b
            result
        }
    }
}
