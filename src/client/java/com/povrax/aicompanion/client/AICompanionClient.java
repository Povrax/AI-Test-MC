package com.povrax.aicompanion.client;

import java.nio.file.Path;

import com.mojang.blaze3d.platform.InputConstants;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.client.debug.CompanionDebugState;
import com.povrax.aicompanion.client.hud.CompanionDebugHudElement;
import com.povrax.aicompanion.client.hud.CompanionHudElement;
import com.povrax.aicompanion.client.render.CompanionRenderLayer;
import com.povrax.aicompanion.client.render.CompanionModel;
import com.povrax.aicompanion.client.render.CompanionRenderer;
import com.povrax.aicompanion.client.screen.CompanionConfigScreen;
import com.povrax.aicompanion.client.screen.CompanionInventoryScreen;
import com.povrax.aicompanion.client.voice.VoskSpeechRecognizer;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.network.CompanionNetwork;
import com.povrax.aicompanion.registry.ModEntities;
import com.povrax.aicompanion.registry.ModMenus;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.ModelLayerRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;

/**
 * Client entry point: renderer registration, the companion status HUD, key
 * bindings (voice push-to-talk, config screen) and the in-game assistant flow.
 */
public final class AICompanionClient implements ClientModInitializer {
	private static final SystemToast.SystemToastId VOICE_TOAST = new SystemToast.SystemToastId();

	private static KeyMapping voiceKey;
	private static KeyMapping configKey;
	private static KeyMapping debugKey;

	private static VoskSpeechRecognizer recognizer;
	private static boolean voiceKeyWasDown = false;

	@Override
	public void onInitializeClient() {
		ModelLayerRegistry.registerModelLayer(CompanionRenderLayer.MAIN, CompanionModel::createBodyLayer);
		// EntityRenderers.register is private in this version; register directly
		// into the client built-in registry the way vanilla test mods do.
		ResourceKey<EntityRendererProvider<?>> rendererKey = ResourceKey.create(
				ClientRegistries.ENTITY_RENDERER,
				BuiltInRegistries.ENTITY_TYPE.getKey(ModEntities.COMPANION));
		EntityRendererProvider<CompanionEntity> rendererProvider = CompanionRenderer::new;
		Registry.register(BuiltInClientRegistries.ENTITY_RENDERER, rendererKey, rendererProvider);

		// Companion inventory screen (spec item 8): register the screen
		// factory for our extended menu type the way the fabric menu
		// testmod does (MenuScreens.register over MENU_SCREEN).
		MenuScreens.register(
				(WritableRegistry<MenuScreens.ScreenConstructor<?, ?>>) BuiltInClientRegistries.MENU_SCREEN,
				ModMenus.COMPANION_INVENTORY,
				CompanionInventoryScreen::new);

		HudElementRegistry.attachElementBefore(
				VanillaHudElements.CHAT,
				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "companion_card"),
				new CompanionHudElement());
		HudElementRegistry.attachElementBefore(
				VanillaHudElements.CHAT,
				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "companion_debug"),
				new CompanionDebugHudElement());

		KeyMapping.Category category = KeyMapping.Category.register(
				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "main"));
		voiceKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.aicompanion.voice", InputConstants.KEY_V, category));
		configKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.aicompanion.config", InputConstants.KEY_K, category));
		debugKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.aicompanion.debug", InputConstants.KEY_F8, category));

		ClientPlayNetworking.registerGlobalReceiver(CompanionNetwork.CompanionStatePayload.TYPE, (payload, context) ->
				context.client().execute(() -> CompanionClientState.update(
						payload.entityId(), payload.name(), payload.personality(), payload.emote(),
						payload.health(), payload.distance(), payload.foodLevel(), payload.armor())));

		ClientPlayNetworking.registerGlobalReceiver(CompanionNetwork.CompanionReplyPayload.TYPE, (payload, context) ->
				context.client().execute(() -> {
					CompanionClientState.applyReply(payload.name(), payload.message());
					Minecraft client = context.client();
					CompanionClientConfig config = CompanionClientConfig.get();
					if (config.voiceFeedbackToasts) {
						showToast(client, Component.translatable("companion.aicompanion.toast.reply.title", payload.name()),
								Component.literal(payload.message()));
					}
				}));

		ClientPlayNetworking.registerGlobalReceiver(CompanionNetwork.CompanionDebugPayload.TYPE, (payload, context) ->
				context.client().execute(() -> CompanionDebugState.setLatest(payload)));

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			CompanionClientState.clear();
			CompanionDebugState.clear();
			if (recognizer != null) {
				recognizer.stop();
			}
		});

		ClientTickEvents.END_CLIENT_TICK.register(AICompanionClient::onEndTick);

		AICompanion.LOGGER.info("AI Companion client ready.");
	}

	private static void onEndTick(Minecraft client) {
		while (configKey != null && configKey.consumeClick()) {
			client.gui.setScreen(new CompanionConfigScreen(client.gui.screen()));
		}

		while (debugKey != null && debugKey.consumeClick() && client.player != null) {
			boolean next = !CompanionDebugState.isEnabled();
			CompanionDebugState.setEnabled(next);
			ClientPlayNetworking.send(new CompanionNetwork.DebugTogglePayload(next));
		}

		if (voiceKey == null) {
			return;
		}

		boolean down = voiceKey.isDown();
		boolean pressed = down && !voiceKeyWasDown;
		boolean released = !down && voiceKeyWasDown;
		voiceKeyWasDown = down;

		if (client.player == null) {
			return;
		}

		CompanionClientConfig config = CompanionClientConfig.get();

		if (pressed) {
			if (recognizer == null) {
				recognizer = new VoskSpeechRecognizer();
			}
			Path modelDir = config.resolvedModelDirectory();
			recognizer.start(modelDir);
			showToast(client, Component.translatable("companion.aicompanion.toast.voice.title"),
					Component.translatable("companion.aicompanion.toast.voice.listening"));
		}

		if (recognizer != null) {
			String complete = recognizer.pollText();
			if (complete != null && !complete.isBlank()) {
				ClientPlayNetworking.send(new CompanionNetwork.SpeechPayload(complete, true));
			}

			if (recognizer.getState() == VoskSpeechRecognizer.State.ERROR) {
				String error = recognizer.getLastError();
				recognizer.stop();
				showToast(client, Component.translatable("companion.aicompanion.toast.voice.title"),
						Component.translatable("companion.aicompanion.toast.voice.error", error));
			}
		}

		if (released && recognizer != null && recognizer.isListening()) {
			// Push-to-talk: releasing the key stops capture. Any utterance that was
			// still being finalized arrives with the last poll above.
			recognizer.stop();
		}
	}

	private static void showToast(Minecraft client, Component title, Component body) {
		if (client.gui != null) {
			SystemToast.addOrUpdate(client.gui.toastManager(), VOICE_TOAST, title, body);
		}
	}
}
