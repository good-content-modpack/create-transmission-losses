package com.goodcontent.transmissionlosses.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LossCacheTest {
    @Test
    fun bootstrapClearsCachedNetworks() {
        LossCache.bootstrap()
        val id = NetworkId("minecraft:overworld", 7L)
        LossCache.set(id, 5L, TransmissionBreakdown(shaftBlocks = 1, rpm = 16f))

        assertEquals(1, LossCache.size())

        LossCache.bootstrap()

        assertEquals(0, LossCache.size())
        assertEquals(0.0, LossCache.getLoss(id))
        assertNull(LossCache.snapshot(id))
    }

    @Test
    fun setStoresLossAndMetadata() {
        LossCache.bootstrap()
        val id = NetworkId("minecraft:the_nether", 11L)
        val breakdown = TransmissionBreakdown(shaftBlocks = 2, cogwheels = 1, rpm = 16f)

        LossCache.set(id, 123L, breakdown)

        val cached = LossCache.snapshot(id)
        requireNotNull(cached)
        assertEquals(NetworkScanner.computeLoss(breakdown), cached.lossSu, 1e-9)
        assertEquals(123L, cached.lastRecalcGameTime)
        assertEquals(breakdown, cached.breakdown)
        assertEquals(false, cached.dirty)
    }

    @Test
    fun markDirtyKeepsExistingCachedValuesAndDefaultsWhenMissing() {
        LossCache.bootstrap()
        val id = NetworkId("minecraft:overworld", 3L)
        val breakdown = TransmissionBreakdown(shaftBlocks = 1, rpm = 32f)
        LossCache.set(id, 10L, breakdown)

        LossCache.markDirty(id)
        val dirty = requireNotNull(LossCache.snapshot(id))
        assertEquals(true, dirty.dirty)
        assertEquals(10L, dirty.lastRecalcGameTime)
        assertEquals(breakdown, dirty.breakdown)

        LossCache.bootstrap()
        val emptyId = NetworkId("minecraft:overworld", 4L)
        LossCache.markDirty(emptyId)
        val initialized = requireNotNull(LossCache.snapshot(emptyId))
        assertEquals(0.0, initialized.lossSu)
        assertEquals(0L, initialized.lastRecalcGameTime)
        assertEquals(true, initialized.dirty)
        assertNull(LossCache.usableSnapshot(emptyId, 0L), "A dirty placeholder isn't a real scan")
    }

    @Test
    fun shouldRecalcHandlesForceDirtyAndCooldownPaths() {
        LossCache.bootstrap()
        val id = NetworkId("minecraft:overworld", 42L)
        val breakdown = TransmissionBreakdown(shaftBlocks = 1, rpm = 32f)
        LossCache.set(id, 100L, breakdown)

        assertEquals(false, LossCache.shouldRecalc(id, 100L, force = false))

        LossCache.markDirty(id)
        assertEquals(false, LossCache.shouldRecalc(id, 105L, force = false))
        assertEquals(true, LossCache.shouldRecalc(id, 105L, force = true))
        assertEquals(false, LossCache.shouldRecalc(id, 110L, force = false))
        assertEquals(true, LossCache.shouldRecalc(id, 120L, force = false))
        assertEquals(true, LossCache.shouldRecalc(id, 120L, force = true))
    }

    @Test
    fun shouldRecalcReturnsTrueWhenNetworkIsNotCached() {
        LossCache.bootstrap()
        assertEquals(true, LossCache.shouldRecalc(NetworkId("minecraft:the_end", 1L), 0L, force = false))
    }

    @Test
    fun validSnapshotIsAHitWithoutRecordingAnotherScan() {
        LossCache.bootstrap()
        val id = NetworkId("minecraft:overworld", 84L)
        LossCache.set(id, 100L, TransmissionBreakdown(shaftBlocks = 1, rpm = 16f))
        LossCache.recordScan()

        val cached = LossCache.usableSnapshot(id, 100L)

        assertEquals(1L, LossCache.scanCount())
        assertEquals(1L, LossCache.cacheHitCount())
        assertEquals(100L, requireNotNull(cached).lastRecalcGameTime)
        assertEquals(cached, LossCache.usableSnapshot(id, 1000L))
        assertEquals(1L, LossCache.scanCount())
        assertEquals(2L, LossCache.cacheHitCount())
    }

    @Test
    fun topologyOrSpeedInvalidationBypassesCooldown() {
        LossCache.bootstrap()
        val id = NetworkId("minecraft:overworld", 85L)
        LossCache.set(id, 100L, TransmissionBreakdown(shaftBlocks = 1, rpm = 16f))

        LossCache.invalidate(id)

        assertEquals(true, LossCache.shouldRecalc(id, 101L, force = false))
        assertNull(LossCache.usableSnapshot(id, 101L))
    }

    @Test
    fun retiredAndUnloadedNetworksCannotRetainOrEvictAnotherLevelSnapshot() {
        LossCache.bootstrap()
        val firstLevel = Any()
        val secondLevel = Any()
        val other = NetworkId("minecraft:overworld", 1L, secondLevel)
        val breakdown = TransmissionBreakdown(shaftBlocks = 1, rpm = 32f)
        LossCache.set(other, 0L, breakdown)
        for (pos in 1L..100L) {
            val current = NetworkId("minecraft:overworld", pos, firstLevel)
            LossCache.set(current, pos, breakdown)
            assertEquals(2, LossCache.size())
            LossCache.evict(current)
            assertEquals(1, LossCache.size())
        }
        val closing = NetworkId("minecraft:overworld", 1L, firstLevel)
        LossCache.set(closing, 100L, breakdown)
        LossCache.evictScope(firstLevel)
        assertNull(LossCache.snapshot(closing))
        assertEquals(breakdown, LossCache.snapshot(other)?.breakdown)
    }

    @Test
    fun disablingAndReenablingRepricesACleanNetworkUsingTheCapturedSettings() {
        LossCache.bootstrap()
        val id = NetworkId("minecraft:overworld", 88L)
        val enabled = configFingerprint().copy(enabled = true, shaft = 2.0,
            speedMode = com.goodcontent.transmissionlosses.config.TransmissionLossConfig.SpeedMode.NONE)
        val disabled = enabled.copy(enabled = false)
        val component = TransmissionComponent(TransmissionComponentKind.SHAFT, 64f)
        val breakdown = TransmissionBreakdown(shaftBlocks = 1, rpm = 64f, components = listOf(component))

        LossCache.set(id, 100L, breakdown, enabled)
        assertEquals(2.0, LossCache.usableSnapshot(id, 100L, config = enabled)?.lossSu)
        assertNull(LossCache.usableSnapshot(id, 100L, config = disabled))
        LossCache.set(id, 100L, breakdown, disabled)
        assertEquals(0.0, LossCache.usableSnapshot(id, 100L, config = disabled)?.lossSu)
        assertEquals(0.0, NetworkScanner.computeLoss(breakdown.copy(components = emptyList()), disabled))
        assertEquals(0.0, NetworkScanner.computeComponentLoss(breakdown, component.kind, disabled))
        assertEquals(0.0, NetworkScanner.computeTypeLoss(1, 2.0, 64f, disabled))

        val repriced = enabled.copy(shaft = 3.0)
        assertNull(LossCache.usableSnapshot(id, 100L, config = repriced))
        LossCache.set(id, 100L, breakdown, repriced)
        assertEquals(3.0, LossCache.usableSnapshot(id, 100L, config = repriced)?.lossSu)
    }

    @Test
    fun changedConfigInvalidatesCachedSnapshotAndMissingSnapshotsStayEmpty() {
        LossCache.bootstrap()
        val id = NetworkId("minecraft:overworld", 86L)
        LossCache.set(id, 100L, TransmissionBreakdown(shaftBlocks = 1, rpm = 16f))
        val cached = requireNotNull(LossCache.snapshot(id))

        assertEquals(cached.lossSu, LossCache.getLoss(id))
        assertNull(LossCache.usableSnapshot(NetworkId("minecraft:the_end", 86L), 100L))

        val changedConfig = cached.configFingerprint.copy(enabled = !cached.configFingerprint.enabled)
        assertEquals(true, LossCache.requiresRecalculation(cached, 101L, force = false, currentConfig = changedConfig))
        assertNull(LossCache.usableSnapshot(id, 101L, force = true))
    }
}
