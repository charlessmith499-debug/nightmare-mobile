package com.abrah.nightmare.bridge

import java.io.DataInputStream
import java.io.DataOutputStream
import javax.net.ssl.SSLSocket

/** One request per connection, one bounded artifact per request. Worker mode must
 * call serveOne only after explicit opt-in and transport pin verification. */
internal object BridgePeer {
    interface Adapter {
        val id: String // versioned identifier includes model/runtime compatibility
        fun execute(input: ByteArray): ByteArray
    }

    class Worker(adapters: List<Adapter>, private val ready: () -> Boolean) {
        private val registered = adapters.associateBy { it.id }
        init { require(registered.size == adapters.size) }

        @Synchronized fun serveOne(socket: SSLSocket) {
            socket.use {
                val input = DataInputStream(it.inputStream)
                val output = DataOutputStream(it.outputStream)
                val request = BridgeWire.read(input)
                val adapter = registered[request.adapter]
                if(request.type==BridgeWire.Type.UPLOAD_REQUEST) {
                    if(adapter is BridgeStreamSession.UploadAdapter && ready()) {
                        BridgeStreamSession.serveUpload(it,request,adapter,ready)
                    } else BridgeWire.write(output,request.copy(type=BridgeWire.Type.ERROR,payload=byteArrayOf()))
                    return
                }
                if(request.type==BridgeWire.Type.STREAM_REQUEST) {
                    if(adapter is BridgeStreamSession.Adapter && ready()) {
                        BridgeStreamSession.serve(it,request,adapter)
                    } else BridgeWire.write(output,request.copy(type=BridgeWire.Type.ERROR,payload=byteArrayOf()))
                    return
                }
                require(request.type == BridgeWire.Type.REQUEST)
                val result = if (adapter == null || (request.adapter != BridgeCapabilities.ADAPTER && !ready())) {
                    request.copy(type = BridgeWire.Type.ERROR, payload = byteArrayOf())
                } else try {
                    val bytes = adapter.execute(request.payload)
                    require(bytes.size <= BridgeWire.MAX_PAYLOAD)
                    request.copy(type = BridgeWire.Type.RESULT, payload = bytes)
                } catch (e: Exception) {
                    request.copy(type = BridgeWire.Type.ERROR, payload = byteArrayOf())
                }
                BridgeWire.write(output, result)
            }
        }
    }

    /** Only current attempts can be committed; retry invalidates earlier responses. */
    class Leases {
        private data class Key(val job: String, val stage: String)
        private data class State(val attempt: Long, val adapter: String, var finished: Boolean)
        private val active = mutableMapOf<Key, State>()
        @Synchronized fun issue(job: String, stage: String, adapter: String,
            payload: ByteArray): BridgeWire.Message {
            val key = Key(job, stage)
            val prior = active[key]
            require(prior?.finished != true) { "Stage already committed" }
            require(prior == null || prior.adapter == adapter)
            val attempt = Math.addExact(prior?.attempt ?: 0L, 1L)
            active[key] = State(attempt, adapter, false)
            return BridgeWire.Message(BridgeWire.Type.REQUEST, job, stage, attempt, adapter, payload.copyOf())
        }
        @Synchronized fun commit(result: BridgeWire.Message): Boolean {
            val state = active[Key(result.job, result.stage)] ?: return false
            if (state.finished || state.attempt != result.attempt ||
                state.adapter != result.adapter || result.type != BridgeWire.Type.RESULT) return false
            state.finished = true
            return true
        }
    }

    fun exchange(socket: SSLSocket, request: BridgeWire.Message): BridgeWire.Message =
        socket.use {
            require(request.type == BridgeWire.Type.REQUEST)
            BridgeWire.write(DataOutputStream(it.outputStream), request)
            val response = BridgeWire.read(DataInputStream(it.inputStream))
            require((response.type == BridgeWire.Type.RESULT || response.type == BridgeWire.Type.ERROR) && response.job == request.job &&
                response.stage == request.stage && response.attempt == request.attempt &&
                response.adapter == request.adapter) { "Response does not match request" }
            response
        }
}
