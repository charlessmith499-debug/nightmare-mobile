package com.abrah.nightmare.bridge

import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun atomicWrite(file:File, data:String) {
    require(data.toByteArray().size <= 6*1024*1024)
    val tmp=File(file.parentFile,file.name+".new")
    tmp.outputStream().use { it.write(data.toByteArray()); it.fd.sync() }
    check(tmp.renameTo(file))
}

internal fun JSONObject.active()=optString("phase") in setOf("Running","Paused","Cancelling")

/** Both peers must report that their local canvas equals the shared revision. */
internal fun bothCanvasesReady(state:JSONObject):Boolean {
    val revision=state.optString("rev")
    val devices=state.optJSONArray("devices") ?: return false
    return revision.isNotEmpty() && state.optBoolean("online") &&
        (0..1).all { i ->
            val d=devices.optJSONObject(i)
            d!=null && d.optString("rev")==revision && d.optBoolean("canvasReady")
        }
}

/** A pair has exactly one writer, elected by certificate order, even across a partition.
 * The caller supplies the actor from its authenticated connection, never from JSON.
 * Telemetry does not advance the revision. Every state transition, including handoff, does. */
internal class StudioJournal(private val file:File) {
    @Volatile private var state=if(file.exists())JSONObject(file.readText()) else
        JSONObject().put("rev","").put("phase","Empty").put("history",JSONArray())
    private val offers=arrayOf(JSONObject(),JSONObject())
    private val seen=LongArray(2)
    private var samples:Array<StudioDeviceSamples>?=null
    private fun commit(next:JSONObject) {
        next.put("rev",UUID.randomUUID().toString())
        atomicWrite(file,next.toString())
        state=next
    }
    private fun score(i:Int,now:Long):Double {
        val d=offers[i]
        if(now-seen[i]>10_000_000_000L || d.optString("rev")!=state.getString("rev") ||
            !d.optBoolean("eligible") || d.optInt("heat")>=3 || d.optInt("battery")<10)return Double.MAX_VALUE
        val measured=d.optLong("millis")
        val estimate=if(measured>0) measured.toDouble() else
            600000.0/(1+d.optInt("arch")/100.0+d.optInt("cpu")/32.0+d.optInt("gpu")/16.0+d.optLong("ram")/16384.0)
        val transfer=1000.0*d.optLong("missing")/d.optLong("rate").coerceAtLeast(262144)
        return estimate*(1+0.25*d.optInt("heat")+(if(d.optInt("battery")<25)0.5 else 0.0))+transfer
    }
    @Synchronized fun exchange(actor:Int,msg:JSONObject,now:Long=System.nanoTime()):JSONObject {
        require(actor in 0..1)
        val op=msg.getString("op")
        val rev=state.getString("rev")
        // Polling is read-only. Large workflows and history need a private
        // mutable copy only when a command actually updates the journal.
        val next by lazy(LazyThreadSafetyMode.NONE){JSONObject(state.toString())}
        if(op=="poll") {
            val report=msg.getJSONObject("report")
            require(report.toString().length<=256000)
            if(state.active() && report.optString("sampleJob")==state.getString("job"))
                samples?.get(actor)?.observe(report)
            offers[actor]=report
            seen[actor]=now
        } else if(op=="finish") {
            check(state.getInt("executor")==actor && state.getString("job")==msg.getString("job"))
            if(state.active()) {
                val status=if(state.getString("phase")=="Cancelling")"Cancelled" else msg.getString("status")
                require(status in listOf("Completed","Cancelled","Failed","Interrupted"))
                next.put("phase",status)
                val mode=StudioCompute.read(state)
                val evidence=samples?.let{JSONArray().put(it[0].result()).put(it[1].result())}
                val workerGraphs=msg.optLong("workerGraphs").takeIf{mode.diffusion && it in 1..10000000L}
                val workerCompute=msg.optLong("workerComputeUs").takeIf{workerGraphs!=null && it in 1..86400000000L}
                val workerCooling=msg.optLong("workerCoolingUs",-1).takeIf{workerCompute!=null && it in 0..86400000000L}
                next.getJSONArray("history").put(JSONObject().put("job",state.getString("job"))
                    .put("status",status).put("executor",actor).put("time",System.currentTimeMillis())
                    .put("failure",if(status=="Failed")msg.optString("failure").take(240) else null)
                    .put("compute",mode.name)
                    .put("renderMs",msg.optLong("renderMs").coerceIn(0L,86400000L))
                    .put("generationMs",msg.optLong("generationMs").coerceIn(0L,86400000L))
                    .put("encodeMs",msg.optLong("encodeMs").coerceIn(0L,86400000L))
                    .put("coolingMs",msg.optLong("coolingMs").coerceIn(0L,86400000L))
                    .put("scope",msg.optString("scope").take(64))
                    .put("interrupted",state.optBoolean("wasPaused") || msg.optBoolean("interrupted",true) || (workerCooling ?: 0L)>=200000L)
                    .put("splitConfirmed",mode.diffusion && msg.optBoolean("splitConfirmed"))
                    .put("helperRefs",mode.media && msg.optBoolean("helperRefs"))
                    .put("helperEncode",mode.media && msg.optBoolean("helperEncode"))
                    .put("helperVae",mode==StudioCompute.AUTO && msg.optBoolean("helperVae"))
                    .put("avoidedSplit",mode==StudioCompute.AUTO && msg.optBoolean("avoidedSplit"))
                    .put("resources",evidence)
                    .put("executorPeakKiB",msg.optLong("executorPeakKiB").takeIf{it in 1..1073741824L})
                    .put("workerPeakKiB",msg.optLong("workerPeakKiB").takeIf{mode.diffusion && it in 1..1073741824L})
                    .put("workerGraphs",workerGraphs).put("workerComputeUs",workerCompute).put("workerCoolingUs",workerCooling)
                    .put("rpcSummary",msg.optString("rpcSummary").take(640))
                    .put("media",if(status=="Completed")msg.optJSONArray("media") else null))
                commit(next)
            }
        } else {
            check(msg.getString("rev")==rev){"Stale revision"}
            when(op) {
                "edit" -> {
                    check(!state.active())
                    val flow=msg.getJSONObject("workflow")
                    require(flow.getJSONArray("nodes").length() in 1..256)
                    next.put("workflow",flow).put("phase","Ready")
                }
                "start" -> {
                    check(!state.active() && state.has("workflow"))
                    check(seen.all{it!=0L && now-it<10_000_000_000L}){"Peer offline"}
                    val costs=DoubleArray(2){score(it,now)}
                    val executor=if(costs[0]<=costs[1])0 else 1
                    check(costs[executor]<Double.MAX_VALUE){"No compatible device available"}
                    val mode=StudioCompute.read(msg)
                    next.put("compute",mode.name).put("wasPaused",false)
                    next.put("job",UUID.randomUUID().toString()).put("owner",actor)
                        .put("executor",executor).put("phase","Running")
                }
                "take" -> { check(state.active()); next.put("owner",actor) }
                "pause","resume","cancel" -> {
                    check(state.active() && state.getInt("owner")==actor)
                    val phase=state.getString("phase")
                    check(phase!="Cancelling")
                    if(op=="pause")next.put("wasPaused",true)
                    next.put("phase",when(op) {
                        "pause" -> { check(phase=="Running"); "Paused" }
                        "resume" -> { check(phase=="Paused"); "Running" }
                        else -> "Cancelling"
                    })
                }
                else -> error("Unknown operation")
            }
            commit(next)
            if(op=="start")samples=Array(2){StudioDeviceSamples(offers[it])}
        }
        val result=if(msg.optString("known")==state.getString("rev")) {
            JSONObject().also { out ->
                for(k in state.keys())if(k!="workflow" && k!="history")out.put(k,state.get(k))
            }
        } else JSONObject(state.toString())
        return result.put("devices",JSONArray().put(offers[0]).put(offers[1]))
            .put("online",seen[1-actor]!=0L && now-seen[1-actor]<10_000_000_000L)
    }
}
