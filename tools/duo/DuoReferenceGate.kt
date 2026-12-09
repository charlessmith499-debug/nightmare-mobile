package com.abrah.nightmare.npu
import kotlin.math.hypot
/** Consistency checks for image-supported chains, before anatomical reconstruction. */
internal object DuoReferenceGate {
    val groups=listOf(arrayOf(5 to 7,6 to 8),arrayOf(7 to 9,8 to 10),arrayOf(5 to 11,6 to 12),arrayOf(11 to 13,12 to 14),arrayOf(13 to 15,14 to 16))
    data class Key(val group:Int,val subject:Int,val side:Int)
    private fun dist(a:FloatArray,b:FloatArray,i:Int,j:Int)=hypot(a[i*2]-b[j*2],a[i*2+1]-b[j*2+1])
    fun validate(frame:Map<Key,DuoLimbEvidence.Match>,scale:Float):Map<Key,DuoLimbEvidence.Match> {
        val bad=mutableSetOf<Key>()
        for((a,x) in frame)for((b,y) in frame){
            if(a==b||a.group==b.group||a.subject!=b.subject)continue
            val u=groups[a.group][a.side];val v=groups[b.group][b.side]
            val aa=listOf(u.first,u.second);val bb=listOf(v.first,v.second)
            for(i in 0..1)for(j in 0..1){
                val d=dist(x.limb.xy,y.limb.xy,i,j)
                if((aa[i]==bb[j]&&d>14f*scale)||(aa[i]!=bb[j]&&d<10f*scale)){
                    if(a.group!=4)bad.add(a)
                    if(b.group!=4)bad.add(b)
                }
            }
        }
        return frame.filterKeys{it !in bad}
    }
    fun fuse(a:Map<Key,DuoLimbEvidence.Match>,b:Map<Key,DuoLimbEvidence.Match>,scale:Float):Map<Key,DuoLimbEvidence.Match> {
        val out=linkedMapOf<Key,DuoLimbEvidence.Match>()
        for(k in a.keys+b.keys){
            val x=a[k];val y=b[k]
            if(x!=null&&y!=null){
                if(maxOf(dist(x.limb.xy,y.limb.xy,0,0),dist(x.limb.xy,y.limb.xy,1,1))>14f*scale)continue
                out[k]=if(x.own<=y.own)x else y
            }else out[k]=x?:y!!
        }
        return validate(out,scale)
    }
}
