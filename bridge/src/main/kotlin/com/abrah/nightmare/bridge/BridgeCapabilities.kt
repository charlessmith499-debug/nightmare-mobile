package com.abrah.nightmare.bridge

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Authenticated capability exchange, through the existing pinned TLS worker.
 * Discovery does not advertise private hardware or installed model information. */
internal object BridgeCapabilities {
    const val ADAPTER = "duo.capabilities.v1"
    private const val VERSION = 1
    private const val MAX_ADAPTERS = 128
    private const val MAX_BYTES = 65536
    data class Snapshot(val availableMiB: Long, val totalMiB: Long,
        val thermalReady: Boolean, val freeStorageMiB: Long,
        val adapters: Set<PipelinePlanner.Adapter>)
    private fun validate(s: Snapshot) {
        require(s.totalMiB > 0 && s.availableMiB in 0..s.totalMiB && s.freeStorageMiB >= 0)
        require(s.adapters.size <= MAX_ADAPTERS)
        require(s.adapters.all { it.id.length in 1..128 && it.fingerprint.length in 1..128 })
        require(s.adapters.map { it.id }.toSet().size == s.adapters.size)
    }
    fun encode(s: Snapshot): ByteArray {
        validate(s)
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION); out.writeLong(s.availableMiB); out.writeLong(s.totalMiB)
            out.writeBoolean(s.thermalReady); out.writeLong(s.freeStorageMiB)
            out.writeInt(s.adapters.size)
            for(a in s.adapters.sortedBy { it.id }) {
                out.writeUTF(a.id); out.writeUTF(a.fingerprint); out.writeUTF(a.backend.name)
            }
        }
        return bytes.toByteArray().also { require(it.size <= MAX_BYTES) }
    }
    fun decode(bytes: ByteArray): Snapshot {
        require(bytes.size <= MAX_BYTES)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readInt()==VERSION)
            val available=input.readLong(); val total=input.readLong()
            val ready=input.readBoolean(); val storage=input.readLong()
            val count=input.readInt(); require(count in 0..MAX_ADAPTERS)
            val list=List(count) {
                PipelinePlanner.Adapter(input.readUTF(),input.readUTF(),
                    PipelinePlanner.Backend.valueOf(input.readUTF()))
            }
            require(input.read()==-1 && list.distinct().size==count)
            Snapshot(available,total,ready,storage,list.toSet()).also { validate(it) }
        }
    }
    fun adapter(provider: () -> Snapshot): BridgePeer.Adapter = object : BridgePeer.Adapter {
        override val id = ADAPTER
        override fun execute(input: ByteArray): ByteArray {
            require(input.isEmpty())
            return encode(provider())
        }
    }
    fun plannerDevice(id: String, s: Snapshot) =
        PipelinePlanner.Device(id,s.availableMiB,s.thermalReady,s.adapters)
}
