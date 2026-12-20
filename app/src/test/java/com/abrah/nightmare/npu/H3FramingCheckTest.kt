package com.abrah.nightmare.npu

import org.junit.Assert.*
import org.junit.Test

class H3FramingCheckTest {
    @Test fun samplingIncludesEndsWithoutFullRateInference() {
        assertEquals(listOf(0,6,12,18,21), H3FramingCheck.sampleIndices(22,24))
        assertEquals(11, H3FramingCheck.sampleIndices(56,24).size)
        assertEquals(listOf(0), H3FramingCheck.sampleIndices(1,24))
    }
    @Test fun repeatedSpinOutReturnAndLiftKeepVerifiedJoinButRejectMissingPartner() {
        val pair = floatArrayOf(155f,38f,490f,344f)
        val overlap = floatArrayOf(195f,40f,440f,342f)
        val single = floatArrayOf(205f,42f,330f,340f)
        fun good(i: Int) = H3FramingCheck.Sample(i*6,pair)
        fun occluded(i: Int) = H3FramingCheck.Sample(i*6,null,single,overlap)
        // Three outward turns, three return turns, then a rotating lift.
        // Each brief overlap is bracketed by independently verified pairs.
        val turns = listOf(good(0),occluded(1),good(2),occluded(3),good(4),
            occluded(5),good(6),occluded(7),good(8),occluded(9),good(10),
            occluded(11),good(12),occluded(13),good(14))
        assertFalse(H3FramingCheck.requiresReview(turns,640,384))
        assertEquals(H3FramingCheck.Endpoint.CLEAR,
            H3FramingCheck.endpointStatus(turns.takeLast(3),640,384,false))
        assertNull(H3FramingCheck.plan(640,384,85,24,turns))
        // A real missing partner or an unverified final join must not be accepted.
        val missing = turns.toMutableList().apply {
            this[11] = H3FramingCheck.Sample(66,null,single)
            this[12] = H3FramingCheck.Sample(72,null,single)
        }
        assertTrue(H3FramingCheck.requiresReview(missing,640,384))
        val badJoin = turns.dropLast(1) + occluded(14)
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,
            H3FramingCheck.endpointStatus(badJoin.takeLast(3),640,384,false))
    }

    @Test fun corroboratedPairAnchorsBriefMergedDetection() {
        val pair = floatArrayOf(200f,40f,440f,340f)
        val merged = floatArrayOf(210f,45f,430f,335f)
        val samples = listOf(
            H3FramingCheck.Sample(0,null,corroboratedPair=pair),
            H3FramingCheck.Sample(6,null,merged),
            H3FramingCheck.Sample(12,null,merged),
            H3FramingCheck.Sample(18,null,corroboratedPair=pair))
        assertEquals(setOf(1,2),H3FramingCheck.overlapUncertain(samples,640,384))
        assertFalse(H3FramingCheck.requiresReview(samples,640,384))
        assertEquals(H3FramingCheck.Endpoint.CLEAR,H3FramingCheck.endpointStatus(samples.takeLast(2),640,384,false))
        assertTrue(H3FramingCheck.requiresReview(samples.dropLast(1),640,384))
    }

    @Test fun flagsMissingPartnerAndEdge() {
        val c = H3FramingCheck.Counter(2, 640, 384)
        val left = floatArrayOf(100f,40f,260f,340f)
        val right = floatArrayOf(280f,40f,460f,340f)
        c.add(listOf(left,right))
        c.add(listOf(left))
        c.add(emptyList())
        c.add(listOf(left,floatArrayOf(500f,30f,639f,340f)))
        assertEquals(H3FramingCheck.Report(4,2,1,2), c.report())
    }

    @Test fun recenterKeepsEndpointsAndRefusesUncertainFrames() {
        val left = floatArrayOf(80f,60f,280f,300f)
        val right = floatArrayOf(150f,60f,350f,300f)
        val samples = listOf(H3FramingCheck.Sample(0,left),
            H3FramingCheck.Sample(6,right), H3FramingCheck.Sample(12,right))
        val plan = requireNotNull(H3FramingCheck.plan(640,384,13,24,samples))
        assertEquals(H3FramingCheck.Crop(0f,0f,640f,384f), plan.at(0f))
        assertEquals(H3FramingCheck.Crop(0f,0f,640f,384f), plan.at(12f))
        val middle = plan.at(6f)
        assertTrue(middle.right - middle.left < 640f)
        assertTrue(middle.left <= right[0] && middle.right >= right[2])
        assertNull(H3FramingCheck.plan(640,384,13,24,samples.toMutableList().apply {
            this[1] = H3FramingCheck.Sample(6,null)
        }))
        assertNull(H3FramingCheck.group(listOf(left),2))
        assertNull(H3FramingCheck.group(listOf(left,right,left),2))
    }
    @Test fun shotLocalCropProtectsLaterDirectedZoomAndAllJoinFrames() {
        val shifted = floatArrayOf(90f,60f,290f,300f)
        val good = floatArrayOf(170f,60f,470f,300f)
        val samples = listOf(0,6,12,18,24).map { frame ->
            H3FramingCheck.Sample(frame, if (frame == 6) shifted else good)
        }
        val plan = requireNotNull(H3FramingCheck.segmentedPlan(640,384,25,24,samples,13,listOf(true,false)))
        val whole = H3FramingCheck.Crop(0f,0f,640f,384f)
        assertEquals(whole,plan.at(0f))
        assertTrue(plan.at(6f).right - plan.at(6f).left < 640f)
        assertEquals(whole,plan.at(12f))
        assertEquals(whole,plan.at(12.5f))
        assertEquals(whole,plan.at(18f))
        assertEquals(whole,plan.at(24f))
        assertNull(H3FramingCheck.segmentedPlan(640,384,24,24,samples,13,listOf(true,false)))
        assertNull(H3FramingCheck.segmentedPlan(640,384,25,24,samples.filter { it.index != 12 },13,listOf(true,false)))
        assertNull(H3FramingCheck.segmentedPlan(640,384,25,24,samples,13,listOf(false,false)))
    }

    @Test fun sustainedLossChecksShotBoundaryAndToleratesOneMiss() {
        val good = floatArrayOf(100f,40f,460f,340f)
        val edge = floatArrayOf(100f,40f,639f,340f)
        fun lost(vararg groups: FloatArray?) = H3FramingCheck.requiresReview(
            groups.mapIndexed { i, b -> H3FramingCheck.Sample(i * 6,b) },640,384)
        assertFalse(lost(good,null,good))
        assertFalse(lost(good,null))
        assertFalse(lost(edge,edge,good))
        assertTrue(lost(good,null,null))
        assertTrue(lost(good,edge,edge))
        assertTrue(lost(good,null,edge,null,good))
        assertFalse(lost(good,good,good))
    }
    @Test fun briefMergedDetectionIsUncertainNotVerifiedOrCropped() {
        val group = floatArrayOf(200f,40f,440f,340f)
        val merged = floatArrayOf(210f,45f,430f,335f)
        val samples = listOf(H3FramingCheck.Sample(0,group),
            H3FramingCheck.Sample(6,null,merged), H3FramingCheck.Sample(12,null,merged),
            H3FramingCheck.Sample(18,group))
        assertEquals(setOf(1,2), H3FramingCheck.overlapUncertain(samples,640,384))
        assertFalse(H3FramingCheck.requiresReview(samples,640,384))
        assertNull(H3FramingCheck.plan(640,384,19,24,samples))
        assertTrue(H3FramingCheck.requiresReview(samples.dropLast(1),640,384))
        assertFalse(H3FramingCheck.requiresReview(samples.drop(1),640,384)) // two initial misses alone are not sustained
        assertTrue(H3FramingCheck.overlapUncertain(samples.drop(1),640,384).isEmpty())
    }

    @Test fun missingPartnerOrExtendedGapIsNotTreatedAsOverlap() {
        val pair = floatArrayOf(180f,40f,460f,340f)
        val one = floatArrayOf(180f,40f,300f,340f)
        val good = H3FramingCheck.Sample(0,pair)
        val missing = listOf(good, H3FramingCheck.Sample(6,null,one),
            H3FramingCheck.Sample(12,null,one), H3FramingCheck.Sample(18,null,one),
            H3FramingCheck.Sample(24,pair))
        assertTrue(H3FramingCheck.overlapUncertain(missing,640,384).isEmpty())
        assertTrue(H3FramingCheck.requiresReview(missing,640,384))
        val longMerged = missing.map { if (it.group == null) it.copy(single = pair) else it }
        assertTrue(H3FramingCheck.overlapUncertain(longMerged,640,384).isEmpty())
        assertTrue(H3FramingCheck.requiresReview(longMerged,640,384))
        val counter = H3FramingCheck.Counter(2,640,384)
        counter.add(listOf(pair,one,one))
        assertEquals(1,counter.report().missing)
    }

    @Test fun continuationChecksActualEndpointWithoutGuessingOrReplacingFrames() {
        val good = floatArrayOf(100f,40f,460f,340f)
        val edge = floatArrayOf(450f,40f,639f,340f)
        fun status(vararg boxes: FloatArray?, close: Boolean = false) =
            H3FramingCheck.endpointStatus(boxes.mapIndexed { i,b -> H3FramingCheck.Sample(i,b,facesVisible=close && b!=null) },640,384,close)
        assertEquals(H3FramingCheck.Endpoint.CLEAR,status(null,good,good))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,status(good,good,null))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,status(good,null,null))
        assertEquals(H3FramingCheck.Endpoint.RISK,status(good,good,edge))
        assertEquals(H3FramingCheck.Endpoint.CLEAR,status(good,good,edge,close = true))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,status(good,null,null,close = true))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,status(null))
    }

    @Test fun closeUpAllowsBodyCropButStillChecksBothPeople() {
        val edge = floatArrayOf(0f,0f,640f,384f)
        val good = (0..3).map { H3FramingCheck.Sample(it * 6,edge,facesVisible=true) }
        assertTrue(H3FramingCheck.sustainedLoss(good,640,384))
        assertFalse(H3FramingCheck.sustainedLoss(good,640,384,closeUp = true))
        val missing = good.take(2) + listOf(H3FramingCheck.Sample(12,null),H3FramingCheck.Sample(18,null))
        assertTrue(H3FramingCheck.requiresReview(missing,640,384,closeUp = true))
    }
    @Test fun catchesSidewaysDriftBeforeEitherDancerLeavesFrame() {
        val good = floatArrayOf(100f,40f,460f,340f)
        val left = floatArrayOf(25f,40f,225f,340f)
        val right = floatArrayOf(415f,40f,615f,340f)
        val wide = floatArrayOf(25f,40f,615f,340f)
        fun lost(vararg b: FloatArray?, close: Boolean = false) = H3FramingCheck.requiresReview(
            b.mapIndexed { i,v -> H3FramingCheck.Sample(i * 6,v,facesVisible=close && v!=null) },640,384,close)
        assertFalse(lost(wide,good,good))
        assertFalse(lost(good,left,good))
        assertTrue(lost(good,left,left))
        assertTrue(lost(good,right,right,right,good))
        assertFalse(lost(good,left,left,close = true))
        assertTrue(lost(good,null,null,close = true))
    }

    @Test fun weakPartnerRequiresDistinctTorsoAndDoesNotAcceptExtraPeople() {
        fun candidate(box: FloatArray, score: Float, x: Float, y: Float = 150f, joints: Int = 4) =
            com.abrah.nightmare.pose.PoseModel.PersonCandidate(box, score, x, y, joints)
        val left = floatArrayOf(180f,40f,330f,340f)
        val right = floatArrayOf(275f,40f,440f,340f)
        val a = candidate(left,.8f,245f)
        val b = candidate(right,.16f,350f)
        assertArrayEquals(floatArrayOf(180f,40f,440f,340f),
            requireNotNull(H3FramingCheck.weakPair(listOf(a,b),640,384)),0f)
        assertNull(H3FramingCheck.weakPair(listOf(a,b.copy(torsoX=247f)),640,384))
        assertNull(H3FramingCheck.weakPair(listOf(a,b.copy(torsoJoints=2)),640,384))
        assertNull(H3FramingCheck.weakPair(listOf(a,b.copy(score=.1f)),640,384))
        assertNull(H3FramingCheck.weakPair(listOf(a,b,b.copy(score=.18f)),640,384))
        assertNull(H3FramingCheck.weakPair(listOf(a,b,b.copy(score=.5f)),640,384))
    }

    @Test fun weakEvidenceBridgesOnlyShortBracketedOverlapAndNeverCertifiesAnEndpoint() {
        val group = floatArrayOf(180f,40f,440f,340f)
        val single = floatArrayOf(180f,40f,330f,340f)
        val start = H3FramingCheck.Sample(0,group)
        val gap = (1..4).map { H3FramingCheck.Sample(it*6,null,single,group) }
        val end = H3FramingCheck.Sample(30,group)
        val samples = listOf(start) + gap + end
        assertEquals(setOf(1,2,3,4),H3FramingCheck.overlapUncertain(samples,640,384))
        assertFalse(H3FramingCheck.requiresReview(samples,640,384))
        assertNull(H3FramingCheck.plan(640,384,31,24,samples))
        assertTrue(H3FramingCheck.requiresReview(samples.dropLast(1),640,384))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(gap.takeLast(3),640,384,false))
        val interrupted = samples.toMutableList().apply { this[2] = this[2].copy(weakPair=null) }
        assertTrue(H3FramingCheck.requiresReview(interrupted,640,384))
        val longer = listOf(start) + gap + H3FramingCheck.Sample(30,null,single,group) + H3FramingCheck.Sample(36,group)
        assertTrue(H3FramingCheck.requiresReview(longer,640,384))
    }

    @Test fun recoveryOnlyCorrectsSmallInteriorDriftWithSafeEndpoints() {
        val center = floatArrayOf(180f,50f,460f,330f)
        val left = floatArrayOf(70f,50f,202f,330f)
        val samples = listOf(center,left,left,left,center).mapIndexed { i,b ->
            H3FramingCheck.Sample(i*6,b)
        }
        val p = requireNotNull(H3FramingCheck.recoveryPlan(640,384,25,24,samples))
        val original = H3FramingCheck.Crop(0f,0f,640f,384f)
        assertEquals(original,p.at(0f))
        assertEquals(original,p.at(24f))
        assertTrue(p.at(6f).right-p.at(6f).left < 640f)
        assertNull(H3FramingCheck.recoveryPlan(640,384,25,24,samples.map {
            if (it.index==12) it.copy(group=null) else it
        }))
        assertNull(H3FramingCheck.recoveryPlan(640,384,25,24,samples.map {
            if (it.index==12) it.copy(group=floatArrayOf(0f,50f,130f,330f)) else it
        }))
        assertNull(H3FramingCheck.recoveryPlan(640,384,25,24,samples.map {
            if (it.index==24) it.copy(group=left) else it
        }))
        assertNull(H3FramingCheck.recoveryPlan(640,384,25,24,samples.map {
            if (it.index in 6..18) it.copy(group=floatArrayOf(65f,50f,175f,330f)) else it
        }))
    }

    @Test fun visibleAnklesCanCorroborateLowBoxWithoutRelaxingSideDrift() {
        val edge = floatArrayOf(20f,40f,620f,383f)
        fun candidate(box: FloatArray, ankle: Float) =
            com.abrah.nightmare.pose.PoseModel.PersonCandidate(box,.8f,200f,180f,4,ankle)
        val a = candidate(floatArrayOf(20f,40f,160f,383f),365f)
        val b = candidate(floatArrayOf(480f,40f,620f,383f),368f)
        assertTrue(H3FramingCheck.bottomMarginSupported(listOf(a,b),2,384))
        assertFalse(H3FramingCheck.bottomMarginSupported(listOf(a,b.copy(lowestAnkleY=Float.NaN)),2,384))
        assertFalse(H3FramingCheck.bottomMarginSupported(listOf(a,b.copy(lowestAnkleY=380f)),2,384))
        assertFalse(H3FramingCheck.bottomMarginSupported(listOf(a),2,384))
        assertFalse(H3FramingCheck.bottomMarginSupported(listOf(a,b,b),2,384))
        val samples = (0..10).map { H3FramingCheck.Sample(it*5,edge,bottomMarginSupported=true) }
        assertFalse(H3FramingCheck.sustainedLoss(samples,640,384))
        assertEquals(H3FramingCheck.Endpoint.CLEAR,H3FramingCheck.endpointStatus(samples.takeLast(3),640,384,false))
        assertNull(H3FramingCheck.plan(640,384,51,24,samples))
        val unverified = samples.map { it.copy(bottomMarginSupported=false) }
        assertTrue(H3FramingCheck.sustainedLoss(unverified,640,384))
        assertEquals(H3FramingCheck.Endpoint.RISK,H3FramingCheck.endpointStatus(unverified,640,384,false))
        val drift = samples.map { it.copy(group=floatArrayOf(0f,40f,220f,383f)) }
        assertTrue(H3FramingCheck.sustainedLoss(drift,640,384))
        assertEquals(H3FramingCheck.Endpoint.RISK,H3FramingCheck.endpointStatus(drift,640,384,false))
        val missing = samples.map { it.copy(group=null) }
        assertTrue(H3FramingCheck.requiresReview(missing,640,384))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(missing,640,384,false))
    }

    @Test fun closeUpUsesDistinctFacialLandmarksEvenWithoutTwoStrongBodyBoxes() {
        fun person(x: Float, score: Float = .8f) =
            com.abrah.nightmare.pose.PoseModel.PersonCandidate(floatArrayOf(0f,0f,640f,384f),
                score,Float.NaN,Float.NaN,0,face=com.abrah.nightmare.pose.PoseModel.FaceEvidence(x,120f,55f,3))
        val a=person(260f)
        val b=person(345f,.15f)
        assertTrue(H3FramingCheck.facesVisible(listOf(a,b),2,640,384))
        assertFalse(H3FramingCheck.facesVisible(listOf(a,person(265f,.15f)),2,640,384))
        assertFalse(H3FramingCheck.facesVisible(listOf(a),2,640,384))
        assertFalse(H3FramingCheck.facesVisible(listOf(a,person(639f)),2,640,384))
        assertFalse(H3FramingCheck.facesVisible(listOf(a,b.copy(face=null)),2,640,384))
        assertFalse(H3FramingCheck.facesVisible(listOf(a,b,person(500f)),2,640,384))
        assertTrue(H3FramingCheck.facesVisible(listOf(a),1,640,384))
        val tight=(0..3).map { H3FramingCheck.Sample(it*6,null,facesVisible=true) }
        assertFalse(H3FramingCheck.sustainedLoss(tight,640,384,closeUp=true))
        assertEquals(H3FramingCheck.Endpoint.CLEAR,H3FramingCheck.endpointStatus(tight,640,384,true))
        assertTrue(H3FramingCheck.requiresReview(tight,640,384))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(tight.dropLast(1)+tight.last().copy(facesVisible=false),640,384,true))
        val lost=tight.take(2)+tight.takeLast(2).map { it.copy(facesVisible=false) }
        assertTrue(H3FramingCheck.requiresReview(lost,640,384,closeUp=true))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(lost,640,384,true))
        val boxesOnly=tight.map { it.copy(group=floatArrayOf(0f,0f,640f,384f),facesVisible=false) }
        assertTrue(H3FramingCheck.requiresReview(boxesOnly,640,384,closeUp=true))
    }

    @Test fun timedZoomPreservesWideOpeningAndRequiresFacesAtFinish() {
        val wide=floatArrayOf(50f,40f,590f,340f)
        val cropped=floatArrayOf(0f,0f,640f,384f)
        fun phased(index: Int, b: FloatArray?, faces: Boolean) =
            H3FramingCheck.transitionSample(H3FramingCheck.Sample(index,b,facesVisible=faces),25,.5f)
        val good=listOf(phased(0,wide,false),phased(6,wide,false),
            phased(12,wide,false),phased(18,cropped,true),phased(24,null,true))
        assertFalse(H3FramingCheck.sustainedLoss(good,640,384,true))
        assertEquals(H3FramingCheck.Endpoint.CLEAR,H3FramingCheck.endpointStatus(good.takeLast(3),640,384,true))
        val early=listOf(phased(0,cropped,true),phased(3,cropped,true),phased(6,cropped,true))+good.drop(2)
        assertTrue(H3FramingCheck.sustainedLoss(early,640,384,true))
        val late=good.take(3)+listOf(phased(18,cropped,false),phased(24,cropped,false))
        assertTrue(H3FramingCheck.requiresReview(late,640,384,true))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(late.takeLast(3),640,384,true))
        val finishWide=good.dropLast(1)+phased(24,wide,false)
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(finishWide.takeLast(3),640,384,true))
    }

    @Test fun compositionDiagnosticsSeparateMissingBodiesFromVisibleFaces() {
        val wide=floatArrayOf(50f,40f,590f,383f)
        val supported=H3FramingCheck.Sample(0,wide,bottomMarginSupported=true,fullBodyRequired=true)
        val transition=H3FramingCheck.Sample(6,wide,bottomMarginSupported=true,wideFallback=true)
        val faceOnly=H3FramingCheck.Sample(12,null,facesVisible=true)
        val unverified=H3FramingCheck.Sample(18,null)
        assertEquals(H3FramingCheck.CompositionReport(1,3,1,1,1,1),
            H3FramingCheck.compositionReport(listOf(supported,transition,faceOnly,unverified),640,384,true))
        assertEquals(H3FramingCheck.CompositionReport(1,0,0,0,0,1),
            H3FramingCheck.compositionReport(listOf(supported),640,384,false))
        val missingFull=H3FramingCheck.Sample(3,null,fullBodyRequired=true)
        val unsafeFull=H3FramingCheck.Sample(4,floatArrayOf(0f,40f,590f,340f),fullBodyRequired=true)
        val report=H3FramingCheck.compositionReport(listOf(supported,missingFull,unsafeFull,faceOnly),640,384,true)
        assertEquals(1,report.missingFullBody)
        assertEquals(1,report.unsafeFullBody)
        assertEquals(0,report.unverifiedTight)
        assertEquals(1,report.facesVerified)
    }

    @Test fun corroboratedOccludedPairCanRetainSafeEndpointWithoutEnablingCrop() {
        fun person(box: FloatArray, score: Float, x: Float, ankle: Float = 365f) =
            com.abrah.nightmare.pose.PoseModel.PersonCandidate(box,score,x,180f,3,ankle,
                com.abrah.nightmare.pose.PoseModel.FaceEvidence(x,70f,22f,3))
        val a = person(floatArrayOf(215f,35f,345f,383f),.8f,270f)
        val b = person(floatArrayOf(255f,35f,395f,383f),.16f,320f)
        val pair = requireNotNull(H3FramingCheck.corroboratedPair(listOf(a,b),640,384))
        val samples = (0..10).map { H3FramingCheck.Sample(it*5,null,a.box,
            bottomMarginSupported=true,corroboratedPair=pair) }
        assertFalse(H3FramingCheck.sustainedLoss(samples,640,384))
        assertEquals(H3FramingCheck.Endpoint.CLEAR,H3FramingCheck.endpointStatus(samples.takeLast(3),640,384,false))
        assertNull(H3FramingCheck.plan(640,384,51,24,samples))
        assertEquals(11,H3FramingCheck.compositionReport(samples,640,384,false).corroboratedPairs)
        assertNull(H3FramingCheck.corroboratedPair(listOf(a),640,384))
        assertNull(H3FramingCheck.corroboratedPair(listOf(a,b,b),640,384))
        assertNull(H3FramingCheck.corroboratedPair(listOf(a,b.copy(face=a.face)),640,384))
        assertNull(H3FramingCheck.corroboratedPair(listOf(a,b.copy(torsoJoints=2)),640,384))
        assertNull(H3FramingCheck.corroboratedPair(listOf(a,b.copy(lowestAnkleY=380f)),640,384))
        val left = person(floatArrayOf(0f,35f,130f,383f),.8f,45f)
        val leftWeak = person(floatArrayOf(35f,35f,170f,383f),.16f,90f)
        assertNull(H3FramingCheck.corroboratedPair(listOf(left,leftWeak),640,384))
        val missing = samples.map { it.copy(corroboratedPair=null) }
        assertTrue(H3FramingCheck.requiresReview(missing,640,384))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(missing.takeLast(3),640,384,false))
    }

    @Test fun repeatedMissesBlockAcceptanceWithoutProvingLoss() {
        val missing = List(5) { H3FramingCheck.Sample(it,null) }
        assertTrue(H3FramingCheck.requiresReview(missing,640,384))
        assertFalse(H3FramingCheck.sustainedLoss(missing,640,384))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(missing,640,384,false))
        for (box in listOf(floatArrayOf(100f,0f,450f,355f),floatArrayOf(100f,40f,450f,384f),
            floatArrayOf(20f,40f,190f,345f))) {
            val unsafe = missing.map { it.copy(group=box) }
            assertTrue(H3FramingCheck.sustainedLoss(unsafe,640,384))
            assertEquals(H3FramingCheck.Endpoint.RISK,H3FramingCheck.endpointStatus(unsafe,640,384,false))
        }
    }

    private val faces = listOf(H3YuNet.Face(240f,50f,30f,40f,.9f),H3YuNet.Face(310f,55f,30f,40f,.9f))

    @Test fun crossScaleRequiresTwoDistinctInteriorFaces() {
        val shifted = faces.map { it.copy(left=it.left+3) }.reversed()
        assertEquals(faces,H3YuNet.match(faces,shifted,640,384))
        assertNull(H3YuNet.match(faces,shifted+faces.first(),640,384))
        assertNull(H3YuNet.match(faces,faces.take(1),640,384))
        assertNull(H3YuNet.match(faces,faces.map { it.copy(left=it.left+15) },640,384))
        val duplicate = List(2) { faces.first() }
        assertNull(H3YuNet.match(duplicate,duplicate,640,384))
        val clipped = faces.map { it.copy(top=-1f) }
        assertNull(H3YuNet.match(clipped,clipped,640,384))
        assertTrue(faces.first().overlaps(shifted.last()))
        assertFalse(faces.first().overlaps(faces.last()))
    }

    @Test fun conditionalFaceEvidenceCannotCreateBodiesOrCrops() {
        val a = com.abrah.nightmare.pose.PoseModel.PersonCandidate(
            floatArrayOf(185f,30f,360f,365f),.7f,250f,170f,4,350f)
        val b = a.copy(score=.16f,torsoX=320f,box=floatArrayOf(245f,30f,440f,365f))
        val missing = H3FramingCheck.Sample(12,null)
        val strong = listOf(a,b.copy(score=.7f))
        val group = requireNotNull(H3FramingCheck.verifiedGroup(strong,2,640,384))
        assertNull(H3FramingCheck.verifiedGroup(listOf(a,a),2,640,384))
        val good = missing.copy(group=group)
        H3FramingCheck.supplement(good,strong,640,384,false) { error("already verified") }
        H3FramingCheck.supplement(missing.copy(facesVisible=true),strong,640,384,true) { error("already verified") }
        fun checkPair(vararg people: com.abrah.nightmare.pose.PoseModel.PersonCandidate) =
            H3FramingCheck.supplement(missing,people.toList(),640,384,false) { faces }
        val retained = checkPair(a,b)
        assertNull(retained.group)
        assertEquals(H3FramingCheck.Evidence.CORROBORATED,H3FramingCheck.evidence(retained,640,384,false))
        assertNull(H3FramingCheck.plan(640,384,13,24,listOf(good.copy(index=0),retained)))
        for (bad in listOf(checkPair(),checkPair(a),checkPair(a,b,b),checkPair(a,b.copy(torsoX=a.torsoX)),
            checkPair(a,b.copy(lowestAnkleY=Float.NaN)),checkPair(a,b.copy(lowestAnkleY=382f)),
            checkPair(a,b.copy(box=floatArrayOf(380f,30f,510f,365f))),
            checkPair(a,b.copy(box=floatArrayOf(245f,0f,440f,365f))))) {
            assertEquals(H3FramingCheck.Evidence.UNCERTAIN,H3FramingCheck.evidence(bad,640,384,false))
        }
        val zoom = H3FramingCheck.supplement(missing,emptyList(),640,384,true) { faces }
        assertEquals(H3FramingCheck.Endpoint.CLEAR,H3FramingCheck.endpointStatus(listOf(zoom),640,384,true))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(listOf(zoom),640,384,false))
    }

    @Test fun lowMemoryAndOversizeSkipSupplement() {
        assertFalse(H3YuNet.fits(640,384,32L shl 20))
        assertFalse(H3YuNet.fits(4096,4096,Long.MAX_VALUE))
        assertTrue(H3YuNet.fits(640,384,512L shl 20))
    }

    @Test(expected = java.util.concurrent.CancellationException::class)
    fun cancellationPropagatesThroughSupplement() {
        H3FramingCheck.supplement(H3FramingCheck.Sample(0,null),emptyList(),640,384,true) {
            throw java.util.concurrent.CancellationException()
        }
    }

    @Test fun syntheticChoreographyEnvelopesStayInsideFrame() {
        // Detector outputs only. These cases cannot measure detector recall on real dancers.
        val standing = floatArrayOf(205f,40f,340f,355f)
        val partner = floatArrayOf(290f,44f,430f,350f)
        val embrace = floatArrayOf(235f,48f,378f,353f)
        val extension = floatArrayOf(265f,45f,608f,353f)
        val dip = floatArrayOf(250f,160f,552f,345f)
        val lift = floatArrayOf(140f,20f,492f,163f)
        val sequence = listOf(partner,embrace,extension,partner,dip,lift,
            floatArrayOf(184f,21f,514f,185f),partner)
        val samples = sequence.mapIndexed { i, box ->
            val people = if (i%2 == 0) listOf(box,standing) else listOf(standing,box)
            H3FramingCheck.Sample(i,H3FramingCheck.group(people,2))
        }
        assertFalse(H3FramingCheck.requiresReview(samples,640,384))
        assertNull(H3FramingCheck.plan(640,384,samples.size,4,samples))
        val clipped = samples.last().copy(group=floatArrayOf(205f,40f,640f,355f))
        assertEquals(H3FramingCheck.Endpoint.RISK,H3FramingCheck.endpointStatus(samples+clipped,640,384,false))
    }
    @Test fun mergedRetentionRequiresBodyLandmarksAndCannotDriveCrop() {
        val box = floatArrayOf(180f,30f,410f,355f)
        val person = com.abrah.nightmare.pose.PoseModel.PersonCandidate(
            box,.6f,290f,175f,4,331f,
            com.abrah.nightmare.pose.PoseModel.FaceEvidence(252f,70f,24f,4),ankleSpan=45f)
        val sample = H3FramingCheck.Sample(0,null,box)
        fun check(p: com.abrah.nightmare.pose.PoseModel.PersonCandidate) =
            H3FramingCheck.supplement(sample,listOf(p),640,384,false) { faces }
        val retained = check(person)
        assertTrue(retained.supplemental)
        assertNull(retained.group)
        assertEquals(H3FramingCheck.Evidence.CORROBORATED,H3FramingCheck.evidence(retained,640,384,false))
        assertNull(H3FramingCheck.plan(640,384,12,24,listOf(retained,retained.copy(index=11))))
        for (p in listOf(person.copy(lowestAnkleY=Float.NaN),person.copy(ankleSpan=0f),
            person.copy(torsoJoints=3),person.copy(face=null),person.copy(lowestAnkleY=210f))) {
            assertEquals(H3FramingCheck.Evidence.UNCERTAIN,H3FramingCheck.evidence(check(p),640,384,false))
        }
    }

    @Test fun smallWristArtifactNeedsPositiveWristEvidence() {
        val hand = H3YuNet.Face(380f,75f,18f,23f,.83f)
        val three = faces + hand
        val wrists = listOf(hand.x to hand.y)
        assertNull(H3YuNet.mergedMatch(three,three,emptyList(),640,384))
        assertEquals(faces,H3YuNet.mergedMatch(three,three,wrists,640,384))
        val extra = faces + faces.first().copy(left=375f)
        assertNull(H3YuNet.mergedMatch(extra,extra,wrists,640,384))
        assertNull(H3YuNet.mergedMatch(faces.map { it.copy(score=.5f) },faces,wrists,640,384))
        assertNull(H3YuNet.mergedMatch(faces,faces.map { it.copy(score=.69f) },wrists,640,384))
    }

    @Test fun mirroredViewNeedsTwoIndependentBodiesAndOriginalAgreement() {
        fun person(x: Float) = com.abrah.nightmare.pose.PoseModel.PersonCandidate(
            floatArrayOf(x-45,40f,x+45,340f),.5f,x,160f,4,321f,
            com.abrah.nightmare.pose.PoseModel.FaceEvidence(x,70f,19f,4),ankleCenterX=x)
        val original = person(210f)
        val sample = H3FramingCheck.Sample(55,null,original.box)
        val a = person(430f)
        val b = person(350f)
        fun evaluate(vararg candidates: com.abrah.nightmare.pose.PoseModel.PersonCandidate) =
            H3FramingCheck.mirrorRetention(sample,original,candidates.toList(),640,360)
        val retained = evaluate(a,b)
        assertArrayEquals(floatArrayOf(165f,40f,335f,340f),retained.corroboratedPair,0f)
        assertNull(retained.group)
        assertEquals(55,retained.index)
        assertEquals(H3FramingCheck.Evidence.CORROBORATED,H3FramingCheck.evidence(retained,640,360,false))
        for (bad in listOf(evaluate(a),evaluate(a,a),evaluate(a,b,b),evaluate(b,person(251f)),
            evaluate(a,b.copy(lowestAnkleY=Float.NaN)),evaluate(a,b.copy(ankleCenterX=a.ankleCenterX)),
            evaluate(a,b.copy(face=a.face)),evaluate(a,b.copy(torsoJoints=2)),
            evaluate(a,b.copy(box=floatArrayOf(305f,0f,395f,340f))))) {
            assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(listOf(bad),640,360,false))
        }
    }

    @Test fun diagnosticSheetShowsActualGapsAndEndpoints() {
        val gaps = listOf(18,24,36,42,48,54,60,72,78)
        val evidence = gaps.associateWith { H3FramingCheck.Evidence.UNCERTAIN } +
            (90 to H3FramingCheck.Evidence.LOSS)
        assertEquals(listOf(0) + gaps + listOf(90,96), H3FramingCheck.diagnosticIndices(97,evidence))
        assertEquals(listOf(0), H3FramingCheck.diagnosticIndices(1,evidence))
        assertEquals((0..6).toList(), H3FramingCheck.diagnosticIndices(7, emptyMap()))
    }

    @Test fun diagnosticSheetBoundsLongRuns() {
        val flagged = (10..80).associateWith { H3FramingCheck.Evidence.LOSS }
        val indices = H3FramingCheck.diagnosticIndices(101,flagged)
        assertEquals(12, indices.distinct().size)
        assertTrue(indices.containsAll(listOf(0,10,80,100)))
        assertEquals(indices.sorted(), indices)
    }

    @Test fun pairOutputRequiresClearEndpointAndResolvedShot() {
        val clear = H3FramingCheck.Scan(H3FramingCheck.Report(3,0,0,0), crop=null)
        assertTrue(H3FramingCheck.acceptsPair(clear))
        assertFalse(H3FramingCheck.acceptsPair(null))
        assertFalse(H3FramingCheck.acceptsPair(clear.copy(unresolved=true)))
        assertFalse(H3FramingCheck.acceptsPair(clear.copy(sustainedLoss=true)))
        assertFalse(H3FramingCheck.acceptsPair(clear.copy(endpoint=H3FramingCheck.Endpoint.RISK)))
        assertFalse(H3FramingCheck.acceptsPair(clear.copy(endpoint=H3FramingCheck.Endpoint.UNCERTAIN)))
    }
}
