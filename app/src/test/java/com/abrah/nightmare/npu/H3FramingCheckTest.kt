package com.abrah.nightmare.npu

import org.junit.Assert.*
import org.junit.Test

class H3FramingCheckTest {
    @Test fun samplingIncludesEndsWithoutFullRateInference() {
        assertEquals(listOf(0,6,12,18,21), H3FramingCheck.sampleIndices(22,24))
        assertEquals(11, H3FramingCheck.sampleIndices(56,24).size)
        assertEquals(listOf(0), H3FramingCheck.sampleIndices(1,24))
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
        fun lost(vararg groups: FloatArray?) = H3FramingCheck.sustainedLoss(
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
        assertFalse(H3FramingCheck.sustainedLoss(samples,640,384))
        assertNull(H3FramingCheck.plan(640,384,19,24,samples))
        assertTrue(H3FramingCheck.sustainedLoss(samples.dropLast(1),640,384))
        assertFalse(H3FramingCheck.sustainedLoss(samples.drop(1),640,384)) // two initial misses alone are not sustained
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
        assertTrue(H3FramingCheck.sustainedLoss(missing,640,384))
        val longMerged = missing.map { if (it.group == null) it.copy(single = pair) else it }
        assertTrue(H3FramingCheck.overlapUncertain(longMerged,640,384).isEmpty())
        assertTrue(H3FramingCheck.sustainedLoss(longMerged,640,384))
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
        assertEquals(H3FramingCheck.Endpoint.RISK,status(good,null,null))
        assertEquals(H3FramingCheck.Endpoint.RISK,status(good,good,edge))
        assertEquals(H3FramingCheck.Endpoint.CLEAR,status(good,good,edge,close = true))
        assertEquals(H3FramingCheck.Endpoint.RISK,status(good,null,null,close = true))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,status(null))
    }

    @Test fun closeUpAllowsBodyCropButStillChecksBothPeople() {
        val edge = floatArrayOf(0f,0f,640f,384f)
        val good = (0..3).map { H3FramingCheck.Sample(it * 6,edge,facesVisible=true) }
        assertTrue(H3FramingCheck.sustainedLoss(good,640,384))
        assertFalse(H3FramingCheck.sustainedLoss(good,640,384,closeUp = true))
        val missing = good.take(2) + listOf(H3FramingCheck.Sample(12,null),H3FramingCheck.Sample(18,null))
        assertTrue(H3FramingCheck.sustainedLoss(missing,640,384,closeUp = true))
    }
    @Test fun catchesSidewaysDriftBeforeEitherDancerLeavesFrame() {
        val good = floatArrayOf(100f,40f,460f,340f)
        val left = floatArrayOf(25f,40f,225f,340f)
        val right = floatArrayOf(415f,40f,615f,340f)
        val wide = floatArrayOf(25f,40f,615f,340f)
        fun lost(vararg b: FloatArray?, close: Boolean = false) = H3FramingCheck.sustainedLoss(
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
        assertFalse(H3FramingCheck.sustainedLoss(samples,640,384))
        assertNull(H3FramingCheck.plan(640,384,31,24,samples))
        assertTrue(H3FramingCheck.sustainedLoss(samples.dropLast(1),640,384))
        assertEquals(H3FramingCheck.Endpoint.RISK,H3FramingCheck.endpointStatus(gap.takeLast(3),640,384,false))
        val interrupted = samples.toMutableList().apply { this[2] = this[2].copy(weakPair=null) }
        assertTrue(H3FramingCheck.sustainedLoss(interrupted,640,384))
        val longer = listOf(start) + gap + H3FramingCheck.Sample(30,null,single,group) + H3FramingCheck.Sample(36,group)
        assertTrue(H3FramingCheck.sustainedLoss(longer,640,384))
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
        assertTrue(H3FramingCheck.sustainedLoss(missing,640,384))
        assertEquals(H3FramingCheck.Endpoint.RISK,H3FramingCheck.endpointStatus(missing,640,384,false))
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
        assertTrue(H3FramingCheck.sustainedLoss(tight,640,384))
        assertEquals(H3FramingCheck.Endpoint.UNCERTAIN,H3FramingCheck.endpointStatus(tight.dropLast(1)+tight.last().copy(facesVisible=false),640,384,true))
        val lost=tight.take(2)+tight.takeLast(2).map { it.copy(facesVisible=false) }
        assertTrue(H3FramingCheck.sustainedLoss(lost,640,384,closeUp=true))
        assertEquals(H3FramingCheck.Endpoint.RISK,H3FramingCheck.endpointStatus(lost,640,384,true))
        val boxesOnly=tight.map { it.copy(group=floatArrayOf(0f,0f,640f,384f),facesVisible=false) }
        assertTrue(H3FramingCheck.sustainedLoss(boxesOnly,640,384,closeUp=true))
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
        assertTrue(H3FramingCheck.sustainedLoss(late,640,384,true))
        assertEquals(H3FramingCheck.Endpoint.RISK,H3FramingCheck.endpointStatus(late.takeLast(3),640,384,true))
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
        assertTrue(H3FramingCheck.sustainedLoss(missing,640,384))
        assertEquals(H3FramingCheck.Endpoint.RISK,H3FramingCheck.endpointStatus(missing.takeLast(3),640,384,false))
    }
}
