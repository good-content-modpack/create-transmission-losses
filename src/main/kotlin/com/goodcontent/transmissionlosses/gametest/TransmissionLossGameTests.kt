package com.goodcontent.transmissionlosses.gametest

import com.goodcontent.transmissionlosses.TransmissionLossMod
import com.goodcontent.transmissionlosses.command.DemoRigSpawner
import com.goodcontent.transmissionlosses.config.TransmissionLossConfig
import com.goodcontent.transmissionlosses.network.NetworkScanner
import com.goodcontent.transmissionlosses.network.TransmissionBreakdown
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraftforge.gametest.GameTestHolder

@GameTestHolder(TransmissionLossMod.MOD_ID)
object TransmissionLossGameTests {
    /** Native calculateStress call: detects a silently unapplied require=0 injection.
     * This isolates the hook, not normal Create topology propagation or an assembled rig. */
    @JvmStatic
    @GameTest(template = "empty")
    fun nativeStressHookPublishesAndReusesLoss(helper: GameTestHelper) {
        val pos = net.minecraft.core.BlockPos(1, 1, 1)
        val absolute = helper.absolutePos(pos)
        val ceiling = net.minecraft.core.BlockPos(absolute.x, helper.level.maxBuildHeight, absolute.z)
        val direction = net.minecraft.core.Direction.EAST
        val supports = (0..7).map { ceiling.relative(direction, it).below() }
        val beforeStates = supports.map(helper.level::getBlockState)
        val rejected = DemoRigSpawner.spawnAt(helper.level, ceiling, direction)
        helper.assertTrue(!rejected.success && supports.map(helper.level::getBlockState) == beforeStates,
            "Refusing a demo beyond build height must leave all supports unchanged")
        helper.setBlock(pos, com.simibubi.create.AllBlocks.SHAFT.defaultState)
        val shaft = helper.getBlockEntity(pos) as com.simibubi.create.content.kinetics.base.KineticBlockEntity
        val network = com.simibubi.create.content.kinetics.KineticNetwork()
        network.members[shaft] = 0f
        try {
            val before = com.goodcontent.transmissionlosses.network.LossCache.scanCount()
            val expected = com.goodcontent.transmissionlosses.network.NetworkRuntimeBridge.computeBlockLoss(shaft.blockState, shaft.speed)
            helper.assertTrue(expected > 0.0, "Fixture requires enabled positive shaft loss")
            val actual = network.calculateStress()
            helper.assertTrue(kotlin.math.abs(actual - expected) < 1e-5, "Native calculateStress must append published loss")
            helper.assertTrue(com.goodcontent.transmissionlosses.network.LossCache.scanCount() == before + 1, "Hook must publish one completed scan")
            helper.assertTrue(network.calculateStress() == actual, "Stable native calculation must preserve loss")
            helper.assertTrue(com.goodcontent.transmissionlosses.network.LossCache.scanCount() == before + 1, "Stable calculation must reuse cache")
            com.goodcontent.transmissionlosses.network.NetworkRuntimeBridge.invalidateTopology(network)
            helper.assertTrue(network.calculateStress() == actual, "Invalidated hook must recalculate the same loss")
            helper.assertTrue(com.goodcontent.transmissionlosses.network.LossCache.scanCount() == before + 2, "Invalidated calculation must complete another scan")

            // Real Create member/source fields, synthetic downstream workload.
            val chain = (0..2).map { offset ->
                val at = pos.east(offset)
                if (offset > 0) helper.setBlock(at, com.simibubi.create.AllBlocks.SHAFT.defaultState)
                (helper.getBlockEntity(at) as com.simibubi.create.content.kinetics.base.KineticBlockEntity).also {
                    it.setSpeed(32f)
                    if (offset > 0) it.source = helper.absolutePos(at.west())
                    network.members[it] = 0f
                }
            }
            com.goodcontent.transmissionlosses.network.NetworkRuntimeBridge.invalidateTopology(network)
            val idle = network.calculateStress()
            network.members[chain.last()] = 32f
            val loaded = network.calculateStress()
            helper.assertTrue(loaded > idle + 1028f && loaded < idle + 1029f,
                "One loaded stage should cost just over 4 SU at 1024 SU throughput: $loaded")
            network.members[chain.last()] = 0f
            helper.assertTrue(network.calculateStress() == idle, "Removing work must immediately release load losses")
        } finally {
            com.goodcontent.transmissionlosses.network.NetworkRuntimeBridge.invalidateTopology(network)
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "empty")
    fun linearSpeedScalingApplies(helper: GameTestHelper) {
        val breakdown = TransmissionBreakdown(shaftBlocks = 1, rpm = 32f)
        val expected = TransmissionLossConfig.shaftValue() * TransmissionLossConfig.speedMultiplier(32f)
        val actual = NetworkScanner.computeLoss(breakdown)
        if (kotlin.math.abs(expected - actual) > 1e-9) {
            helper.fail("Expected $expected but got $actual")
            return
        }
        helper.succeed()
    }
}
