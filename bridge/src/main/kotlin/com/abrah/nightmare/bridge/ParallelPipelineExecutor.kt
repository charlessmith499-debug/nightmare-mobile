package com.abrah.nightmare.bridge

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

/** Actual concurrent executor, separate from advisory planning. One in-flight
 * stage per device; dependency outputs are immutable copies. No implicit retry. */
internal object ParallelPipelineExecutor {
    data class Artifact(val bytes:ByteArray,val sha256:ByteArray=BridgeWire.digest(bytes)) {
        fun verified():ByteArray {
            require(bytes.size<=BridgeWire.MAX_PAYLOAD &&
                java.security.MessageDigest.isEqual(sha256,BridgeWire.digest(bytes)))
            return bytes.copyOf()
        }
    }
    data class Completion(val stage:String,val device:String,val elapsedNanos:Long,val artifact:Artifact)
    fun execute(stages:List<PipelinePlanner.Stage>,assignments:List<PipelinePlanner.Assignment>,
        cancelled:()->Boolean={false},
        run:(PipelinePlanner.Stage,String,Map<String,ByteArray>)->Artifact):List<Completion> {
        val byId=stages.associateBy{it.id}
        val plan=assignments.associateBy{it.stageId}
        require(byId.size==stages.size && plan.size==assignments.size && byId.keys==plan.keys)
        require(stages.all{s->s.dependencies.all{it in byId} && s.id !in s.dependencies})
        require(assignments.all{it.deviceId.isNotBlank()})
        if(stages.isEmpty())return emptyList()
        val pool=Executors.newFixedThreadPool(assignments.map{it.deviceId}.distinct().size.coerceAtMost(8))
        val service=ExecutorCompletionService<Completion>(pool)
        val pending=LinkedHashSet(stages.map{it.id})
        val finished=linkedMapOf<String,Completion>()
        val running=mutableMapOf<Future<Completion>,String>()
        try {
            while(pending.isNotEmpty() || running.isNotEmpty()) {
                if(cancelled() || Thread.currentThread().isInterrupted)throw CancellationException("Pipeline cancelled")
                for(id in pending.toList()) {
                    val s=byId.getValue(id);val device=plan.getValue(id).deviceId
                    if(device in running.values || !finished.keys.containsAll(s.dependencies))continue
                    val inputs=s.dependencies.associateWith{finished.getValue(it).artifact.verified()}
                    val future=service.submit(Callable {
                        val start=System.nanoTime()
                        val output=run(s,device,inputs)
                        val copy=output.verified()
                        Completion(id,device,System.nanoTime()-start,Artifact(copy))
                    })
                    running[future]=device;pending.remove(id)
                }
                check(running.isNotEmpty()){"Pipeline dependency cycle or no runnable stage"}
                val f=service.poll(100,TimeUnit.MILLISECONDS) ?: continue
                running.remove(f)
                val completion=f.get()
                finished[completion.stage]=completion
            }
            return stages.map{finished.getValue(it.id)}
        } finally {
            running.keys.forEach{it.cancel(true)}
            pool.shutdownNow()
        }
    }
}
