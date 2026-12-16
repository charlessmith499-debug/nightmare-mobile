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
            assertTrue(result.contains("S1 and S2 are distinct recurring subjects"))
            assertTrue(result.contains("No generated music."))
            assertEquals(result,H3Retention.merge(result,guide,true))
        }
        val original=H3Prompt.build("Two people dancing",107,reference=true)
        val result=H3Retention.merge(original,guide,true)
        assertFalse(result.contains("Picture 1: keep the subject's identity"))
        val one=H3Retention.merge(original,"Picture 1: S1.",false)
        assertFalse(one.contains("S1 and S2 are distinct recurring subjects"))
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

    @Test fun thirteenShotTangoMasterKeepsFinalCloseupAndHatContinuity() {
        val actions = listOf(
            "Approach each other across the snowy pathway.",
            "Lift her hat off her head and throw it onto the snow.",
            "Enter the close tango embrace.",
            "Perform controlled ochos.",
            "Lead a complete underarm spin.",
            "Perform a rotating giro.",
            "Perform a controlled gancho.",
            "Complete a supported side dip and recover.",
            "Travel with rhythmic tango footwork.",
            "Lead the second outward spin.",
            "Perform crossed steps and low boleos.",
            "Lower into the final deep supported dip.",
            "Kiss while she remains in the dip."
        )
        val master = buildString {
            append("subject_definitions:\nS1 is the leader. S2 is the follower.\n\n")
            append("summary:\nOne continuous Argentine tango.\n\n")
            append("retention_analysis:\nPreserve both faces and outfits. After the opening toss the hat stays on the ground. Full-body framing except the final kiss.\n\n")
            append("detailed_description:\n\n")
            actions.forEachIndexed { index, action ->
                append("[Shot ").append(index + 1).append("]\n\n")
                append(action).append("\n\n")
                if (index == actions.lastIndex) {
                    append("Begin a slow close-up only when their lips meet.\n\n")
                }
            }
            append("overall_soundscape:\nFollow the supplied musical accents.\n\n")
            append("non_diegetic_music:\nPreserve the supplied soundtrack without restarting.\n")
        }
        val plan = H3ShotPlan.compile(master, 56)!!
        assertEquals(13, plan.count)
        assertTrue(plan.prompts.all { it.contains("The target video lasts 2.33 seconds.") })
        val guide = "Picture 1: S1.\\nPicture 2: S2.\\nPicture 3: pose only.".replace("\\n", "\n")
        plan.prompts.forEachIndexed { index, prompt ->
            val merged = H3Retention.merge(prompt, guide, true)
            assertTrue(merged.contains("[Shot 1] " + actions[index]))
            actions.forEachIndexed { other, action ->
                if (other != index) assertFalse(merged.contains(action))
            }
            assertTrue(merged.contains("After the opening toss the hat stays on the ground."))
            assertTrue(merged.contains("Full-body framing except the final kiss."))
            assertTrue(merged.contains("Preserve the supplied soundtrack without restarting."))
            assertTrue(merged.contains("Picture 3: pose only."))
            assertEquals(index == actions.lastIndex,
                merged.contains("Begin a slow close-up only when their lips meet."))
            assertEquals(merged, H3Retention.merge(merged, guide, true))
        }
    }

    @Test fun inlineSectionsKeepGlobalAudioAndIsolateActions() {
        val inline = """
            subject_definitions: S1 is the leader. S2 is the follower.
            summary: One continuous tango.
            retention_analysis: Keep both identities and clothing.
            detailed_description: Snowy park and stable full-body framing.
            [Shot 1] Approach.
            [Shot 2] Pivot.
            overall_soundscape: Quiet footsteps.
            non_diegetic_music: Continue the supplied soundtrack.
        """.trimIndent()
        val plan = H3ShotPlan.compile(inline, 56)!!
        assertEquals(2, plan.count)
        for (prompt in plan.prompts) {
            assertTrue(prompt.contains("Snowy park and stable full-body framing."))
            assertTrue(prompt.contains("Keep both identities and clothing."))
            assertTrue(prompt.contains("overall_soundscape: Quiet footsteps."))
            assertTrue(prompt.contains("non_diegetic_music: Continue the supplied soundtrack."))
            assertTrue(prompt.contains("The target video lasts 2.33 seconds."))
        }
        assertTrue(plan.prompts[0].contains("[Shot 1] Approach."))
        assertFalse(plan.prompts[0].contains("Pivot."))
        assertTrue(plan.prompts[1].contains("[Shot 1] Pivot."))
        assertFalse(plan.prompts[1].contains("Approach."))
    }

    @Test fun firstMarkerMayFollowHeaderAndInlineAudioIsNotFinalAction() {
        val inline = """
            subject_definitions: Two dancers.
            detailed_description: [Shot 1] Approach.
            [Shot 2] Pivot.
            overall_soundscape: Quiet footsteps.
            non_diegetic_music: Continue the supplied soundtrack.
        """.trimIndent()
        val plan = H3ShotPlan.compile(inline, 56)!!
        assertEquals(2, plan.count)
        assertTrue(plan.prompts[0].contains("[Shot 1] Approach.\n\noverall_soundscape:"))
        assertTrue(plan.prompts[1].contains("[Shot 1] Pivot.\n\noverall_soundscape:"))
        assertNull(H3ShotPlan.compile(inline.replace("[Shot 2] Pivot.\n", ""), 56))
    }

    @Test fun officialMultimodalPromptSplitsOnlyVisualActionsAndRetimesEachShot() {
        val official = """
            integrated_multimodal_description:
            The target video lasts 30.00 seconds.
            A cyclist in a futuristic city.
            [Shot 1] The cyclist arrives.
            [Shot 2] The cyclist removes a helmet.
            overall_soundscape: Quiet traffic.
            non_diegetic_music: Continue the supplied score.
        """.trimIndent()
        val plan = H3ShotPlan.compile(official, 56)!!
        assertEquals(2, plan.count)
        for (shot in plan.prompts) {
            assertTrue(shot.startsWith("integrated_multimodal_description:"))
            assertTrue(shot.contains("The target video lasts 2.33 seconds."))
            assertTrue(shot.contains("A cyclist in a futuristic city."))
            assertTrue(shot.contains("overall_soundscape: Quiet traffic."))
            assertTrue(shot.contains("non_diegetic_music: Continue the supplied score."))
            assertFalse(shot.contains("subject_definitions:"))
        }
        assertTrue(plan.prompts[0].contains("[Shot 1] The cyclist arrives."))
        assertFalse(plan.prompts[0].contains("removes a helmet"))
        assertTrue(plan.prompts[1].contains("[Shot 1] The cyclist removes a helmet."))
        assertFalse(plan.prompts[1].contains("cyclist arrives"))
        assertNull(H3ShotPlan.compile(official.replace("[Shot 2] The cyclist removes a helmet.\n", ""), 56))
    }

    @Test fun automaticFirstShotMatchesEquivalentManualSixSectionPrompt() {
        val manual = master.substringBefore("[Shot 2]") + "\n" +
            master.substring(master.indexOf("overall_soundscape:"))
        val automatic = H3ShotPlan.compile(master, 56)!!.prompts.first()
        val expected = H3Prompt.build(manual, 56)
        assertEquals(expected.trim(), automatic.trim())
    }


    @Test fun composedTangoConditioningRetainsActionsAndFinalCameraTiming() {
        val actions = listOf(
            "S1 approaches S2, who is wearing her hat.",
            "S1 removes S2's hat and tosses it onto the snow.",
            "S1 leads S2 through a pivot; her hat stays on the ground.",
            "S1 supports S2 in a dip; zoom to a close-up only when they kiss."
        )
        val input = "subject_definitions:\nS1 wears a dark hoodie; S2 wears a white hoodie.\n" +
            "summary:\nOne continuous Argentine tango.\n" +
            "retention_analysis:\nKeep both identities, blue jeans, snowy park and flame lamps.\n" +
            "detailed_description:\nLarge falling snowflakes.\n" +
            actions.mapIndexed { i, action -> "[Shot ${i + 1}] $action" }.joinToString("\n") +
            "\noverall_soundscape:\nQuiet footsteps.\n" +
            "non_diegetic_music:\nContinue the supplied soundtrack without restarting."
        val guide = "Picture 1: S1.\nPicture 2: S2.\nPicture 3: pose only."
        val plan = H3ShotPlan.compile(input, 56)!!
        assertEquals(4, plan.count)
        plan.prompts.forEachIndexed { i, shot ->
            val referenced = H3Retention.merge(shot, guide, true)
            val followed = H3FollowPerson.guide(referenced, true)
            val final = H3AudioPrompt.apply(followed)
            assertTrue(final.contains(actions[i]))
            assertTrue(actions.filterIndexed { j, _ -> i != j }.none { it in final })
            assertTrue(final.contains("Keep both identities, blue jeans, snowy park and flame lamps."))
            assertTrue(final.contains("Large falling snowflakes."))
            assertTrue(final.contains(guide))
            assertTrue(final.contains("Continue the supplied soundtrack without restarting."))
            assertTrue(final.contains("Audio 1 is the supplied soundtrack segment"))
            if (i == actions.lastIndex) {
                assertTrue(final.contains("natural hair detail"))
                assertFalse(final.contains("normally from head to toe"))
                assertTrue(final.contains("only when they kiss"))
            } else {
                assertTrue(final.contains("normally from head to toe"))
                assertTrue(final.contains("never zoom early"))
            }
            assertEquals(final, H3AudioPrompt.apply(final))
        }
    }

}
