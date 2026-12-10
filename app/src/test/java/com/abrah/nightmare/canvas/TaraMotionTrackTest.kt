package com.abrah.nightmare.canvas

import com.abrah.nightmare.Source
import com.abrah.nightmare.npu.H3Node
import com.abrah.nightmare.npu.LoadVideoNode
import com.abrah.nightmare.npu.WanFunNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaraMotionTrackTest {
    @Test fun taraFlowExposesTwoIdentityImagesAndAClip() {
        val workflow = RECIPES.single { it.id == H3TARA }.build()
        val graph = workflow.graph
        val render = graph.byId.getValue("video")
        assertEquals(H3Node.name, render.type)
        assertEquals(Source("image"), render.inputs[H3Node.REFERENCE])
        assertEquals(Source("image_2"), render.inputs[H3Node.SECOND_REFERENCE])
        assertEquals(Source("clip", "video"), render.inputs[H3Node.GUIDE_VIDEO])
        assertEquals(LoadVideoNode.name, graph.byId.getValue("clip").type)
        assertEquals(Source("video", "video"), graph.byId.getValue("output").inputs["media"])
        assertTrue(H3Node.hasTaraInput(render))
        assertEquals("TARA motion transfer", H3Node.titleFor(render))
        assertEquals("Motion guide", H3Node.inputLabel(H3Node.GUIDE_VIDEO))
        assertEquals(graph.byId.keys, workflow.positions.keys)
    }

    @Test fun existingMotionAndSingleReferenceFlowsKeepTheirInputs() {
        val wan = motionTransferWorkflow().graph.byId.getValue("motion")
        assertEquals(WanFunNode.name, wan.type)
        assertEquals(Source("clip"), wan.inputs[WanFunNode.CONTROL])
        val h3 = h3ReferenceWorkflow().graph.byId.getValue("video")
        assertEquals(setOf("prompt", H3Node.REFERENCE), h3.inputs.keys)
    }
}
