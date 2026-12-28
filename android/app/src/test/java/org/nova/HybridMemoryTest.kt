package org.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridMemoryTest {
    @Test
    fun fourGbPhoneUsesSmallContextAndMmap() {
        val plan = HybridMemory.plan(
            totalRamBytes = 4_000_000_000L,
            availableRamBytes = 900_000_000L,
            modelBytes = 2_400_000_000L,
            hybridEnabled = true
        )

        assertTrue(plan.useMmap)
        assertFalse(plan.useMlock)
        assertEquals(1024, plan.contextSize)
        assertEquals(64, plan.batchSize)
    }

    @Test
    fun extremelyLowFreeRamUsesTheSmallestProfile() {
        val plan = HybridMemory.plan(
            totalRamBytes = 4_000_000_000L,
            availableRamBytes = 400_000_000L,
            modelBytes = 2_000_000_000L,
            hybridEnabled = true
        )

        assertEquals(512, plan.contextSize)
        assertEquals(32, plan.batchSize)
        assertTrue(plan.warning?.contains("Very little RAM") == true)
    }

    @Test
    fun largerDevicesGetLargerContextAndBatch() {
        val plan = HybridMemory.plan(
            totalRamBytes = 8_000_000_000L,
            availableRamBytes = 2_000_000_000L,
            modelBytes = 3_000_000_000L,
            hybridEnabled = true
        )

        assertEquals(4096, plan.contextSize)
        assertEquals(256, plan.batchSize)
    }

    @Test
    fun disablingHybridDisablesMmapAndExplainsRamCost() {
        val plan = HybridMemory.plan(
            totalRamBytes = 4_000_000_000L,
            availableRamBytes = 1_000_000_000L,
            modelBytes = 1_500_000_000L,
            hybridEnabled = false
        )

        assertFalse(plan.useMmap)
        assertTrue(plan.warning?.contains("Standard loading") == true)
    }

    @Test
    fun modelLargerThanRoughRamBudgetGetsHonestWarning() {
        val plan = HybridMemory.plan(
            totalRamBytes = 4_000_000_000L,
            availableRamBytes = 1_000_000_000L,
            modelBytes = 3_000_000_000L,
            hybridEnabled = true
        )

        assertTrue(plan.warning?.contains("storage page-ins") == true)
    }
}
