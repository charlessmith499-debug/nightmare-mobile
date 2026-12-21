"""Stage camera safeguards after the existing H3 AV/ABI 113 integration.

Every replacement must match exactly once; refuse a partially applied integration.
Do not change native ABI, audio windows, or independent reference inputs.
"""
from pathlib import Path
import sys
import textwrap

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
    "                    H3FramingCheck.scan(android, raw, if (twoPeople) 2 else 1, cancelled,\n                        closeUp = node.type == H3Node.name && partCount == 1 && H3FollowPerson.framing(promptText) == H3FollowPerson.Framing.CLOSE_UP,\n                        transitionStart = if (node.type == H3Node.name && partCount == 1) H3FollowPerson.transitionStart(promptText) else null,\n                        shotFrames = clipFrames,\n                        recenterShots = if (node.type == H3Node.name && partCount > 1) partPrompts.map { H3FollowPerson.allowsRecentering(it) } else emptyList())"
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
    "                            referenceAudio = soundtrack?.window(pi, frames, fps),\n                        ),\n                        partRaw,\n                    )\n                    val shotSeed = H3ShotSeeds.seed(used, pi, shotSeedStrategy)\n                    if (node.type == H3Node.name) ctx.say(\"  H3 shot ${pi + 1} seed $shotSeed ($shotSeedStrategy)\")\n                    var c = renderPart(prompts[pi], shotSeed)\n                    // Every shot retains both people; intentional close-ups may crop bodies.\n                    val closeUp = H3FollowPerson.framing(prompts[pi]) == H3FollowPerson.Framing.CLOSE_UP\n                    val app = ctx.android\n                    if (guardPair && app != null) {\n                        var missingSamples = 0\n                        var edgeSamples = 0\n                        var framingEvidence = \"unavailable\"\n                        var firstEvidence = \"unavailable\"\n                        var firstImage = \"not saved\"\n                        fun saveEvidence(attempt: Int): String {\n                            // Failure-only diagnostic contact sheet. Never append to the accepted video.\n                            return try {\n                                val thumbW = 240\n                                val thumbH = (thumbW * h / w).coerceIn(1, 240)\n                                val count = c.frames.coerceAtLeast(1)\n                                val indices = (0 until minOf(12, count)).map { it * (count - 1) / (minOf(12, count) - 1).coerceAtLeast(1) }\n                                val sheet = Bitmap.createBitmap(thumbW * 3, (thumbH + 22) * ((indices.size + 2) / 3) + 44, Bitmap.Config.ARGB_8888)\n                                val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)\n                                try {\n                                    val canvas = android.graphics.Canvas(sheet)\n                                    val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply { color = android.graphics.Color.WHITE; textSize = 14f }\n                                    canvas.drawColor(android.graphics.Color.BLACK)\n                                    canvas.drawText(\"REJECTED - shot ${pi + 1}, attempt $attempt (not accepted output)\", 6f, 18f, paint)\n                                    canvas.drawText(framingEvidence.take(95), 6f, 36f, paint)\n                                    val rgb = ByteArray(w * h * 3)\n                                    val pixels = IntArray(w * h)\n                                    RandomAccessFile(partRaw, \"r\").use { input ->\n                                        for ((j, index) in indices.withIndex()) {\n                                            if (cancelled()) throw kotlinx.coroutines.CancellationException(\"H3 diagnostic cancelled\")\n                                            input.seek(HEADER_BYTES + index.toLong() * rgb.size)\n                                            input.readFully(rgb)\n                                            for (p in pixels.indices) {\n                                                val q = p * 3\n                                                pixels[p] = 0xff000000.toInt() or ((rgb[q].toInt() and 255) shl 16) or ((rgb[q+1].toInt() and 255) shl 8) or (rgb[q+2].toInt() and 255)\n                                            }\n                                            frame.setPixels(pixels, 0, w, 0, 0, w, h)\n                                            val x = (j % 3 * thumbW).toFloat()\n                                            val y = (44 + j / 3 * (thumbH + 22)).toFloat()\n                                            canvas.drawBitmap(frame, null, android.graphics.RectF(x, y, x + thumbW, y + thumbH), paint)\n                                            canvas.drawText(\"Frame $index\", x + 6f, y + thumbH + 16f, paint)\n                                        }\n                                    }\n                                    val name = \"H3-rejected-${System.currentTimeMillis()}-shot${pi + 1}-attempt$attempt.jpg\"\n                                    val values = android.content.ContentValues().apply {\n                                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)\n                                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, \"image/jpeg\")\n                                        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, \"Download/Nightmare/Diagnostics\")\n                                        put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)\n                                    }\n                                    val resolver = app.contentResolver\n                                    val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error(\"diagnostic destination unavailable\")\n                                    try {\n                                        resolver.openOutputStream(uri)?.use { check(sheet.compress(Bitmap.CompressFormat.JPEG, 85, it)) } ?: error(\"diagnostic stream unavailable\")\n                                        values.clear()\n                                        values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)\n                                        check(resolver.update(uri, values, null, null) == 1)\n                                    } catch (e: Exception) {\n                                        runCatching { resolver.delete(uri, null, null) }\n                                        throw e\n                                    }\n                                    ctx.say(\"  Rejected framing diagnostic saved: Download/Nightmare/Diagnostics/$name\")\n                                    name\n                                } finally { sheet.recycle(); frame.recycle() }\n                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }\n                            catch (e: Exception) { ctx.warn(\"Follow the person: diagnostic save failed: ${e.message}\"); \"not saved\" }\n                        }\n                        fun lostFraming(shotPrompt: String): Boolean {\n                            val scan = try {\n                                H3FramingCheck.scan(app, partRaw, 2, cancelled, closeUp = closeUp, continuation = pi < n - 1, transitionStart = H3FollowPerson.transitionStart(shotPrompt))\n                            } catch (e: kotlinx.coroutines.CancellationException) {\n                                throw e\n                            } catch (e: Exception) {\n                                ctx.warn(\"Follow the person: shot check unavailable: \" + (e.message ?: e.javaClass.simpleName))\n                                null\n                            }\n                            if (scan == null) {\n                                ctx.warn(\"Follow the person: shot framing could not be verified\")\n                                return false\n                            }\n                            ctx.say(\"  Follow the person: shot ${pi + 1}, ${if (closeUp) \"close-up\" else \"full-body\"}, ${scan.report.samples} samples, ${scan.report.missing} raw detector count mismatches, ${scan.composition.corroboratedPairs} corroborated pairs, ${scan.report.edge} near edge, ${scan.overlapUncertain} possible overlap (unverified)\")\n                            missingSamples = scan.composition.missingFullBody + scan.composition.unverifiedTight\n                            edgeSamples = scan.composition.unsafeFullBody\n                            framingEvidence = \"samples=${scan.report.samples}, bodyMissing=${scan.report.missing}, edge=${scan.report.edge}, overlap=${scan.overlapUncertain}, longestMissing=${scan.report.longestMissingRun}, sustained=${scan.sustainedLoss}, endpoint=${scan.endpoint}, fullBody=${scan.composition.fullBodySamples}, tight=${scan.composition.tightSamples}, facesVerified=${scan.composition.facesVerified}, wideFallback=${scan.composition.wideFallbacks}, tightUnverified=${scan.composition.unverifiedTight}, safeBottom=${scan.composition.corroboratedBottomMargins}, fullBodyMissing=${scan.composition.missingFullBody}, fullBodyUnsafe=${scan.composition.unsafeFullBody}, corroboratedPairs=${scan.composition.corroboratedPairs}\"\n                            ctx.say(\"  Framing detail: $framingEvidence\")\n                            if (scan.endpoint == H3FramingCheck.Endpoint.UNCERTAIN) ctx.warn(\"Follow the person: final frame unverified; no corroborating loss in adjacent frames\")\n                            if (scan.endpoint == H3FramingCheck.Endpoint.RISK) ctx.warn(\"Follow the person: unsafe continuation framing at shot end\")\n                            val recovery = scan.recovery\n                            if (recovery != null && H3FollowPerson.allowsRecentering(shotPrompt)) {\n                                H3FramingCheck.applyRecovery(partRaw, recovery, cancelled)\n                                // A second lightweight scan is restricted to the rare corrected\n                                // shot, before it can be appended or become a continuation anchor.\n                                val verified = H3FramingCheck.scan(app, partRaw, 2, cancelled, continuation = pi < n - 1)\n                                if (verified != null && !verified.sustainedLoss && verified.endpoint == H3FramingCheck.Endpoint.CLEAR && verified.report.missing == 0 && verified.report.edge == 0) {\n                                    recoveryMarker.writeText(\"verified\")\n                                    ctx.say(\"  Follow the person: recovered shot ${pi + 1} with bounded recentering; join frames unchanged\")\n                                    return false\n                                }\n                                ctx.warn(\"Follow the person: corrected framing not verified; rejecting shot\")\n                                return true\n                            }\n                            return scan.sustainedLoss || scan.endpoint == H3FramingCheck.Endpoint.RISK\n                        }\n                        if (lostFraming(prompts[pi])) {\n                            ctx.warn(\"Follow the person: sustained framing loss in shot ${pi + 1}; retrying this shot once, not the completed shots\")\n                            firstEvidence = framingEvidence\n                            firstImage = saveEvidence(1)\n                            ms += c.serverMs\n                            c.audioPath?.let { File(it).delete() }\n                            partRaw.delete()\n                            File(partRaw.path + \".pcm\").delete()\n                            kotlin.coroutines.coroutineContext[com.abrah.nightmare.bridge.StudioGate]?.checkpoint()\n                            kotlin.coroutines.coroutineContext.ensureActive()\n                            val retryPrompt = H3FollowPerson.retryGuide(prompts[pi], missingSamples, edgeSamples)\n                            val retrySeed = H3ShotSeeds.retry(shotSeed)\n                            ctx.say(\"  H3 shot ${pi + 1} retry seed $retrySeed\")\n                            c = renderPart(retryPrompt, retrySeed)\n                            if (lostFraming(retryPrompt)) {\n                                val retryImage = saveEvidence(2)\n                                c.audioPath?.let { File(it).delete() }\n                                throw IllegalStateException(\"Follow the person: shot ${pi + 1} still loses framing after one retry. Earlier completed shots are preserved; no bad continuation was accepted. First: $firstEvidence. Retry: $framingEvidence. Rejected contact sheets in Download/Nightmare/Diagnostics: $firstImage; $retryImage.\")\n                            }\n                        }\n                    }\n                    ms += c.serverMs"
  ],
  [
    "        val partCount = shotPlan?.count ?: if (driving == null && frames > 1) WanParts.countOf(p) else 1",
    "        val partCount = shotPlan?.count ?: if (driving == null && frames > 1) WanParts.countOf(p) else 1\n        val shotSeedStrategy = if (node.type == H3Node.name) H3ShotSeeds.policy(p[H3ShotSeeds.PARAM]) else H3ShotSeeds.SEQUENTIAL"
  ],
  [
    "                \"h3_follow_policy=5\".takeIf { followPeople },",
    "                \"h3_follow_policy=7\".takeIf { followPeople },\n                \"h3_shot_seed=$shotSeedStrategy\".takeIf { partCount > 1 && node.type == H3Node.name && shotSeedStrategy != H3ShotSeeds.SEQUENTIAL },"
  ],
  ["partPrompts.map { H3FollowPerson.allowsRecentering(it) } else emptyList())","partPrompts.mapIndexed { i, prompt -> H3FollowPerson.allowsRecentering(prompt) && !H3FramingCheck.recoveryMarker(raw, i).isFile } else emptyList())"],
  ["                val partRaw = File(dir, \"wan_${key}_p$pi.nmv\")\n                try {","                val partRaw = File(dir, \"wan_${key}_p$pi.nmv\")\n                val recoveryMarker = H3FramingCheck.recoveryMarker(raw, pi)\n                // Only a resumed, already accepted part may retain its recovery marker.\n                if (guardPair) recoveryMarker.delete()\n                try {"],
  ["            session?.close()\n            raw.delete()","            session?.close()\n            if (followPeople && twoPeople && partCount > 1) {\n                for (i in 0 until partCount) H3FramingCheck.recoveryMarker(raw, i).delete()\n            }\n            raw.delete()"],
  # Use the evidence for this exact attempt, including any corrected pixels.
  ['var firstImage = "not saved"', 'var firstImage = "not saved"\n                        var diagnosticEvidence = emptyMap<Int, H3FramingCheck.Evidence>()'],
  ['val indices = (0 until minOf(12, count)).map { it * (count - 1) / (minOf(12, count) - 1).coerceAtLeast(1) }',
   'val indices = H3FramingCheck.diagnosticIndices(count, diagnosticEvidence)'],
  ['canvas.drawText("Frame $index",', 'canvas.drawText("Frame $index " + (diagnosticEvidence[index]?.name ?: "unsampled"),'],
  ['if (scan == null) {', 'diagnosticEvidence = scan?.diagnosticEvidence.orEmpty()\n                            if (scan == null) {'],
  ['if (verified != null && !verified.sustainedLoss', 'diagnosticEvidence = verified?.diagnosticEvidence.orEmpty()\n                                framingEvidence = "Corrected shot, endpoint=${verified?.endpoint}, loss=${verified?.sustainedLoss}, unresolved=${verified?.unresolved}"\n                                if (verified != null && !verified.sustainedLoss'],
  ["                val report = scan?.report", """                val report = scan?.report
                // Multipart and sequence shots were already checked before commit.
                if (twoPeople && partCount == 1 && sequence == null && !H3FramingCheck.acceptsPair(scan)) {
                    val detail = if (scan == null) "verification unavailable" else
                        "endpoint=${scan.endpoint}, loss=${scan.sustainedLoss}, unresolved=${scan.unresolved}"
                    val diagnostic = saveFramingEvidence(ctx, android, raw, clip.frames, w, h, 0, 1,
                        detail, scan?.diagnosticEvidence.orEmpty(), cancelled)
                    error("Follow the person: single shot withheld ($detail). Diagnostic $diagnostic")
                }"""],
  # A completed checkpoint can go straight to encoding without entering the shot loop.
  ["                    lock.apply(buf.copyOf())\n                }",
   """                    lock.apply(buf.copyOf())
                }
                if (guardPair) {
                    kotlin.coroutines.coroutineContext[com.abrah.nightmare.PartGuard]?.awaitClear()
                    kotlin.coroutines.coroutineContext[com.abrah.nightmare.bridge.StudioGate]?.checkpoint()
                    kotlin.coroutines.coroutineContext.ensureActive()
                    val tight = H3FollowPerson.framing(prompts[resume.first - 1]) == H3FollowPerson.Framing.CLOSE_UP
                    H3FramingCheck.checkRestoredFrame(all, total, buf) {
                        H3FramingCheck.resumeEndpoint(checkNotNull(ctx.android), it, w, h, tight, cancelled)
                    }
                }"""],
  # The aggregate encoder pass only consumes MoveNet crops. Never repeat YuNet there.
  ["shotFrames = clipFrames,", "shotFrames = clipFrames, corroborate = node.type == H3Node.name && partCount == 1 && sequence == null,"],
  ["if (guardPair && app != null) {", 'if (guardPair) {\n                        checkNotNull(app) { "Follow the person: verification context unavailable" }'],
  ['ctx.warn("Follow the person: shot framing could not be verified")\n                                return false',
   'framingEvidence = "verification unavailable"\n                                ctx.warn("Follow the person: shot framing could not be verified")\n                                return true'],
  ["sustained=${scan.sustainedLoss}", "sustained=${scan.sustainedLoss}, unresolved=${scan.unresolved}, yunet=${scan.supplementalSamples}"],
  ["final frame unverified; no corroborating loss in adjacent frames", "final frame unverified; withholding continuation"],
  ["return scan.sustainedLoss || scan.endpoint == H3FramingCheck.Endpoint.RISK",
   "return !H3FramingCheck.acceptsPair(scan)"],
  ["!verified.sustainedLoss && verified.endpoint", "!verified.sustainedLoss && !verified.unresolved && verified.endpoint"],
  ["sustained framing loss in shot", "unsafe or unresolved framing in shot"],
  ["still loses framing after one retry", "remains unsafe or unverified after one retry"],

]

def integrate(text):
    for old, new in EDITS:
        if text.count(old) != 1:
            raise ValueError("Camera integration context mismatch: " + old[:160])
        text = text.replace(old, new, 1)
    # Share the 706 sheet writer between single shots and guarded part retries.
    start = "                        fun saveEvidence(attempt: Int): String {"
    end = "                        fun lostFraming(shotPrompt: String): Boolean {"
    anchor = "    private const val HEADER_BYTES = 20"
    if any(text.count(token) != 1 for token in (start, end, anchor)):
        raise ValueError("Diagnostic writer context mismatch")
    writer = text[text.index(start):text.index(end, text.index(start))]
    if writer.count("c.frames") != 1:
        raise ValueError("Diagnostic frame count mismatch")
    body = textwrap.indent(textwrap.dedent(writer).split("{", 1)[1].replace("c.frames", "frameCount"), "    ")
    method = """    private fun saveFramingEvidence(
        ctx: NodeCtx, app: android.content.Context, partRaw: File, frameCount: Int,
        w: Int, h: Int, pi: Int, attempt: Int, framingEvidence: String,
        diagnosticEvidence: Map<Int,H3FramingCheck.Evidence>, cancelled: () -> Boolean,
    ): String {
        try {
            H3RejectedEnding.capture(app.noBackupFilesDir, partRaw, w, h, frameCount,
                pi + 1, attempt, diagnosticEvidence, cancelled)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ctx.warn("Private ending capture unavailable (" + e.javaClass.simpleName + ")")
        }""" + body
    wrapper = """                        fun saveEvidence(attempt: Int) = saveFramingEvidence(
                            ctx, app, partRaw, c.frames, w, h, pi, attempt, framingEvidence,
                            diagnosticEvidence, cancelled)
"""
    return text.replace(writer, wrapper).replace(anchor, method + "\n" + anchor)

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

