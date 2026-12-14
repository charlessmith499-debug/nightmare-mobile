package com.abrah.nightmare.bridge

import java.io.File
import java.util.Locale

/** Measured inside the helper's synchronous GGML graph calls. A missing stop
 * response is an unknown measurement, even if the link moved many bytes. */
internal data class StudioWorkerTimes(val graphs:Long,val computeUs:Long,val coolingUs:Long,val peakKiB:Long=0) {
    companion object {
        fun parse(value:String):StudioWorkerTimes? {
            if(value.length !in 5..80)return null
            val fields=value.split(' ').map{it.toLongOrNull() ?: return null}
            if(fields.size !in 3..4 || fields[0] !in 1..10000000 || fields[1] !in 1..86400000000L ||
                fields[2] !in 0..86400000000L)return null
            val peak=fields.getOrElse(3){0L}
            if(peak !in 0..1073741824L)return null
            return StudioWorkerTimes(fields[0],fields[1],fields[2],peak)
        }
    }
}

/** One job-private append file and a bounded set of atomic per-scope cache entries.
 * The profile contains a digest and numbers only. Never pass peer paths or
 * JSON to the engine. A cache miss keeps the bounded memory-only split. */
internal class StudioRpcProfile(cache:File,scope:String) {
    val key=BridgePairing.format(BridgeWire.digest(scope.toByteArray()))
    private val historyDir=File(cache,"studio-split-v2")
    private val history=File(historyDir,key)
    private val legacy=File(cache,"studio-split-v1")
    private companion object {
        val historyLock=Any()
        const val MAX_PROFILES=16
        const val MAX_AGE_MS=7L*86400000
        val digestName=Regex("[0-9a-f]{64}")
    }

    private fun readProfile(file:File,now:Long):String? {
        if(!file.isFile || file.length() !in 1..256 ||
            file.lastModified() !in (now-MAX_AGE_MS)..now)return null
        val fields=file.readText().split(' ')
        if(fields.size!=6 || fields.first()!=key ||
            fields.drop(1).any{it.toLongOrNull()==null})return null
        return fields.drop(1).joinToString(" ")
    }

    private fun saveProfile(value:String) = synchronized(historyLock) {
        check(historyDir.isDirectory || historyDir.mkdirs())
        atomicWrite(history,value)
        val now=System.currentTimeMillis()
        val profiles=historyDir.listFiles()?.filter{it.isFile && digestName.matches(it.name)}.orEmpty()
        for(file in profiles)if(file.lastModified() !in (now-MAX_AGE_MS)..now)file.delete()
        // Always retain the just-written profile even with equal timestamps.
        profiles.filter{it!=history && it.exists()}
            .sortedWith(compareByDescending<File>{it.lastModified()}.thenBy{it.name})
            .drop(MAX_PROFILES-1).forEach{it.delete()}
    }
    private val samples=File(cache,"studio-cuts-"+java.util.UUID.randomUUID())
    @Volatile var interrupted=false
    var splitConfirmed=false
        private set
    private var launches=0

    fun environment():Map<String,String> {
        launches++
        val env=mutableMapOf("NM_STUDIO_H3_TIMINGS" to samples.absolutePath)
        runCatching {
            val now=System.currentTimeMillis()
            synchronized(historyLock) {
                // Preserve a compatible pre-upgrade calibration only if fresh.
                (readProfile(history,now) ?: readProfile(legacy,now))?.let {
                    env["NM_STUDIO_H3_PROFILE"]=it
                }
            }
        }
        return env
    }

    fun finish(completed:Boolean,worker:StudioWorkerTimes?):String {
        val native=worker?.let {
            String.format(Locale.ROOT,"GGML %d graphs %.2fs, cooling %.2fs",it.graphs,it.computeUs/1e6,it.coolingUs/1e6)
        } ?: "Helper compute unconfirmed"
        return try {
            if(samples.length() !in 1..132000)return native
            val lines=samples.readLines()
            if(lines.size !in 1..512)return native
            val sums=LongArray(12)
            // layout, suffix bytes, then local and remote (cuts, wall,
            // weight preparation, execute+sync, input+capture), in us.
            for((index,line) in lines.withIndex()) {
                if(line.length>300)return native
                val row=line.split(' ').map{it.toLongOrNull() ?: return native}
                if(row.size!=12 || row[0]<0 || row[1]<=0)return native
                if(index==0) { sums[0]=row[0]; sums[1]=row[1] }
                if(row[0]!=sums[0] || row[1]!=sums[1])return native
                for(i in 2..11) {
                    if(row[i] !in 0..86400000000L)return native
                    sums[i]+=row[i]
                }
                for(i in listOf(2,7))if(row[i]==0L || row[i+1]==0L || row[i+3]>row[i+1])return native
            }
            // A worker graph by itself could be scheduler fallback. Require
            // measured activity on both sides of the split in this launch.
            splitConfirmed=launches==1 && worker!=null && sums[5]>0 && sums[10]>0
            if(worker!=null && worker.coolingUs>=200000)interrupted=true
            if(completed && !interrupted && splitConfirmed && lines.size>=2) {
                val profile=listOf(key,sums[0],sums[1],sums[3],sums[8],lines.size).joinToString(" ")
                runCatching { saveProfile(profile) }
            }
            String.format(Locale.ROOT,
                "%s. Local/remote cuts %d/%d, wall %.2f/%.2fs, weights %.2f/%.2fs, exec+sync %.2f/%.2fs, I/O %.2f/%.2fs",
                native,sums[2],sums[7],sums[3]/1e6,sums[8]/1e6,sums[4]/1e6,sums[9]/1e6,
                sums[5]/1e6,sums[10]/1e6,sums[6]/1e6,sums[11]/1e6)
        } catch(_:Exception) { native } finally { samples.delete() }
    }
}

/** High-water RSS of the native executor through each generated segment.
 * Android UI, GPU and other processes have separate memory accounting. */
internal class StudioNativePeak(cache:File) {
    private val file=File(cache,"h3-peak-"+java.util.UUID.randomUUID())
    @Synchronized fun path():String?=runCatching {
        if(file.isFile || file.createNewFile())file.absolutePath else null
    }.getOrNull()
    @Synchronized fun finish():Long?=try {
        if(file.length() in 1..8224)file.readLines().mapNotNull{it.toLongOrNull()}
            .filter{it in 1..1073741824L}.maxOrNull() else null
    } catch(_:Exception) { null } finally { file.delete() }
}
