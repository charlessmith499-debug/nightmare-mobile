"""Stage camera safeguards after the existing H3 AV/ABI 113 integration.

Every replacement must match exactly once; refuse a partially applied integration.
Do not change native ABI, audio windows, or independent reference inputs.
"""
from pathlib import Path
import sys

EDITS = [
  [
    "                \"smooth=2x\".takeIf { smooth },",
    "                \"smooth=2x\".takeIf { smooth },\n                \"h3_follow_policy=5\".takeIf { followPeople },"
  ],
  [
    "            startPng, clipLoras, vaeTile, dir, key, raw, ::unwrap, avReferences, soundtrack,",
    "            startPng, clipLoras, vaeTile, dir, key, raw, ::unwrap, avReferences, soundtrack,\n            guardPair = followPeople && twoPeople, cancelled = cancelled, shotSeedStrategy = shotSeedStrategy,"
  ],
  [
    "        soundtrack: H3Soundtrack?,\n    ): Ops.Clip {",
    "        soundtrack: H3Soundtrack?,\n        guardPair: Boolean = false, cancelled: () -> Boolean = { false },\n        shotSeedStrategy: String = H3ShotSeeds.SEQUENTIAL,\n    ): Ops.Clip {"
  ],
  [
    "                    H3FramingCheck.scan(android, raw, if (twoPeople) 2 else 1, cancelled)",
    "                    H3FramingCheck.scan(android, raw, if (twoPeople) 2 else 1, cancelled,\n                        shotFrames = clipFrames,\n                        recenterShots = if (node.type == H3Node.name && partCount > 1) partPrompts.map { H3FollowPerson.allowsRecentering(it) } else emptyList())"
  ],
  [
    "                framingPlan = scan?.crop",
    "                val shotLocal = node.type == H3Node.name && partCount > 1\n                val directed = if (shotLocal) false else !H3FollowPerson.allowsRecentering(promptText)\n                framingPlan = if (directed) null else scan?.crop"
  ],
  [
    "                    val c = unwrap(\n                        ctx.host.videoAv(\n                            prompt = if (soundtrack != null) H3AudioPrompt.apply(prompts[pi]) else prompts[pi], negative = negative, width = w, height = h, frames = frames, fps = fps,\n                            seed = used + pi,",
    "                    suspend fun renderPart(shotPrompt: String, shotSeed: Long): Ops.Clip = unwrap(\n                        ctx.host.videoAv(\n                            prompt = if (soundtrack != null) H3AudioPrompt.apply(shotPrompt) else shotPrompt, negative = negative, width = w, height = h, frames = frames, fps = fps,\n                            seed = shotSeed,"
  ],
  [
    "                            referenceAudio = soundtrack?.window(pi, frames, fps),\n                        ),\n                        partRaw,\n                    )\n                    ms += c.serverMs",
    "                            referenceAudio = soundtrack?.window(pi, frames, fps),\n                        ),\n                        partRaw,\n                    )\n                    val shotSeed = H3ShotSeeds.seed(used, pi, shotSeedStrategy)\n                    if (node.type == H3Node.name) ctx.say(\"  H3 shot ${pi + 1} seed $shotSeed ($shotSeedStrategy)\")\n                    var c = renderPart(prompts[pi], shotSeed)\n                    // Every shot retains both people; intentional close-ups may crop bodies.\n                    val closeUp = H3FollowPerson.framing(prompts[pi]) == H3FollowPerson.Framing.CLOSE_UP\n                    val app = ctx.android\n                    if (guardPair && app != null) {\n                        var missingSamples = 0\n                        var edgeSamples = 0\n                        var framingEvidence = \"unavailable\"\n                        var firstEvidence = \"unavailable\"\n                        var firstImage = \"not saved\"\n                        fun saveEvidence(attempt: Int): String {\n                            // Failure-only diagnostic contact sheet. Never append to the accepted video.\n                            return try {\n                                val thumbW = 240\n                                val thumbH = (thumbW * h / w).coerceIn(1, 240)\n                                val count = c.frames.coerceAtLeast(1)\n                                val indices = (0 until minOf(12, count)).map { it * (count - 1) / (minOf(12, count) - 1).coerceAtLeast(1) }\n                                val sheet = Bitmap.createBitmap(thumbW * 3, (thumbH + 22) * ((indices.size + 2) / 3) + 44, Bitmap.Config.ARGB_8888)\n                                val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)\n                                try {\n                                    val canvas = android.graphics.Canvas(sheet)\n                                    val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply { color = android.graphics.Color.WHITE; textSize = 14f }\n                                    canvas.drawColor(android.graphics.Color.BLACK)\n                                    canvas.drawText(\"REJECTED - shot ${pi + 1}, attempt $attempt (not accepted output)\", 6f, 18f, paint)\n                                    canvas.drawText(framingEvidence.take(95), 6f, 36f, paint)\n                                    val rgb = ByteArray(w * h * 3)\n                                    val pixels = IntArray(w * h)\n                                    RandomAccessFile(partRaw, \"r\").use { input ->\n                                        for ((j, index) in indices.withIndex()) {\n                                            if (cancelled()) throw kotlinx.coroutines.CancellationException(\"H3 diagnostic cancelled\")\n                                            input.seek(HEADER_BYTES + index.toLong() * rgb.size)\n                                            input.readFully(rgb)\n                                            for (p in pixels.indices) {\n                                                val q = p * 3\n                                                pixels[p] = 0xff000000.toInt() or ((rgb[q].toInt() and 255) shl 16) or ((rgb[q+1].toInt() and 255) shl 8) or (rgb[q+2].toInt() and 255)\n                                            }\n                                            frame.setPixels(pixels, 0, w, 0, 0, w, h)\n                                            val x = (j % 3 * thumbW).toFloat()\n                                            val y = (44 + j / 3 * (thumbH + 22)).toFloat()\n                                            canvas.drawBitmap(frame, null, android.graphics.RectF(x, y, x + thumbW, y + thumbH), paint)\n                                            canvas.drawText(\"Frame $index\", x + 6f, y + thumbH + 16f, paint)\n                                        }\n                                    }\n                                    val name = \"H3-rejected-${System.currentTimeMillis()}-shot${pi + 1}-attempt$attempt.jpg\"\n                                    val values = android.content.ContentValues().apply {\n                                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)\n                                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, \"image/jpeg\")\n                                        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, \"Download/Nightmare/Diagnostics\")\n                                        put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)\n                                    }\n                                    val resolver = app.contentResolver\n                                    val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error(\"diagnostic destination unavailable\")\n                                    try {\n                                        resolver.openOutputStream(uri)?.use { check(sheet.compress(Bitmap.CompressFormat.JPEG, 85, it)) } ?: error(\"diagnostic stream unavailable\")\n                                        values.clear()\n                                        values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)\n                                        check(resolver.update(uri, values, null, null) == 1)\n                                    } catch (e: Exception) {\n                                        runCatching { resolver.delete(uri, null, null) }\n                                        throw e\n                                    }\n                                    ctx.say(\"  Rejected framing diagnostic saved: Download/Nightmare/Diagnostics/$name\")\n                                    name\n                                } finally { sheet.recycle(); frame.recycle() }\n                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }\n                            catch (e: Exception) { ctx.warn(\"Follow the person: diagnostic save failed: ${e.message}\"); \"not saved\" }\n                        }\n                        fun lostFraming(): Boolean {\n                            val scan = try {\n                                H3FramingCheck.scan(app, partRaw, 2, cancelled, closeUp = closeUp, continuation = pi < n - 1)\n                            } catch (e: kotlinx.coroutines.CancellationException) {\n                                throw e\n                            } catch (e: Exception) {\n                                ctx.warn(\"Follow the person: shot check unavailable: \" + (e.message ?: e.javaClass.simpleName))\n                                null\n                            }\n                            if (scan == null) {\n                                ctx.warn(\"Follow the person: shot framing could not be verified\")\n                                return false\n                            }\n                            ctx.say(\"  Follow the person: shot ${pi + 1}, ${if (closeUp) \"close-up\" else \"full-body\"}, ${scan.report.samples} samples, ${scan.report.missing} missing, ${scan.report.edge} near edge, ${scan.overlapUncertain} possible overlap (unverified)\")\n                            missingSamples = scan.report.missing\n                            edgeSamples = scan.report.edge\n                            framingEvidence = \"samples=${scan.report.samples}, missing=$missingSamples, edge=$edgeSamples, overlap=${scan.overlapUncertain}, longestMissing=${scan.report.longestMissingRun}, sustained=${scan.sustainedLoss}, endpoint=${scan.endpoint}\"\n                            if (scan.endpoint == H3FramingCheck.Endpoint.UNCERTAIN) ctx.warn(\"Follow the person: final frame unverified; no corroborating loss in adjacent frames\")\n                            if (scan.endpoint == H3FramingCheck.Endpoint.RISK) ctx.warn(\"Follow the person: unsafe continuation framing at shot end\")\n                            return scan.sustainedLoss || scan.endpoint == H3FramingCheck.Endpoint.RISK\n                        }\n                        if (lostFraming()) {\n                            ctx.warn(\"Follow the person: sustained framing loss in shot ${pi + 1}; retrying this shot once, not the completed shots\")\n                            firstEvidence = framingEvidence\n                            firstImage = saveEvidence(1)\n                            ms += c.serverMs\n                            c.audioPath?.let { File(it).delete() }\n                            partRaw.delete()\n                            File(partRaw.path + \".pcm\").delete()\n                            kotlin.coroutines.coroutineContext[com.abrah.nightmare.bridge.StudioGate]?.checkpoint()\n                            kotlin.coroutines.coroutineContext.ensureActive()\n                            val retryPrompt = H3FollowPerson.retryGuide(prompts[pi], missingSamples, edgeSamples)\n                            val retrySeed = H3ShotSeeds.retry(shotSeed)\n                            ctx.say(\"  H3 shot ${pi + 1} retry seed $retrySeed\")\n                            c = renderPart(retryPrompt, retrySeed)\n                            if (lostFraming()) {\n                                val retryImage = saveEvidence(2)\n                                c.audioPath?.let { File(it).delete() }\n                                throw IllegalStateException(\"Follow the person: shot ${pi + 1} still loses framing after one retry. Earlier completed shots are preserved; no bad continuation was accepted. First: $firstEvidence. Retry: $framingEvidence. Rejected contact sheets in Download/Nightmare/Diagnostics: $firstImage; $retryImage.\")\n                            }\n                        }\n                    }\n                    ms += c.serverMs"
  ],
  [
    "        val partCount = shotPlan?.count ?: if (driving == null && frames > 1) WanParts.countOf(p) else 1",
    "        val partCount = shotPlan?.count ?: if (driving == null && frames > 1) WanParts.countOf(p) else 1\n        val shotSeedStrategy = if (node.type == H3Node.name) H3ShotSeeds.policy(p[H3ShotSeeds.PARAM]) else H3ShotSeeds.SEQUENTIAL"
  ],
  [
    "                \"h3_follow_policy=5\".takeIf { followPeople },",
    "                \"h3_follow_policy=5\".takeIf { followPeople },\n                \"h3_shot_seed=$shotSeedStrategy\".takeIf { partCount > 1 && node.type == H3Node.name && shotSeedStrategy != H3ShotSeeds.SEQUENTIAL },"
  ]
]

def integrate(text):
    for old, new in EDITS:
        if text.count(old) != 1:
            raise ValueError("Camera integration context mismatch: " + old[:160])
        text = text.replace(old, new, 1)
    return text

if __name__ == "__main__":
    root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(".")
    path = root / "app/src/main/java/com/abrah/nightmare/npu/WanVideoNode.kt"
    path.write_text(integrate(path.read_text(encoding="utf-8")), encoding="utf-8")
    for relative, old, new in [
        [
            "app/src/main/java/com/abrah/nightmare/npu/H3Node.kt",
            "        Widget(\"seed\", \"int\", \"0\", hintRes = R.string.hint_seed_clip),",
            "        Widget(\"seed\", \"int\", \"0\", hintRes = R.string.hint_seed_clip),\n        Widget(H3ShotSeeds.PARAM, \"string\", H3ShotSeeds.SEQUENTIAL, options = H3ShotSeeds.OPTIONS,\n            hint = \"Shot seed strategy: Fixed repeats the starting seed, Sequential increments it, Random varies it reproducibly. A failed framing check may retry with an alternate seed.\"),"
        ],
        [
            "app/src/test/java/com/abrah/nightmare/npu/H3NodeTest.kt",
            "H3Node.SOUNDTRACK_WAV) + WanParts.KNOBS,",
            "H3Node.SOUNDTRACK_WAV, H3ShotSeeds.PARAM) + WanParts.KNOBS,"
        ]
    ]:
        target = root / relative
        source = target.read_text(encoding="utf-8")
        if source.count(old) != 1:
            raise ValueError("Shot seed UI integration context mismatch: " + relative)
        target.write_text(source.replace(old, new, 1), encoding="utf-8")

