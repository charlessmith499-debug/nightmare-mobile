package com.abrah.nightmare.npu

import android.content.Context
import android.net.Uri
import com.abrah.nightmare.canvas.LoadedWorkflow
import com.abrah.nightmare.canvas.workflowFromJson
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Private, opt-in project ZIP import. Ordinary PNG/JSON imports fall through unchanged.
 * Build a trusted graph, never execute arbitrary configuration from the archive.
 */
internal object DirectorProjectStore {
    const val PROJECT_PARAM = "director_project_id"
    const val MAX_ARCHIVE_BYTES = 1_100_000_000L
    private val idPattern = Regex("director-[0-9a-f-]{36}")
    data class Installed(val bundle: DirectorShotBundle, val root: File)
    private fun projectRoot(ctx: Context) = File(ctx.noBackupFilesDir, "director-projects").apply {
        check(isDirectory || mkdirs()) { "Unable to create private Director storage." }
    }

    fun tryImport(ctx: Context, uri: Uri): LoadedWorkflow? {
        val zip = ctx.contentResolver.openInputStream(uri)?.use {
            val signature = ByteArray(4)
            var offset = 0
            while (offset < 4) { val n = it.read(signature, offset, 4 - offset); if (n < 0) break; offset += n }
            offset == 4 && signature.contentEquals(byteArrayOf(80,75,3,4))
        } ?: false
        if (!zip) return null
        val parent = projectRoot(ctx)
        val pending = File(parent, ".incoming-${UUID.randomUUID()}.zip")
        var installed: File? = null
        var committed = false
        try {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                pending.outputStream().buffered().use { out ->
                    val buf = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ARCHIVE_BYTES) throw IOException("Director archive is too large.")
                        out.write(buf, 0, n)
                    }
                }
            } ?: throw IOException("Unable to read that ZIP.")
            // Only recognize the new profile. An existing, unrelated ZIP import route can still handle its own bundle.
            val director = java.util.zip.ZipFile(pending).use { z ->
                val e = z.getEntry("Metadata/manifest.json") ?: return@use false
                if (e.size !in 1..(1024L * 1024)) return@use false
                val metadata = z.getInputStream(e).use { source ->
                    val buffer = ByteArray(e.size.toInt())
                    java.io.DataInputStream(source).readFully(buffer)
                    if (source.read() != -1) throw IOException("Invalid Director manifest size")
                    buffer.decodeToString()
                }
                JSONObject(metadata).optString("profile") == DirectorShotBundle.PROFILE
            }
            if (!director) return null
            val bundle = DirectorShotBundle.read(pending)
            val root = bundle.materialize(parent)
            installed = root
            check(pending.renameTo(File(root, "source.zip"))) { "Unable to retain the Director project for resume." }
            val flow = buildGraph(bundle, root)
            committed = true
            return flow
        } finally {
            pending.delete()
            if (!committed) installed?.deleteRecursively()
        }
    }

    fun open(ctx: Context, id: String): Installed {
        require(idPattern.matches(id)) { "Invalid private Director project ID." }
        val parent = projectRoot(ctx).canonicalFile
        val root = File(parent, id).canonicalFile
        require(root.parentFile == parent && root.isDirectory) { "Director project is unavailable; import it again." }
        val archive = File(root,"source.zip")
        val bundle=DirectorShotBundle.read(archive)
        bundle.verifyMaterialized(root)
        return Installed(bundle, root)
    }

    private fun buildGraph(bundle: DirectorShotBundle, root: File): LoadedWorkflow {
        val nodes = JSONArray()
        val wires = JSONObject()
        fun node(id: String, type: String, x: Int, y: Int, params: JSONObject, inputs: JSONObject = JSONObject()) {
            nodes.put(JSONObject().put("id",id).put("type",type).put("x",x).put("y",y).put("params",params).put("inputs",inputs))
        }
        val identities = linkedMapOf<String, String>()
        for (shot in bundle.shots) for (pose in shot.poses) for (actor in pose.actors) {
            val old = identities[actor.id]
            if (old.isNullOrEmpty() && actor.reference.isNotEmpty()) identities[actor.id] = actor.reference
            else if (actor.id !in identities) identities[actor.id] = ""
            else require(actor.reference.isEmpty() || old == actor.reference) { "Different references assigned to one Director actor." }
        }
        val ports = listOf("reference","reference_character_2")
        identities.values.take(2).forEachIndexed { index, path ->
            val port = ports[index]
            if (path.isNotEmpty()) {
                node(port,"core.image",0,index*300,JSONObject().put("uri",File(root,path).absolutePath))
                wires.put(port,"$port:image")
            }
        }
        val environment = bundle.shots.first().poses.first().environment
        if (environment.isNotEmpty()) {
            node("reference_environment","core.image",0,600,JSONObject().put("uri",File(root,environment).absolutePath))
            wires.put("reference_environment","reference_environment:image")
        }
        // Do NOT wire Director pose image as a legacy visual identity/picture. Timed-guide provider owns it.
        node("description","core.prompt",0,900,JSONObject().put("prompt",bundle.masterPrompt).put("negative",""))
        wires.put("prompt","description:prompt")
        val settings = JSONObject().put(PROJECT_PARAM,root.name).put("seconds","2.3").put("width","640").put("height","480")
        if (bundle.soundtrack.isNotEmpty()) settings.put("soundtrack_wav",File(root,bundle.soundtrack).absolutePath)
        node("render","h3.sample",650,160,settings,wires)
        node("output","core.output",1100,160,JSONObject(),JSONObject().put("media","render:video"))
        return workflowFromJson(JSONObject().put("format",2).put("nodes",nodes).put("requires",JSONArray()).toString()).let { loaded ->
            val notes = mutableListOf("Director: ${bundle.shots.size} shots, ${bundle.shots.sumOf { it.poses.size }} pose states.")
            if (bundle.missingGuides.isNotEmpty()) notes += "Some pose guide renders are missing; export them from Director before full-pose render."
            if (identities.size > 2) notes += "H3 currently has two character reference ports; resolve additional identities before rendering."
            if (identities.values.any { it.isEmpty() }) notes += "Assign any missing character reference photos in the H3 graph."
            if (bundle.shots.any { it.handoff == DirectorShotBundle.Handoff.NEW_SCENE }) notes += "Scene cuts are saved; automatic scene-group rendering requires further integration."
            loaded.copy(notes = loaded.notes + notes)
        }
    }
}
