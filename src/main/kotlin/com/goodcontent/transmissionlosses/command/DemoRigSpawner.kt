package com.goodcontent.transmissionlosses.command

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BooleanProperty
import net.minecraft.world.level.block.state.properties.DirectionProperty
import net.minecraft.world.level.block.state.properties.EnumProperty
import net.minecraftforge.registries.ForgeRegistries

object DemoRigSpawner {
    fun spawn(player: ServerPlayer): SpawnResult {
        val forward = player.direction
        return spawnAt(player.serverLevel(), player.blockPosition().relative(forward, 3).above(), forward)
    }

    internal fun spawnAt(level: ServerLevel, origin: BlockPos, forward: Direction): SpawnResult {
        val placements = plan(origin, forward)
        val resolved = mutableMapOf<ResourceLocation, Block>()
        val supports = mutableListOf<Placement>()
        val parts = mutableListOf<Placement>()
        for (placement in placements) {
            val pos = placement.pos
            val below = pos.below()
            for (checked in listOf(pos, below)) {
                if (level.isOutsideBuildHeight(checked) || !level.worldBorder.isWithinBounds(checked) || !level.hasChunkAt(checked))
                    return SpawnResult(false, "Demo needs loaded positions inside world bounds: ${checked.toShortString()}.")
            }
            val previous = level.getBlockState(pos)
            if (!previous.isAir || level.getBlockEntity(pos) != null)
                return SpawnResult(false, "Demo rig area is blocked at ${pos.toShortString()}.")
            val support = level.getBlockState(below)
            if (support.isAir && level.getBlockEntity(below) == null)
                supports += Placement(below, support, Blocks.ANDESITE.defaultBlockState())
            else if (support.canBeReplaced())
                return SpawnResult(false, "Demo support is obstructed at ${below.toShortString()}.")
            val block = resolved[placement.blockId] ?: resolveBlock(placement.blockId)?.also { resolved[placement.blockId] = it }
                ?: return SpawnResult(false, "Missing Create block ${placement.blockId}.")
            parts += Placement(pos, previous, placement.configure(block.defaultBlockState()))
        }

        val written = mutableListOf<Placement>()
        try {
            for (placement in supports + parts) {
                val (pos, before, after) = placement
                check(level.hasChunkAt(pos) && level.getBlockState(pos) == before && level.getBlockEntity(pos) == null) {
                    "position changed at ${pos.toShortString()}"
                }
                written += placement
                check(level.setBlock(pos, after, Block.UPDATE_ALL)) { "write rejected at ${pos.toShortString()}" }
            }
        } catch (failure: RuntimeException) {
            var rollbackIncomplete = false
            for ((pos, before, after) in written.asReversed()) {
                try {
                    if (!level.hasChunkAt(pos)) { rollbackIncomplete = true; continue }
                    val current = level.getBlockState(pos)
                    if (current == before) continue
                    if (!current.`is`(after.block) || !level.setBlock(pos, before, Block.UPDATE_ALL or Block.UPDATE_SUPPRESS_DROPS))
                        rollbackIncomplete = true
                } catch (cleanup: RuntimeException) {
                    if (failure !== cleanup) failure.addSuppressed(cleanup)
                    rollbackIncomplete = true
                }
            }
            val detail = if (rollbackIncomplete) " Some demo positions could not be rolled back." else " Demo changes were rolled back."
            return SpawnResult(false, "Could not spawn demo rig: ${failure.message}.$detail")
        }

        return SpawnResult(
            success = true,
            message = "Spawned demo rig at ${origin.x} ${origin.y} ${origin.z}. Look at the motor or a shaft and run /transloss debug here."
        )
    }

    private fun plan(origin: BlockPos, forward: Direction): List<BlockPlacement> {
        val axis = forward.axis
        return listOf(
            BlockPlacement(origin, id("creative_motor")) { state -> setDirection(state, forward) },
            BlockPlacement(origin.relative(forward, 1), id("shaft")) { state -> setAxis(state, axis) },
            BlockPlacement(origin.relative(forward, 2), id("cogwheel")) { state -> setAxis(state, axis) },
            BlockPlacement(origin.relative(forward, 3), id("large_cogwheel")) { state -> setAxis(state, axis) },
            BlockPlacement(origin.relative(forward, 4), id("gearbox")) { state -> setAxis(state, axis) },
            BlockPlacement(origin.relative(forward, 5), id("andesite_encased_shaft")) { state -> setAxis(state, axis) },
            BlockPlacement(origin.relative(forward, 6), id("encased_chain_drive")) { state ->
                setBoolean(setAxis(state, axis), "connected_along_first_coordinate", axis != Direction.Axis.X)
            },
            BlockPlacement(origin.relative(forward, 7), id("shaft")) { state -> setAxis(state, axis) }
        )
    }

    private fun resolveBlock(id: ResourceLocation): Block? =
        if (ForgeRegistries.BLOCKS.containsKey(id)) ForgeRegistries.BLOCKS.getValue(id)?.takeUnless { it === Blocks.AIR } else null

    private data class Placement(val pos: BlockPos, val before: BlockState, val after: BlockState)

    private fun id(path: String) = ResourceLocation("create", path)

    private fun setDirection(state: BlockState, direction: Direction): BlockState {
        val property = state.properties.firstOrNull { it.name == "facing" } as? DirectionProperty ?: return state
        return state.setValue(property, direction)
    }

    private fun setAxis(state: BlockState, axis: Direction.Axis): BlockState {
        val property = state.properties.firstOrNull { it.name == "axis" } as? EnumProperty<*> ?: return state
        @Suppress("UNCHECKED_CAST")
        return state.setValue(property as EnumProperty<Direction.Axis>, axis)
    }

    private fun setBoolean(state: BlockState, name: String, value: Boolean): BlockState {
        val property = state.properties.firstOrNull { it.name == name } as? BooleanProperty ?: return state
        return state.setValue(property, value)
    }

    private data class BlockPlacement(
        val pos: BlockPos,
        val blockId: ResourceLocation,
        val configure: (BlockState) -> BlockState
    )

    data class SpawnResult(
        val success: Boolean,
        val message: String
    )
}
