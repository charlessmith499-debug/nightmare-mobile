package com.abrah.nightmare.npu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.abrah.nightmare.H3BundledEngine
import com.abrah.nightmare.NodeCtx
import com.abrah.nightmare.Ops
import com.abrah.nightmare.canvas.DirectorH3WireRequest
import com.abrah.nightmare.canvas.DirectorRenderHeartbeat
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import org.json.JSONObject

/** Exact signed H3 Studio runtime, not the Director ABI113 import ZIP. */
internal object DirectorStudioRuntime {
    const val APPLICATION_ID = "com.abrah.nightmare.h3studioav"
    @Volatile private var verified = false

    private fun hash(stream: InputStream): String = stream.use {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        while (true) {
            val n = it.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
        digest.digest().joinToString("") { b -> "%02x".format(b.toInt() and 255) }
    }

    @Synchronized fun ready(context: Context): Boolean {
        if (context.packageName != APPLICATION_ID) return false
        if (verified) return true
        verified = runCatching {
            val manifest = JSONObject(context.assets.open("director-studio-runtime.json").bufferedReader().use { it.readText() })
            require(manifest.getInt("abi") == 114 && manifest.getString("application_id") == APPLICATION_ID)
            require(H3BundledEngine.available(context))
            val engine = context.assets.open("h3-av-engine/manifest.txt").bufferedReader().use { it.readText() }.trim().split(Regex("\\s+"))
            require(engine.size == 3 && engine[0] == "114" && engine[2] == manifest.getString("engine_sha256"))
            require(hash(context.assets.open("h3-av-engine/libdit_engine.so")) == engine[2])
            val backend = File(context.applicationInfo.nativeLibraryDir, "libstable_diffusion_core.so")
            require(backend.isFile && hash(backend.inputStream()) == manifest.getString("backend_sha256"))
            for (arch in listOf("79", "81")) {
                require(hash(context.assets.open("ditlibs/libggml-htp-v$arch.so")) == manifest.getString("skel_$arch"))
            }
            true
        }.getOrDefault(false)
        return verified
    }
}

/** Pure translation from the authenticated, already validated Director shot to ABI114 role/timing order. */
internal object DirectorStudioContract {
    data class Reference(val subject: Int?, val image: String)
    data class Guide(val frame: Int, val image: String)
    data class Plan(val opening: String, val references: List<Reference>, val guides: List<Guide>, val frames: Int) {
        val compositionOnly: Boolean get() = references.singleOrNull()?.subject == null && references.size == 1
    }

    fun plan(wire: JSONObject): Plan {
        val frames = wire.getInt("frames")
        require(frames >= 3)
        val opening = wire.getString("image")
        val photos = wire.optJSONArray("director_identities")
        val references = (0 until (photos?.length() ?: 0)).map { i ->
            val item = requireNotNull(photos).getJSONObject(i)
            Reference(item.getInt("subject").also { require(it > 0) }, item.getString("image"))
        }
        require(references.size <= 4 && references.map { it.subject }.distinct().size == references.size)
        require(references.zipWithNext().all { (a,b) -> requireNotNull(a.subject) < requireNotNull(b.subject) })
        val timed = wire.getJSONArray("timed_guides")
        require(timed.length() <= 2)
        val cues = (0 until timed.length()).map { i ->
            val item = timed.getJSONObject(i)
            Guide(item.getInt("frame"), item.getString("image"))
        } + Guide(frames - 1, wire.getString("end_image"))
        require(cues.all { it.frame in 1 until frames } && cues.zipWithNext().all { (a,b) -> a.frame < b.frame })
        require((listOf(opening) + references.map { it.image } + cues.map { it.image }).all { it.isNotBlank() })
        // ABI114 requires an untimed reference before timed guides. If there
        // are no character photos, the opening scene is a composition-only
        // reference, never declared to be a character identity.
        return Plan(opening, references.ifEmpty { listOf(Reference(null, opening)) }, cues, frames)
    }
}

/** Single-shot context, scoped only to Director's existing generation owner. */
internal class DirectorStudioShot(
    val prepared: DirectorH3WireRequest.PreparedLiveShot,
    val heartbeat: DirectorRenderHeartbeat,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DirectorStudioShot>
    private val plan = DirectorStudioContract.plan(prepared.wire)
    val identityCount = plan.references.count { it.subject != null }
    val opening: ByteArray = Base64.getDecoder().decode(plan.opening)
    val address: String = MessageDigest.getInstance("SHA-256").digest(prepared.wire.toString().toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    fun prompt(): String = prepared.wire.getString("prompt").let { original ->
        if (!plan.compositionOnly) original else original +
            "\nPicture 1 is only a composition/pose reference, not a character identity. " +
            "Do not reproduce mannequin mesh, joints or diagram markings as a person's appearance."
    }

    fun validate(w: Int, h: Int, frames: Int, fps: Int) {
        require(w == prepared.wire.getInt("width") && h == prepared.wire.getInt("height") &&
            frames == plan.frames && fps == prepared.wire.getInt("fps"))
        require(w in 32..1024 && h in 32..1024)
        require(plan.guides.size * w.toLong() * h + H3ReferenceBudget.totalPixels(w,h) <= 2L * 1024 * 1024) {
            "Director guides exceed H3 Studio's ABI114 reference pixel budget; reduce the resolution or interior guide count."
        }
    }

    private fun decode(encoded: String): Bitmap {
        val bytes = Base64.getDecoder().decode(encoded)
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "Invalid staged Director PNG" }
    }

    fun references(w: Int,h: Int): List<Ops.AvReference> {
        val bitmaps = mutableListOf<Bitmap>()
        try {
            for (ref in plan.references) bitmaps += decode(ref.image)
            val shapes = H3ReferenceBudget.allocate(w, h, plan.references.map { it.subject != null },
                bitmaps.map { H3ReferenceBudget.Shape(it.width,it.height) })
            return bitmaps.mapIndexed { i, src ->
                val shape = shapes[i]
                val scaled = Bitmap.createScaledBitmap(src,shape.width,shape.height,true)
                try {
                    val rgb = ByteArray(shape.width * shape.height * 3)
                    val row = IntArray(shape.width)
                    var offset = 0
                    for (y in 0 until shape.height) {
                        scaled.getPixels(row,0,shape.width,0,y,shape.width,1)
                        for (pixel in row) {
                            rgb[offset++] = (pixel ushr 16).toByte()
                            rgb[offset++] = (pixel ushr 8).toByte()
                            rgb[offset++] = pixel.toByte()
                        }
                    }
                    Ops.AvReference(shape.width,shape.height,rgb)
                } finally { if (scaled !== src) scaled.recycle() }
            }
        } finally { bitmaps.forEach { it.recycle() } }
    }

    fun guidePlan(w: Int, h: Int): H3Guides.Plan {
        val cues = plan.guides.mapIndexed { i,g -> H3Guides.Cue(H3Guides.ports[i],1,g.frame) }
        val images = plan.guides.mapIndexed { i,g ->
            val bitmap = decode(g.image)
            try { H3Guides.ports[i] to H3Guides.pixels(bitmap,w,h) } finally { bitmap.recycle() }
        }.toMap()
        return H3Guides.Plan(cues,images,false)
    }
}
