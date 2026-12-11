package com.abrah.nightmare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryHeatTest {
    private fun reading(
        battery: Double? = null, status: Int? = null, headroom: Float? = null, charging: Boolean = false,
    ) = ThermalPolicy.Reading(battery, status, headroom, charging)

    @Test fun aWarmRoomDoesNotRequireCoolingToThirtyFiveDegrees() {
        val policy = ThermalPolicy(40.0)
        assertFalse(policy.update(reading(39.9)).paused)
        assertEquals(setOf(ThermalPolicy.Cause.BATTERY), policy.update(reading(40.0)).reasons)
        repeat(218) { assertTrue(policy.update(reading(40.0)).paused) }
        assertTrue(policy.update(reading(38.1)).paused)
        assertTrue(policy.update(reading(38.0)).paused)
        val recovered = policy.update(reading(38.0))
        assertFalse(recovered.paused)
        assertEquals(2, recovered.cpuThreads)
        assertEquals(4, policy.update(reading(37.9)).cpuThreads)
        assertEquals(0, policy.update(reading(37.9)).cpuThreads)
    }

    @Test fun criticalAndroidStatusOverridesDisabledBatteryPausing() {
        val policy = ThermalPolicy(null)
        assertEquals(setOf(ThermalPolicy.Cause.ANDROID), policy.update(reading(status = 4)).reasons)
        assertTrue(policy.update(reading(status = 3)).paused)
        assertTrue(policy.update(reading(status = 2)).paused)
        assertTrue(policy.update(reading()).paused)
        assertTrue(policy.update(reading(status = 2)).paused)
        assertFalse(policy.update(reading(status = 2)).paused)
    }

    @Test fun aRisingBatteryOrLostReadingRestartsRecovery() {
        val policy = ThermalPolicy(45.0)
        assertTrue(policy.update(reading(45.0, 4)).paused)
        assertTrue(policy.update(reading(42.0, 2)).paused)
        assertTrue(policy.update(reading(42.1, 2)).paused)
        assertTrue(policy.update(reading(null, 2)).paused)
        assertTrue(policy.update(reading(42.0, 2)).paused)
        assertFalse(policy.update(reading(42.0, 2)).paused)
    }

    @Test fun loadFollowsChargingTrendsAndForecastWithoutStartingAHold() {
        val policy = ThermalPolicy(45.0)
        assertEquals(0, policy.update(reading(35.0, 0, 0.4f, true)).cpuThreads)
        assertEquals(4, policy.update(reading(35.1, 0, 0.5f, true)).cpuThreads)
        val severe = policy.update(reading(35.1, 0, 1.1f))
        assertFalse(severe.paused)
        assertEquals(2, severe.cpuThreads)
        assertEquals(180, severe.restMs)
        val moderate = policy.update(reading(35.1, 2, null))
        assertEquals(4, moderate.cpuThreads)
        assertEquals(60, moderate.restMs)
    }

    @Test fun taraStopsAtFortyFiveAndRecoversAtFortyWhenPowered() {
        val policy = ThermalPolicy(45.0, 40.0)
        assertFalse(policy.update(reading(44.0, charging = true)).paused)
        assertEquals(2, policy.update(reading(44.2, charging = true)).cpuThreads)
        assertTrue(policy.update(reading(45.0, charging = true)).paused)
        assertTrue(policy.update(reading(40.1, charging = true)).paused)
        assertTrue(policy.update(reading(40.0, charging = true)).paused)
        assertFalse(policy.update(reading(40.0, charging = true)).paused)
    }
}
