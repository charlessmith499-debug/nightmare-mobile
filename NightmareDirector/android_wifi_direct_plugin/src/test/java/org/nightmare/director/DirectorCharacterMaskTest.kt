package org.nightmare.director

import org.junit.Assert.*
import org.junit.Test

class DirectorCharacterMaskTest {
    @Test fun fullBodyAndRearWithoutFace() {
        val n=80
        val map=IntArray(n*n)
        fun box(x0:Int,y0:Int,x1:Int,y1:Int,label:Int) {
            for (y in y0..y1) for (x in x0..x1) map[y*n+x]=label
        }
        box(33,5,46,18,2);box(25,19,54,42,4)
        box(30,43,48,68,6);box(30,69,48,74,9)
        assertTrue(DirectorCharacterMask.fullBody(map,n,n,"back"))
        assertTrue(DirectorCharacterMask.fullBody(map,n,n,"front"))
        assertFalse(DirectorCharacterMask.fullBody(map,n,n,"face"))
        val cropped=map.copyOf()
        for(y in 40 until n) for(x in 0 until n) cropped[y*n+x]=0
        assertFalse(DirectorCharacterMask.fullBody(cropped,n,n,"front"))
        box(0,0,6,20,4)
        assertFalse(DirectorCharacterMask.fullBody(map,n,n,"left"))
    }

    @Test fun exposedBodySkinDoesNotFollowFaceOnlySwatch() {
        val map=IntArray(80*80)
        for(i in 200..600) map[i]=11
        assertFalse(DirectorCharacterMask.hasBodySkin(map))
        for(i in 800..810) map[i]=12
        assertFalse(DirectorCharacterMask.hasBodySkin(map))
        for(i in 1000..1080) map[i]=14
        assertTrue(DirectorCharacterMask.hasBodySkin(map))
    }

    @Test fun calibratedHairMeasuresLengthWidthAndAsymmetry() {
        val w=100;val h=100
        val map=IntArray(w*h)
        for(y in 20..50)for(x in 40..59) map[y*w+x]=11
        for(y in 10..19)for(x in 30..69) map[y*w+x]=2
        for(y in 20..72)for(x in 30..39) map[y*w+x]=2
        val fit=DirectorCharacterMask.hairGeometry(map,w,h,100,100)!!
        assertEquals(39f/30f,fit[0],.001f)
        assertEquals(62f/30f,fit[1],.001f)
        assertEquals(22f/30f,fit[2],.001f)
        assertEquals(0f,fit[3],.001f)
        // Cropping the hairstyle at a photo edge makes scale unknown.
        map[0]=2
        assertNull(DirectorCharacterMask.hairGeometry(map,w,h,100,100))
        assertNull(DirectorCharacterMask.hairGeometry(IntArray(w*h),w,h,100,100))
    }

    @Test fun matteRejectsDistantNonpersonButPreservesFineEdges() {
        val w=64;val h=64
        val map=IntArray(w*h)
        for(y in 8..55) for(x in 24..40) map[y*w+x]=4
        val raw=FloatArray(w*h){.9f};raw[0]=0f
        val gated=DirectorCharacterMask.gateMatte(map,w,h,raw,w,h,true)
        assertEquals(0f,gated[32*w+5],.001f)
        assertEquals(.9f,gated[32*w+23],.001f)
        assertEquals(.9f,gated[32*w+32],.001f)
    }
}
