package com.goodcontent.transmissionlosses

import com.mojang.brigadier.CommandDispatcher
import com.goodcontent.transmissionlosses.command.TransmissionLossCommands
import com.goodcontent.transmissionlosses.config.TransmissionLossConfig
import com.goodcontent.transmissionlosses.network.LossCache
import com.goodcontent.transmissionlosses.network.NetworkRuntimeBridge
import net.minecraft.commands.CommandSourceStack
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.event.RegisterCommandsEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.event.server.ServerStoppedEvent
import net.minecraft.world.level.Level
import net.minecraftforge.event.TickEvent
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext
import com.goodcontent.transmissionlosses.diagnostics.PlaytestLog
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod

@Mod(TransmissionLossMod.MOD_ID)
class TransmissionLossMod {
    init {
        TransmissionLossConfig.register()
        LossCache.bootstrap()
        NetworkRuntimeBridge.bootstrap()
        MinecraftForge.EVENT_BUS.register(this)
        FMLJavaModLoadingContext.get().modEventBus.addListener<FMLCommonSetupEvent> {
            val ownFile = net.minecraftforge.fml.ModList.get().getModFileById(MOD_ID)
            val source = if (ownFile == null) "UNKNOWN" else PLAYTEST.sourceIdentity(
                ownFile.file.findResource("META-INF", "better-content-source.properties"))
            PLAYTEST.status("common", net.minecraftforge.fml.ModList.get().getModContainerById(MOD_ID)
                .map { container -> container.modInfo.version.toString() }.orElse("UNKNOWN"), source) {
                PlaytestLog.fields("enabled", TransmissionLossConfig.valueOrDefault(TransmissionLossConfig.enabled, true),
                    "integration", "create_present", "hook_execution", "UNKNOWN")
            }
        }
    }

    @SubscribeEvent
    fun onRegisterCommands(event: RegisterCommandsEvent) {
        register(event.dispatcher)
    }

    @SubscribeEvent
    fun onLevelUnload(event: LevelEvent.Unload) {
        (event.level as? Level)?.let(NetworkRuntimeBridge::unload)
    }

    @SubscribeEvent
    fun onServerStopped(event: ServerStoppedEvent) {
        // Release native level bindings between integrated-server lifetimes.
        NetworkRuntimeBridge.bootstrap()
        LossCache.bootstrap()
        PLAYTEST.reset("server")
    }

    @SubscribeEvent
    fun onServerTick(event: TickEvent.ServerTickEvent) {
        if (event.phase == TickEvent.Phase.END && PLAYTEST.enabled("summary")) PLAYTEST.summary("server")
    }

    private fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        TransmissionLossCommands.register(dispatcher)
    }

    companion object {
        const val MOD_ID = "transmission_losses"
        @JvmField val PLAYTEST = PlaytestLog(MOD_ID, PlaytestLog.Focus.POSITION, "network")
    }
}
