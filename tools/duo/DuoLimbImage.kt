package com.abrah.nightmare.npu

import android.graphics.Bitmap
import kotlin.math.*

/** Collect output-only leg evidence from visible pixels. No global clothing
 * assumptions: descriptors are learned from each independently masked anchor. */
internal object DuoLimbImage {
    private val legs=arrayOf(13 to 15,14 to 16)
    private fun lab(rgb:Int):FloatArray {
        fun linear(v:Int):Double { val s=v/255.0;return if(s<=.04045)s/12.92 else ((s+.055)/1.055).pow(2.4) }
        val r=linear((rgb shr 16) and 255);val g=linear((rgb shr 8) and 255);val b=linear(rgb and 255)
        fun f(t:Double)=if(t>.008856)t.pow(1.0/3.0)else 7.787*t+16.0/116.0
        val x=f((.4124564*r+.3575761*g+.1804375*b)/.95047)
        val y=f(.2126729*r+.7151522*g+.0721750*b)
        val z=f((.0193339*r+.1191920*g+.9503041*b)/1.08883)
        return floatArrayOf(((116*y-16)*2.55).roundToInt().coerceIn(0,255).toFloat(),
            (500*(x-y)+128).roundToInt().coerceIn(0,255).toFloat(),
            (200*(y-z)+128).roundToInt().coerceIn(0,255).toFloat())
    }
    private fun owns(m:FloatArray,im:Bitmap,x:Float,y:Float):Boolean {
        if(m.size!=65536||x<0||y<0||x>=im.width||y>=im.height)return false
        return m[(y*256/im.height).toInt()*256+(x*256/im.width).toInt()]>0f
    }
    private fun candidate(im:Bitmap,p:FloatArray?,side:Int,mask:FloatArray?=null,chains:Array<Pair<Int,Int>> = legs):DuoLimbEvidence.Candidate? {
        val (a,b)=chains[side];if(!DuoArticulated.visible(p,a)||!DuoArticulated.visible(p,b))return null
        p!!
        val x=p[a*3];val y=p[a*3+1];val u=p[b*3];val v=p[b*3+1]
        if(listOf(x,u).any{it<0f||it>=im.width}||listOf(y,v).any{it<0f||it>=im.height})return null
        if(mask!=null&&(!owns(mask,im,x,y)||!owns(mask,im,u,v)))return null
        val dx=u-x;val dy=v-y;val len=hypot(dx,dy);if(len<4f)return null
        val scale=im.height/540f
        val values=Array(3){FloatArray(105)};var k=0
        for(i in 0..20)for(o in -2..2){
            val t=.18f+.6f*i/20f
            val px=(x+dx*t-dy/len*o*scale).roundToInt().coerceIn(0,im.width-1)
            val py=(y+dy*t+dx/len*o*scale).roundToInt().coerceIn(0,im.height-1)
            val c=lab(im.getPixel(px,py));for(j in 0..2)values[j][k]=c[j];k++
        }
        fun q(a:FloatArray,t:Float):Float{val k=(a.size-1)*t;val i=k.toInt();return a[i]+(a[minOf(i+1,a.lastIndex)]-a[i])*(k-i)}
        val feature=FloatArray(6)
        for(j in 0..2){val a=values[j].sortedArray();feature[j]=q(a,.5f);feature[j+3]=q(a,.75f)-q(a,.25f)}
        return DuoLimbEvidence.Candidate(floatArrayOf(x,y,u,v),feature)
    }
    fun references(im:Bitmap,poses:List<FloatArray>,masks:List<FloatArray>,refs:MutableMap<DuoLimbEvidence.Key,MutableList<DuoLimbEvidence.Candidate>>,chains:Array<Pair<Int,Int>> = legs){
        if(poses.size!=2||masks.size!=2||DuoOcclusion.maskIoU(masks[0],masks[1])>.25f)return
        for(j in 0..1)for(side in 0..1){
            val c=candidate(im,poses[j],side,masks[j],chains)?:continue
            refs.getOrPut(DuoLimbEvidence.Key(j,side)){mutableListOf()}.add(c)
        }
    }
    fun candidates(im:Bitmap,poses:List<FloatArray?>,chains:Array<Pair<Int,Int>> = legs):List<DuoLimbEvidence.Candidate> {
        val out=mutableListOf<DuoLimbEvidence.Candidate>()
        for(p in poses)for(side in 0..1){
            val c=candidate(im,p,side,chains=chains)?:continue
            if(out.none{near(it.xy,c.xy,4f*im.height/540f)})out.add(c)
        }
        return out
    }
    private fun near(a:FloatArray,b:FloatArray,tol:Float)=maxOf(hypot(a[0]-b[0],a[1]-b[1]),hypot(a[2]-b[2],a[3]-b[3]))<tol
    private fun chain(p:FloatArray?,side:Int,chains:Array<Pair<Int,Int>>):FloatArray? {
        val(a,b)=chains[side];if(!DuoArticulated.visible(p,a)||!DuoArticulated.visible(p,b))return null
        return floatArrayOf(p!![a*3],p[a*3+1],p[b*3],p[b*3+1])
    }
    /** A partial observation is permitted without torso support. Require both
     * independent subjects and adjacent limb evidence before writing. When an
     * unambiguous missing-subject chain is already in a merged rival pose,
     * transfer its ownership in the output only, never alter raw observations. */
    fun apply(out:List<MutableList<FloatArray?>>,original:List<List<FloatArray?>>,ids:List<Int>,
              frames:List<Int>,matched:List<Map<DuoLimbEvidence.Key,DuoLimbEvidence.Match>>,
              a:Int,b:Int,pixelScale:Float,chains:Array<Pair<Int,Int>> = legs):Int {
        if(ids.size!=2||frames.size!=matched.size)return 0
        val size=original.firstNotNullOfOrNull{it.firstNotNullOfOrNull{p->p?.size}}?:return 0
        var added=0
        for((i,at) in frames.withIndex()){
            if(at !in a until b)continue
            val m=matched[i]
            if(m.keys.map{it.subject}.distinct().size!=2)continue
            for((key,hit) in m){
                val id=ids[key.subject];val rival=ids[1-key.subject]
                if(DuoArticulated.reliable(original[at].getOrNull(id)))continue
                val xy=hit.limb.xy
                val steady=(-1..1).filter{it!=0}.any{d->
                    val adjacent=matched.getOrNull(i+d)?.get(key)
                    adjacent!=null&&near(adjacent.limb.xy,xy,30f*pixelScale)
                }
                if(!steady)continue
                val(k0,k1)=chains[key.side]
                val current=out[at][id]
                if(current!=null&&current.size!=size)continue
                if(DuoArticulated.visible(current,k0)&&hypot(current!![k0*3]-xy[0],current[k0*3+1]-xy[1])>10f*pixelScale)continue
                if(DuoArticulated.visible(current,k1)&&hypot(current!![k1*3]-xy[2],current[k1*3+1]-xy[3])>10f*pixelScale)continue
                if(DuoArticulated.visible(current,k0)&&DuoArticulated.visible(current,k1))continue
                val other=out[at][rival]
                val conflict=(0..1).firstOrNull{side->chain(other,side,chains)?.let{near(it,xy,10f*pixelScale)}==true}
                if(conflict!=null){
                    // Never transfer from an independently detected reliable pair.
                    if(DuoArticulated.reliable(original[at].getOrNull(id)))continue
                    if(m.none{(k,v)->k.subject==1-key.subject&&!near(v.limb.xy,xy,20f*pixelScale)})continue
                    val (u,v)=chains[conflict]
                    val copied=other!!.copyOf();copied[u*3+2]=0f;copied[v*3+2]=0f
                    out[at][rival]=copied
                }
                val p=current?.copyOf()?:FloatArray(size)
                for((k,j) in listOf(k0 to 0,k1 to 2))if(!DuoArticulated.visible(p,k)){
                    p[k*3]=xy[j];p[k*3+1]=xy[j+1];p[k*3+2]=.47f;added++
                }
                out[at][id]=p
            }
        }
        return added
    }

    /** Prevent the later generic interpolation pass from restoring a transferred
     * limb to the wrong dancer. Keep original data intact; suppress output-only
     * conflicts, never suppress independent measured evidence. */
    fun protect(original:List<List<FloatArray?>>,evidence:List<List<FloatArray?>>,
                reconstructed:List<List<FloatArray?>>,pixelScale:Float,
                cancelled:()->Boolean={false},chains:Array<Pair<Int,Int>> = legs):List<List<FloatArray?>> {
        val out=reconstructed.map{r->r.map{it?.copyOf()}}
        for(i in out.indices){
            if(cancelled())throw java.io.IOException("cancelled")
            for(id in out[i].indices){
                val a=original.getOrNull(i)?.getOrNull(id)?:continue
                val b=evidence.getOrNull(i)?.getOrNull(id)?:continue
                val c=out[i][id]?:continue
                for(k in 0..16){
                    if(a.size<k*3+3||b.size<k*3+3||c.size<k*3+3)continue
                    if(DuoArticulated.visible(a,k)&&!DuoArticulated.visible(b,k)&&
                        abs(a[k*3]-b[k*3])<.001f&&abs(a[k*3+1]-b[k*3+1])<.001f){
                        for(q in 0..2)c[k*3+q]=b[k*3+q]
                    }
                }
            }
            for(id in out[i].indices){
                val r=evidence.getOrNull(i)?.getOrNull(id)?:continue
                val a=original.getOrNull(i)?.getOrNull(id)
                for(side in 0..1){
                    val (k0,k1)=chains[side];val xy=chain(r,side,chains)?:continue
                    if(chain(a,side,chains)!=null||listOf(k0,k1).none{abs(r[it*3+2]-.47f)<.001f})continue
                    for(j in out[i].indices){
                        if(j==id)continue
                        val p=out[i][j]?:continue
                        val e=evidence.getOrNull(i)?.getOrNull(j)
                        for(s in 0..1){
                            val other=chain(p,s,chains)?:continue
                            if(!near(other,xy,10f*pixelScale))continue
                            val(u,v)=chains[s]
                            for(k in listOf(u,v))if(!DuoArticulated.visible(e,k))p[k*3+2]=0f
                        }
                    }
                }
            }
        }
        return out
    }
}
