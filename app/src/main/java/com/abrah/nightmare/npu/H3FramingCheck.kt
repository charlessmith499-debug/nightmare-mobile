package com.abrah.nightmare.npu

import android.content.Context
import android.graphics.Bitmap
import com.abrah.nightmare.pose.PoseModel
import kotlin.math.hypot
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException

/** Low-overhead quality check of generated frames, after diffusion and before encoding.
 * Sampling cannot guarantee visibility between checks or recover missing pixels.
 */
object H3FramingCheck {
    fun sampleIndices(count: Int, fps: Int): List<Int> {
        if (count <= 0) return emptyList()
        val step = (fps / 4).coerceAtLeast(1)
        return ((0 until count step step).toList() + (count - 1)).distinct()
    }

    data class Report(val samples: Int, val missing: Int, val edge: Int, val longestMissingRun: Int)

    data class Sample(val index: Int, val group: FloatArray?, val single: FloatArray? = null,
        val weakPair: FloatArray? = null, val bottomMarginSupported: Boolean = false,
        val facesVisible: Boolean = false, val fullBodyRequired: Boolean = false,
        val wideFallback: Boolean = false,
        val corroboratedPair: FloatArray? = null, val supplemental: Boolean = false)
    data class Crop(val left: Float, val top: Float, val right: Float, val bottom: Float)
    enum class Endpoint { CLEAR, UNCERTAIN, RISK }
    data class CompositionReport(val fullBodySamples: Int = 0, val tightSamples: Int = 0,
        val facesVerified: Int = 0, val wideFallbacks: Int = 0, val unverifiedTight: Int = 0,
        val corroboratedBottomMargins: Int = 0, val missingFullBody: Int = 0,
        val unsafeFullBody: Int = 0, val corroboratedPairs: Int = 0)
    data class Scan(val report: Report, val crop: Plan?, val sustainedLoss: Boolean = false,
        val overlapUncertain: Int = 0, val endpoint: Endpoint = Endpoint.CLEAR,
        val recovery: Plan? = null, val composition: CompositionReport = CompositionReport(),
        val unresolved: Boolean = false, val supplementalSamples: Int = 0,
        val diagnosticEvidence: Map<Int, Evidence> = emptyMap())

    // A failed or unavailable pair check cannot supply a continuation image.
    internal fun acceptsPair(scan: Scan?): Boolean =
        scan != null && !scan.sustainedLoss && !scan.unresolved && scan.endpoint == Endpoint.CLEAR

    // Keep the actual boundaries and spread remaining slots across flagged frames.
    internal fun diagnosticIndices(count: Int, evidence: Map<Int, Evidence>): List<Int> {
        if (count <= 0) return emptyList()
        val limit = minOf(12, count)
        val chosen = sortedSetOf(0, count - 1)
        val flagged = evidence.filter { (index, status) ->
            index in 1 until count - 1 && (status == Evidence.LOSS || status == Evidence.UNCERTAIN)
        }.keys.sorted()
        val slots = minOf(flagged.size, limit - chosen.size)
        repeat(slots) { i ->
            chosen.add(flagged[i * (flagged.size - 1) / (slots - 1).coerceAtLeast(1)])
        }
        while (chosen.size < limit) {
            val gap = chosen.zipWithNext().maxBy { (a,b) -> b - a }
            chosen.add(gap.first + (gap.second - gap.first) / 2)
        }
        return chosen.toList()
    }

    /** Reject repeated evidence of lost framing, not a single uncertain detection.
     * Samples are about 250 ms apart. A bad ending is especially important because
     * Shot Phaser uses that exact last frame to start the next shot.
     */
    private fun farOffCentre(b: FloatArray, w: Int): Boolean {
        val centreX = (b[0] + b[2]) * .5f
        return centreX < .22f * w || centreX > .78f * w
    }

    private fun area(b: FloatArray): Float = (b[2] - b[0]).coerceAtLeast(0f) * (b[3] - b[1]).coerceAtLeast(0f)
    private fun intersection(a: FloatArray, b: FloatArray): Float =
        (minOf(a[2], b[2]) - maxOf(a[0], b[0])).coerceAtLeast(0f) *
            (minOf(a[3], b[3]) - maxOf(a[1], b[1])).coerceAtLeast(0f)

    private fun interior(b: FloatArray, w: Int, h: Int): Boolean =
        !farOffCentre(b, w) && b[0] > .025f * w && b[1] > .025f * h &&
            b[2] < .975f * w && b[3] < .975f * h

    /** A low padded box is not sufficient evidence of lost framing when both
     * ankles of every expected person are confidently inside the image.
     * This is corroboration, not proof that every pixel of a shoe is visible. */
    fun bottomMarginSupported(candidates: List<PoseModel.PersonCandidate>, expected: Int, h: Int): Boolean {
        if (h <= 0 || expected < 1 || candidates.size != expected) return false
        return candidates.all { p ->
            if (p.box[3] < .975f * h) true
            else p.lowestAnkleY.isFinite() && p.lowestAnkleY <= .97f * h &&
                p.lowestAnkleY in (p.box[3] - .10f * h)..p.box[3]
        }
    }

    private fun safeFraming(sample: Sample, w: Int, h: Int): Boolean {
        val b = sample.group ?: sample.corroboratedPair ?: return false
        return !farOffCentre(b, w) && b[0] > .025f * w && b[1] > .025f * h &&
            b[2] < .975f * w && (b[3] < .975f * h || sample.bottomMarginSupported)
    }

    /** A deliberately tight shot is checked using distinct in-frame head evidence,
     * not body box margins. A weak person slot may count only with its own face
     * landmarks; extra strong detections and duplicate heads remain ambiguous. */
    fun facesVisible(candidates: List<PoseModel.PersonCandidate>, expected: Int, w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0 || expected < 1 || candidates.count { it.score >= .2f } > expected) return false
        val heads = candidates.filter { it.score >= .12f }.mapNotNull { p ->
            p.face?.takeIf { f ->
                f.landmarks >= 2 && f.x.isFinite() && f.y.isFinite() && f.span.isFinite() &&
                    f.span >= .008f * minOf(w,h) &&
                    f.x in (.01f*w)..(.99f*w) && f.y in (.01f*h)..(.99f*h)
            }
        }
        if (heads.size != expected) return false
        for (i in heads.indices) for (j in i+1 until heads.size) {
            val a = heads[i]
            val b = heads[j]
            val dx = a.x-b.x
            val dy = a.y-b.y
            val separation = maxOf(.02f*minOf(w,h), .45f*minOf(a.span,b.span))
            if (dx*dx + dy*dy < separation*separation) return false
        }
        return true
    }

    private fun retained(sample: Sample, w: Int, h: Int, closeUp: Boolean): Boolean =
        if (!closeUp || sample.fullBodyRequired) safeFraming(sample,w,h)
        else sample.facesVisible || (sample.wideFallback && safeFraming(sample,w,h))

    fun compositionReport(samples: List<Sample>, w: Int, h: Int, closeUp: Boolean): CompositionReport {
        val full = samples.filter { !closeUp || it.fullBodyRequired }
        val tight = samples.filter { closeUp && !it.fullBodyRequired }
        val faces = tight.count { it.facesVisible }
        val fallback = tight.count { !it.facesVisible && it.wideFallback && safeFraming(it,w,h) }
        val bottom = full.count { it.bottomMarginSupported && ((it.group ?: it.corroboratedPair)?.get(3) ?: 0f) >= .975f*h && safeFraming(it,w,h) }
        return CompositionReport(full.size,tight.size,faces,fallback,tight.size-faces-fallback,bottom,
            full.count { it.group == null && it.corroboratedPair == null },
            full.count { (it.group != null || it.corroboratedPair != null) && !safeFraming(it,w,h) },
            full.count { it.corroboratedPair != null && safeFraming(it,w,h) })
    }

    /** Before the directed transition protect head-to-toe framing. After it
     * begins, a safely framed wide view or distinct faces supports the zoom;
     * the actual last frame still requires facial evidence. */
    fun transitionSample(sample: Sample, frameCount: Int, start: Float?): Sample {
        if (start == null || frameCount < 2 || !start.isFinite() || start !in 0f..1f) return sample
        val progress = sample.index.toFloat() / (frameCount - 1)
        return sample.copy(fullBodyRequired = progress < start,
            wideFallback = progress >= start && sample.index < frameCount - 1)
    }

    /** A weak second candidate is supporting evidence only, never a verified pair.
     * Require one normal-confidence detection, exactly one plausible weak candidate,
     * and distinct torso centres rather than two slots describing the same dancer. */
    fun weakPair(candidates: List<PoseModel.PersonCandidate>, w: Int, h: Int): FloatArray? {
        val strong = candidates.filter { it.score >= .2f }
        val a = strong.singleOrNull() ?: return null
        if (a.torsoJoints < 3 || !interior(a.box, w, h)) return null
        val weak = candidates.filter { b ->
            if (b.score < .12f || b.score >= .2f || b.torsoJoints < 3 || !interior(b.box, w, h)) false
            else {
                val dx = (a.torsoX - b.torsoX) / w
                val dy = (a.torsoY - b.torsoY) / h
                val minWidth = minOf(a.box[2] - a.box[0], b.box[2] - b.box[0])
                val distinct = dx * dx + dy * dy >= .035f * .035f
                val horizontal = kotlin.math.abs(a.torsoX - b.torsoX) >= .20f * minWidth
                val similarScale = area(b.box) in (.35f * area(a.box))..(2.8f * area(a.box))
                distinct && horizontal && similarScale &&
                    intersection(a.box, b.box) < .85f * minOf(area(a.box), area(b.box))
            }
        }.singleOrNull() ?: return null
        return group(listOf(a.box, weak.box), 2)
    }

    /** A low instance score can be caused by mutual occlusion, not missing pixels.
     * Require independent heads, reliable torso landmarks and safe full-body geometry
     * from exactly two existing slots. Do not synthesize a partner from a single box.
     * This evidence can validate retention, but is never used for a corrective crop. */
    fun corroboratedPair(candidates: List<PoseModel.PersonCandidate>, w: Int, h: Int): FloatArray? {
        if (w <= 0 || h <= 0) return null
        val pair = candidates.filter { it.score >= .12f }
        if (pair.size != 2 || pair.count { it.score >= .2f } != 1) return null
        if (pair.any { !it.lowestAnkleY.isFinite() || it.lowestAnkleY !in it.torsoY..(.97f*h) || it.torsoJoints < 3 || !it.torsoX.isFinite() || !it.torsoY.isFinite() }) return null
        if (hypot(pair[0].torsoX-pair[1].torsoX,pair[0].torsoY-pair[1].torsoY) < .035f*minOf(w,h)) return null
        if (!facesVisible(pair, 2, w, h)) return null
        val a = pair[0].box
        val b = pair[1].box
        if (area(a) <= 0f || area(b) <= 0f || area(b) !in (.35f*area(a))..(2.8f*area(a))) return null
        val envelope = group(pair.map { it.box }, 2) ?: return null
        return envelope.takeIf { safeFraming(Sample(0, null,
            bottomMarginSupported = bottomMarginSupported(pair, 2, h), corroboratedPair = it), w, h) }
    }

    internal fun verifiedGroup(strong: List<PoseModel.PersonCandidate>, expected: Int, w: Int, h: Int): FloatArray? {
        val envelope = group(strong.map { it.box },expected) ?: return null
        if (expected == 2) {
            val (a,b) = strong
            // Duplicate MoveNet slots may otherwise authorize an encoder crop.
            if (intersection(a.box,b.box) > .85f*minOf(area(a.box),area(b.box)) &&
                !(hypot(a.torsoX-b.torsoX,a.torsoY-b.torsoY) >= .035f*minOf(w,h)) &&
                !facesVisible(strong,2,w,h)) return null
        }
        return envelope
    }

    /** One extra view of the same frame, never a replacement image or crop source.
     * Keep coordinates in the mirrored view until both poses pass all checks. */
    internal fun mirrorRetention(sample: Sample, original: PoseModel.PersonCandidate,
        mirrored: List<PoseModel.PersonCandidate>, w: Int, h: Int): Sample {
        val head = original.face ?: return sample
        if (sample.group != null || sample.corroboratedPair != null || sample.single == null ||
            !interior(original.box,w,h) || !facesVisible(mirrored,2,w,h) || mirrored.size != 2) return sample
        val (a,b) = mirrored
        if (mirrored.any { p ->
            val height = p.box[3]-p.box[1]
            p.score < .2f || p.torsoJoints != 4 || !interior(p.box,w,h) ||
                p.lowestAnkleY !in (p.box[3]-.15f*height)..minOf(.95f*h,p.box[3]) ||
                p.torsoY !in (p.box[1]+.2f*height)..(p.box[1]+.7f*height) ||
                p.face == null || p.face.y >= p.torsoY
        }) return sample
        val scale = minOf(a.box[3]-a.box[1],b.box[3]-b.box[1])
        if (!(kotlin.math.abs(a.ankleCenterX-b.ankleCenterX) >= .08f*scale) ||
            !(hypot(a.torsoX-b.torsoX,a.torsoY-b.torsoY) >= .1f*scale) ||
            area(a.box) !in (.35f*area(b.box))..(2.8f*area(b.box))) return sample
        if (mirrored.none { p ->
            val f = requireNotNull(p.face)
            hypot(w-f.x-head.x,f.y-head.y) <= .1f*scale &&
                hypot(w-p.torsoX-original.torsoX,p.torsoY-original.torsoY) <= .15f*scale
        }) return sample
        val envelope = group(mirrored.map { it.box },2) ?: return sample
        val mapped = floatArrayOf(w-envelope[2],envelope[1],w-envelope[0],envelope[3])
        return if (interior(mapped,w,h)) sample.copy(corroboratedPair=mapped) else sample
    }

    internal fun supplement(sample: Sample, candidates: List<PoseModel.PersonCandidate>,
        w: Int, h: Int, closeUp: Boolean, detect: () -> List<H3YuNet.Face>?): Sample {
        val tight = closeUp && !sample.fullBodyRequired
        if (candidates.count { it.score >= .2f } > 2) return sample
        if (tight) {
            if (sample.facesVisible || (sample.wideFallback && safeFraming(sample,w,h))) return sample
            return if (detect()?.size == 2) sample.copy(facesVisible=true,supplemental=true) else sample
        }
        if (sample.group != null || sample.corroboratedPair != null) return sample
        // A merged slot can support retention only. Never put this envelope in group.
        if (candidates.size == 1) {
            val p = candidates.single()
            val box = sample.single ?: return sample
            val height = box[3]-box[1]
            val head = p.face ?: return sample
            if (p.score < .4f || p.torsoJoints != 4 || !interior(box,w,h) ||
                height < .45f*h || box[2]-box[0] < .3f*height ||
                p.torsoY !in (box[1]+.2f*height)..(box[1]+.7f*height) ||
                p.lowestAnkleY !in (box[3]-.15f*height)..minOf(box[3],.95f*h) ||
                !(p.ankleSpan >= .06f*height)) return sample
            val pair = detect() ?: return sample
            if (pair.size != 2 || pair.any { f ->
                f.height !in (.065f*height)..(.22f*height) ||
                    f.left < box[0] || f.left+f.width > box[2] ||
                    f.top < box[1] || f.y > box[1]+.30f*height ||
                    f.top+f.height >= p.torsoY
            }) return sample
            val (a,b) = pair
            if (a.height/b.height !in .7f..1.43f ||
                kotlin.math.abs(a.y-b.y) > maxOf(a.height,b.height) ||
                kotlin.math.abs(a.x-b.x) !in (.7f*maxOf(a.width,b.width))..(.35f*height) ||
                pair.none { hypot(head.x-it.x,head.y-it.y) <= it.height*.8f }) return sample
            return sample.copy(corroboratedPair=box,supplemental=true)
        }
        if (candidates.size != 2) return sample
        val (a,b) = candidates
        if (candidates.count { it.score >= .2f } != 1 ||
            candidates.any { it.score < .12f || it.torsoJoints < 3 ||
                it.lowestAnkleY !in it.torsoY..(.97f*h) } ||
            hypot(a.torsoX-b.torsoX,a.torsoY-b.torsoY) < .035f*minOf(w,h)) return sample
        val faces = detect() ?: return sample
        if (faces.size != 2) return sample
        fun fits(p: PoseModel.PersonCandidate, f: H3YuNet.Face): Boolean {
            val box = p.box
            return f.x in box[0]..box[2] && f.y in box[1]..box[3] &&
                f.height in (.05f*(box[3]-box[1]))..(.45f*(box[3]-box[1])) &&
                (p.face == null || hypot(p.face.x-f.x,p.face.y-f.y) <= .75f*f.height)
        }
        if (!(fits(a,faces[0]) && fits(b,faces[1]) || fits(a,faces[1]) && fits(b,faces[0]))) return sample
        val envelope = group(candidates.map { it.box },2) ?: return sample
        if (area(a.box) !in (.35f*area(b.box))..(2.8f*area(b.box))) return sample
        val result = sample.copy(corroboratedPair=envelope, supplemental=true,
            bottomMarginSupported=bottomMarginSupported(candidates,2,h))
        return if (safeFraming(result,w,h) && faces.all { it.top > .025f*h &&
            it.left > .025f*w && it.left+it.width < .975f*w && it.top+it.height < .975f*h }) result else sample
    }

    /** A short merged detection can occur during a close embrace. Only discount it
     * when real two-person detections bracket the gap, the envelopes agree, and
     * the single box covers most of both envelopes. Never infer a boundary frame,
     * and never turn this uncertainty into a verified pair or encoder crop. */
    fun overlapUncertain(samples: List<Sample>, w: Int, h: Int): Set<Int> {
        val uncertain = mutableSetOf<Int>()
        var i = 0
        fun confirmed(s: Sample): FloatArray? = s.group ?: s.corroboratedPair
        while (i < samples.size) {
            if (confirmed(samples[i]) != null) { i++; continue }
            val start = i
            while (i < samples.size && confirmed(samples[i]) == null) i++
            val before = samples.getOrNull(start - 1)?.let(::confirmed) ?: continue
            val after = samples.getOrNull(i)?.let(::confirmed) ?: continue
            if (i - start > 4 || !interior(before, w, h) || !interior(after, w, h)) continue
            val shared = intersection(before, after)
            if (shared < .6f * maxOf(area(before), area(after))) continue
            // Longer gaps require distinct torso evidence on every missing sample;
            // the original merged-box exception remains limited to two samples.
            if ((start until i).all { k ->
                    val weak = samples[k].weakPair
                    val single = samples[k].single
                    val envelope = weak ?: single
                    val minCoverage = if (weak != null) .60f else .75f
                    (weak != null || i - start <= 2) &&
                        envelope != null && interior(envelope, w, h) &&
                        listOf(before, after).all { pair ->
                            val overlap = intersection(envelope, pair)
                            overlap >= minCoverage * area(pair) && overlap >= minCoverage * area(envelope)
                        }
                }) uncertain.addAll(start until i)
        }
        return uncertain
    }

    enum class Evidence { VERIFIED, CORROBORATED, UNCERTAIN, LOSS }

    fun evidence(sample: Sample, w: Int, h: Int, closeUp: Boolean): Evidence {
        if (retained(sample,w,h,closeUp)) {
            return if (sample.supplemental || sample.corroboratedPair != null) Evidence.CORROBORATED
                else Evidence.VERIFIED
        }
        return if ((!closeUp || sample.fullBodyRequired) && sample.group != null) Evidence.LOSS
            else Evidence.UNCERTAIN
    }

    fun endpointStatus(tail: List<Sample>, w: Int, h: Int, closeUp: Boolean): Endpoint {
        val last = tail.lastOrNull() ?: return Endpoint.UNCERTAIN
        return when (evidence(last,w,h,closeUp)) {
            Evidence.LOSS -> Endpoint.RISK
            Evidence.UNCERTAIN -> Endpoint.UNCERTAIN
            else -> Endpoint.CLEAR
        }
    }

    fun sustainedLoss(samples: List<Sample>, w: Int, h: Int, closeUp: Boolean = false): Boolean {
        var run = 0
        for (sample in samples) {
            run = if (evidence(sample,w,h,closeUp) == Evidence.LOSS) run+1 else 0
            if (run >= 3) return true
        }
        return run >= 2
    }

    // Keep 706's conservative retry boundary for unresolved gaps separately.
    fun requiresReview(samples: List<Sample>, w: Int, h: Int, closeUp: Boolean = false): Boolean {
        var run = 0
        val overlap = if (closeUp && samples.none { it.fullBodyRequired }) emptySet() else overlapUncertain(samples, w, h)
        for ((i, sample) in samples.withIndex()) {
            if (i in overlap && (!closeUp || sample.fullBodyRequired)) { run = 0; continue }
            val bad = !retained(sample,w,h,closeUp)
            run = if (bad) run + 1 else 0
            if (run >= 3) return true
        }
        return run >= 2
    }

    /** At most 8% digital zoom. Keep the original shot if any sample is uncertain.
     * Endpoints remain untouched for continuation between independently rendered clips.
     */
    class Plan internal constructor(private val w: Int, private val h: Int,
        private val count: Int, private val step: Int, private val samples: List<Sample>,
        private val segments: List<Pair<IntRange, Plan>> = emptyList()) {
        fun at(frame: Float): Crop {
            if (segments.isNotEmpty()) {
                val segment = segments.firstOrNull { frame >= it.first.first && frame <= it.first.last }
                return segment?.second?.at(frame - segment.first.first) ?: Crop(0f, 0f, w.toFloat(), h.toFloat())
            }
            val i = samples.indexOfLast { it.index <= frame }.coerceAtLeast(0)
            val j = (i + 1).coerceAtMost(samples.lastIndex)
            val a = samples[i]
            val b = samples[j]
            val t = if (a.index == b.index) 0f else ((frame - a.index) / (b.index - a.index)).coerceIn(0f, 1f)
            val ga = a.group!!
            val gb = b.group!!
            val cx = ((ga[0] + ga[2]) * (1f - t) + (gb[0] + gb[2]) * t) / 2f
            val cy = ((ga[1] + ga[3]) * (1f - t) + (gb[1] + gb[3]) * t) / 2f
            val fade = minOf(1f, frame / step, (count - 1 - frame) / step).coerceIn(0f, 1f)
            val cw = w * (1f - .08f * fade)
            val ch = h * (1f - .08f * fade)
            val x = (cx - cw / 2f).coerceIn(0f, w - cw)
            val y = (cy - ch / 2f).coerceIn(0f, h - ch)
            return Crop(x, y, x + cw, y + ch)
        }
    }

    fun plan(w: Int, h: Int, count: Int, fps: Int, samples: List<Sample>): Plan? {
        if (count < 3 || samples.size < 2 || samples.any { it.group == null }) return null
        // Any crop at 8% must retain a safety margin; otherwise do not crop the clip.
        val groups = samples.map { it.group!! }
        if (groups.any { it[0] < .10f * w || it[1] < .10f * h || it[2] > .90f * w || it[3] > .90f * h }) return null
        // Do not rescale when the people are already well centred.
        if (groups.none { kotlin.math.abs((it[0] + it[2]) / 2f - w / 2f) > .08f * w ||
                kotlin.math.abs((it[1] + it[3]) / 2f - h / 2f) > .08f * h }) return null
        return Plan(w, h, count, (fps / 4).coerceAtLeast(1), samples)
    }

    /** Sidecar lives with the resumable raw clip, not the temporary part. */
    fun recoveryMarker(raw: File, shot: Int): File = File(raw.path + ".recovered-" + shot)

    /** Only rescue off-centre but fully present pairs. Verify every sampled box in
     * the proposed output coordinates, and preserve the actual join frames. No
     * crop can recover missing pixels, missing people, or an unsafe endpoint. */
    fun recoveryPlan(w: Int, h: Int, count: Int, fps: Int, samples: List<Sample>): Plan? {
        if (samples.firstOrNull()?.index != 0 || samples.lastOrNull()?.index != count - 1) return null
        if (!sustainedLoss(samples, w, h) || samples.any { it.group == null }) return null
        val p = plan(w, h, count, fps, samples) ?: return null
        for (sample in samples) {
            val b = sample.group ?: return null
            val c = p.at(sample.index.toFloat())
            val cw = c.right - c.left
            val ch = c.bottom - c.top
            val mapped = floatArrayOf((b[0]-c.left)*w/cw, (b[1]-c.top)*h/ch,
                (b[2]-c.left)*w/cw, (b[3]-c.top)*h/ch)
            if (!interior(mapped,w,h)) return null
        }
        return p
    }

    /** Apply an already checked recovery in place to the unaccepted shot only.
     * Reuse two frame-sized bitmaps/buffers; never allocate the entire clip.
     * The exact first/last RGB frames are untouched. Failure aborts this shot. */
    fun applyRecovery(raw: File, p: Plan, cancelled: () -> Boolean) {
        RandomAccessFile(raw, "rw").use { file ->
            val header = ByteArray(20).also { file.readFully(it) }
            check(String(header,0,4,Charsets.US_ASCII) == "NMV1")
            val ints = ByteBuffer.wrap(header,4,16).order(ByteOrder.LITTLE_ENDIAN)
            val w = ints.int
            val h = ints.int
            val count = ints.int
            check(w in 1..4096 && h in 1..4096 && count > 2)
            val rgb = ByteArray(w*h*3)
            check(file.length() >= 20L + count.toLong()*rgb.size)
            val px = IntArray(w*h)
            val src = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            try {
                val dst = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                try {
                    val canvas = android.graphics.Canvas(dst)
                    val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                    for (k in 1 until count-1) {
                        if (cancelled()) throw CancellationException("H3 framing recovery cancelled")
                        val c = p.at(k.toFloat())
                        val offset = 20L + k.toLong()*rgb.size
                        file.seek(offset)
                        file.readFully(rgb)
                        for (i in px.indices) {
                            val j=i*3
                            px[i]=0xff000000.toInt() or ((rgb[j].toInt() and 255) shl 16) or
                                ((rgb[j+1].toInt() and 255) shl 8) or (rgb[j+2].toInt() and 255)
                        }
                        src.setPixels(px,0,w,0,0,w,h)
                        val matrix = android.graphics.Matrix().apply {
                            setTranslate(-c.left,-c.top)
                            postScale(w/(c.right-c.left),h/(c.bottom-c.top))
                        }
                        canvas.drawBitmap(src,matrix,paint)
                        dst.getPixels(px,0,w,0,0,w,h)
                        for (i in px.indices) {
                            val j=i*3
                            rgb[j]=(px[i] shr 16).toByte()
                            rgb[j+1]=(px[i] shr 8).toByte()
                            rgb[j+2]=px[i].toByte()
                        }
                        file.seek(offset)
                        file.write(rgb)
                    }
                    file.fd.sync()
                } finally { dst.recycle() }
            } finally { src.recycle() }
        }
    }

    /** Multipart H3 joins duplicate endpoints. Refuse correction if the actual
     * frame count does not establish the exact shot boundaries. */
    fun shotRanges(count: Int, shotFrames: Int, shots: Int): List<IntRange> {
        if (shotFrames < 2 || shots < 1 || count.toLong() != 1L + shots.toLong() * (shotFrames - 1)) return emptyList()
        return List(shots) { i -> (i * (shotFrames - 1))..((i + 1) * (shotFrames - 1)) }
    }

    fun segmentedPlan(w: Int, h: Int, count: Int, fps: Int, samples: List<Sample>,
        shotFrames: Int, recenterShots: List<Boolean>): Plan? {
        val ranges = shotRanges(count, shotFrames, recenterShots.size)
        if (ranges.isEmpty()) return null
        val segments = ranges.mapIndexedNotNull { i, range ->
            if (!recenterShots[i]) return@mapIndexedNotNull null
            val local = samples.filter { it.index in range }.map { it.copy(index = it.index - range.first) }
            if (local.firstOrNull()?.index != 0 || local.lastOrNull()?.index != shotFrames - 1) return@mapIndexedNotNull null
            plan(w, h, shotFrames, fps, local)?.let { range to it }
        }
        return if (segments.isEmpty()) null else Plan(w, h, count, (fps / 4).coerceAtLeast(1), emptyList(), segments)
    }

    fun group(boxes: List<FloatArray>, expected: Int): FloatArray? {
        // Extra people or missing people are ambiguous: do not guess their identity.
        if (boxes.size != expected || expected < 1) return null
        return floatArrayOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] })
    }

    class Counter(private val expected: Int, private val w: Int, private val h: Int) {
        private var samples = 0
        private var missing = 0
        private var edge = 0
        private var run = 0
        private var longest = 0
        fun add(boxes: List<FloatArray>) {
            samples++
            val selected = boxes.take(expected)
            if (boxes.size != expected) {
                missing++
                run++
                longest = maxOf(longest, run)
            } else run = 0
            if (selected.any { it[0] <= w * .025f || it[1] <= h * .025f ||
                    it[2] >= w * .975f || it[3] >= h * .975f }) edge++
        }
        fun report() = Report(samples, missing, edge, longest)
    }

    /** Read only the last committed frame, even if an interrupted write left a tail. */
    internal fun checkRestoredFrame(raw: RandomAccessFile, total: Int, rgb: ByteArray,
        verify: (ByteArray) -> Endpoint) {
        require(total > 0 && rgb.isNotEmpty())
        raw.seek(20L + (total - 1L) * rgb.size)
        raw.readFully(rgb)
        val status = verify(rgb)
        check(status == Endpoint.CLEAR) {
            "Follow the person: stored continuation is $status. Completed shots retained."
        }
    }

    /** Validate a restored join without changing the saved movie or checkpoint journal. */
    fun resumeEndpoint(context: Context, rgb: ByteArray, w: Int, h: Int, closeUp: Boolean,
        cancelled: () -> Boolean): Endpoint {
        if (cancelled()) throw CancellationException("H3 resume check cancelled")
        require(rgb.size.toLong() == 3L*w*h)
        val frame = File.createTempFile("h3-join-", ".nmv", context.cacheDir)
        try {
            frame.outputStream().use { out ->
                out.write(ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                    .put("NMV1".toByteArray()).putInt(w).putInt(h).putInt(1).putInt(1).array())
                out.write(rgb)
            }
            return scan(context,frame,2,cancelled,closeUp,continuation=true)?.endpoint ?: Endpoint.UNCERTAIN
        } finally {
            frame.delete()
        }
    }

    /** Stream sampled frames through MoveNet. Only eligible gaps use the lazy YuNet session. */
    fun scan(context: Context, raw: File, expected: Int, cancelled: () -> Boolean, closeUp: Boolean = false,
        shotFrames: Int = 0, recenterShots: List<Boolean> = emptyList(), continuation: Boolean = false,
        transitionStart: Float? = null, corroborate: Boolean = true): Scan? {
        if (cancelled()) throw CancellationException("H3 framing check cancelled")
        val detector = PoseModel.open(context) ?: return null
        detector.use { model ->
            RandomAccessFile(raw, "r").use { file ->
                val head = ByteArray(20).also { file.readFully(it) }
                check(String(head, 0, 4, Charsets.US_ASCII) == "NMV1")
                val ints = ByteBuffer.wrap(head, 4, 16).order(ByteOrder.LITTLE_ENDIAN)
                val w = ints.int
                val h = ints.int
                val count = ints.int
                val fps = ints.int
                check(w in 1..4096 && h in 1..4096 && count > 0 && fps > 0)
                val rgb = ByteArray(w * h * 3)
                check(file.length() >= 20L + count.toLong() * rgb.size)
                val px = IntArray(w * h)
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val yunet = H3YuNet(context,cancelled)
                try {
                    val counter = Counter(expected, w, h)
                    val samples = ArrayList<Sample>()
                    val ranges = shotRanges(count, shotFrames, recenterShots.size)
                    val indices = (sampleIndices(count, fps) + ranges.flatMap { listOf(it.first, it.last) }).distinct().sorted()
                    fun readCandidates(k: Int): List<PoseModel.PersonCandidate> {
                        if (cancelled()) throw CancellationException("H3 framing check cancelled")
                        file.seek(20L + k.toLong() * rgb.size)
                        file.readFully(rgb)
                        for (i in px.indices) {
                            val j = i * 3
                            px[i] = 0xff000000.toInt() or ((rgb[j].toInt() and 255) shl 16) or
                                ((rgb[j + 1].toInt() and 255) shl 8) or (rgb[j + 2].toInt() and 255)
                        }
                        bitmap.setPixels(px, 0, w, 0, 0, w, h)
                        return model.personCandidates(bitmap, if (expected == 2 || closeUp) .12f else .2f)
                    }
                    fun sample(k: Int, candidates: List<PoseModel.PersonCandidate>, countSample: Boolean = false): Sample {
                        val strong = candidates.filter { it.score >= .2f }
                        val boxes = strong.map { it.box }
                        if (countSample) counter.add(boxes)
                        val corroborated = if (expected == 2) corroboratedPair(candidates, w, h) else null
                        val marginCandidates = if (corroborated != null) candidates.filter { it.score >= .12f } else strong
                        val sample = Sample(k, verifiedGroup(strong,expected,w,h), if (expected == 2) boxes.singleOrNull() else null,
                            if (expected == 2) weakPair(candidates, w, h) else null,
                            expected == 2 && bottomMarginSupported(marginCandidates, expected, h),
                            closeUp && facesVisible(candidates, expected, w, h), corroboratedPair = corroborated)
                        val phased = if (closeUp) transitionSample(sample, count, transitionStart) else sample
                        if (expected != 2 || !corroborate) return phased
                        val only = candidates.singleOrNull()
                        val mirrorEligible = only != null && phased.single != null && only.face != null &&
                            only.torsoJoints >= 3 && interior(only.box,w,h) && (!closeUp || phased.fullBodyRequired)
                        fun reflectedSample(): Sample {
                            if (cancelled()) throw CancellationException("H3 mirror check cancelled")
                            // Reuse the scratch pixels. readCandidates overwrites them on the next sample.
                            for (row in 0 until h) for (x in 0 until w/2) {
                                val left = row*w+x
                                val right = row*w+w-1-x
                                val tmp = px[left]
                                px[left] = px[right]
                                px[right] = tmp
                            }
                            bitmap.setPixels(px,0,w,0,0,w,h)
                            val reflected = model.personCandidates(bitmap,.12f)
                            if (cancelled()) throw CancellationException("H3 mirror check cancelled")
                            return mirrorRetention(phased,requireNotNull(only),reflected,w,h)
                        }
                        // At joins prefer two independent pose slots over merged evidence.
                        // YuNet still reads the original RGB if the reflected view fails.
                        val boundary = k == 0 || k == count-1
                        if (boundary && mirrorEligible) {
                            val reflected = reflectedSample()
                            if (reflected.corroboratedPair != null) return reflected
                        }
                        val result = supplement(phased,candidates,w,h,closeUp) {
                            val merged = only != null && (!closeUp || phased.fullBodyRequired)
                            yunet.pair(rgb,w,h,merged,only?.wrists.orEmpty())
                        }
                        // A failed YuNet attempt must not suppress the independent
                        // mirrored MoveNet view. This matters during tango embraces:
                        // a single merged pose can hide the second dancer from both
                        // the normal detector and YuNet while the mirrored view
                        // still resolves two independently supported bodies.
                        if (!boundary && mirrorEligible && result.corroboratedPair == null) {
                            val reflected = reflectedSample()
                            if (reflected.corroboratedPair != null) return reflected
                        }
                        return result
                    }
                    for (k in indices) samples.add(sample(k, readCandidates(k), countSample = true))
                    if (cancelled()) throw CancellationException("H3 framing check cancelled")
                    val endpoint = if (continuation || closeUp || (expected == 2 && corroborate))
                        endpointStatus(samples,w,h,closeUp) else Endpoint.CLEAR
                    val crop = when {
                        closeUp -> null
                        recenterShots.isNotEmpty() -> segmentedPlan(w, h, count, fps, samples, shotFrames, recenterShots)
                        else -> plan(w, h, count, fps, samples)
                    }
                    val loss = sustainedLoss(samples, w, h, closeUp)
                    val recovery = if (expected == 2 && loss && !closeUp && endpoint == Endpoint.CLEAR && recenterShots.isEmpty())
                        recoveryPlan(w,h,count,fps,samples) else null
                    return Scan(counter.report(), crop, loss,
                        if (closeUp) 0 else overlapUncertain(samples, w, h).size, endpoint, recovery,
                        compositionReport(samples,w,h,closeUp),
                        !loss && requiresReview(samples,w,h,closeUp), samples.count { it.supplemental },
                        if (expected == 2 && corroborate) samples.associate { it.index to evidence(it,w,h,closeUp) }
                        else emptyMap())
                } finally { bitmap.recycle(); yunet.close() }
            }
        }
    }
}
