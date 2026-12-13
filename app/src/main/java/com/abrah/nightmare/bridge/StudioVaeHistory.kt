package com.abrah.nightmare.bridge

import android.content.Context
import org.json.JSONObject

/** Bounded local-only history, isolated by signed engine, weight hash, peer,
 * backend and exact clip dimensions. No prompt or personal media is stored. */
internal class StudioVaeHistory(context:Context) {
    private val prefs=context.getSharedPreferences("studio-vae-measurements-v1",Context.MODE_PRIVATE)
    fun key(scope:String,c:H3VideoLatent.Contract,s:H3VideoLatent.Shape,mode:String)=
        "$scope:${c.engineSha256}:${c.vaeSha256}:${s.width}x${s.height}x${s.frames}@${s.fps}:$mode"
    fun get(key:String):StudioVaePolicy.Sample?=runCatching {
        val j=JSONObject(prefs.getString(key,null) ?: return null)
        StudioVaePolicy.Sample(j.getLong("ms"),j.getLong("ram"),j.getInt("heat"),
            j.getInt("fail"),j.getInt("count"),j.optLong("rate"))
    }.getOrNull()
    @Synchronized fun record(key:String,sample:StudioVaePolicy.Sample) {
        val old=get(key)
        val next=if(old==null || old.failures>0)sample else old.blend(sample)
        put(key,next)
    }
    @Synchronized fun fail(key:String) {
        val old=get(key) ?: StudioVaePolicy.Sample(3_600_000)
        put(key,old.copy(failures=(old.failures+1).coerceAtMost(1000)))
    }
    private fun put(key:String,s:StudioVaePolicy.Sample) {
        val edit=prefs.edit()
        if(prefs.all.size>=128 && !prefs.contains(key))prefs.all.keys.firstOrNull()?.let{edit.remove(it)}
        edit.putString(key,JSONObject().put("ms",s.millis).put("ram",s.minimumRamMiB)
            .put("heat",s.peakThermal).put("fail",s.failures).put("count",s.count).put("rate",s.rate).toString()).apply()
    }
}
