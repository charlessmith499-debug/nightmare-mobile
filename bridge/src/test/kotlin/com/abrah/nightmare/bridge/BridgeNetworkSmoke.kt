package com.abrah.nightmare.bridge

import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** CI-only synthetic adapter. Does not claim AI model execution or device benchmarks. */
internal object BridgeNetworkSmoke {
    private val password = "bridge-test-only".toCharArray()
    private fun store(path: String): KeyStore = KeyStore.getInstance("PKCS12").apply {
        File(path).inputStream().use { load(it, password) }
    }
    private fun context(keys: KeyStore, trust: KeyStore): SSLContext {
        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        km.init(keys, password)
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tm.init(trust)
        return SSLContext.getInstance("TLS").apply { init(km.keyManagers, tm.trustManagers, null) }
    }
    private fun pinnedContext(keys: KeyStore, pin: ByteArray): SSLContext {
        val km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        km.init(keys,password)
        return SSLContext.getInstance("TLS").apply {
            init(km.keyManagers,arrayOf(BridgePairing.trust(pin)),null)
        }
    }
    @JvmStatic fun main(args: Array<String>) {
        val phone = store(args[0]); val tablet = store(args[1]); val trust = store(args[2])
        val phonePin = BridgeWire.digest(phone.getCertificate("phone").encoded)
        val tabletPin = BridgeWire.digest(tablet.getCertificate("tablet").encoded)
        val phoneText=BridgePairing.format(phonePin)
        val tabletText=BridgePairing.format(tabletPin)
        check(BridgePairing.confirm(phoneText,phoneText.uppercase()).contentEquals(phonePin))
        check(runCatching { BridgePairing.confirm(phoneText,tabletText) }.isFailure)
        check(runCatching { BridgePairing.parse("123456") }.isFailure)
        val phoneContext = context(phone, trust); val tabletContext = context(tablet, trust)
        val loop = InetAddress.getLoopbackAddress()
        val pool = Executors.newSingleThreadExecutor()
        try {
            BridgeWire.listen(tabletContext, InetSocketAddress(loop, 0)).use { server ->
                val address = InetSocketAddress(loop, server.localPort)
                val adapter = object : BridgePeer.Adapter {
                    override val id = "test-v1"
                    override fun execute(input: ByteArray) = input.reversedArray()
                }
                val worker = BridgePeer.Worker(listOf(adapter)) { true }
                val leases = BridgePeer.Leases()
                val old = leases.issue("job", "stage", adapter.id, byteArrayOf(1, 2, 3))
                val req = leases.issue("job", "stage", adapter.id, old.payload)
                check(!leases.commit(old.copy(type = BridgeWire.Type.RESULT)))
                val serving = pool.submit { worker.serveOne(BridgeWire.accept(server, phonePin)) }
                val result = BridgePeer.exchange(BridgeWire.connect(phoneContext, address, tabletPin), req)
                serving.get(15, TimeUnit.SECONDS)
                check(result.payload.contentEquals(byteArrayOf(3, 2, 1)))
                check(leases.commit(result)); check(!leases.commit(result))
                val second = pool.submit { worker.serveOne(BridgeWire.accept(server, phonePin)) }
                val refused = BridgePeer.exchange(BridgeWire.connect(phoneContext, address, tabletPin),
                    leases.issue("job", "unknown", "unregistered", byteArrayOf(4)))
                second.get(15, TimeUnit.SECONDS)
                check(refused.type == BridgeWire.Type.ERROR && !leases.commit(refused))
                val third = pool.submit { BridgeWire.accept(server, phonePin).close() }
                check(runCatching { BridgeWire.connect(phoneContext, address, ByteArray(32)).close() }.isFailure)
                third.get(15, TimeUnit.SECONDS)
                val fourth = pool.submit {
                    check(runCatching { BridgeWire.accept(server, ByteArray(32)).close() }.isFailure)
                }
                runCatching { BridgeWire.connect(phoneContext, address, tabletPin).close() }
                fourth.get(15, TimeUnit.SECONDS)
            }
            BridgeWire.listen(pinnedContext(tablet,phonePin), InetSocketAddress(loop,0)).use { server ->
                val address=InetSocketAddress(loop,server.localPort)
                val accepted=pool.submit { BridgeWire.accept(server,phonePin).close() }
                BridgeWire.connect(pinnedContext(phone,tabletPin),address,tabletPin).close()
                accepted.get(15,TimeUnit.SECONDS)
                val rejected=pool.submit {
                    check(runCatching { BridgeWire.accept(server,phonePin).close() }.isFailure)
                }
                check(runCatching { BridgeWire.connect(pinnedContext(phone,phonePin),address,tabletPin).close() }.isFailure)
                rejected.get(15,TimeUnit.SECONDS)
            }
            val streamDir=java.nio.file.Files.createTempDirectory("duo-tls-stream").toFile()
            try {
                val began=java.util.concurrent.CountDownLatch(1)
                val cancelled=java.util.concurrent.CountDownLatch(1)
                val adapter=object:BridgeStreamSession.Adapter {
                    override val id="stream-v1"
                    override fun executeFile(input:ByteArray):File {
                        if(input.contentEquals(byteArrayOf(1))) {
                            began.countDown()
                            try { Thread.sleep(60000);error("Cancellation did not reach worker") }
                            catch(e:InterruptedException){cancelled.countDown();throw e}
                        }
                        return File.createTempFile("result-",".bin",streamDir).apply {
                            outputStream().use{out->repeat(68){out.write(ByteArray(256*1024){7})}}
                        }
                    }
                }
                val worker=BridgePeer.Worker(listOf(adapter)){true}
                BridgeWire.listen(pinnedContext(tablet,phonePin),InetSocketAddress(loop,0)).use{server->
                    val address=InetSocketAddress(loop,server.localPort)
                    fun request(payload:ByteArray)=BridgeWire.Message(BridgeWire.Type.STREAM_REQUEST,"streamjob","render",1,adapter.id,payload)
                    val serving=pool.submit{worker.serveOne(BridgeWire.accept(server,phonePin))}
                    val output=BridgeStreamSession.exchange(BridgeWire.connect(pinnedContext(phone,tabletPin),address,tabletPin),
                        request(byteArrayOf()),streamDir,BridgeStreamSession.Cancellation())
                    serving.get(20,TimeUnit.SECONDS)
                    check(output.length()==68L*256*1024);output.delete()
                    val serving2=pool.submit{worker.serveOne(BridgeWire.accept(server,phonePin))}
                    val signal=BridgeStreamSession.Cancellation()
                    val clientPool=Executors.newSingleThreadExecutor()
                    try {
                        val client=clientPool.submit<Boolean>{
                            runCatching{BridgeStreamSession.exchange(BridgeWire.connect(pinnedContext(phone,tabletPin),address,tabletPin),
                                request(byteArrayOf(1)),streamDir,signal)}.isFailure
                        }
                        check(began.await(10,TimeUnit.SECONDS))
                        signal.close()
                        check(cancelled.await(10,TimeUnit.SECONDS))
                        check(client.get(10,TimeUnit.SECONDS))
                        serving2.get(10,TimeUnit.SECONDS)
                    } finally {signal.close();clientPool.shutdownNow()}
                    check(streamDir.listFiles()!!.isEmpty())
                }
                // Independent large input + small output; never allocates input as a ByteArray.
                val uploadSource=File(streamDir,"source.bin").apply {
                    outputStream().use { out->repeat(68){out.write(ByteArray(256*1024){9})} }
                }
                val workerDir=File(streamDir,"worker").apply{mkdirs()}
                val receivedDir=File(streamDir,"client").apply{mkdirs()}
                val upload=object:BridgeStreamSession.UploadAdapter {
                    override val id="test-upload-v1"
                    override fun prepare(metadata:ByteArray):BridgeStreamSession.UploadAdapter.Intake {
                        require(metadata.contentEquals(byteArrayOf(1)))
                        return BridgeStreamSession.UploadAdapter.Intake(workerDir,20L*1024*1024)
                    }
                    override fun executeUploaded(metadata:ByteArray,source:File,progress:(String)->Unit):File {
                        check(source.length()==uploadSource.length())
                        check(BridgeModelManifest.fingerprint(listOf("test"),listOf(BridgeModelManifest.Entry("input",source)))==
                              BridgeModelManifest.fingerprint(listOf("test"),listOf(BridgeModelManifest.Entry("input",uploadSource))))
                        return File.createTempFile("decoded-",".bin",workerDir).apply{writeBytes(byteArrayOf(4,5,6))}
                    }
                }
                val uploadWorker=BridgePeer.Worker(listOf(upload)){true}
                BridgeWire.listen(pinnedContext(tablet,phonePin),InetSocketAddress(loop,0)).use{server->
                    val address=InetSocketAddress(loop,server.localPort)
                    fun request(metadata:ByteArray)=BridgeWire.Message(BridgeWire.Type.UPLOAD_REQUEST,"latent","decode",1,upload.id,metadata)
                    val serving=pool.submit{uploadWorker.serveOne(BridgeWire.accept(server,phonePin))}
                    val result=BridgeStreamSession.exchangeUpload(BridgeWire.connect(pinnedContext(phone,tabletPin),address,tabletPin),
                        request(byteArrayOf(1)),uploadSource,receivedDir,BridgeStreamSession.Cancellation())
                    serving.get(20,TimeUnit.SECONDS)
                    check(result.readBytes().contentEquals(byteArrayOf(4,5,6)));result.delete()
                    check(workerDir.listFiles()!!.isEmpty())
                    val denied=pool.submit{uploadWorker.serveOne(BridgeWire.accept(server,phonePin))}
                    check(runCatching{BridgeStreamSession.exchangeUpload(BridgeWire.connect(pinnedContext(phone,tabletPin),address,tabletPin),
                        request(byteArrayOf(0)),uploadSource,receivedDir,BridgeStreamSession.Cancellation())}.isFailure)
                    denied.get(10,TimeUnit.SECONDS)
                    check(workerDir.listFiles()!!.isEmpty() && receivedDir.listFiles()!!.isEmpty())
                }
            } finally {streamDir.deleteRecursively()}
        } finally { pool.shutdownNow() }
        println("Bridge mutual TLS, job round trip, retries and pin rejection passed")
    }
}
