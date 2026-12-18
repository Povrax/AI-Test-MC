package com.povrax.aicompanion.client.hud;

import com.povrax.aicompanion.client.debug.CompanionDebugState;
import com.povrax.aicompanion.network.CompanionNetwork.CompanionDebugPayload;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * F8 telemetry overlay rendered under the status card: active goal, movement
 * mode, hazard score, target coordinates and the last ten decision lines plus
 * the most recent captured error.
 */
public final class CompanionDebugHudElement implements HudElement {
	private static final int MARGIN = 6;
	private static final int PANEL_TOP = 44;
	private static final int PANEL_WIDTH = 240;
	private static final int LINE_HEIGHT = 9;

	private static final int COLOR_PANEL = 0xB0000000;
	private static final int COLOR_HEADER = 0xFF55FFFF;
	private static final int COLOR_LABEL = 0xFFFFAA00;
	private static final int COLOR_VALUE = 0xFFFFFFFF;
	private static final int COLOR_ERROR = 0xFFFF5555;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		Minecraft client = Minecraft.getInstance();
		if (!CompanionDebugState.isEnabled() || client.player == null || client.gui.hud.isHidden()) {
			return;
		}
		CompanionDebugPayload payload = CompanionDebugState.latest();
		if (payload == null) {
			return;
		}

		Font font = client.font;
		String[] decisionLines = payload.decisions().isEmpty()
				? new String[0]
				: payload.decisions().split("\n", 11);
		boolean hasError = payload.lastError() != null && !payload.lastError().isEmpty();
		int lines = 6 + decisionLines.length + (hasError ? 1 : 0);
		int height = 6 + lines * LINE_HEIGHT;

		int x = MARGIN;
		int y = PANEL_TOP;
		graphics.fill(x, y, x + PANEL_WIDTH, y + height, COLOR_PANEL);
		graphics.fill(x, y, x + 2, y + height, COLOR_HEADER);

		int textX = x + 6;
		int textY = y + 4;
		int index = 0;

		graphics.text(font, "COMPANION DEBUG  [F8]", textX, textY + index++ * LINE_HEIGHT, COLOR_HEADER, true);
		graphics.text(font, "goal    " + trim(font, payload.goal(), PANEL_WIDTH - 60),
				textX, textY + index++ * LINE_HEIGHT, COLOR_VALUE, true);
		graphics.text(font, "mode    " + payload.speedMode() + "   hazard " + format(payload.hazardScore())
						+ "   hp " + format(payload.health()) + "/24",
				textX, textY + index++ * LINE_HEIGHT, COLOR_VALUE, true);
		graphics.text(font, "target  " + formatTarget(payload), textX, textY + index++ * LINE_HEIGHT, COLOR_VALUE, true);
		graphics.text(font, "-- decisions --", textX, textY + index++ * LINE_HEIGHT, COLOR_LABEL, true);

		for (String line : decisionLines) {
			if (index >= 6 + decisionLines.length) {
				break;
			}
			graphics.text(font, trim(font, line, PANEL_WIDTH - 12),
					textX, textY + index++ * LINE_HEIGHT, COLOR_VALUE, true);
		}

		if (hasError) {
			graphics.text(font, trim(font, "! " + payload.lastError(), PANEL_WIDTH - 12),
					textX, textY + index * LINE_HEIGHT, COLOR_ERROR, true);
		}
	}

	private static String formatTarget(CompanionDebugPayload payload) {
		if (Float.isNaN(payload.targetX())) {
			return "-";
		}
		return format(payload.targetX()) + ", " + format(payload.targetY()) + ", " + format(payload.targetZ());
	}

	private static String format(float value) {
		if (Float.isNaN(value)) {
			return "-";
		}
		return String.valueOf(Math.round(value * 10.0F) / 10.0F);
	}

	private static String trim(Font font, String text, int maxWidth) {
		return font.plainSubstrByWidth(text, maxWidth);
	}
}
