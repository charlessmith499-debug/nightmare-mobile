package com.abrah.nightmare.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class H3ShotPlanTest {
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
