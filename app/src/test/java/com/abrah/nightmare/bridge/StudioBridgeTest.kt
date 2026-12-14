package com.abrah.nightmare.bridge

import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import kotlin.io.path.createTempDirectory

class StudioBridgeTest {
    @Test fun canvasSyncRequiresBothMatchingCleanRevisions() {
        val a=JSONObject().put("rev","revision").put("canvasReady",true)
        val b=JSONObject().put("rev","revision").put("canvasReady",true)
        val state=JSONObject().put("rev","revision").put("online",true)
            .put("devices",org.json.JSONArray().put(a).put(b))
        assertTrue(bothCanvasesReady(state))
        b.put("canvasReady",false)
        assertFalse(bothCanvasesReady(state))
        b.put("canvasReady",true).put("rev","old")
        assertFalse(bothCanvasesReady(state))
        b.put("rev","revision")
        state.put("online",false)
        assertFalse(bothCanvasesReady(state))
        state.put("online",true).put("rev","")
        assertFalse(bothCanvasesReady(state))
    }

    @Test fun rpcBudgetSafetyInvariantsAcrossBoundarySamples() {
        val m=StudioRpcBudget.MIB
        val q=256*m
        val values=(0L..4096L step 64).map{it*m}.plus(
            listOf(Long.MIN_VALUE,-1,Long.MAX_VALUE,1792*m-1,1792*m+1,
                1536*m-1,1536*m+1,2048*m+1))
        val caps=(-1L..9L).flatMap{listOf(it*q-1,it*q,it*q+1)} +
            listOf(Long.MIN_VALUE,Long.MAX_VALUE)
        for(p in values) for(r in values) for(c in caps) {
            val actual=StudioRpcBudget.agreedBytes(p,r,c)
            val valid=p>=1792*m && r>=1536*m && c in q..2048*m && c%q==0L
            if(!valid) check(actual==null) else {
                check(actual!=null)
                check(actual in q..2048*m && actual%q==0L && actual<=c)
                check(actual<=p-512*m && actual<=r-512*m)
                check(actual==(minOf(p-512*m,r-512*m,c,2048*m)/q)*q)
            }
        }
    }

    @Test fun rpcBudgetNeverExceedsWorkerEnforcedCap() {
        val m=StudioRpcBudget.MIB
        fun agree(probe:Long,ready:Long,cap:Long)=StudioRpcBudget.agreedBytes(probe*m,ready*m,cap*m)
        // Memory fell between the phone's probe and actual tablet launch.
        assertEquals(1024L*m,agree(2500,2400,1024))
        assertEquals(1280L*m,agree(1850,2200,1536))
        assertEquals(2048L*m,agree(4096,4096,2048))
        assertNull(agree(2500,2500,0))
        assertNull(agree(2500,2500,2304))
        assertNull(agree(2500,2500,1200))
        assertNull(agree(1700,2500,1024))
        assertNull(agree(2500,1400,1024))
    }

    @Test fun matchedTrialComparisonRequiresRealComputeAndMatchingConditions() {
        val now=1000000000L
        fun trial(mode:String,render:Long=10000,temp:Double=34.0)=JSONObject()
            .put("compute",mode).put("scope","same").put("executor",0).put("status","Completed")
            .put("interrupted",false).put("time",now).put("renderMs",render)
            .put("generationMs",render-1000).put("executorPeakKiB",2000000).put("coolingMs",0)
            .put("splitConfirmed",mode=="SPLIT").put("workerGraphs",8).put("workerComputeUs",2000000)
            .put("workerPeakKiB",1000000).put("workerCoolingUs",0)
            .put("resources",org.json.JSONArray().apply {
                repeat(2){put(JSONObject().put("startC",temp).put("samples",3).put("peakHeat",1).put("minRam",1000))}
            })
        val a=trial("EXECUTOR")
        fun compare(c:JSONObject)=StudioTrialComparison.report(org.json.JSONArray().put(a).put(c),now)
        val c=trial("SPLIT",8000)
        assertTrue(compare(c)!!.contains("render -20.0%"))
        assertTrue(compare(c)!!.contains("8 GGML graphs"))
        assertNull(compare(trial("SPLIT").put("workerGraphs",0)))
        assertNull(compare(trial("SPLIT").put("scope","different")))
        assertNull(compare(trial("SPLIT").put("executor",1)))
        assertNull(compare(trial("SPLIT",temp=37.0)))
        assertNull(compare(trial("SPLIT").put("workerCoolingUs",200000)))
        assertNull(compare(trial("SPLIT").put("interrupted",true)))
        assertNull(compare(trial("SPLIT").put("splitConfirmed",false)))
        for (flag in listOf("helperRefs", "helperEncode", "helperVae")) {
            assertNull(compare(trial("SPLIT").put(flag,true)))
            val mixedA=trial("EXECUTOR").put(flag,true)
            assertNull(StudioTrialComparison.report(org.json.JSONArray().put(mixedA).put(c),now))
        }
        assertNull(compare(trial("MEDIA")))
        assertNull(compare(trial("SPLIT").put("time",now-8L*86400000)))
    }

    @Test(timeout=90000) fun actualMutualTlsOverTcpAndRelayedTransport() {
        val dir=createTempDirectory().toFile()
        val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            fun identity(name:String):Pair<java.security.PrivateKey,java.security.cert.X509Certificate> {
                val file=File(dir,"$name.p12")
                val keytool=File(System.getProperty("java.home"),"bin/keytool").absolutePath
                val p=ProcessBuilder(keytool,"-genkeypair","-alias",name,"-keyalg","EC","-groupname","secp256r1",
                    "-dname","CN=$name","-validity","30","-storetype","PKCS12","-keystore",file.absolutePath,
                    "-storepass","testpass","-keypass","testpass","-noprompt").redirectErrorStream(true).start()
                val log=p.inputStream.bufferedReader().readText()
                assertEquals(log,0,p.waitFor())
                val ks=java.security.KeyStore.getInstance("PKCS12")
                file.inputStream().use{ks.load(it,"testpass".toCharArray())}
                return (ks.getKey(name,"testpass".toCharArray()) as java.security.PrivateKey) to
                    (ks.getCertificate(name) as java.security.cert.X509Certificate)
            }
            val a=identity("left")
            val b=identity("right")
            val ap=BridgeWire.digest(a.second.encoded)
            val bp=BridgeWire.digest(b.second.encoded)
            for(relay in listOf(false,true))for(tls12 in listOf(false,true)) {
                java.net.ServerSocket(0,1,java.net.InetAddress.getLoopbackAddress()).use { listener ->
                    val left=java.net.Socket(listener.inetAddress,listener.localPort)
                    val incoming=listener.accept()
                    val right=if(relay)BridgeWire.adapt(incoming.getInputStream(),incoming.getOutputStream(),incoming) else incoming
                    left.use { l -> right.use { r ->
                        val client=pool.submit<javax.net.ssl.SSLSocket>{
                            assertEquals(BridgePairing.format(bp),BridgeWire.hello(l,BridgePairing.format(ap)))
                            BridgeWire.secure(l,true,bridgeTls("left",a.first,arrayOf(a.second),bp),bp,tls12)
                        }
                        val server=pool.submit<javax.net.ssl.SSLSocket>{
                            assertEquals(BridgePairing.format(ap),BridgeWire.hello(r,BridgePairing.format(bp)))
                            BridgeWire.secure(r,false,bridgeTls("right",b.first,arrayOf(b.second),ap),ap,tls12)
                        }
                        client.get(20,java.util.concurrent.TimeUnit.SECONDS).use { c ->
                            server.get(20,java.util.concurrent.TimeUnit.SECONDS).use { s ->
                                Duplex(c){it.reversedArray()}.use { dc ->
                                    Duplex(s){it}.use { ds ->
                                        assertArrayEquals("phone".toByteArray(),dc.call("phone".toByteArray()))
                                        assertArrayEquals("telbat".toByteArray(),ds.call("tablet".toByteArray()))
                                    }
                                }
                            }
                        }
                    }}
                }
            }
            java.net.ServerSocket(0,1,java.net.InetAddress.getLoopbackAddress()).use { listener ->
                val left=java.net.Socket(listener.inetAddress,listener.localPort)
                val right=listener.accept()
                left.use { l -> right.use { r ->
                    val ca=pool.submit<LocalFrameAuth>{
                        BridgeWire.agreeMode(l,true)
                        LocalBridgeAuth.authenticate(l,true,a.first,a.second,bp)
                    }
                    val sa=pool.submit<LocalFrameAuth>{
                        BridgeWire.agreeMode(r,true)
                        LocalBridgeAuth.authenticate(r,false,b.first,b.second,ap)
                    }
                    Duplex(l,ca.get(20,java.util.concurrent.TimeUnit.SECONDS)){it.reversedArray()}.use { dc ->
                        Duplex(r,sa.get(20,java.util.concurrent.TimeUnit.SECONDS)){it}.use { ds ->
                            val data=ByteArray(STAGE_CHUNK){it.toByte()}
                            assertArrayEquals(data,dc.call(data))
                            assertArrayEquals("telbat".toByteArray(),ds.call("tablet".toByteArray()))
                        }
                    }
                }}
            }
            val key=ByteArray(32){it.toByte()}
            val sender=LocalFrameAuth(key,key)
            val receiver=LocalFrameAuth(key,key)
            val payload="frame".toByteArray()
            val tag=sender.tag(0,payload)
            receiver.verify(0,payload,tag)
            assertThrows(java.io.IOException::class.java){receiver.verify(0,payload,tag)}
            val fresh=LocalFrameAuth(key,key)
            assertThrows(java.io.IOException::class.java){fresh.verify(0,"altered".toByteArray(),tag)}
            // A certificate not matching the approved pin must never authenticate.
            val trust=BridgePairing.trust(bp)
            assertThrows(java.security.cert.CertificateException::class.java){
                trust.checkServerTrusted(arrayOf(a.second),"EC")
            }
        } finally {pool.shutdownNow();dir.deleteRecursively()}
    }

    @Test(timeout=30000) fun duplexReusesOneResponderAndServesConcurrentCallers() {
        val pool=java.util.concurrent.Executors.newFixedThreadPool(4)
        val threads=java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()
        try {
            java.net.ServerSocket(0,1,java.net.InetAddress.getLoopbackAddress()).use { listener ->
                java.net.Socket(listener.inetAddress,listener.localPort).use { local ->
                    listener.accept().use { remote ->
                        Duplex(local){it.reversedArray()}.use { left ->
                            Duplex(remote){bytes->
                                threads.add(Thread.currentThread())
                                bytes.reversedArray()
                            }.use { right ->
                                val jobs=(0 until 4).map { worker ->
                                    pool.submit {
                                        repeat(32) { part ->
                                            val input=ByteArray(4096){(it+worker+part).toByte()}
                                            val endpoint=if(worker==3)right else left
                                            assertArrayEquals(input.reversedArray(),endpoint.call(input))
                                        }
                                    }
                                }
                                jobs.forEach{it.get(20,java.util.concurrent.TimeUnit.SECONDS)}
                                assertEquals(1,threads.size)
                                assertTrue(left.live && right.live)
                            }
                        }
                    }
                }
            }
        } finally {pool.shutdownNow()}
    }

    @Test(timeout=15000) fun closeInterruptsResponderAndReconnectionHasNoStaleReplies() {
        val pool=java.util.concurrent.Executors.newSingleThreadExecutor()
        val seconds=java.util.concurrent.TimeUnit.SECONDS
        val started=java.util.concurrent.CountDownLatch(1)
        val stopped=java.util.concurrent.CountDownLatch(1)
        try {
            java.net.ServerSocket(0,1,java.net.InetAddress.getLoopbackAddress()).use { server ->
                fun connect()=java.net.Socket(server.inetAddress,server.localPort)
                Duplex(connect()){it}.use { client ->
                    Duplex(server.accept()){ bytes ->
                        started.countDown()
                        try { java.util.concurrent.CountDownLatch(1).await() } finally { stopped.countDown() }
                        bytes
                    }.use { peer ->
                        val pending=pool.submit<Boolean>{runCatching{client.call(byteArrayOf(1))}.isFailure}
                        assertTrue(started.await(3,seconds))
                        peer.close()
                        peer.close()
                        assertTrue(stopped.await(3,seconds))
                        assertTrue(pending.get(3,seconds))
                        assertFalse(client.live)
                    }
                }
                Duplex(connect()){it}.use { client ->
                    Duplex(server.accept()){it}.use {
                        assertArrayEquals(byteArrayOf(2),client.call(byteArrayOf(2)))
                    }
                }
            }
        } finally { pool.shutdownNow() }
    }

    @Test fun nativePeaksArePerProcessAndTemporary() {
        val dir=createTempDirectory().toFile()
        try {
            val peak=StudioNativePeak(dir)
            val file=File(requireNotNull(peak.path()))
            file.writeText("1090\n7202\n2142\n")
            assertEquals(7202L,peak.finish())
            assertFalse(file.exists())
            assertNull(StudioNativePeak(dir).finish())
            assertEquals(8765L,StudioWorkerTimes.parse("3 74000 0 8765")?.peakKiB)
            assertNull(StudioWorkerTimes.parse("3 74000 0 -1"))
        } finally {dir.deleteRecursively()}
    }

    @Test fun explicitModesAreIndependentOfTheControllerAndSurviveHandoff() {
        assertEquals(StudioCompute.AUTO,StudioCompute.read(JSONObject()))
        assertFalse(StudioCompute.EXECUTOR.media || StudioCompute.EXECUTOR.diffusion)
        assertTrue(StudioCompute.MEDIA.media && !StudioCompute.MEDIA.diffusion)
        assertTrue(StudioCompute.SPLIT.diffusion && !StudioCompute.SPLIT.media)
        val dir=createTempDirectory().toFile()
        try {
            val file=File(dir,"job")
            var journal=StudioJournal(file)
            fun command(actor:Int,op:String,rev:String="",msg:JSONObject=JSONObject())=
                journal.exchange(actor,msg.put("op",op).put("rev",rev),1000)
            val rev=command(0,"edit",msg=JSONObject().put("workflow",
                JSONObject("""{"nodes":[{"type":"h3.sample"}]}"""))).getString("rev")
            fun report(i:Int,ram:Int,temp:Double,job:String="") {
                val info=JSONObject().put("rev",rev).put("eligible",i==0).put("battery",90)
                    .put("batteryC",temp).put("ram",ram).put("heat",1).put("sampleJob",job)
                command(i,"poll",msg=JSONObject().put("report",info))
            }
            for(i in 0..1)report(i,5000,32.0)
            assertThrows(IllegalArgumentException::class.java){
                command(1,"start",rev,JSONObject().put("compute","BAD"))
            }
            val start=command(1,"start",rev,JSONObject().put("compute","SPLIT"))
            val job=start.getString("job")
            assertEquals(0,start.getInt("executor"))
            assertEquals(1,start.getInt("owner"))
            val delta=command(0,"poll",msg=JSONObject().put("known",start.getString("rev"))
                .put("report",JSONObject()))
            assertFalse(delta.has("workflow") || delta.has("history"))
            assertEquals("SPLIT",delta.getString("compute"))
            val takeover=command(0,"take",start.getString("rev"),JSONObject().put("compute","MEDIA"))
            assertTrue(takeover.has("workflow") && takeover.has("history"))
            assertEquals("SPLIT",takeover.getString("compute"))
            report(1,100,55.0,"unrelated")
            report(0,2000,36.5,job)
            report(1,1500,34.0,job)
            val done=JSONObject().put("job",job).put("status","Completed")
                .put("compute","MEDIA").put("splitConfirmed",true).put("helperEncode",true)
                .put("renderMs",42000).put("interrupted",false)
                .put("generationMs",38000).put("encodeMs",1800).put("coolingMs",0)
                .put("executorPeakKiB",2500000).put("workerPeakKiB",1800000)
                .put("workerGraphs",12).put("workerComputeUs",750000).put("workerCoolingUs",200000)
            command(0,"finish",msg=done)
            journal=StudioJournal(file)
            val saved=command(0,"finish",msg=done).getJSONArray("history").getJSONObject(0)
            assertEquals("SPLIT",saved.getString("compute"))
            assertTrue(saved.getBoolean("splitConfirmed"))
            assertFalse(saved.getBoolean("helperEncode"))
            assertEquals(42000L,saved.getLong("renderMs"))
            assertEquals(38000L,saved.getLong("generationMs"))
            assertEquals(1800L,saved.getLong("encodeMs"))
            assertEquals(0L,saved.getLong("coolingMs"))
            assertEquals(2500000L,saved.getLong("executorPeakKiB"))
            assertEquals(1800000L,saved.getLong("workerPeakKiB"))
            assertEquals(12L,saved.getLong("workerGraphs"))
            assertEquals(750000L,saved.getLong("workerComputeUs"))
            assertEquals(200000L,saved.getLong("workerCoolingUs"))
            assertTrue(saved.getBoolean("interrupted"))
            val samples=saved.getJSONArray("resources")
            assertEquals(2000L,samples.getJSONObject(0).getLong("minRam"))
            assertEquals(1500L,samples.getJSONObject(1).getLong("minRam"))
            assertEquals(34.0,samples.getJSONObject(1).getDouble("peakC"),0.001)
        } finally {dir.deleteRecursively()}
    }

    @Test fun automaticChoiceNeedsTwoMatchingCleanTrialsOnBothSides() {
        val history=org.json.JSONArray()
        val now=1800000000000L
        val devices=org.json.JSONArray()
        val resources=org.json.JSONArray()
        repeat(2) {
            val d=JSONObject().put("batteryC",34.0).put("heat",1).put("ram",2000)
            devices.put(d)
            resources.put(StudioDeviceSamples(d).apply{observe(d)}.result())
        }
        fun trial(mode:String,ms:Long)=JSONObject().put("time",now).put("scope","same")
            .put("status","Completed").put("executor",0).put("interrupted",false)
            .put("renderMs",ms).put("compute",mode).put("resources",resources)
            .put("generationMs",ms-100).put("executorPeakKiB",2500000).put("coolingMs",0)
            .put("splitConfirmed",mode=="SPLIT")
            .put("workerGraphs",12).put("workerComputeUs",750000).put("workerCoolingUs",1000).put("workerPeakKiB",1800000)
        fun avoid()=StudioSplitChoice.avoidSlowSplit(history,"same",0,devices,now)
        repeat(2){history.put(trial("EXECUTOR",10000))}
        history.put(trial("SPLIT",13000))
        history.put(trial("SPLIT",13000).put("interrupted",true))
        history.put(trial("SPLIT",13000).put("splitConfirmed",false))
        history.put(trial("SPLIT",13000).put("time",now-8L*86400000))
        history.put(trial("SPLIT",13000).put("scope","other"))
        history.put(trial("SPLIT",13000).put("executor",1))
        history.put(trial("SPLIT",13000).put("generationMs",0))
        history.put(trial("SPLIT",13000).put("executorPeakKiB",0))
        history.put(trial("SPLIT",13000).put("coolingMs",200))
        history.put(trial("SPLIT",13000).put("workerGraphs",0))
        history.put(trial("SPLIT",13000).put("workerComputeUs",0))
        history.put(trial("SPLIT",13000).put("workerCoolingUs",-1))
        history.put(trial("SPLIT",13000).put("workerCoolingUs",200000))
        history.put(trial("SPLIT",13000).put("workerPeakKiB",0))
        history.put(trial("SPLIT",13000).apply { remove("coolingMs") })
        for(flag in listOf("helperRefs","helperEncode","helperVae")) {
            history.put(trial("SPLIT",13000).put(flag,true))
            val mixed=org.json.JSONArray().put(trial("EXECUTOR",10000))
                .put(trial("EXECUTOR",10000).put(flag,true))
                .put(trial("SPLIT",13000)).put(trial("SPLIT",13000))
            assertFalse(StudioSplitChoice.avoidSlowSplit(mixed,"same",0,devices,now))
        }
        assertFalse(avoid())
        history.put(trial("SPLIT",12000))
        assertTrue(avoid())
        devices.getJSONObject(0).put("batteryC",150.0)
        resources.getJSONObject(0).put("startC",150.0)
        assertFalse(avoid())
        devices.getJSONObject(0).put("batteryC",34.0)
        resources.getJSONObject(0).put("startC",34.0)
        devices.getJSONObject(1).put("batteryC",37.0)
        assertFalse(avoid())
        devices.getJSONObject(1).put("batteryC",34.0)
        history.put(trial("SPLIT",11500))
        assertFalse(avoid())
    }

    @Test fun coolingClockCountsEachIntervalOnceAcrossStageChanges() {
        val heat=StudioHeat("render",true,40)
        fun at(c:Double?,ms:Long)=heat.sample(c,ms*1000000L)
        assertFalse(at(36.0,0))
        assertTrue(at(40.0,50))
        assertTrue(at(null,100))
        assertTrue(at(38.0,200))
        assertEquals(200L,heat.coolingMs(250000000L))
        assertFalse(at(35.0,300))
        assertEquals(250L,heat.coolingMs(350000000L))
        assertTrue(at(41.0,400))
        assertFalse(at(34.0,500))
        assertEquals(350L,heat.coolingMs(900000000L))
        assertTrue(heat.wasCooling)
    }

    @Test fun helperHeatPolicyIsFencedAndPersistsAcrossStages() {
        for(limit in listOf(40,45)) {
            val msg=StudioHeat("render",true,limit).attach(JSONObject().put("job","render"))
            val policy=StudioHeat.receive(msg,"render",null)
            assertFalse(policy.sample(limit-0.1))
            assertTrue(policy.sample(limit.toDouble()))
            assertTrue(policy.sample(null))
            val next=StudioHeat.receive(msg,"render",policy)
            assertSame(policy,next)
            assertTrue(next.sample(limit-4.9))
            assertFalse(next.sample(limit-5.0))
            assertThrows(IllegalArgumentException::class.java){StudioHeat.receive(msg,"other",policy)}
            assertThrows(IllegalArgumentException::class.java){StudioHeat.receive(msg.put("heatPause",false),"render",policy)}
        }
        assertFalse(StudioHeat("disabled",false,40).sample(45.0))
        assertThrows(IllegalArgumentException::class.java){StudioHeat("render",true,55)}
    }

    @Test fun onlyConfirmedCompatibleGraphsTrainTheNextLaunch() {
        val dir=createTempDirectory().toFile()
        try {
            val row="42 2048 5 200000 100 100000 100 3 600000 300 400000 300"
            val times=StudioWorkerTimes.parse("12 750000 0")
            assertNotNull(times)
            assertNull(StudioWorkerTimes.parse("0 750000 0"))
            assertNull(StudioWorkerTimes.parse("10 -1 0"))
            fun run(completed:Boolean,worker:StudioWorkerTimes?,data:String):String {
                val profile=StudioRpcProfile(dir,"pair-usb-contract-workflow")
                val file=File(profile.environment().getValue("NM_STUDIO_H3_TIMINGS"))
                file.writeText(data)
                return profile.finish(completed,worker).also{assertFalse(file.exists())}
            }
            fun previous(key:String="pair-usb-contract-workflow")=
                StudioRpcProfile(dir,key).environment()["NM_STUDIO_H3_PROFILE"]
            val data="$row\n$row\n"
            run(false,times,data)
            run(true,null,data)
            val unconfirmed=StudioRpcProfile(dir,"same")
            val probe=File(unconfirmed.environment().getValue("NM_STUDIO_H3_TIMINGS"))
            probe.writeText(data)
            unconfirmed.finish(true,null)
            assertFalse(unconfirmed.splitConfirmed)
            val noCuts=StudioRpcProfile(dir,"same")
            noCuts.environment()
            noCuts.finish(true,times)
            assertFalse(noCuts.splitConfirmed)
            run(true,times?.copy(coolingUs=2000000),data)
            run(true,times,"$row\n"+row.replace("42 ","33 "))
            run(true,times,"bad record")
            assertNull(previous())
            val summary=run(true,times,data)
            assertTrue(summary.contains("GGML 12 graphs 0.75s"))
            assertTrue(summary.contains("cuts 10/6"))
            assertEquals("42 2048 400000 1200000 2",previous())
            assertNull(previous("other-route"))
            run(false,times,data)
            assertEquals("42 2048 400000 1200000 2",previous())
        } finally {dir.deleteRecursively()}
    }

    @Test fun rpcPollYieldsToUploadsAndBoundsIdleWait() {
        val poll=StudioRpcPoll()
        repeat(128) {
            poll.activity()
            assertEquals(0L,poll.timeoutMs())
        }
        assertEquals(listOf(5L,25L,100L,200L,200L),List(5){poll.timeoutMs()})
        poll.activity()
        assertEquals(0L,poll.timeoutMs())
    }

    @Test fun rpcMetricsSeparatePayloadFromEmptyPolls() {
        val m=StudioRpcMetrics()
        m.record(StudioRpcWire.WRITE,512,byteArrayOf(StudioRpcWire.WAIT.toByte()),10)
        m.record(StudioRpcWire.READ,0,byteArrayOf(StudioRpcWire.DATA.toByte(),1,2),20)
        m.record(StudioRpcWire.READ,0,byteArrayOf(StudioRpcWire.WAIT.toByte()),30)
        m.record(StudioRpcWire.READ,0,byteArrayOf(StudioRpcWire.EOF.toByte()),40)
        m.record(StudioRpcWire.READ,0,byteArrayOf(StudioRpcWire.DATA.toByte()),50)
        m.record(StudioRpcWire.WRITE,10,byteArrayOf(99),60)
        assertEquals(StudioRpcMetrics.Sample(512,2,10,20,1,30,1),m.snapshot())
        assertTrue(m.summary().contains("idle polls 1"))
        val rate=StudioRpcMetrics()
        rate.record(StudioRpcWire.WRITE,1048576,byteArrayOf(StudioRpcWire.WAIT.toByte()),500000000)
        assertTrue(rate.summary().contains("2.00 MiB/s"))
        assertTrue(rate.summary().contains("500.00 ms"))
    }

    @Test fun splitProfilesRetainIndependentScopesWithBoundedFreshHistory() {
        val dir=createTempDirectory().toFile()
        try {
            val worker=StudioWorkerTimes(12,750000,0)
            val row="42 2048 5 200000 100 100000 100 3 600000 300 400000 300"
            fun train(scope:String) {
                val profile=StudioRpcProfile(dir,scope)
                File(profile.environment().getValue("NM_STUDIO_H3_TIMINGS")).writeText("$row\n$row\n")
                profile.finish(true,worker)
                assertTrue(profile.splitConfirmed)
            }
            fun previous(scope:String)=StudioRpcProfile(dir,scope).environment()["NM_STUDIO_H3_PROFILE"]
            train("landscape")
            train("portrait")
            val expected="42 2048 400000 1200000 2"
            assertEquals(expected,previous("landscape"))
            assertEquals(expected,previous("portrait"))
            assertNull(previous("different transport"))
            val storage=File(dir,"studio-split-v2")
            val landscape=File(storage,StudioRpcProfile(dir,"landscape").key)
            assertTrue(landscape.setLastModified(System.currentTimeMillis()-8L*86400000))
            assertNull(previous("landscape"))
            repeat(20){train("scope-$it")}
            assertTrue(storage.listFiles()!!.size<=16)
            assertEquals(expected,previous("scope-19"))
            assertFalse(landscape.exists())
            val old=StudioRpcProfile(dir,"old-scope")
            File(dir,"studio-split-v1").writeText(old.key+" "+expected)
            assertEquals(expected,previous("old-scope"))
        } finally {dir.deleteRecursively()}
    }

    @Test fun rpcBudgetUsesLowerFreshMeasurementAndRoundsDown() {
        val mib=1024L*1024
        assertTrue(StudioRpcBudget.canProbe(2048*mib))
        assertTrue(StudioRpcBudget.canProbe(1792*mib))
        assertFalse(StudioRpcBudget.canProbe(1792*mib-1))
        assertTrue(StudioRpcBudget.canReady(1536*mib))
        assertFalse(StudioRpcBudget.canReady(1536*mib-1))
        assertEquals(1024*mib,StudioRpcBudget.conservativeBytes(1792*mib,1536*mib))
        assertEquals(1280*mib,StudioRpcBudget.conservativeBytes(2048*mib,1792*mib))
        assertEquals(1536*mib,StudioRpcBudget.conservativeBytes(2048*mib,2304*mib))
        assertEquals(2048*mib,StudioRpcBudget.conservativeBytes(4096*mib,3072*mib))
        assertNull(StudioRpcBudget.conservativeBytes(2048*mib,1536*mib-1))
        assertNull(StudioRpcBudget.conservativeBytes(1792*mib-1,2048*mib))
        assertNull(StudioRpcBudget.conservativeBytes(2048*mib,0))
        assertNull(StudioRpcBudget.conservativeBytes(-1,2048*mib))
        assertEquals(1.25,StudioRpcBudget.gibFloor(1536*mib-1),0.0)
        assertEquals(0.0,StudioRpcBudget.gibFloor(-1),0.0)
    }

    @Test fun rpcBinaryFragmentsAreBoundedAndFenced() {
        val id=java.util.UUID.randomUUID()
        val data=ByteArray(StudioRpcWire.LIMIT){(it%251).toByte()}
        val packet=StudioRpcWire.request(StudioRpcWire.WRITE,id,data)
        val parsed=StudioRpcWire.parse(packet)
        assertEquals(id,parsed.id)
        assertEquals(data.size,parsed.bytes)
        assertArrayEquals(data,packet.copyOfRange(StudioRpcWire.HEADER,packet.size))
        assertFalse(StudioRpcWire.isFrame("{\"op\":\"poll\"}".toByteArray()))
        assertThrows(IllegalArgumentException::class.java) {
            StudioRpcWire.request(StudioRpcWire.WRITE,id,ByteArray(StudioRpcWire.LIMIT+1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            StudioRpcWire.parse(packet.copyOf(StudioRpcWire.HEADER-1))
        }
        var calls=0
        var stopped=false
        StudioRpcClient(id,{request->
            assertEquals(id,StudioRpcWire.parse(request).id)
            calls++
            when(calls) {
                1,2 -> byteArrayOf(StudioRpcWire.WAIT.toByte())
                3 -> byteArrayOf(StudioRpcWire.DATA.toByte(),42)
                else -> byteArrayOf(StudioRpcWire.EOF.toByte())
            }
        },{stopped=true}).use { client ->
            client.write(data,0,data.size)
            assertArrayEquals(byteArrayOf(),client.read())
            assertArrayEquals(byteArrayOf(42),client.read())
            assertNull(client.read())
        }
        assertTrue(stopped)
    }

    @Test fun rpcStartupRejectsStaleOrUnreadyWorkers() {
        val id=java.util.UUID.randomUUID()
        val valid=JSONObject().put("ready",true).put("id",id.toString())
        assertSame(valid,StudioRpcWire.requireReady(valid,id))
        assertThrows(IllegalStateException::class.java) {
            StudioRpcWire.requireReady(JSONObject().put("ready",false).put("id",id.toString()),id)
        }
        assertThrows(IllegalStateException::class.java) {
            StudioRpcWire.requireReady(JSONObject().put("ready",true).put("id",java.util.UUID.randomUUID().toString()),id)
        }
        assertThrows(IllegalStateException::class.java) { StudioRpcWire.requireReady(JSONObject(),id) }
    }

    @Test fun disconnectedTabletDoesNotBlockStandaloneGeneration() {
        for(mode in StudioCompute.values()) {
            assertEquals(StudioRunRoute.LOCAL,StudioRunRoute.select(false,false,false,mode))
            assertEquals(StudioRunRoute.SHARED,StudioRunRoute.select(true,true,true,mode))
            val expected=if(mode==StudioCompute.SPLIT || mode==StudioCompute.MEDIA)
                StudioRunRoute.CHOOSE_LOCAL else StudioRunRoute.LOCAL
            assertEquals(expected,StudioRunRoute.select(true,false,true,mode))
            assertEquals(expected,StudioRunRoute.select(true,true,false,mode))
        }
    }

    @Test fun retryRetainsOnlyExplicitApprovalForTheSamePeer() {
        val approval=BridgeApproval()
        val peer="ab".repeat(32)
        val other="cd".repeat(32)
        val code=BridgeWire.code("01".repeat(32),peer)
        assertFalse(approval.allowed(peer,code,null))
        approval.approve(peer,code)
        repeat(3){assertTrue(approval.allowed(peer,code,null))}
        assertFalse(approval.allowed(other,code,null))
        assertFalse(approval.allowed(peer,"different",null))
        assertFalse(approval.allowed(peer,code,other))
        approval.clear()
        assertFalse(approval.allowed(peer,code,null))
        assertTrue(approval.allowed(peer,code,peer))
        assertFalse(approval.allowed(other,code,peer))
    }

    @Test fun bridgeHeaderDistinguishesVersionFromTransportCorruption() {
        BridgeWire.checkHelloMagic(BridgeWire.PROTOCOL_MAGIC)
        val mismatch=assertThrows(java.io.IOException::class.java){BridgeWire.checkHelloMagic(0x48334102)}
        assertTrue(mismatch.message!!.contains("local 4, peer 2"))
        val corrupt=assertThrows(java.io.IOException::class.java){BridgeWire.checkHelloMagic(0x16030300)}
        assertTrue(corrupt.message!!.contains("Unexpected bridge stream"))
        assertFalse(corrupt.message!!.contains("protocol mismatch"))
    }

    @Test fun directPairingIsIndependentOfCableAndRadioRoles() {
        val a="01".repeat(32)
        val b="ab".repeat(32)
        assertEquals(BridgeWire.code(a,b),BridgeWire.code(b,a))
        assertNotEquals(BridgeWire.code(a,b),BridgeWire.code(a,"02".repeat(32)))
    }

    @Test(timeout=15000) fun concurrentMediaAndControl() {
        val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            java.net.ServerSocket(0,1,java.net.InetAddress.getLoopbackAddress()).use { server ->
                val client=java.net.Socket(server.inetAddress,server.localPort)
                val device=server.accept()
                val relay=BridgeWire.adapt(device.getInputStream(),device.getOutputStream(),device)
                Duplex(client){it.reversedArray()}.use { left ->
                    Duplex(relay){it}.use { right ->
                        val data=ByteArray(CHUNK){it.toByte()}
                        val download=pool.submit<ByteArray>{left.call(data)}
                        val control=pool.submit<ByteArray>{right.call("pause".toByteArray())}
                        assertArrayEquals(data,download.get())
                        assertEquals("esuap",control.get().decodeToString())
                    }
                }
            }
        } finally { pool.shutdownNow() }
    }

    @Test fun handoffAndRecovery() {
        val dir=createTempDirectory().toFile()
        try {
            val file=File(dir,"state")
            var journal=StudioJournal(file)
            fun request(actor:Int,op:String,rev:String="",extra:JSONObject=JSONObject())=
                journal.exchange(actor,extra.put("op",op).put("rev",rev),1000L)
            val workflow=JSONObject("""{"nodes":[{"type":"h3.sample","params":{"soundtrack_wav":"studio:hash:21","seconds":"1.6"}}]}""")
            val saved=request(1,"edit",extra=JSONObject().put("workflow",workflow))
            val rev=saved.getString("rev")
            assertThrows(IllegalStateException::class.java){request(0,"edit","")}
            for(actor in 0..1) {
                val report=JSONObject().put("rev",rev).put("eligible",true).put("battery",80).put("millis",1000+actor*500)
                request(actor,"poll",extra=JSONObject().put("report",report))
            }
            val started=request(1,"start",rev)
            assertEquals(0,started.getInt("executor"))
            assertEquals(1,started.getInt("owner"))
            assertThrows(IllegalStateException::class.java){request(0,"start",rev)}
            journal=StudioJournal(file)
            val handoff=request(0,"take",started.getString("rev"))
            assertEquals(started.getString("job"),handoff.getString("job"))
            assertThrows(IllegalStateException::class.java){request(1,"cancel",handoff.getString("rev"))}
            val paused=request(0,"pause",handoff.getString("rev"))
            request(0,"resume",paused.getString("rev"))
            val done=JSONObject().put("rpcSummary","measured RPC").put("job",started.getString("job")).put("status","Completed")
            assertThrows(IllegalStateException::class.java){request(1,"finish",extra=done)}
            repeat(2) {
                val history=request(0,"finish",extra=done).getJSONArray("history")
                assertEquals(1,history.length())
                assertEquals("measured RPC",history.getJSONObject(0).getString("rpcSummary"))
                journal=StudioJournal(file)
            }
        } finally {dir.deleteRecursively()}
    }
    @Test fun boundedAssistantReferenceRoles() {
        StudioAssist.validateShape(640,384,setOf("reference","reference_character_2"))
        assertThrows(IllegalArgumentException::class.java) {
            StudioAssist.validateShape(640,384,setOf("reference","unknown"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            StudioAssist.validateShape(3000,384,setOf("reference","reference_pose"))
        }
        StudioAssist.validateShape(640,384,setOf("reference"))
        assertThrows(IllegalArgumentException::class.java) {
            StudioAssist.validateShape(640,384,emptySet())
        }
        val roles=listOf("reference","reference_character_2")
        val sources=listOf(com.abrah.nightmare.npu.H3ReferenceBudget.Shape(128,128),
            com.abrah.nightmare.npu.H3ReferenceBudget.Shape(256,128))
        val expected=com.abrah.nightmare.npu.H3ReferenceBudget.allocate(640,384,listOf(true,true),sources)
        val data=java.nio.ByteBuffer.allocate(4+expected.sumOf{8+it.width*it.height*3})
            .order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(2)
        for(shape in expected)data.putInt(shape.width).putInt(shape.height).put(ByteArray(shape.width*shape.height*3))
        val result=StudioAssist.decodeReferences(data.array(),640,384,roles,sources)
        assertEquals(expected.map{it.width to it.height},result.map{it.width to it.height})
        assertThrows(IllegalArgumentException::class.java) {
            StudioAssist.decodeReferences(data.array().copyOf(data.capacity()-1),640,384,roles,sources)
        }
        data.putInt(4,999)
        assertThrows(IllegalArgumentException::class.java) {
            StudioAssist.decodeReferences(data.array(),640,384,roles,sources)
        }
    }

    @Test fun h3LatentPreflight() {
        val dir=createTempDirectory().toFile()
        try {
            val shape=H3VideoLatent.Shape(32,32,22)
            assertArrayEquals(longArrayOf(2,2,7,24,1),shape.dimensions)
            val data=java.nio.ByteBuffer.allocate(shape.bytes.toInt())
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .put("H3VLAT01".toByteArray()).putLong(32).putLong(32).putLong(22).putLong(24)
            for(d in shape.dimensions)data.putLong(d)
            val file=File(dir,"video.h3latent")
            val contract=H3VideoLatent.Contract("a".repeat(64),"b".repeat(64))
            fun hash()=fingerprint(file.inputStream()).first
            file.writeBytes(data.array())
            val goodHash=hash()
            H3VideoLatent.verify(file,shape,goodHash,contract,contract)
            assertThrows(IllegalArgumentException::class.java) {
                H3VideoLatent.verify(file,shape,goodHash,contract,contract.copy(vaeSha256="c".repeat(64)))
            }
            data.putFloat(H3VideoLatent.HEADER_BYTES,Float.NaN)
            file.writeBytes(data.array())
            assertThrows(IllegalArgumentException::class.java) {
                H3VideoLatent.verify(file,shape,hash(),contract,contract)
            }
            data.putFloat(H3VideoLatent.HEADER_BYTES,1f)
            file.writeBytes(data.array())
            assertThrows(IllegalArgumentException::class.java) {
                H3VideoLatent.verify(file,shape,goodHash,contract,contract)
            }
            file.writeBytes(data.array().copyOf(data.capacity()-4))
            assertThrows(IllegalArgumentException::class.java) {
                H3VideoLatent.verify(file,shape,hash(),contract,contract)
            }
        } finally {dir.deleteRecursively()}
    }

    @Test(timeout=15000) fun nativeVaeRendezvousDecidesWithoutResampling() {
        val root=createTempDirectory().toFile()
        try {
            val shape=H3VideoLatent.Shape(32,32,22)
            val contract=H3VideoLatent.Contract("a".repeat(64),"b".repeat(64))
            val header=java.nio.ByteBuffer.allocate(20).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .put("NMV1".toByteArray()).putInt(32).putInt(32).putInt(22).putInt(24).array()
            for(mode in listOf("valid","malformed","failed","mismatch")) {
                var nativeCalls=0
                var remoteCalls=0
                val gate=StudioGate(peerVaeContract={
                    if(mode=="mismatch")contract.copy(vaeSha256="c".repeat(64)) else contract
                },decodeVae={latent,out,_,_,_ ->
                    remoteCalls++
                    assertTrue(latent.isFile)
                    if(mode=="valid")out.writeBytes(header+ByteArray(32*32*3*22))
                    if(mode=="malformed")out.writeBytes(header)
                    mode!="failed"
                })
                val decision=kotlinx.coroutines.runBlocking(gate) {
                    StudioNativeVaeHandoff.run(root,shape,contract){path->
                        nativeCalls++
                        if(path==null)"disabled" else {
                            val dir=File(path)
                            File(dir,"latent.part").writeText("synthetic handoff signal")
                            check(File(dir,"latent.part").renameTo(File(dir,"latent.h3")))
                            kotlinx.coroutines.withTimeout(5000){
                                val result=File(dir,"decision")
                                while(!result.isFile)kotlinx.coroutines.delay(25)
                                result.readText()
                            }
                        }
                    }
                }
                assertEquals(1,nativeCalls)
                assertEquals(if(mode=="mismatch")0 else 1,remoteCalls)
                assertEquals(when(mode){"valid"->"remote";"mismatch"->"disabled";else->"local"},decision)
                assertEquals(0,root.listFiles()?.size)
            }
        } finally {root.deleteRecursively()}
    }

    @Test fun stageChunksAreBoundedAndVerified() {
        assertEquals(CHUNK,stageChunkLimit(STAGE_CHUNK,false))
        assertEquals(STAGE_CHUNK,stageChunkLimit(Int.MAX_VALUE,true))
        assertEquals(1,stageChunkLimit(-1,true))
        val root=createTempDirectory().toFile()
        try {
            val data=ByteArray(STAGE_CHUNK+17){(it%251).toByte()}
            val hash=BridgePairing.format(BridgeWire.digest(data))
            val target=File(root,"large")
            var calls=0
            receiveVerified(target,hash,data.size.toLong(),maxChunk=STAGE_CHUNK){offset->
                calls++
                data.copyOfRange(offset.toInt(),minOf(data.size,offset.toInt()+STAGE_CHUNK))
            }
            assertEquals(2,calls)
            assertArrayEquals(data,target.readBytes())
            val rejected=runCatching {
                receiveVerified(File(root,"ordinary"),hash,data.size.toLong()){data}
            }
            assertTrue(rejected.isFailure)
        } finally {root.deleteRecursively()}
    }

    @Test fun offlineHandoffUsesLocalMarkerAndCleansUp() {
        val root=createTempDirectory().toFile()
        val shape=H3VideoLatent.Shape(32,32,22)
        try {
            kotlinx.coroutines.runBlocking {
                var calls=0
                val answer=StudioNativeVaeHandoff.runLocal(root,shape){path->
                    calls++
                    assertNotNull(path)
                    val dir=File(requireNotNull(path))
                    assertTrue(File(dir,"prefer-local").isFile)
                    assertFalse(File(dir,"latent.h3").exists())
                    "local"
                }
                assertEquals("local",answer)
                assertEquals(1,calls)
                assertEquals(0,root.listFiles()?.size)
                val failed=runCatching {
                    StudioNativeVaeHandoff.runLocal(root,shape){path->
                        assertNotNull(path)
                        throw java.io.IOException("simulated native failure")
                    }
                }
                assertTrue(failed.exceptionOrNull() is java.io.IOException)
                assertEquals(0,root.listFiles()?.size)
            }
        } finally {root.deleteRecursively()}
    }

    @Test fun vaeOnlyInstallRejectsWrongFileHeaders() {
        val v3=byteArrayOf(71,71,85,70,3,0,0,0)
        assertTrue(StudioVaeWeights.validHeader(v3))
        assertTrue(StudioVaeWeights.validHeader(v3.copyOf().apply{this[4]=2}))
        assertFalse(StudioVaeWeights.validHeader(v3.copyOf().apply{this[0]=0}))
        assertFalse(StudioVaeWeights.validHeader(v3.copyOf().apply{this[4]=99}))
        assertFalse(StudioVaeWeights.validHeader(v3.copyOf(7)))
        assertEquals(2_936_962_688L,StudioVaeWeights.BYTES)
    }

    @Test(timeout=15000) fun segmentedDecodeSurvivesDisconnectAndRecovers() {
        val root=createTempDirectory().toFile()
        try {
            val shape=H3VideoLatent.Shape(32,32,22)
            val contract=H3VideoLatent.Contract("a".repeat(64),"b".repeat(64))
            val header=java.nio.ByteBuffer.allocate(20).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .put("NMV1".toByteArray()).putInt(32).putInt(32).putInt(22).putInt(24).array()
            var segment=0
            var samplingCalls=0
            var remoteCalls=0
            var peerReady=true
            val results=mutableListOf<String>()
            val measurements=mutableListOf<String>()
            val gate=StudioGate(peerVaeContract={if(peerReady)contract else null},
                chooseVae={_,_->segment!=0},
                recordVae={_,_,mode,_,_->measurements.add(mode)},
                decodeVae={latent,out,_,_,_ ->
                    remoteCalls++
                    assertTrue(latent.isFile)
                    if(segment==1) {
                        peerReady=false
                        throw java.io.IOException("simulated link loss")
                    }
                    out.writeBytes(header+ByteArray(32*32*3*22))
                    true
                })
            kotlinx.coroutines.runBlocking(gate) {
                repeat(4){i->
                    segment=i
                    if(i==3)peerReady=true
                    val choice=StudioNativeVaeHandoff.run(root,shape,contract){path->
                        samplingCalls++
                        if(path==null)"local" else {
                            val dir=File(path)
                            val mode=if(File(dir,"prefer-local").exists())"local" else {
                                File(dir,"latent.part").writeText("sampled once")
                                check(File(dir,"latent.part").renameTo(File(dir,"latent.h3")))
                                kotlinx.coroutines.withTimeout(4000){
                                    val decision=File(dir,"decision")
                                    while(!decision.isFile)kotlinx.coroutines.delay(25)
                                    decision.readText()
                                }
                            }
                            File(dir,"timing").writeText("$mode 100")
                            mode
                        }
                    }
                    results.add(choice)
                    assertEquals(0,root.listFiles()?.size)
                }
            }
            assertEquals(listOf("local","local","local","remote"),results)
            assertEquals(4,samplingCalls)
            assertEquals(2,remoteCalls)
            assertEquals(listOf("local","local","remote"),measurements)
        } finally {root.deleteRecursively()}
    }

    @Test fun schedulerRetriesOneFailedTrialButNotRepeatedFailure() {
        val local=StudioVaePolicy.Sample(120000,1200,1)
        val failed=StudioVaePolicy.Sample(3600000,failures=1)
        val bytes=20L*1024*1024
        val rate=10L*1024*1024
        assertTrue(StudioVaePolicy.remote(local,failed,bytes,rate,0,6000))
        assertFalse(StudioVaePolicy.remote(local,failed.copy(failures=2),bytes,rate,0,6000))
        assertFalse(StudioVaePolicy.remote(local,failed,bytes,rate,3,6000))
        assertFalse(StudioVaePolicy.remote(local,failed,bytes,rate,0,3500))
    }

    @Test fun directVerifiedTransferSupportsResumeAndRejectsCorruption() {
        val dir=createTempDirectory().toFile()
        try {
            val bytes=ByteArray(CHUNK+8193){(it*31).toByte()}
            val hash=BridgePairing.format(BridgeWire.digest(bytes))
            val target=File(dir,"frames.nmv")
            val partial=File(dir,"frames.nmv.part")
            fun chunk(offset:Long)=bytes.copyOfRange(offset.toInt(),minOf(bytes.size,offset.toInt()+CHUNK))
            // A failed transfer retains only its partial, not a usable output.
            assertThrows(java.io.IOException::class.java){
                receiveVerified(target,hash,bytes.size.toLong()){offset->
                    if(offset>0)throw java.io.IOException("link lost")
                    chunk(offset)
                }
            }
            assertFalse(target.exists())
            assertEquals(CHUNK.toLong(),partial.length())
            val offsets=mutableListOf<Long>()
            receiveVerified(target,hash,bytes.size.toLong()){offset->
                offsets.add(offset)
                chunk(offset)
            }
            assertEquals(listOf(CHUNK.toLong()),offsets)
            assertArrayEquals(bytes,target.readBytes())
            assertFalse(partial.exists())
            assertTrue(target.delete())
            assertThrows(IllegalStateException::class.java){
                receiveVerified(target,hash,bytes.size.toLong()){offset->
                    chunk(offset).apply{this[0]=(this[0].toInt() xor 1).toByte()}
                }
            }
            assertFalse(target.exists())
            assertFalse(partial.exists())
            var cancelled=false
            assertThrows(IllegalStateException::class.java){
                receiveVerified(target,hash,bytes.size.toLong(),{cancelled}){offset->
                    cancelled=true
                    chunk(offset)
                }
            }
            assertFalse(target.exists())
            assertEquals(0L,partial.length())
        } finally {dir.deleteRecursively()}
    }

    @Test fun measuredVaePolicyAvoidsSlowOrHotWorkers() {
        val cpu=StudioVaePolicy.Sample(100000,900,1)
        val gpu=StudioVaePolicy.Sample(60000,800,1)
        val bytes=100L*1024*1024
        val fast=10L*1024*1024
        val slow=100L*1024
        assertEquals(StudioVaePolicy.Backend.VULKAN,StudioVaePolicy.backend(null,null,true,6000,0))
        assertEquals(StudioVaePolicy.Backend.CPU,StudioVaePolicy.backend(null,gpu,true,6000,0))
        assertEquals(StudioVaePolicy.Backend.VULKAN,StudioVaePolicy.backend(cpu,gpu,true,6000,0))
        assertEquals(StudioVaePolicy.Backend.CPU,StudioVaePolicy.backend(cpu,gpu,true,6000,2))
        assertEquals(StudioVaePolicy.Backend.CPU,StudioVaePolicy.backend(cpu,gpu.copy(minimumRamMiB=400),true,6000,0))
        assertEquals(StudioVaePolicy.Backend.CPU,StudioVaePolicy.backend(cpu,gpu.copy(millis=99000),true,6000,0))
        assertTrue(StudioVaePolicy.remote(null,null,bytes,fast,0,6000))
        assertFalse(StudioVaePolicy.remote(null,null,bytes,0,0,6000))
        assertFalse(StudioVaePolicy.remote(null,null,bytes,slow,0,6000))
        assertFalse(StudioVaePolicy.remote(null,null,bytes,fast,3,6000))
        assertFalse(StudioVaePolicy.remote(null,null,bytes,fast,0,3500))
        assertFalse(StudioVaePolicy.remote(null,null,200L*1024*1024,fast,0,6000))
        assertFalse(StudioVaePolicy.remote(null,gpu.copy(rate=fast),bytes,fast,0,6000))
        assertTrue(StudioVaePolicy.remote(cpu,null,bytes,fast,0,6000))
        assertFalse(StudioVaePolicy.remote(cpu,null,bytes,slow,0,6000))
        assertTrue(StudioVaePolicy.remote(cpu,gpu.copy(rate=fast),bytes,fast,0,6000))
        assertFalse(StudioVaePolicy.remote(cpu,gpu.copy(rate=fast),bytes,slow,0,6000))
        assertFalse(StudioVaePolicy.remote(cpu,gpu.copy(rate=fast),bytes,fast,3,6000))
        assertFalse(StudioVaePolicy.remote(cpu,gpu.copy(rate=fast,failures=2),bytes,fast,0,6000))
    }

    @Test fun rawEncodeShapeAndExactLength() {
        val dir=createTempDirectory().toFile()
        try {
            val file=File(dir,"frames.nmv")
            fun header(w:Int,h:Int,frames:Int,fps:Int)=java.nio.ByteBuffer.allocate(20)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).put("NMV1".toByteArray())
                .putInt(w).putInt(h).putInt(frames).putInt(fps).array()
            file.writeBytes(header(4,2,3,24)+ByteArray(4*2*3*3))
            assertEquals(StudioEncodeAssist.Shape(4,2,3,24),StudioEncodeAssist.inspect(file))
            file.appendBytes(byteArrayOf(1))
            assertThrows(IllegalArgumentException::class.java){StudioEncodeAssist.inspect(file)}
            file.writeBytes(header(2048,2048,2400,24)+ByteArray(1))
            assertThrows(IllegalArgumentException::class.java){StudioEncodeAssist.inspect(file)}
            file.writeBytes(header(3,2,1,24)+ByteArray(18))
            assertThrows(IllegalArgumentException::class.java){StudioEncodeAssist.inspect(file)}
        } finally {dir.deleteRecursively()}
    }

    @Test fun verifiedResume() {
        val dir=createTempDirectory().toFile()
        try {
            val data=ByteArray(2*CHUNK+12){(it%191).toByte()}
            val (hash,size)=fingerprint(data.inputStream())
            val target=File(dir,hash)
            assertThrows(IllegalStateException::class.java) {
                receive(target,size){offset->check(offset==0L);data.copyOf(CHUNK)}
            }
            assertFalse(target.exists())
            receive(target,size){offset->
                assertTrue(offset>=CHUNK)
                data.copyOfRange(offset.toInt(),minOf(data.size,offset.toInt()+CHUNK))
            }
            assertArrayEquals(data,target.readBytes())
            val wrong=File(dir,"aa".repeat(32))
            assertThrows(IllegalStateException::class.java){receive(wrong,1){byteArrayOf(1)}}
            assertFalse(wrong.exists())
        } finally {dir.deleteRecursively()}
    }
}
