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
        val latent=java.io.File.createTempFile("wan-latent-",".bin")
        try {
            val dims=listOf(2L,3L,1L,2L)
            val raw=java.nio.ByteBuffer.allocate(40+48).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            raw.putLong(4);dims.forEach{raw.putLong(it)};repeat(12){raw.putFloat(it.toFloat())}
            latent.writeBytes(raw.array())
            val verified=WanLatentArtifact.verify(latent,dims)
            check(verified.elements==12L && verified.sha256==BridgePairing.format(BridgeWire.digest(raw.array())))
            check(runCatching{WanLatentArtifact.verify(latent,listOf(3,2,1,2).map{it.toLong()})}.isFailure)
            check(runCatching{WanLatentArtifact.verify(latent,listOf(Long.MAX_VALUE,3,1,2).map{it.toLong()})}.isFailure)
            check(runCatching{WanLatentArtifact.verify(latent,dims,64)}.isFailure)
            check(runCatching{WanLatentArtifact.verify(latent,dims,cancelled={true})}.exceptionOrNull() is java.io.InterruptedIOException)
            raw.putFloat(40,Float.NaN);latent.writeBytes(raw.array())
            check(runCatching{WanLatentArtifact.verify(latent,dims)}.isFailure)
            raw.putFloat(40,0f);latent.writeBytes(raw.array().copyOf(87))
            check(runCatching{WanLatentArtifact.verify(latent,dims)}.isFailure)
        } finally {latent.delete()}
        val contract=WanDecodeStage.Contract("ab".repeat(32),16)
        val dir=java.nio.file.Files.createTempDirectory("duo-wan-stage").toFile()
        try {
            val source=java.io.File(dir,"latent.bin")
            val request0=WanDecodeStage.Request(contract.fingerprint,"00".repeat(32),256,256,5,24)
            val shape=WanDecodeStage.shape(request0,contract)
            check(shape==listOf(16L,16L,2L,48L,1L))
            val data=java.nio.ByteBuffer.allocate(WanDecodeStage.size(request0,contract).toInt())
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            data.putLong(5);shape.forEach{data.putLong(it)}
            source.writeBytes(data.array())
            val request=request0.copy(latentHash=BridgePairing.format(BridgeWire.digest(data.array())))
            val metadata=WanDecodeStage.encode(request)
            check(WanDecodeStage.decode(metadata)==request)
            check(runCatching{WanDecodeStage.decode(metadata+byteArrayOf(0))}.isFailure)
            var runs=0
            val runtime=object:WanDecodeStage.Runtime {
                override fun contract()=contract
                override fun checkReady(request:WanDecodeStage.Request){}
                override fun decode(request:WanDecodeStage.Request,latent:java.io.File,progress:(String)->Unit):java.io.File {
                    runs++;return java.io.File(dir,"synthetic-output").apply{writeBytes(byteArrayOf(1))}
                }
            }
            val denied=WanDecodeStage.Adapter(runtime,dir){false}
            check(runCatching{denied.prepare(metadata)}.isFailure)
            val adapter=WanDecodeStage.Adapter(runtime,dir){true}
            check(adapter.prepare(metadata).maxBytes==source.length())
            check(runCatching{adapter.prepare(WanDecodeStage.encode(request.copy(fingerprint="cd".repeat(32))))}.isFailure)
            val wrong=WanDecodeStage.encode(request.copy(latentHash="ff".repeat(32)))
            check(runCatching{adapter.executeUploaded(wrong,source){}}.isFailure && runs==0)
            check(adapter.executeUploaded(metadata,source){}.isFile && runs==1)
        } finally {dir.deleteRecursively()}
        println("Concurrent execution, generation protocol and Wan stage contract tests passed")
    }
}
