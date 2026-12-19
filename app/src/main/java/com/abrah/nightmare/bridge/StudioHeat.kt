package com.abrah.nightmare.bridge

import android.content.Context
import com.abrah.nightmare.BatteryHeat
import com.abrah.nightmare.Prefs
import org.json.JSONObject

/** One frozen executor policy, independent battery readings on each device.
 * Retain hysteresis across helper stages, including a temporarily missing sample. */
internal class StudioHeat(val job:String,val enabled:Boolean,val limit:Int) {
    init { require(job.isNotEmpty() && limit in Prefs.HEAT_PAUSE_STOPS) }
    @Volatile var wasCooling=false
        private set
    private var paused=false
    private var since=0L
    private var elapsed=0L
    private var chargeHold=false
    private var sampledAt:Long?=null
    fun attach(msg:JSONObject):JSONObject {
        require(msg.getString("job")==job)
        return msg.put("heatPause",enabled).put("heatPauseAt",limit)
    }
    @Synchronized fun sample(c:Double?,now:Long=System.nanoTime()):Boolean {
        if(c==null || !c.isFinite())return paused
        val next=enabled && BatteryHeat.nextPaused(paused,c,limit.toDouble())
        if(next && !paused)since=now
        if(!next && paused)elapsed+=(now-since).coerceAtLeast(0)
        paused=next
        if(paused)wasCooling=true
        return paused
    }
    @Synchronized fun coolingMs(now:Long=System.nanoTime())=
        (elapsed+if(paused)(now-since).coerceAtLeast(0) else 0L)/1_000_000L
    @Synchronized fun cooling(context:Context):Boolean {
        val now=System.nanoTime()
        if(sampledAt?.let{now-it<1_000_000_000L}==true)return paused || chargeHold
        sampledAt=now
        chargeHold=com.abrah.nightmare.PowerMonitor.held(context) || com.abrah.nightmare.PowerMonitor.manual(context)
        return sample(BatteryHeat.celsius(context)) || chargeHold
    }
    companion object {
        fun receive(msg:JSONObject,authorized:String,previous:StudioHeat?):StudioHeat {
            require(authorized.isNotEmpty() && msg.getString("job")==authorized)
            val enabled=msg.getBoolean("heatPause")
            val limit=msg.getInt("heatPauseAt")
            if(previous?.job==authorized) {
                require(previous.enabled==enabled && previous.limit==limit)
                return previous
            }
            return StudioHeat(authorized,enabled,limit)
        }
    }
}
