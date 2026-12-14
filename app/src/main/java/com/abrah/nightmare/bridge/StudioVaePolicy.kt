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

    data class Decision(val remote:Boolean,val reason:String)

    fun remoteDecision(local:Sample?,remote:Sample?,bytes:Long,rate:Long,thermal:Int,ramMiB:Long,
                       testRemote:Boolean=false):Decision {
        if(thermal>=3)return Decision(false,"Peer thermal status $thermal requires cooling")
        if(ramMiB<4608)return Decision(false,"Peer RAM $ramMiB MiB below 4608 MiB")
        if(bytes<=0)return Decision(false,"Invalid transfer size")
        if(testRemote)return Decision(true,"Explicit remote test; safety limits still enforced")
        if(local==null)return Decision(false,"Measuring local VAE first for this exact clip geometry")
        if(remote?.failures?.let{it>=2}==true)return Decision(false,"Two or more remote failures for this geometry")
        val transfer=transferMillis(bytes,rate)
        if(transfer!=null && transfer>=local.millis*9/10)
            return Decision(false,"Estimated transfer ${transfer}ms exceeds 90% of local decode ${local.millis}ms")
        if(remote==null)return Decision(true,"First remote measurement after local baseline")
        if(remote.failures==1)return Decision(true,"Retry remote measurement after one failure")
        val previous=transferMillis(bytes,remote.rate)
        val penalty=if(previous!=null && transfer!=null)(transfer-previous).coerceAtLeast(0) else 0
        if(remote.peakThermal>=3)return Decision(false,"Previous remote decode reached thermal limit")
        val faster=(remote.millis+penalty)*100<=local.millis*90
        return Decision(faster,"Local ${local.millis}ms; remote ${remote.millis}ms; link penalty ${penalty}ms")
    }

    fun remote(local:Sample?,remote:Sample?,bytes:Long,rate:Long,thermal:Int,ramMiB:Long):Boolean =
        remoteDecision(local,remote,bytes,rate,thermal,ramMiB).remote
}
