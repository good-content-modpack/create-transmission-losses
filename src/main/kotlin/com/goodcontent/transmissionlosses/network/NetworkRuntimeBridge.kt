package com.goodcontent.transmissionlosses.network

import com.goodcontent.transmissionlosses.TransmissionLossMod
import com.goodcontent.transmissionlosses.diagnostics.PlaytestLog
import com.simibubi.create.content.kinetics.KineticNetwork
import com.simibubi.create.content.kinetics.base.KineticBlockEntity
import net.minecraft.network.chat.Component
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraftforge.registries.ForgeRegistries
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs

object NetworkRuntimeBridge {
    private data class NetworkBinding(val id: NetworkId, val level: net.minecraft.world.level.Level)
    private val bindings = Collections.synchronizedMap(IdentityHashMap<KineticNetwork, NetworkBinding>())
    data class BlockLossSummary(val individualLoss: Double, val network: NetworkTypeLoss?)
    data class NetworkTypeLoss(val su: Double, val count: Int, val kind: TransmissionComponentKind)

    fun bootstrap() {
        bindings.clear()
    }

    fun computeBlockLoss(state: BlockState, rpm: Float): Double {
        val config = configFingerprint()
        if (!config.enabled) return 0.0
        val kind = blockKind(state, config.includeEncased) ?: return 0.0
        return NetworkScanner.computeTypeLoss(1, TransmissionComponentKind.valueOf(kind.name).baseCost(config), rpm, config)
    }

    fun summarizeBlockLoss(blockEntity: KineticBlockEntity, state: BlockState): BlockLossSummary? {
        val config = configFingerprint()
        if (!config.enabled) return null
        val kind = blockKind(state, config.includeEncased) ?: return null
        val componentKind = TransmissionComponentKind.valueOf(kind.name)
        val rpm = blockEntity.theoreticalSpeed
        val individualLoss = NetworkScanner.computeTypeLoss(1, componentKind.baseCost(config), rpm, config)
        if (individualLoss <= 0.0) return null

        val cached = if (blockEntity.level?.isClientSide == false) cachedLossFromBlockEntity(blockEntity, config) else null
        return BlockLossSummary(individualLoss, networkTypeLoss(cached?.breakdown, componentKind, config))
    }

    internal fun networkTypeLoss(breakdown: TransmissionBreakdown?, kind: TransmissionComponentKind,
                                 config: ConfigFingerprint): NetworkTypeLoss? {
        if (breakdown == null) return null
        val count = breakdown.count(kind)
        return NetworkTypeLoss(NetworkScanner.computeComponentLoss(breakdown, kind, config), count, kind)
    }

    fun networkDetail(network: NetworkTypeLoss): Component {
        val kind = TransmissionBlockKind.valueOf(network.kind.name)
        return Component.translatableWithFallback("tooltip.transmission_losses.network", "across %1\$s %2\$s on network",
            network.count, kind.label(network.count))
    }

    fun resolveNetworkId(network: KineticNetwork): NetworkId? {
        val selection = NetworkIdentityAccumulator()
        networkMembers(network).forEach { member ->
            member.level?.let { selection.add(it.dimension().location().toString(), member.blockPos.asLong(), it) }
        }
        return selection.id()
    }

    // Native stress (including dynamic motors and clutches) can change without
    // topology or RPM changes. Never reuse a cached drag sample for branch loads.
    private val processingBlocks = setOf("mechanical_press", "mechanical_mixer", "mechanical_saw",
        "mechanical_drill", "millstone", "crushing_wheel", "deployer", "mechanical_crafter")

    fun loadedLoss(network: KineticNetwork, base: Float, unloadedCapacity: Float): Double {
        if (base <= 0f || network.members.isEmpty()) return 0.0
        val members = network.members.keys.toList()
        val positions = HashMap<Long, Int>(members.size)
        members.forEachIndexed { i, be -> positions[be.blockPos.asLong()] = i }
        val nodes = members.map { be ->
            val parent = be.source?.let { positions[it.asLong()] } ?: -1
            val gap = if (parent < 0) 0 else {
                val distance = kotlin.math.sqrt(be.blockPos.distSqr(members[parent].blockPos))
                (kotlin.math.round(distance).toInt() - 1).coerceAtLeast(0)
            }
            val stress = network.getActualStressOf(be).toDouble()
            val key = if (stress > 0) ForgeRegistries.BLOCKS.getKey(be.blockState.block) else null
            DriveLoad.Node(parent, gap, be.theoreticalSpeed, stress,
                if (be in network.sources) network.getActualCapacityOf(be).toDouble() else 0.0,
                key?.namespace == "create" && key.path in processingBlocks)
        }
        val result = DriveLoad.solve(nodes)
        if (!result.limited) return result.extra
        // Trip Create's normal overstress protection without destroying blocks.
        val available = unloadedCapacity + network.sources.keys.sumOf { network.getActualCapacityOf(it).toDouble() }
        return maxOf(result.extra, available * 1.001 + 1 - base)
    }

    fun refreshLoss(network: KineticNetwork, force: Boolean = false): CachedLoss? {
        val config = configFingerprint()
        cachedLoss(network, force, config)?.let { return it }
        val sample = sampleNetwork(network, config.includeEncased) ?: run { invalidateTopology(network); return null }
        LossCache.recordScan()
        bindings.put(network, NetworkBinding(sample.id, sample.level))?.let { old ->
            if (old.id != sample.id) LossCache.evict(old.id)
        }
        val log = TransmissionLossMod.PLAYTEST
        val observing = log.enabled("network")
        val previous = if (observing) LossCache.snapshot(sample.id) else null
        LossCache.set(sample.id, sample.gameTime, sample.breakdown, config)
        val published = LossCache.snapshot(sample.id)
        // Give the focused sibling first claim on this scan's shared token.
        if (published != null && log.traceEnabled("network")) {
            val pos = net.minecraft.core.BlockPos.of(sample.id.canonicalPosLong)
            log.trace("network", "network.scan.focus", PlaytestLog.Context("server", sample.id.dimension,
                sample.gameTime, "", "${pos.x},${pos.y},${pos.z}"), "published", "sampled") {
                PlaytestLog.fields("loss_su", published.lossSu, "rpm", sample.breakdown.rpm,
                    "shafts", sample.breakdown.shaftBlocks, "cogwheels", sample.breakdown.cogwheels,
                    "gearboxes", sample.breakdown.gearboxes, "belts", sample.breakdown.beltSegments)
            }
        }
        if (observing && published != null) {
            log.debug("network", "network.scan", PlaytestLog.Context.server(sample.id.dimension, sample.gameTime),
                "published", LossObservation.scanReason(previous, published, force)) {
                PlaytestLog.fields("network_pos_long", sample.id.canonicalPosLong,
                    "before_su", previous?.lossSu ?: "UNKNOWN", "after_su", published.lossSu,
                    "rpm", sample.breakdown.rpm, "components", sample.breakdown.components.size,
                    "scans", LossCache.scanCount(), "cache_hits", LossCache.cacheHitCount())
            }
        }
        return published
    }

    fun observeOverload(network: KineticNetwork, previous: Boolean, current: Boolean,
                        base: Float, loss: Float, capacity: Float, committedStress: Float) {
        val log = TransmissionLossMod.PLAYTEST
        if (!log.enabled("network")) return
        val transition = LossObservation.overloadTransition(previous, current) ?: return
        val binding = bindings[network] ?: return
        log.debug("network", "network.overload", PlaytestLog.Context.server(binding.id.dimension, binding.level.gameTime),
            "observed", transition) {
            PlaytestLog.fields("network_pos_long", binding.id.canonicalPosLong, "base_su", base,
                "loss_su", loss, "capacity_su", capacity, "committed_su", committedStress)
        }
    }

    fun refreshLossFromBlockEntity(blockEntity: KineticBlockEntity, force: Boolean = false): CachedLoss? {
        if (!blockEntity.hasNetwork()) return null
        val network = blockEntity.getOrCreateNetwork()
        val drag = refreshLoss(network, force) ?: return null
        if (!drag.configFingerprint.enabled) return drag
        val base = network.members.keys.sumOf { network.getActualStressOf(it).toDouble() }
        return drag.copy(lossSu = drag.lossSu + loadedLoss(network, base.toFloat(), 0f))
    }

    fun invalidateTopology(network: KineticNetwork) {
        bindings.remove(network)?.let { LossCache.evict(it.id) }
    }

    fun unload(level: Level) {
        synchronized(bindings) { bindings.entries.removeIf { it.value.level === level } }
        LossCache.evictScope(level)
    }

    fun invalidateSpeed(blockEntity: KineticBlockEntity) {
        if (!blockEntity.hasNetwork()) return
        bindings[blockEntity.getOrCreateNetwork()]?.let { LossCache.invalidate(it.id) }
    }

    private fun cachedLossFromBlockEntity(blockEntity: KineticBlockEntity, config: ConfigFingerprint): CachedLoss? =
        if (!blockEntity.hasNetwork()) null else cachedLoss(blockEntity.getOrCreateNetwork(), force = false, config = config)

    private fun cachedLoss(network: KineticNetwork, force: Boolean, config: ConfigFingerprint): CachedLoss? {
        val binding = bindings[network] ?: return null
        return LossCache.usableSnapshot(binding.id, binding.level.gameTime, force, config)
    }

    private fun sampleNetwork(network: KineticNetwork, includeEncased: Boolean): NetworkSample? {
        val members = networkMembers(network)
        if (members.isEmpty()) return null

        val selection = NetworkIdentityAccumulator()
        var gameTime = 0L
        var sampleLevel: net.minecraft.world.level.Level? = null
        var maxRpm = 0f
        val tally = BreakdownTally()

        members.forEach { member ->
            // Create's getActualStressOf uses theoretical speed, including stalled networks.
            val rpm = member.theoreticalSpeed
            member.level?.let { level ->
                selection.add(level.dimension().location().toString(), member.blockPos.asLong(), level)
                if (sampleLevel == null) sampleLevel = level
                gameTime = maxOf(gameTime, level.gameTime)
                val kind = blockKind(level.getBlockState(member.blockPos), includeEncased)
                countTransmissionBlock(kind, rpm, tally)
                if (rpm.isFinite()) maxRpm = maxOf(maxRpm, abs(rpm))
            }
        }

        val level = sampleLevel ?: return null
        return NetworkSample(
            id = selection.id() ?: return null,
            gameTime = gameTime,
            breakdown = tally.toBreakdown(maxRpm),
            level = level
        )
    }

    private fun networkMembers(network: KineticNetwork): Set<KineticBlockEntity> =
        network.members.keys + network.sources.keys

    internal fun selectNetworkId(members: Collection<NetworkMemberIdentity>): NetworkId? {
        val selection = NetworkIdentityAccumulator()
        members.forEach { selection.add(it.dimension, it.blockPos) }
        return selection.id()
    }

    internal data class NetworkMemberIdentity(val dimension: String?, val blockPos: Long)

    private class NetworkIdentityAccumulator {
        private var dimension: String? = null
        private var scope: Any? = null
        private var min = Long.MAX_VALUE
        private var mixed = false

        fun add(dimension: String?, pos: Long, scope: Any? = null) {
            if (dimension == null) return // Detached members cannot establish a world or cache key.
            if (this.dimension == null) {
                this.dimension = dimension
                this.scope = scope
            } else if (this.dimension != dimension || this.scope !== scope) mixed = true
            min = minOf(min, pos)
        }

        fun id(): NetworkId? = dimension?.takeUnless { mixed }?.let { NetworkId(it, min, scope) }
    }

    private fun countTransmissionBlock(kind: TransmissionBlockKind?, rpm: Float, tally: BreakdownTally) {
        when (kind) {
            TransmissionBlockKind.GEARBOX -> { tally.gearboxes += 1; tally.components += TransmissionComponent(TransmissionComponentKind.GEARBOX, rpm) }
            TransmissionBlockKind.LARGE_COGWHEEL -> { tally.largeCogwheels += 1; tally.components += TransmissionComponent(TransmissionComponentKind.LARGE_COGWHEEL, rpm) }
            TransmissionBlockKind.COGWHEEL -> { tally.cogwheels += 1; tally.components += TransmissionComponent(TransmissionComponentKind.COGWHEEL, rpm) }
            TransmissionBlockKind.BELT -> { tally.beltSegments += 1; tally.components += TransmissionComponent(TransmissionComponentKind.BELT, rpm) }
            TransmissionBlockKind.ENCASED_SHAFT -> { tally.encasedShaftBlocks += 1; tally.components += TransmissionComponent(TransmissionComponentKind.ENCASED_SHAFT, rpm) }
            TransmissionBlockKind.CHAIN_DRIVE -> { tally.chainDrives += 1; tally.components += TransmissionComponent(TransmissionComponentKind.CHAIN_DRIVE, rpm) }
            TransmissionBlockKind.SHAFT -> { tally.shaftBlocks += 1; tally.components += TransmissionComponent(TransmissionComponentKind.SHAFT, rpm) }
            null -> Unit
        }
    }

    private fun blockKind(state: BlockState, includeEncased: Boolean): TransmissionBlockKind? {
        val key = ForgeRegistries.BLOCKS.getKey(state.block) ?: return null
        if (key.namespace != "create") return null

        return when {
            key.path == "gearbox" -> TransmissionBlockKind.GEARBOX
            key.path == "large_cogwheel" || key.path.endsWith("_large_cogwheel") -> TransmissionBlockKind.LARGE_COGWHEEL
            key.path == "cogwheel" || key.path.endsWith("_cogwheel") -> TransmissionBlockKind.COGWHEEL
            key.path == "belt" -> TransmissionBlockKind.BELT
            key.path.contains("encased_shaft") && includeEncased -> TransmissionBlockKind.ENCASED_SHAFT
            key.path == "chain_conveyor" || key.path.contains("chain_drive") || key.path.contains("chain_gearshift") -> TransmissionBlockKind.CHAIN_DRIVE
            key.path == "shaft" || key.path.endsWith("_shaft") -> TransmissionBlockKind.SHAFT
            else -> null
        }
    }

    private data class NetworkSample(
        val id: NetworkId,
        val gameTime: Long,
        val breakdown: TransmissionBreakdown,
        val level: net.minecraft.world.level.Level
    )

    private data class BreakdownTally(
        var shaftBlocks: Int = 0,
        var encasedShaftBlocks: Int = 0,
        var cogwheels: Int = 0,
        var largeCogwheels: Int = 0,
        var gearboxes: Int = 0,
        var beltSegments: Int = 0,
        var beltPulleys: Int = 0,
        var chainDrives: Int = 0,
        val components: MutableList<TransmissionComponent> = mutableListOf()
    ) {
        fun toBreakdown(rpm: Float) = TransmissionBreakdown(
            shaftBlocks = shaftBlocks,
            encasedShaftBlocks = encasedShaftBlocks,
            cogwheels = cogwheels,
            largeCogwheels = largeCogwheels,
            gearboxes = gearboxes,
            beltSegments = beltSegments,
            beltPulleys = beltPulleys,
            chainDrives = chainDrives,
            rpm = rpm,
            components = components.toList()
        )
    }

    private enum class TransmissionBlockKind(private val singularLabel: String, private val pluralLabel: String) {
        SHAFT("shaft", "shafts"),
        ENCASED_SHAFT("encased shaft", "encased shafts"),
        COGWHEEL("cogwheel", "cogwheels"),
        LARGE_COGWHEEL("large cogwheel", "large cogwheels"),
        GEARBOX("gearbox", "gearboxes"),
        BELT("belt segment", "belt segments"),
        CHAIN_DRIVE("chain drive", "chain drives");

        fun label(count: Int): Component {
            val form = if (count == 1) "one" else "many"
            return Component.translatableWithFallback("tooltip.transmission_losses.kind.${name.lowercase()}.$form",
                if (count == 1) singularLabel else pluralLabel)
        }
    }
}
