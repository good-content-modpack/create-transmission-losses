package com.goodcontent.transmissionlosses.mixin

import com.goodcontent.transmissionlosses.network.NetworkRuntimeBridge
import com.goodcontent.transmissionlosses.network.LossObservation
import com.simibubi.create.content.kinetics.KineticNetwork
import org.objectweb.asm.Opcodes
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Pseudo
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.Unique
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Pseudo
@Mixin(targets = ["com.simibubi.create.content.kinetics.KineticNetwork"], remap = false)
abstract class StressCalculatorMixin {
    @Shadow private var currentCapacity: Float = 0f
    @Shadow private var currentStress: Float = 0f
    @Unique private var sampledBaseStress: Float = Float.NaN
    @Unique private var sampledLoss: Float = 0f
    @Unique private var committingBaseStress: Float = Float.NaN
    @Unique private var committingLoss: Float = 0f
    @Unique private var discoveryBaseStress: Float = Float.NaN
    @Unique private var discoveryLoss: Float = 0f
    @Unique private var discoveryOverloaded: Boolean = false
    @Inject(method = ["calculateStress"], at = [At("RETURN")], cancellable = true, require = 0, remap = false)
    private fun appendNetworkLoss(cir: CallbackInfoReturnable<Float>) {
        val cached = NetworkRuntimeBridge.refreshLoss(this as KineticNetwork)
        sampledBaseStress = cir.returnValue
        val proposed = cached?.lossSu?.toFloat() ?: 0f
        sampledLoss = proposed.takeIf { it.isFinite() && it >= 0 && (sampledBaseStress + it).isFinite() } ?: 0f
        if (sampledLoss > 0) cir.returnValue = sampledBaseStress + sampledLoss
    }
    @Inject(method = ["updateStress", "updateNetwork"], at = [At(value = "INVOKE",
        target = "Lcom/simibubi/create/content/kinetics/KineticNetwork;calculateStress()F", shift = At.Shift.AFTER)], require = 0)
    private fun captureNativeUpdateSample(ci: CallbackInfo) {
        committingBaseStress = sampledBaseStress
        committingLoss = sampledLoss
    }
    @Inject(method = ["updateStress", "updateNetwork"], at = [At(value = "FIELD",
        target = "Lcom/simibubi/create/content/kinetics/KineticNetwork;currentStress:F", opcode = Opcodes.PUTFIELD,
        shift = At.Shift.AFTER)], require = 0)
    private fun recordNativeStressCommit(ci: CallbackInfo) {
        discoveryBaseStress = committingBaseStress
        discoveryLoss = committingLoss
    }
    @Inject(method = ["sync"], at = [At("TAIL")], remap = false)
    private fun signalCommittedOverload(ci: CallbackInfo) {
        val causedByLoss = LossObservation.isLossOverloaded(
            discoveryBaseStress, discoveryLoss, currentCapacity, currentStress)
        val previous = discoveryOverloaded
        discoveryOverloaded = causedByLoss
        NetworkRuntimeBridge.observeOverload(this as KineticNetwork, previous, causedByLoss,
            discoveryBaseStress, discoveryLoss, currentCapacity, currentStress)
        if (causedByLoss && !previous) {
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(
                com.goodcontent.transmissionlosses.api.TransmissionOverloadEvent(
                    this as KineticNetwork, discoveryBaseStress, discoveryLoss, currentCapacity))
        }
    }
}
