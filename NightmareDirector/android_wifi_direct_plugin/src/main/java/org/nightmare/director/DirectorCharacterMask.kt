package org.nightmare.director

/** ATR silhouette completeness gate, independent of Android and model IO.
 * A rear view need not contain facial skin; a full-body view needs a head,
 * upper body and a lower-body observation near the bottom of the subject.
 * Camera pose alignment and joint coverage are checked in the 3D builder. */
internal object DirectorCharacterMask {
    private val roles=setOf("front","left","right","back")
    private val headLabels=setOf(1,2,3,11)
    private val trunkLabels=setOf(4,5,6,7,11,14,15,17)
    private val lowerLabels=setOf(5,6,7,8,9,10,12,13)
    // ATR 12/13 = legs and 14/15 = arms. A face label (11) or a
    // few isolated segmentation pixels cannot establish body skin.
    fun hasBodySkin(map: IntArray): Boolean =
        map.count { it in 12..15 } >= maxOf(24,map.size/200)

    fun gateMatte(map: IntArray, w: Int, h: Int, matte: FloatArray, mw: Int, mh: Int, absolute: Boolean): FloatArray {
        require(map.size==w*h && matte.size==mw*mh)
        val lo=matte.minOrNull()!!; val hi=matte.maxOrNull()!!
        require(hi-lo>1e-6f)
        // Dilate the coarse semantic person by ~1.2% of image size to give
        // fine hair/clothing edges room, without admitting unrelated objects.
        val radius=maxOf(2,minOf(w,h)/85)
        val prefix=IntArray((w+1)*(h+1))
        for(y in 0 until h) {
            var row=0
            for(x in 0 until w) {
                if(map[y*w+x] in 1..17)row++
                prefix[(y+1)*(w+1)+x+1]=prefix[y*(w+1)+x+1]+row
            }
        }
        return FloatArray(mw*mh) { i ->
            val x=((i%mw)*w/mw).coerceIn(0,w-1);val y=((i/mw)*h/mh).coerceIn(0,h-1)
            val x0=maxOf(0,x-radius);val x1=minOf(w,x+radius+1)
            val y0=maxOf(0,y-radius);val y1=minOf(h,y+radius+1)
            val present=prefix[y1*(w+1)+x1]-prefix[y1*(w+1)+x0]-prefix[y0*(w+1)+x1]+prefix[y0*(w+1)+x0]
            if(present==0)0f else (if(absolute)matte[i] else (matte[i]-lo)/(hi-lo)).coerceIn(0f,1f)
        }
    }
    fun fullBody(map: IntArray, w: Int, h: Int, role: String): Boolean {
        if (w < 16 || h < 16 || map.size != w*h || role !in roles) return false
        var x0=w; var x1=-1; var y0=h; var y1=-1
        var foreground=0
        for(y in 0 until h) for(x in 0 until w) if(map[y*w+x] in 1..17) {
            x0=minOf(x0,x); x1=maxOf(x1,x); y0=minOf(y0,y); y1=maxOf(y1,y); foreground++
        }
        if (x0<1 || y0<1 || x1>=w-1 || y1>=h-1 || y1-y0<h*.48 || foreground<w*h*.035) return false
        val span=y1-y0
        var head=0;var lower=0;var lowest=0;var trunk=0
        for(y in y0..y1) for(x in x0..x1) {
            val cls=map[y*w+x]
            val relative=(y-y0).toFloat()/span
            if (relative<.25f && cls in headLabels) head++
            if (relative in 0.18f..0.68f && cls in trunkLabels) trunk++
            if (relative>.55f && cls in lowerLabels) lower++
            if (relative>.86f && cls in lowerLabels) lowest++
        }
        return head>=8 && trunk>=16 && lower>=16 && lowest>=6
    }
}
