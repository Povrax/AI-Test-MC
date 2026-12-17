package com.povrax.aicompanion;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.povrax.aicompanion.ai.CompanionBrain;
import com.povrax.aicompanion.ai.CompanionMonsterAggro;
import com.povrax.aicompanion.ai.debug.CompanionDebugSessions;
import com.povrax.aicompanion.command.CompanionCommand;
import com.povrax.aicompanion.event.CompanionChatListener;
import com.povrax.aicompanion.network.CompanionNetwork;
import com.povrax.aicompanion.registry.ModItems;
import com.povrax.aicompanion.registry.ModMenus;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTab;

/**
 * Entry point of the AI Companion mod: one tameable, expressive buddy that chats
 * with you, reacts with body language and can be driven by chat messages,
 * voice (client side) or the {@code /companion} command.
 */
public final class AICompanion implements ModInitializer {
	public static final String MOD_ID = "aicompanion";
	public static final String MOD_NAME = "AI Companion";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_NAME);

	@Override
	public void onInitialize() {
		ModItems.register();
		// Companion inventory menu type (spec item 8).
		ModMenus.register();
		// Monsters aggro onto companions like players (spec item 7).
		CompanionMonsterAggro.register();

		// Vanilla's spawn-egg tab key is private; recreate it from its vanilla id.
		ResourceKey<CreativeModeTab> spawnEggsTab = ResourceKey.create(
				Registries.CREATIVE_MODE_TAB,
				Identifier.withDefaultNamespace("spawn_eggs"));
		CreativeModeTabEvents.modifyOutputEvent(spawnEggsTab)
				.register(output -> output.accept(ModItems.COMPANION_SPAWN_EGG));

		CompanionNetwork.registerPayloadTypes();
		CompanionNetwork.registerServerReceivers();

		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) ->
				CompanionCommand.register(dispatcher));

		CompanionChatListener.register();

		ServerLifecycleEvents.SERVER_STARTED.register(server -> CompanionBrain.get().onServerStarted(server));
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			CompanionBrain.get().onServerStopping();
			CompanionDebugSessions.get().clear();
		});
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			CompanionBrain.get().tick(server);
			CompanionDebugSessions.get().tick(server);
		});

		LOGGER.info("{} loaded — say hi to your new companion!", MOD_NAME);
	}
}
