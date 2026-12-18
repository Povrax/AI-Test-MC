package com.povrax.aicompanion.event;

import com.povrax.aicompanion.ai.CompanionBrain;

import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.server.level.ServerPlayer;

/** Turns ordinary player chat into conversations with nearby owned companions. */
public final class CompanionChatListener {
	private CompanionChatListener() {
	}

	public static void register() {
		ServerMessageEvents.CHAT_MESSAGE.register((message, sender, boundChatType) -> {
			ServerPlayer player = sender;
			if (player == null) {
				return;
			}
			String text = message.signedContent();
			if (text == null || text.isBlank()) {
				text = message.decoratedContent().getString();
			}
			CompanionBrain.get().onPlayerChat(player, text);
		});
	}
}
