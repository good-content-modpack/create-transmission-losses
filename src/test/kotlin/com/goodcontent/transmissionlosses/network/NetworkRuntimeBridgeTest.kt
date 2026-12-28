package com.goodcontent.transmissionlosses.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotEquals
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents

class NetworkRuntimeBridgeTest {
    @Test
    fun selectsLowestPositionAndItsNetworkDimension() {
        val id = NetworkRuntimeBridge.selectNetworkId(listOf(
            NetworkRuntimeBridge.NetworkMemberIdentity("minecraft:the_nether", 20L),
            NetworkRuntimeBridge.NetworkMemberIdentity("minecraft:the_nether", 7L)
        ))

        assertEquals(NetworkId("minecraft:the_nether", 7L), id)
    }

    @Test
    fun returnsNullWhenThereAreNoMembers() {
        assertNull(NetworkRuntimeBridge.selectNetworkId(emptyList()))
    }

    @Test
    fun detachedMembersNeverCreateOrClaimAWorldKey() {
        val detached = NetworkRuntimeBridge.NetworkMemberIdentity(null, 9L)
        assertNull(NetworkRuntimeBridge.selectNetworkId(listOf(detached)))
        val live = NetworkRuntimeBridge.NetworkMemberIdentity("test:world", 20L)
        assertEquals(NetworkId("test:world", 20L), NetworkRuntimeBridge.selectNetworkId(listOf(detached, live)))
    }

    @Test
    fun canonicalRemovalAndOverlappingPositionsInDifferentDimensionsKeepDistinctLosses() {
        fun member(world: String, pos: Long) = NetworkRuntimeBridge.NetworkMemberIdentity(world, pos)
        val first = member("test:first", 3L)
        val second = member("test:first", 6L)
        val independent = member("test:other", 6L)
        val oldId = NetworkRuntimeBridge.selectNetworkId(listOf(first, second))!!
        val newId = NetworkRuntimeBridge.selectNetworkId(listOf(second))!!
        val otherId = NetworkRuntimeBridge.selectNetworkId(listOf(independent))!!
        assertNotEquals(oldId, newId)
        assertNotEquals(newId, otherId)
        assertNull(NetworkRuntimeBridge.selectNetworkId(listOf(second, independent)))
        LossCache.bootstrap()
        try {
            LossCache.set(newId, 100L, TransmissionBreakdown(shaftBlocks = 1, rpm = 32f))
            LossCache.set(otherId, 100L, TransmissionBreakdown(shaftBlocks = 2, rpm = 32f))
            assertEquals(2 * LossCache.snapshot(newId)!!.lossSu, LossCache.snapshot(otherId)!!.lossSu, 1e-9)
            assertNull(LossCache.snapshot(oldId))
        } finally { LossCache.bootstrap() }
    }

    @Test
    fun aggregateNeedsABindingAndCarriesLocalizedCountAndKind() {
        val config = configFingerprint()
        val kind = TransmissionComponentKind.SHAFT
        assertNull(NetworkRuntimeBridge.networkTypeLoss(null, kind, config))
        val measured = TransmissionBreakdown(shaftBlocks = 2, components = listOf(
            TransmissionComponent(kind, 16f), TransmissionComponent(kind, 64f)))
        val summary = NetworkRuntimeBridge.networkTypeLoss(measured, kind, config)!!
        assertEquals(NetworkScanner.computeLoss(measured, config), summary.su, 1e-9)
        val detail = NetworkRuntimeBridge.networkDetail(summary).contents as TranslatableContents
        assertEquals("tooltip.transmission_losses.network", detail.key)
        assertEquals(2, detail.args[0])
        assertEquals("tooltip.transmission_losses.kind.shaft.many", ((detail.args[1] as Component).contents as TranslatableContents).key)
    }
}
