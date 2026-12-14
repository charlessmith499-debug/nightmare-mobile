package com.abrah.nightmare.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/** Report measured A/C differences without using them to change scheduling.
 * Only explicit, completed, confirmed, non-cooled trials on the same scope
 * and executor, with comparable starting temperatures on both devices. */
internal object StudioTrialComparison {
    private data class Trial(val entry:JSONObject,val mode:String,val scope:String,
                             val executor:Int,val render:Long,val generation:Long,
                             val peak:Long,val starts:List<Double>)
    private fun read(e:JSONObject,now:Long):Trial? {
        val mode=e.optString("compute")
        val scope=e.optString("scope")
        val executor=e.optInt("executor",-1)
        val render=e.optLong("renderMs")
        val generation=e.optLong("generationMs")
        val peak=e.optLong("executorPeakKiB")
        if(mode !in setOf("EXECUTOR","SPLIT") || scope.isBlank() || executor !in 0..1 ||
            e.optString("status")!="Completed" || e.optBoolean("interrupted",true) ||
            e.optLong("time") !in (now-7L*86400000)..now ||
            render !in 1..86400000 || generation !in 1..render ||
            peak !in 1..1073741824L || e.optLong("coolingMs",-1)!=0L)return null
        // A and C isolate diffusion: media-assisted results are not comparable.
        if(e.optBoolean("helperRefs") || e.optBoolean("helperEncode") || e.optBoolean("helperVae"))return null
        if(mode=="SPLIT") {
            if(!e.optBoolean("splitConfirmed") || e.optLong("workerGraphs") !in 1..10000000 ||
                e.optLong("workerComputeUs") !in 1..86400000000L ||
                e.optLong("workerPeakKiB") !in 1..1073741824L ||
                e.optLong("workerCoolingUs",-1) !in 0..199999L)return null
        } else if(e.optBoolean("splitConfirmed"))return null
        val samples=e.optJSONArray("resources") ?: return null
        val starts=(0..1).map { i ->
            val sample=samples.optJSONObject(i) ?: return null
            val start=sample.optDouble("startC",Double.NaN)
            if(!start.isFinite() || start !in -40.0..100.0 || sample.optInt("samples")<2 ||
                sample.optInt("peakHeat",-1) !in 0..2 || sample.optLong("minRam")<512)return null
            start
        }
        return Trial(e,mode,scope,executor,render,generation,peak,starts)
    }
    fun report(history:JSONArray,now:Long=System.currentTimeMillis()):String? {
        val trials=(history.length()-1 downTo maxOf(0,history.length()-64))
            .mapNotNull { history.optJSONObject(it)?.let { e->read(e,now) } }
        for(newest in trials) {
            val match=trials.firstOrNull { it.mode!=newest.mode && it.scope==newest.scope &&
                it.executor==newest.executor && (0..1).all { i->abs(it.starts[i]-newest.starts[i])<=2.0 } } ?: continue
            val a=if(newest.mode=="EXECUTOR")newest else match
            val c=if(newest.mode=="SPLIT")newest else match
            fun seconds(ms:Long)=String.format(Locale.ROOT,"%.2fs",ms/1000.0)
            fun change(before:Long,after:Long)=String.format(Locale.ROOT,"%+.1f%%",(after-before)*100.0/before)
            val e=c.entry
            return listOf(
                "H3 matched A/C comparison (one trial per mode; not a repeatability claim)",
                "Same workflow scope and executor; both start temperatures within 2 C.",
                "A executor-only: render ${seconds(a.render)}, generation ${seconds(a.generation)}, native peak ${a.peak/1024} MiB.",
                "C confirmed split: render ${seconds(c.render)}, generation ${seconds(c.generation)}, executor native peak ${c.peak/1024} MiB.",
                "C vs A: render ${change(a.render,c.render)}, generation ${change(a.generation,c.generation)}, executor peak ${change(a.peak,c.peak)} (negative means reduction).",
                "Peer: ${e.optLong("workerGraphs")} GGML graphs, ${seconds(e.optLong("workerComputeUs")/1000)} compute, ${e.optLong("workerPeakKiB")/1024} MiB native peak.",
                "Native RSS is per process; not whole-device memory. Output quality requires video inspection."
            ).joinToString("\n")
        }
        return null
    }
}
