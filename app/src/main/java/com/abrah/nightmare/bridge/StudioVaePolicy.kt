package com.abrah.nightmare.bridge

/** Conservative exact-geometry measurements: no extrapolation to larger clips.
 * Cold trials use real requested segments; no duplicate diffusion or VAE benchmark.
 * A completed decode includes process startup; a remote measurement also includes
 * transport, verification and the native handoff. */
internal object StudioVaePolicy {
    data class Sample(val millis:Long,val minimumRamMiB:Long=0,val peakThermal:Int=0,
                      val failures:Int=0,val count:Int=1,val rate:Long=0) {
        init {
            require(millis in 1..3_600_000 && minimumRamMiB>=0 && peakThermal in 0..6 &&
                failures in 0..1000 && count in 1..1000 && rate>=0)
        }
        fun blend(next:Sample)=Sample((millis*3+next.millis)/4,
            next.minimumRamMiB,next.peakThermal,0,(count+1).coerceAtMost(1000),next.rate)
    }

    const val STANDARD_RAM_MIB=4608L
    const val TRIAL_RAM_MIB=2500L
    const val TRIAL_RESERVE_MIB=768L

    data class MemoryPlan(val tile:Int,val graphMiB:Long,val experimental:Boolean)
    fun trialShape(shape:H3VideoLatent.Shape):Boolean =
        shape.width.toLong()*shape.height<=640L*384 && shape.frames<=56

    fun memoryPlan(availableMiB:Long,thermal:Int,lowMemory:Boolean,trial:Boolean,
                   shape:H3VideoLatent.Shape):MemoryPlan? {
        if(lowMemory || thermal>=3)return null
        if(trial) {
            if(availableMiB<TRIAL_RAM_MIB || !trialShape(shape))return null
            // Graph allowance is not an overall memory guarantee. The isolated
            // worker still monitors Android free memory and cancels on pressure.
            return MemoryPlan(if(availableMiB<3200)8 else 12,
                (availableMiB-TRIAL_RESERVE_MIB-1024).coerceIn(512,1536),true)
        }
        if(availableMiB<STANDARD_RAM_MIB)return null
        return MemoryPlan(16,3072,false)
    }

    enum class Backend { CPU, VULKAN }
    fun backend(cpu:Sample?,gpu:Sample?,gpuReady:Boolean,availableMiB:Long,thermal:Int):Backend {
        if(!gpuReady || thermal>=2 || availableMiB<4608)return Backend.CPU
        if(gpu?.failures?.let{it>=2}==true)return Backend.CPU
        if(gpu==null)return Backend.VULKAN
        if(cpu==null)return Backend.CPU
        // One failed GPU trial must not be mistaken for a measured 1-hour decode.
        if(gpu.failures>0)return Backend.CPU
        // Avoid repeatedly exploring an already measured slow or hot GPU.
        return if(gpu.peakThermal<3 && gpu.minimumRamMiB>=512 &&
            gpu.millis*100<=cpu.millis*90)Backend.VULKAN else Backend.CPU
    }

    fun transferMillis(bytes:Long,rate:Long):Long? {
        if(bytes<=0 || rate<=0)return null
        return ((bytes.coerceAtMost(640L*1024*1024)*1000)/rate).coerceAtLeast(1)
    }

    fun remote(local:Sample?,remote:Sample?,bytes:Long,rate:Long,thermal:Int,ramMiB:Long):Boolean {
        if(thermal>=3 || ramMiB<4608 || bytes<=0)return false
        // Measure local first. On the next eligible segment learn remote cost.
        if(local==null)return false
        if(remote?.failures?.let{it>=2}==true)return false
        val transfer=transferMillis(bytes,rate)
        if(transfer!=null && transfer>=local.millis*9/10)return false
        if(remote==null)return true
        // A failed trial uses a placeholder duration, not a benchmark.
        // Permit one new attempt after the link/resources recover.
        if(remote.failures==1)return true
        // Historical wall time already includes transfer. Adjust only for a
        // measured slowdown; never subtract speculative speed improvements.
        val previous=transferMillis(bytes,remote.rate)
        val penalty=if(previous!=null && transfer!=null)(transfer-previous).coerceAtLeast(0) else 0
        return remote.peakThermal<3 && (remote.millis+penalty)*100<=local.millis*90
    }
}
