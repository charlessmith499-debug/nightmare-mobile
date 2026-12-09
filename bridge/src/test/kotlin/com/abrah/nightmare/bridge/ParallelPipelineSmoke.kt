package com.abrah.nightmare.bridge

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal object ParallelPipelineSmoke {
    @JvmStatic fun main(args:Array<String>) {
        val p=PipelinePlanner
        val adapter=PipelinePlanner.Adapter("test","v1",PipelinePlanner.Backend.CPU)
        fun stage(id:String,deps:Set<String> = emptySet()) =
            PipelinePlanner.Stage(id,PipelinePlanner.Kind.CUSTOM,deps,adapter,1,1,mapOf("phone" to 1.0,"tablet" to 1.0))
        val stages=listOf(stage("a"),stage("b"),stage("c",setOf("a","b")))
        val plan=listOf(PipelinePlanner.Assignment("a","phone",0.0,1.0),
            PipelinePlanner.Assignment("b","tablet",0.0,1.0),PipelinePlanner.Assignment("c","phone",1.0,2.0))
        val together=CountDownLatch(2)
        val active=AtomicInteger()
        val complete=ParallelPipelineExecutor.execute(stages,plan){ s,_,inputs->
            if(s.id=="a" || s.id=="b") {
                active.incrementAndGet()
                together.countDown()
                check(together.await(5,TimeUnit.SECONDS))
                active.decrementAndGet()
                ParallelPipelineExecutor.Artifact(byteArrayOf(if(s.id=="a")1 else 2))
            } else {
                check(active.get()==0 && inputs.getValue("a")[0].toInt()==1 && inputs.getValue("b")[0].toInt()==2)
                ParallelPipelineExecutor.Artifact(byteArrayOf(3))
            }
        }
        check(complete.map{it.artifact.bytes[0].toInt()}==listOf(1,2,3))
        check(runCatching{ParallelPipelineExecutor.execute(stages,plan,{true}){_,_,_->error("cancelled work must not start")}}.isFailure)
        check(runCatching{ParallelPipelineExecutor.Artifact(byteArrayOf(1),ByteArray(32)).verified()}.isFailure)
        val serial=AtomicInteger()
        ParallelPipelineExecutor.execute(stages,plan.map{it.copy(deviceId="phone")}){_,_,_->
            check(serial.incrementAndGet()==1)
            try { Thread.sleep(10); ParallelPipelineExecutor.Artifact(byteArrayOf(1)) }
            finally { serial.decrementAndGet() }
        }
        val r=BridgeGenerateJob.Request(BridgeGenerateJob.Kind.IMAGE,"model-v1","ab".repeat(32),"a mountain","",42,512,512,4,0)
        check(BridgeGenerateJob.decode(BridgeGenerateJob.encode(r))==r)
        check(BridgeGenerateJob.decode(BridgeGenerateJob.encode(r.copy(kind=BridgeGenerateJob.Kind.VIDEO,seconds=2))).seconds==2)
        check(runCatching{BridgeGenerateJob.encode(r.copy(seed=0))}.isFailure)
        check(runCatching{BridgeGenerateJob.encode(r.copy(modelId="../model"))}.isFailure)
        check(runCatching{BridgeGenerateJob.decode(BridgeGenerateJob.encode(r)+byteArrayOf(0))}.isFailure)
        check(!BridgeGenerateJob.validResult(BridgeGenerateJob.Kind.VIDEO,ByteArray(32)))
        println("Concurrent device execution and typed generation protocol tests passed")
    }
}
