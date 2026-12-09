package com.abrah.nightmare.npu
import kotlin.math.*
/** Local limb hypotheses. Never create live identities or update identity memory. */
internal object DuoLimbEvidence {
    data class Candidate(val xy:FloatArray,val feature:FloatArray)
    data class Key(val subject:Int,val side:Int)
    data class Match(val limb:Candidate,val own:Float)
    private data class State(val cost:Float,val prev:Candidate,val at:Int,val path:List<Match?>)
    private fun pointDistance(a:FloatArray,b:FloatArray,k:Int)=hypot(a[k*2]-b[k*2],a[k*2+1]-b[k*2+1])
    private fun length(a:Candidate)=hypot(a.xy[0]-a.xy[2],a.xy[1]-a.xy[3])
    private fun dist(a:FloatArray,b:FloatArray):Float {
        if(a.size!=6||b.size!=6)return Float.POSITIVE_INFINITY
        val weights=floatArrayOf(.7f,1f,1f,.3f,.3f,.3f)
        return sqrt(a.indices.sumOf{val d=(a[it]-b[it])*weights[it];(d*d).toDouble()}).toFloat()
    }
    private fun valid(c:Candidate)=c.xy.size==4&&c.feature.size==6&&c.xy.all{it.isFinite()}&&c.feature.all{it.isFinite()}&&length(c)>=4f
    private fun close(a:Candidate,b:Candidate,tol:Float)=maxOf(pointDistance(a.xy,b.xy,0),pointDistance(a.xy,b.xy,1))<tol
    fun match(refs:Map<Key,List<Candidate>>,frames:List<List<Candidate>>,pixelScale:Float=1f,cancelled:()->Boolean={false}):List<Map<Key,Match>> {
        require(pixelScale.isFinite()&&pixelScale>0f)
        val clean=refs.mapValues{(_,v)->v.filter(::valid)}.filterValues{it.size>=2}
        val paths=mutableMapOf<Key,List<Match?>>()
        for((key,reference) in clean){
            if(cancelled())throw java.io.IOException("cancelled")
            val rival=clean.filterKeys{it.subject!=key.subject}.values.flatten();if(rival.isEmpty())continue
            val l=reference.map(::length).sorted()[reference.size/2]
            var states=listOf(State(0f,reference.first(),frames.size,emptyList()))
            for(i in frames.indices.reversed()){
                if(cancelled())throw java.io.IOException("cancelled")
                val choices=frames[i].filter(::valid).mapNotNull{c->
                    if(length(c) !in .6f*l..1.4f*l)return@mapNotNull null
                    val own=reference.minOf{dist(c.feature,it.feature)};val other=rival.minOf{dist(c.feature,it.feature)}
                    if(own>=36f||other-own<8f)null else Match(c,own)
                }
                val next=mutableListOf<State>()
                for(s in states){
                    next.add(State(s.cost+2.6f,s.prev,s.at,s.path+listOf(null)))
                    for(m in choices){
                        val c=m.limb;val d0=pointDistance(c.xy,s.prev.xy,0);val d1=pointDistance(c.xy,s.prev.xy,1);val dt=s.at-i
                        if(maxOf(d0,d1)>(18f*dt+8f)*pixelScale||maxOf(d0,d1)>l*1.5f)continue
                        val cost=m.own/22f+(d0+d1)/2f/maxOf(8f*pixelScale,dt*15f*pixelScale)+.15f*abs(length(c)-l)/l
                        next.add(State(s.cost+cost,c,i,s.path+m))
                    }
                }
                states=next.sortedBy{it.cost}.take(24)
            }
            paths[key]=states.first().path.reversed()
        }
        // Resolve duplicate side hypotheses across the whole interval, not per frame.
        for(subject in paths.keys.map{it.subject}.distinct()){
            val a=Key(subject,0);val b=Key(subject,1);val x=paths[a]?:continue;val y=paths[b]?:continue
            val both=x.zip(y).filter{it.first!=null&&it.second!=null}
            if(both.size<5||both.count{close(it.first!!.limb,it.second!!.limb,14f*pixelScale)}<both.size*.55f)continue
            fun edgeCost(key:Key,path:List<Match?>):Float {
                val i=path.indexOfLast{it!=null};if(i<0)return Float.POSITIVE_INFINITY
                val c=path[i]!!.limb.xy;val r=clean.getValue(key).first().xy
                return (pointDistance(c,r,0)+pointDistance(c,r,1))/2f/maxOf(1,frames.size-i)
            }
            val ca=edgeCost(a,x);val cb=edgeCost(b,y)
            if(abs(ca-cb)<3f*pixelScale){paths.remove(a);paths.remove(b)}else paths.remove(if(ca<cb)b else a)
        }
        return frames.indices.map{i->
            val accepted=linkedMapOf<Key,Match>()
            for((key,m) in paths.mapNotNull{(k,v)->v[i]?.let{k to it}}.sortedBy{it.second.own}){
                if(accepted.values.none{close(it.limb,m.limb,14f*pixelScale)})accepted[key]=m
            }
            accepted
        }
    }
}
