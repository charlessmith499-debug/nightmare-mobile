package com.abrah.nightmare.npu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.abrah.nightmare.H3BundledEngine
import com.abrah.nightmare.NodeCtx
import com.abrah.nightmare.Ops
import com.abrah.nightmare.canvas.DirectorH3WireRequest
import com.abrah.nightmare.canvas.DirectorRenderHeartbeat
import com.abrah.nightmare.canvas.DirectorMediaTransfer
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import org.json.JSONObject

/** Exact signed H3 Studio runtime, not the Director ABI113 import ZIP. */
internal object DirectorStudioRuntime {
    const val APPLICATION_ID = "com.abrah.nightmare.h3studioav"
    @Volatile private var verifiedAbi = 0
    @Volatile private var verifiedPair = ""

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
        if (verifiedAbi != 0) return true
        verifiedAbi = runCatching {
            val manifest = JSONObject(context.assets.open("director-studio-runtime.json").bufferedReader().use { it.readText() })
            val abi = manifest.getInt("abi")
            require(abi in 114..115 && manifest.getString("application_id") == APPLICATION_ID)
            require(H3BundledEngine.available(context))
            val engine = context.assets.open("h3-av-engine/manifest.txt").bufferedReader().use { it.readText() }.trim().split(Regex("\\s+"))
            require(engine.size == 3 && engine[0] == abi.toString() && engine[2] == manifest.getString("engine_sha256"))
            require(hash(context.assets.open("h3-av-engine/libdit_engine.so")) == engine[2])
            val backend = File(context.applicationInfo.nativeLibraryDir, "libstable_diffusion_core.so")
            require(backend.isFile && hash(backend.inputStream()) == manifest.getString("backend_sha256"))
            for (arch in listOf("79", "81")) {
                require(hash(context.assets.open("ditlibs/libggml-htp-v$arch.so")) == manifest.getString("skel_$arch"))
            }
            if (abi == 115) {
                require(manifest.getLong("native_run") == 52783084688L)
                require(manifest.getString("native_source") == "dbf678834431ef13f6ac67030cf4f50473f9fc45")
                require(manifest.getString("engine_sha256") == "5348cd3ed703727aebb47b2accf266f335b727b41b0eabf06f6b602ed7978429")
                require(manifest.getString("backend_sha256") == "eb469dc56d62e41e95b061d241ebb1d4d5e38d905e2fb97a89f98ac549593197")
            }
            verifiedPair = manifest.getString("engine_sha256")
            abi
        }.getOrDefault(0)
        return verifiedAbi != 0
    }
    fun abi(context: Context): Int = if (ready(context)) verifiedAbi else 0
    fun pair(context: Context): String = if (ready(context)) verifiedPair else ""
}

/** Pure translation from the authenticated, already validated Director shot to ABI114 role/timing order. */
internal object DirectorStudioContract {
    data class Reference(val subject: Int?, val image: String,
                         val role: String = "identity", val label: String = "")
    data class Guide(val frame: Int, val image: String)
    data class Plan(val opening: String, val references: List<Reference>, val guides: List<Guide>, val frames: Int) {
        val compositionOnly: Boolean get() = references.singleOrNull()?.subject == null && references.size == 1
    }

    fun plan(wire: JSONObject, extras: List<DirectorH3WireRequest.StudioReference> = emptyList()): Plan {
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
        val primary = references.ifEmpty { listOf(Reference(null, opening, "composition", "opening composition")) }
        require(primary.size + extras.size <= 4)
        val auxiliary = extras.map { ref ->
            require(ref.role in setOf("prop","environment","actor_view","opening_pose") &&
                ref.label.isNotBlank() && ref.image.isNotBlank())
            Reference(null, ref.image, ref.role, ref.label)
        }
        return Plan(opening, primary + auxiliary, cues, frames)
    }

    /** Picture identifiers match the real independent native reference list.
     * Timed guide offsets never consume picture numbers. Preserve the user's
     * retention, action, dialogue and music sections rather than replace them. */
    fun prompt(original: String, plan: Plan): String {
        val guidance = plan.references.mapIndexedNotNull { index, ref ->
            val picture = "Picture ${index + 1}"
            when(ref.role) {
                "identity" -> "$picture is the primary identity of S${requireNotNull(ref.subject)}; preserve that actor and distinguish them from every other subject."
                "composition" -> "$picture is only a composition/pose reference, not a character identity."
                "prop" -> "$picture is an object appearance reference for ${ref.label}. Use only that object's appearance; follow the authored poses for contact and visibility."
                "environment" -> "$picture is an environment reference for ${ref.label}. Use the setting and lighting, not people in the photograph."
                "actor_view" -> "$picture is an additional identity view of ${ref.label}. Do not introduce a new person or change the authored wardrobe."
                "opening_pose" -> "$picture is the ${ref.label}. Use body and object placement only, not character identity; preserve the actual preceding shot's continuity."
                else -> error("Unrecognized Director reference role")
            }
        }
        val block = (listOf("Use the following actual picture-role binding for this shot. Pasted picture numbers from earlier workflow text describe the original intent only; pose-guide references in that text refer to the authored poses, not to other numbered identity or scene pictures.") + guidance + "Timed guide images establish the authored scene, framing, poses and contacts at their specified local video frames; they are not extra people or independent identity pictures. Do not reproduce mannequin mesh, joints or diagram markings as a person's appearance. Match the authored movement and wardrobe between the guides.").joinToString("\n")
        val marker = "\n\ndetailed_description:"
        return if (marker in original) original.replaceFirst(marker, "\n$block$marker")
            else "$original\n$block"
    }
}

/** Single-shot context, scoped only to Director's existing generation owner. */
internal class DirectorStudioShot(
    val prepared: DirectorH3WireRequest.PreparedLiveShot,
    val heartbeat: DirectorRenderHeartbeat,
    private val abi: Int = 114,
    private val pair: String = "",
    private val prior: DirectorMediaTransfer.PriorTail? = null,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DirectorStudioShot>
    private val plan = DirectorStudioContract.plan(prepared.wire, prepared.studioReferences)
    private val w = prepared.wire.getInt("width")
    private val h = prepared.wire.getInt("height")
    private val fps = prepared.wire.getInt("fps")
    private val eligible = abi == 115 && w in 32..1024 && h in 32..1024 &&
        w % 32 == 0 && h % 32 == 0 && fps == 24 &&
        plan.frames >= 5 && (plan.frames-5) % 17 == 0
    private fun shot(width: Int,height: Int,frames: Int,rate: Int,cut: Boolean) =
        H3ContinuationPolicy.Shot(width,height,rate,frames,true,true,cut,true)

    // Prefer the shortest supported overlap, keeping more of each authored
    // shot. A guide inside the held interval cannot be honored by the sampler;
    // in that case keep its timing and use the existing RGB opening path.
    val overlap: Int = if (!eligible || prior == null) 0 else {
        val old = prior.tail
        val decision = H3ContinuationPolicy.decide(
            shot(old.width,old.height,old.frames,old.fps,false),
            shot(w,h,plan.frames,fps,prepared.snapshot.getJSONObject("shot").getString("transition") == "cut"),
            H3ContinuationPolicy.NativeCapability(abi,true,true,true,true), true)
        if (decision.enabled && old.pair == pair && plan.guides.all { it.frame >= 5 }) 5 else 0
    }
    private var input: File? = null
    private var output: File? = null
    private var accepted = false
    val identityCount = plan.references.count { it.subject != null }
    val opening: ByteArray = Base64.getDecoder().decode(plan.opening)
    val address: String = MessageDigest.getInstance("SHA-256").apply {
        update((prepared.wire.toString() + if (abi == 115) "|abi=$abi|overlap=$overlap|" +
            (if (overlap > 0) prior?.clipHash.orEmpty() else "") else "").toByteArray(Charsets.UTF_8))
        // Bind the exact added independent images and roles to the native
        // request address, not just the timed pose and primary identity wire.
        for (ref in prepared.studioReferences) {
            update(ref.role.toByteArray(Charsets.UTF_8)); update(0.toByte())
            update(ref.label.toByteArray(Charsets.UTF_8)); update(0.toByte())
            update(ref.image.toByteArray(Charsets.US_ASCII)); update(0.toByte())
        }
    }.digest().joinToString("") { "%02x".format(it.toInt() and 255) }

    fun openingForRender(): ByteArray? = if (overlap > 0) null else opening

    // The backend only accepts app-owned basenames next to its NMV1 output.
    // The continuation checkpoint never enters the tablet wire or user prompt.
    fun appendCheckpoint(body: JSONObject, raw: String, start: ByteArray?) {
        if (!eligible) return
        check(input == null && output == null) { "Director native checkpoint request repeated" }
        val parent = requireNotNull(File(raw).absoluteFile.parentFile).canonicalFile
        require(parent.isDirectory)
        fun fresh() = File(parent,"h3-held-${UUID.randomUUID()}.nmh3").also { check(!it.exists()) }
        output = fresh()
        body.put("keep_latents",requireNotNull(output).name)
        if (overlap > 0) {
            require(start == null)
            val source = requireNotNull(prior).tail.file
            input = fresh()
            source.inputStream().use { src ->
                requireNotNull(input).outputStream().use { dest -> src.copyTo(dest); dest.fd.sync() }
            }
            body.put("continue_latents",requireNotNull(input).name).put("continue_frames",overlap)
        }
    }

    fun confirmCheckpoint(complete: JSONObject) {
        val kept = output ?: return
        check(complete.optString("kept_latents") == kept.name && kept.isFile && kept.length() in 37..(128L * 1024 * 1024)) {
            "ABI115 did not return its exact native checkpoint"
        }
        accepted = true
    }

    fun nativeTail(): DirectorMediaTransfer.NativeTail? {
        val kept = output ?: return null
        check(accepted) { "Cannot retain unconfirmed ABI115 checkpoint" }
        return DirectorMediaTransfer.NativeTail(kept,pair,w,h,plan.frames,fps,overlap,
            if (overlap > 0) requireNotNull(prior).clipHash else "")
    }

    fun cleanCheckpoint() {
        input?.delete()
        output?.let {
            it.delete()
            File(it.path + ".pending").delete()
            File(it.path + ".pending.part").delete()
        }
    }

    fun prompt(): String = DirectorStudioContract.prompt(prepared.wire.getString("prompt"), plan)

    fun guidanceReport(): List<String> = listOf(
        "Director: ${identityCount} character identity picture(s), ${prepared.studioReferences.size} additional scene picture(s), ${plan.guides.size} timed pose guide(s)."
    ) + prepared.guidanceWarnings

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
