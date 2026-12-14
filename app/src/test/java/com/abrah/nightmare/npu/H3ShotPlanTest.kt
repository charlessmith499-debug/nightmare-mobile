package com.abrah.nightmare.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class H3ShotPlanTest {
    @Test fun independentRetentionPreservesCustomConstraintsAcrossShots() {
        val guide="Picture 1: S1.\nPicture 2: S2.\nPicture 3: pose only."
        val plan=H3ShotPlan.compile(master,107)!!
        for(prompt in plan.prompts) {
            val result=H3Retention.merge(prompt,guide,true)
            assertTrue(result.contains("Preserve both identities and clothing."))
            assertTrue(result.contains("Picture 3: pose only."))
            assertTrue(result.contains("exactly two distinct recurring people"))
            assertTrue(result.contains("No generated music."))
            assertEquals(result,H3Retention.merge(result,guide,true))
        }
        val original=H3Prompt.build("Two people dancing",107,reference=true)
        val result=H3Retention.merge(original,guide,true)
        assertFalse(result.contains("Picture 1: keep the subject's identity"))
        val one=H3Retention.merge(original,"Picture 1: S1.",false)
        assertFalse(one.contains("exactly two distinct recurring people"))
        val custom="subject_definitions:\nS1 and S2.\nretention_analysis:\nKeep snow, flame lamps, jeans and white hoodie.\ndetailed_description:\n[Shot 1] Dance."
        val kept=H3Retention.merge(custom,guide,true)
        assertTrue(kept.contains("Keep snow, flame lamps, jeans and white hoodie."))
        assertTrue(kept.contains("[Shot 1] Dance."))
    }

    private val master = """
        subject_definitions:
        S1 is the leader. S2 is the follower.

        summary:
        One continuous Argentine tango.

        retention_analysis:
        Preserve both identities and clothing.

        detailed_description:
        The target video lasts 119.00 seconds.
        [Shot 1] Establish the embrace.
        [Shot 2] Walk on the beat.
        Keep both feet visible.
        [Shot 3] Pivot.

        overall_soundscape:
        Quiet snowfall.

        non_diegetic_music:
        No generated music.
    """.trimIndent()

    @Test fun eachPartContainsOnlyItsOwnMovementAndSharedSections() {
        val plan = H3ShotPlan.compile(master, 107)!!
        assertEquals(3, plan.count)
        val second = plan.prompts[1]
        assertTrue(second.contains("S1 is the leader. S2 is the follower."))
        assertTrue(second.contains("The target video lasts 4.46 seconds."))
        assertTrue(second.contains("[Shot 1] Walk on the beat."))
        assertTrue(second.contains("Keep both feet visible."))
        assertTrue(second.contains("No generated music."))
        assertFalse(second.contains("Establish the embrace."))
        assertFalse(second.contains("[Shot 3]"))
    }

    @Test fun singleShotKeepsLegacyBehavior() {
        assertNull(H3ShotPlan.compile("Two people dancing", 39))
    }

    @Test(expected = IllegalArgumentException::class)
    fun missingNumberIsRejected() {
        H3ShotPlan.compile(master.replace("[Shot 2]", "[Shot 4]"), 39)
    }
}
