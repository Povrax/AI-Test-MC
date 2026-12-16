package com.povrax.aicompanion.client.hud;

import com.povrax.aicompanion.client.CompanionClientConfig;
import com.povrax.aicompanion.client.CompanionClientState;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Small status card in the top-left corner: the companion's name, temperament,
 * current emote and health, plus its most recent line of dialogue.
 */
public final class CompanionHudElement implements HudElement {
	private static final int MARGIN = 6;
	private static final int LINE_HEIGHT = 10;
	private static final int PANEL_WIDTH = 168;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		Minecraft client = Minecraft.getInstance();
		CompanionClientConfig config = CompanionClientConfig.get();
		if (!config.showHud || client.player == null || client.gui.hud.isHidden()) {
			return;
		}

		CompanionClientState state = CompanionClientState.getLatest();
		if (state == null) {
			return;
		}

		Font font = client.font;
		boolean hasReply = config.showHudReply && !state.replyText.isEmpty();
		int lines = hasReply ? 2 : 1;
		int height = 6 + lines * LINE_HEIGHT + 2;
		int x = MARGIN;
		int y = MARGIN;

		graphics.fill(x, y, x + PANEL_WIDTH, y + height, 0x90000000);

		int accent = 0xFF000000 | state.personality.color;
		graphics.fill(x, y, x + 2, y + height, accent);

		int textX = x + 6;
		int textY = y + 4;
		String title = state.name + " · " + state.personality.displayName().getString()
				+ (state.emote.ordinal() != 0 ? " · " + state.emote.name().toLowerCase() : "");
		String trimmedTitle = font.plainSubstrByWidth(title, PANEL_WIDTH - 10);
		graphics.text(font, trimmedTitle, textX, textY, accent, true);

		if (hasReply) {
			String reply = "“" + state.replyText + "”";
			String trimmed = font.plainSubstrByWidth(reply, PANEL_WIDTH - 10);
			graphics.text(font, trimmed, textX, textY + LINE_HEIGHT, ChatFormatting.WHITE.getColor() | 0xFF000000, true);
		}

		// Thin health bar along the bottom edge of the panel.
		float maxHealth = 24.0F;
		float ratio = Math.max(0.0F, Math.min(1.0F, state.health / maxHealth));
		int barWidth = PANEL_WIDTH - 8;
		int barY = y + height - 3;
		graphics.fill(textX, barY, textX + barWidth, barY + 1, 0x80FFFFFF);
		graphics.fill(textX, barY, textX + Math.round(barWidth * ratio), barY + 1, 0xFF55FF55);
	}
}
