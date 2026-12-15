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
    "                            referenceAudio = soundtrack?.window(pi, frames, fps),\n                        ),\n                        partRaw,\n                    )\n                    val shotSeed = H3ShotSeeds.seed(used, pi, shotSeedStrategy)\n                    if (node.type == H3Node.name) ctx.say(\"  H3 shot ${pi + 1} seed $shotSeed ($shotSeedStrategy)\")\n                    var c = renderPart(prompts[pi], shotSeed)\n                    // Every shot retains both people; intentional close-ups may crop bodies.\n                    val closeUp = H3FollowPerson.framing(prompts[pi]) == H3FollowPerson.Framing.CLOSE_UP\n                    val app = ctx.android\n                    if (guardPair && app != null) {\n                        var missingSamples = 0\n                        var edgeSamples = 0\n                        fun lostFraming(): Boolean {\n                            val scan = try {\n                                H3FramingCheck.scan(app, partRaw, 2, cancelled, closeUp = closeUp, continuation = pi < n - 1)\n                            } catch (e: kotlinx.coroutines.CancellationException) {\n                                throw e\n                            } catch (e: Exception) {\n                                ctx.warn(\"Follow the person: shot check unavailable: \" + (e.message ?: e.javaClass.simpleName))\n                                null\n                            }\n                            if (scan == null) {\n                                ctx.warn(\"Follow the person: shot framing could not be verified\")\n                                return false\n                            }\n                            ctx.say(\"  Follow the person: shot ${pi + 1}, ${if (closeUp) \"close-up\" else \"full-body\"}, ${scan.report.samples} samples, ${scan.report.missing} missing, ${scan.report.edge} near edge, ${scan.overlapUncertain} possible overlap (unverified)\")\n                            missingSamples = scan.report.missing\n                            edgeSamples = scan.report.edge\n                            if (scan.endpoint == H3FramingCheck.Endpoint.UNCERTAIN) ctx.warn(\"Follow the person: final frame unverified; no corroborating loss in adjacent frames\")\n                            if (scan.endpoint == H3FramingCheck.Endpoint.RISK) ctx.warn(\"Follow the person: unsafe continuation framing at shot end\")\n                            return scan.sustainedLoss || scan.endpoint == H3FramingCheck.Endpoint.RISK\n                        }\n                        if (lostFraming()) {\n                            ctx.warn(\"Follow the person: sustained framing loss in shot ${pi + 1}; retrying this shot once, not the completed shots\")\n                            ms += c.serverMs\n                            c.audioPath?.let { File(it).delete() }\n                            partRaw.delete()\n                            File(partRaw.path + \".pcm\").delete()\n                            kotlin.coroutines.coroutineContext[com.abrah.nightmare.bridge.StudioGate]?.checkpoint()\n                            kotlin.coroutines.coroutineContext.ensureActive()\n                            val retryPrompt = H3FollowPerson.retryGuide(prompts[pi], missingSamples, edgeSamples)\n                            val retrySeed = H3ShotSeeds.retry(shotSeed)\n                            ctx.say(\"  H3 shot ${pi + 1} retry seed $retrySeed\")\n                            c = renderPart(retryPrompt, retrySeed)\n                            if (lostFraming()) {\n                                c.audioPath?.let { File(it).delete() }\n                                throw IllegalStateException(\"Follow the person: shot ${pi + 1} still loses framing after one retry. Earlier completed shots are preserved; no bad continuation was accepted.\")\n                            }\n                        }\n                    }\n                    ms += c.serverMs"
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

