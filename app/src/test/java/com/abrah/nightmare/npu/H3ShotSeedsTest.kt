package com.abrah.nightmare.npu

import org.junit.Assert.*
import org.junit.Test

class H3ShotSeedsTest {
    @Test fun oldWorkflowsRemainSequential() {
        assertEquals(H3ShotSeeds.SEQUENTIAL,H3ShotSeeds.policy(null))
        assertEquals(H3ShotSeeds.SEQUENTIAL,H3ShotSeeds.policy("unknown"))
        assertEquals(listOf(1234L,1235L,1236L,1237L,1238L),
            (0..4).map { H3ShotSeeds.seed(1234L,it,H3ShotSeeds.SEQUENTIAL) })
    }

    @Test fun fixedSeedDoesNotVaryAcrossShots() {
        assertEquals(List(5) { 1234L },(0..4).map { H3ShotSeeds.seed(1234L,it,H3ShotSeeds.FIXED) })
        assertEquals(H3ShotSeeds.FIXED,H3ShotSeeds.policy("fixed"))
    }

    @Test fun randomSeedsCanResumeWithoutChangingTheSequence() {
        fun seed(i: Int) = H3ShotSeeds.seed(1234L,i,H3ShotSeeds.RANDOM)
        val first = (0..12).map(::seed)
        assertEquals(1234L,first[0])
        assertEquals(13,first.distinct().size)
        assertEquals(first.drop(5),(5..12).map(::seed))
        assertTrue(first.all { it > 0 })
    }

    @Test fun retryChangesOnlyTheFailedShotsSeed() {
        for (policy in H3ShotSeeds.OPTIONS) {
            val before = (0..4).map { H3ShotSeeds.seed(1234L,it,policy) }
            assertNotEquals(before[2],H3ShotSeeds.retry(before[2]))
            assertEquals(before,(0..4).map { H3ShotSeeds.seed(1234L,it,policy) })
        }
    }

    @Test fun controlIsExposedOnExistingH3Node() {
        val widget = H3Node.widgets.single { it.name == H3ShotSeeds.PARAM }
        assertEquals(H3ShotSeeds.SEQUENTIAL,widget.default)
        assertEquals(H3ShotSeeds.OPTIONS,widget.options)
    }
}
