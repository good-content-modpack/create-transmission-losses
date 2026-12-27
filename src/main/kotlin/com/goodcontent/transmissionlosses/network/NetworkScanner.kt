package com.goodcontent.transmissionlosses.network

import com.goodcontent.transmissionlosses.config.TransmissionLossConfig

/**
 * Belts are counted as pulley-pair Manhattan span on purpose for stability across Create internals.
 */
object NetworkScanner {
    fun computeLoss(breakdown: TransmissionBreakdown, config: ConfigFingerprint = configFingerprint()): Double {
        if (!config.enabled) return 0.0
        if (breakdown.components.isNotEmpty()) {
            return breakdown.components.sumOf { component ->
                computeTypeLoss(1, component.kind.baseCost(config), component.rpm, config)
            }
        }
        val base = breakdown.shaftBlocks * config.shaft +
            breakdown.encasedShaftBlocks * config.encasedShaft +
            breakdown.cogwheels * config.cogwheel +
            breakdown.largeCogwheels * config.largeCogwheel +
            breakdown.gearboxes * config.gearbox +
            breakdown.beltSegments * config.beltSegment +
            breakdown.beltPulleys * config.beltPulley +
            breakdown.chainDrives * config.chainDrive
        return computeTypeLoss(1, base, breakdown.rpm, config)
    }

    fun computeTypeLoss(count: Int, baseCost: Double, rpm: Float, config: ConfigFingerprint = configFingerprint()): Double {
        if (!config.enabled || count <= 0 || baseCost <= 0.0) return 0.0
        return count * baseCost * TransmissionLossConfig.speedMultiplier(rpm, config.speedMode, config.baseRpm, config.k, config.maxMult)
    }

    fun computeComponentLoss(breakdown: TransmissionBreakdown, kind: TransmissionComponentKind,
                             config: ConfigFingerprint = configFingerprint()): Double =
        breakdown.components.asSequence().filter { it.kind == kind }
            .sumOf { component -> computeTypeLoss(1, kind.baseCost(config), component.rpm, config) }
}

enum class TransmissionComponentKind {
    SHAFT,
    ENCASED_SHAFT,
    COGWHEEL,
    LARGE_COGWHEEL,
    GEARBOX,
    BELT,
    CHAIN_DRIVE;

    internal fun baseCost(config: ConfigFingerprint): Double = when (this) {
        SHAFT -> config.shaft
        ENCASED_SHAFT -> config.encasedShaft
        COGWHEEL -> config.cogwheel
        LARGE_COGWHEEL -> config.largeCogwheel
        GEARBOX -> config.gearbox
        BELT -> config.beltSegment
        CHAIN_DRIVE -> config.chainDrive
    }
}

data class TransmissionComponent(val kind: TransmissionComponentKind, val rpm: Float)

data class TransmissionBreakdown(
    val shaftBlocks: Int = 0,
    val encasedShaftBlocks: Int = 0,
    val cogwheels: Int = 0,
    val largeCogwheels: Int = 0,
    val gearboxes: Int = 0,
    val beltSegments: Int = 0,
    val beltPulleys: Int = 0,
    val chainDrives: Int = 0,
    val rpm: Float = 0f,
    val components: List<TransmissionComponent> = emptyList()
)
