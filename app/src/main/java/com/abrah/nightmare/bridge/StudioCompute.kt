package com.abrah.nightmare.bridge

import org.json.JSONArray
import org.json.JSONObject

/** The initiator selects the experiment. The coordinator still elects the
 * executor and freezes the mode in the same transaction as the job ID. */
internal enum class StudioCompute(val label:String,val media:Boolean,val diffusion:Boolean) {
    AUTO("Automatic",true,true),
    EXECUTOR("A · Executor only",false,false),
    MEDIA("B · Media help",true,false),
    SPLIT("C · Split diffusion",false,true);

    companion object {
        fun read(msg:JSONObject):StudioCompute=valueOf(msg.optString("compute",AUTO.name))
    }
}

/** An offline AUTO/A run is local; explicit remote modes must not be silently downgraded. */
internal enum class StudioRunRoute {
    LOCAL, SHARED, CHOOSE_LOCAL;
    companion object {
        fun select(connected:Boolean,live:Boolean,online:Boolean,mode:StudioCompute):StudioRunRoute =
            when {
                connected && live && online -> SHARED
                connected && (mode==StudioCompute.SPLIT || mode==StudioCompute.MEDIA) -> CHOOSE_LOCAL
                else -> LOCAL
            }
    }
}

/** Coordinator-side observations. RAM means system memory available, never
 * the app's RSS. Keep live samples out of the journal until completion. */
internal class StudioDeviceSamples(first:JSONObject) {
    private val startC=first.optDouble("batteryC",Double.NaN)
    private var peakC=Double.NaN
    private var minRam=Long.MAX_VALUE
    private var peakHeat=-1
    private var count=0

    init { observe(first) }

    fun observe(report:JSONObject) {
        val c=report.optDouble("batteryC",Double.NaN)
        if(c.isFinite() && c in -40.0..100.0)peakC=if(peakC.isNaN())c else maxOf(peakC,c)
        val ram=report.optLong("ram")
        if(ram>0)minRam=minOf(minRam,ram)
        peakHeat=maxOf(peakHeat,report.optInt("heat",-1))
        count++
    }

    fun result()=JSONObject().put("samples",count)
        .put("startC",startC.takeIf{it.isFinite()})
        .put("peakC",peakC.takeIf{it.isFinite()})
        .put("minRam",minRam.takeIf{it!=Long.MAX_VALUE})
        .put("peakHeat",peakHeat)
}

/** Compare only fresh, cold-start A and C trials from the same environment.
 * Stay with the existing native planner unless even the faster split trial
 * lost to the slower solo trial by 15%. Never use B or fallback runs as C. */
internal object StudioSplitChoice {
    fun avoidSlowSplit(history:JSONArray?,key:String,executor:Int,devices:JSONArray?,now:Long):Boolean {
        if(history==null || devices==null || key.isBlank())return false
        val solo=mutableListOf<Long>()
        val split=mutableListOf<Long>()
        for(i in history.length()-1 downTo maxOf(0,history.length()-64)) {
            val entry=history.optJSONObject(i) ?: continue
            if(entry.optString("status")!="Completed" || entry.optString("scope")!=key ||
                entry.optInt("executor",-1)!=executor || entry.optBoolean("interrupted",true) ||
                entry.optLong("time") !in (now-7L*86400000)..now)continue
            val ms=entry.optLong("renderMs")
            if(ms !in 1..86400000 || entry.optLong("generationMs") !in 1..ms ||
                entry.optLong("executorPeakKiB")<=0 || entry.optLong("coolingMs",-1)!=0L ||
                entry.optBoolean("helperRefs") || entry.optBoolean("helperEncode") || entry.optBoolean("helperVae"))continue
            val observed=entry.optJSONArray("resources") ?: continue
            if(!(0..1).all { index ->
                val device=devices.optJSONObject(index) ?: return@all false
                val sample=observed.optJSONObject(index) ?: return@all false
                val start=sample.optDouble("startC",Double.NaN)
                val current=device.optDouble("batteryC",Double.NaN)
                start.isFinite() && current.isFinite() && start in -40.0..100.0 && current in -40.0..100.0 &&
                    sample.optInt("samples")>=2 && sample.optInt("peakHeat",-1) in 0..2 &&
                    kotlin.math.abs(start-current)<=2.0 && sample.optLong("minRam")>=512
            })continue
            when(entry.optString("compute")) {
                StudioCompute.EXECUTOR.name -> if(solo.size<2 && !entry.optBoolean("splitConfirmed"))solo.add(ms)
                StudioCompute.SPLIT.name -> if(split.size<2 && entry.optBoolean("splitConfirmed") &&
                    entry.optLong("workerGraphs")>0 && entry.optLong("workerComputeUs")>0 &&
                    entry.optLong("workerCoolingUs",-1) in 0..199999L && entry.optLong("workerPeakKiB")>0)split.add(ms)
            }
            if(solo.size==2 && split.size==2)return split.minOrNull()!!*100>solo.maxOrNull()!!*115
        }
        return false
    }
}
