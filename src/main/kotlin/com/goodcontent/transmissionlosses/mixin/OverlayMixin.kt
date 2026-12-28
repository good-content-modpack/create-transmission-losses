package com.goodcontent.transmissionlosses.mixin

import com.simibubi.create.content.kinetics.base.KineticBlockEntity
import com.simibubi.create.foundation.utility.CreateLang
import com.goodcontent.transmissionlosses.network.NetworkRuntimeBridge
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Pseudo
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Pseudo
@Mixin(value = [KineticBlockEntity::class], remap = false)
abstract class OverlayMixin {
    @Suppress("UNUSED_PARAMETER", "USELESS_CAST")
    @Inject(method = ["addToGoggleTooltip"], at = [At("RETURN")], cancellable = true, require = 0, remap = false)
    private fun addTransmissionLossToGoggles(
        tooltip: MutableList<Component>,
        _isPlayerSneaking: Boolean,
        cir: CallbackInfoReturnable<Boolean>
    ) {
        val blockEntity = this as Any as KineticBlockEntity
        val level = blockEntity.level ?: return
        val state = level.getBlockState(blockEntity.blockPos)
        val summary = NetworkRuntimeBridge.summarizeBlockLoss(blockEntity, state) ?: return

        if (!cir.returnValue) {
            CreateLang.translate("gui.goggles.kinetic_stats").forGoggles(tooltip)
        }

        CreateLang.translate("tooltip.stressImpact")
            .style(ChatFormatting.GRAY)
            .forGoggles(tooltip)

        CreateLang.number(summary.individualLoss)
            .translate("generic.unit.stress")
            .style(ChatFormatting.AQUA)
            .space()
            .add((if (level.isClientSide)
                Component.translatableWithFallback("tooltip.transmission_losses.estimate", "transmission loss (local estimate)")
            else Component.translatableWithFallback("tooltip.transmission_losses.individual", "from transmission loss"))
                .withStyle(ChatFormatting.DARK_GRAY))
            .forGoggles(tooltip, 1)

        // A missing process-local binding is not evidence about the rest of the network.
        summary.network?.let { network ->
            CreateLang.number(network.su)
                .translate("generic.unit.stress")
                .style(ChatFormatting.AQUA)
                .space()
                .add(NetworkRuntimeBridge.networkDetail(network).copy().withStyle(ChatFormatting.DARK_GRAY))
                .forGoggles(tooltip, 1)
        }

        cir.returnValue = true
    }
}
