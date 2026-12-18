package com.povrax.aicompanion.client.screen;

import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.inventory.CompanionMenu;
import com.povrax.aicompanion.network.CompanionNetwork;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.social.EntityPortraitWidget;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.entity.player.Inventory;

/**
 * Companion inventory GUI (spec 5A item 5): a dark-slate 284x198 panel
 * with zero gaps between the two columns.
 *
 * <ul>
 *   <li>Left column — framed 3D preview (#14161C box), the 4 armor slots,
 *       the 2 hand slots, then the two side-by-side state toggle buttons
 *       (Follow/Stay, Passive/Aggressive) at y=90..104.</li>
 *   <li>Right column — the 9x3 backpack (x=120..280, y=14..66) above the
 *       inset stats card (y=72..106) grouping the 10-icon Health / Armor /
 *       Hunger bars with their exact numbers.</li>
 *   <li>Bottom — the player's 9x3 + hotbar on vanilla spacing from
 *       y=114 (hotbar y=172, ending at 188 inside the 198 panel).</li>
 * </ul>
 *
 * <p>Colors: {@code #1E2028} panel fill, {@code #3A3F4B} border,
 * {@code #14161C} slot / preview / card interiors, {@code #4A5060} 1px
 * frames. Hearts shake while health &le; 6 and the hunger icons jitter
 * while food &le; 6. Button labels always show the CURRENT state.
 */
public class CompanionInventoryScreen extends AbstractContainerScreen<CompanionMenu> {
	private static final Identifier HEART_FULL = Identifier.withDefaultNamespace("hud/heart/full");
	private static final Identifier HEART_HALF = Identifier.withDefaultNamespace("hud/heart/half");
	private static final Identifier HEART_EMPTY = Identifier.withDefaultNamespace("hud/heart/container");
	private static final Identifier ARMOR_FULL = Identifier.withDefaultNamespace("hud/armor_full");
	private static final Identifier ARMOR_HALF = Identifier.withDefaultNamespace("hud/armor_half");
	private static final Identifier ARMOR_EMPTY = Identifier.withDefaultNamespace("hud/armor_empty");
	private static final Identifier FOOD_FULL = Identifier.withDefaultNamespace("hud/food_full");
	private static final Identifier FOOD_HALF = Identifier.withDefaultNamespace("hud/food_half");
	private static final Identifier FOOD_EMPTY = Identifier.withDefaultNamespace("hud/food_empty");

	/** Dark-slate panel (spec 5A item 5). */
	private static final int PANEL_FILL = 0xFF1E2028;
	private static final int PANEL_BORDER = 0xFF3A3F4B;

	/** Slot / preview / stats-card interiors + their 1px frames. */
	private static final int INSET_FILL = 0xFF14161C;
	private static final int FRAME = 0xFF4A5060;

	/** Label colors: white pops on the dark slate. */
	private static final int LABEL_COLOR = 0xFFFFFFFF;
	private static final int HEALTH_COLOR = 0xFF6C6C;
	private static final int ARMOR_COLOR = 0xFFB0B0B0;
	private static final int HUNGER_COLOR = 0xFFAA00;

	/** Left-column state toggles (spec 5A item 5): y=90..104. */
	private static final int BUTTON_Y = 90;
	private static final int BUTTON_HEIGHT = 14;
	private static final int FOLLOW_BUTTON_X = 6;
	private static final int MODE_BUTTON_X = 60;
	private static final int BUTTON_WIDTH = 52;

	/** Inset stats card on the right column (spec 5A item 5). */
	private static final int CARD_X = 120;
	private static final int CARD_RIGHT = 280;
	private static final int CARD_Y = 72;
	private static final int CARD_BOTTOM = 106;
	private static final int BAR_X = 124;
	private static final int BAR_Y_ONE = 74;
	private static final int BAR_Y_TWO = 85;
	private static final int BAR_Y_THREE = 96;
	private static final int NUMBER_X = 216;

	private Button followButton;
	private Button modeButton;

	public CompanionInventoryScreen(CompanionMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, 284, 198);
		this.titleLabelX = 8;
		this.titleLabelY = 4;
		this.inventoryLabelX = 8;
		// Player caption sits between the buttons (end y=104) and the
		// player grid (y=114): 105 + 9px font ends exactly at 114.
		this.inventoryLabelY = 105;
	}

	@Override
	protected void init() {
		super.init();
		this.followButton = this.addRenderableWidget(Button.builder(this.followLabel(), button -> {
			if (this.menu != null) {
				ClientPlayNetworking.send(new CompanionNetwork.ToggleFollowPayload(this.menu.getEntityId()));
			}
		}).bounds(this.leftPos + FOLLOW_BUTTON_X, this.topPos + BUTTON_Y,
				BUTTON_WIDTH, BUTTON_HEIGHT).build());
		this.modeButton = this.addRenderableWidget(Button.builder(this.modeLabel(), button -> {
			if (this.menu != null) {
				ClientPlayNetworking.send(new CompanionNetwork.ToggleCombatModePayload(this.menu.getEntityId()));
			}
		}).bounds(this.leftPos + MODE_BUTTON_X, this.topPos + BUTTON_Y,
				BUTTON_WIDTH, BUTTON_HEIGHT).build());
	}

	/**
	 * Action label (spec 5A item 5): shows the CURRENT state — a staying
	 * (seated) companion offers "Stay", a following one "Follow".
	 */
	private Component followLabel() {
		CompanionEntity companion = this.menu != null ? this.menu.getCompanion() : null;
		return Component.literal(companion != null && companion.isOrderedToSit() ? "Stay" : "Follow");
	}

	/** Stance label (spec 5A item 5): "Passive" or "Aggressive". */
	private Component modeLabel() {
		CompanionEntity companion = this.menu != null ? this.menu.getCompanion() : null;
		return Component.literal(companion != null && companion.isPassive() ? "Passive" : "Aggressive");
	}

	@Override
	public void extractLabels(GuiGraphicsExtractor graphics) {
		// White labels on the dark slate (spec 5A item 5).
		graphics.text(this.font, this.title, this.titleLabelX, this.titleLabelY,
				LABEL_COLOR, false);
		graphics.text(this.font, this.playerInventoryTitle, this.inventoryLabelX, this.inventoryLabelY,
				LABEL_COLOR, false);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
		int xo = this.leftPos;
		int yo = this.topPos;

		// Dark-slate panel: 1px #3A3F4B border, #1E2028 fill (spec 5A item 5).
		graphics.fill(xo, yo, xo + this.imageWidth, yo + this.imageHeight, PANEL_BORDER);
		graphics.fill(xo + 1, yo + 1, xo + this.imageWidth - 1, yo + this.imageHeight - 1, PANEL_FILL);

		// Framed 3D preview box (6,14)-(76,86) with #14161C interior.
		graphics.fill(xo + 6, yo + 14, xo + 76, yo + 86, INSET_FILL);
		frameRect(graphics, xo + 6, yo + 14, xo + 76, yo + 86);

		CompanionEntity companion = this.menu.getCompanion();
		if (companion != null && companion.isAlive()) {
			EntityPortraitWidget.extractEntityInInventoryFollowsMouse(
					graphics, xo + 8, yo + 16, xo + 74, yo + 84, 34.0F, 0.0625F, companion);
		}

		// Inset stats card (120,72)-(280,106) grouping the three bars.
		graphics.fill(xo + CARD_X, yo + CARD_Y, xo + CARD_RIGHT, yo + CARD_BOTTOM, INSET_FILL);
		frameRect(graphics, xo + CARD_X, yo + CARD_Y, xo + CARD_RIGHT, yo + CARD_BOTTOM);

		// Buttons keep their labels in sync with the (server-mirrored)
		// entity state every frame (spec 5A item 5).
		if (this.followButton != null) {
			this.followButton.setMessage(this.followLabel());
		}
		if (this.modeButton != null) {
			this.modeButton.setMessage(this.modeLabel());
		}

		// Every bound slot: #14161C interior + 1px #4A5060 frame.
		for (Slot slot : this.menu.slots) {
			int sx = xo + slot.x;
			int sy = yo + slot.y;
			graphics.fill(sx, sy, sx + 16, sy + 16, INSET_FILL);
			frameRect(graphics, sx, sy, sx + 16, sy + 16);
		}

		// 10-icon bars + exact numbers inside the card (spec 5A item 5).
		float maxHealth = companion != null ? companion.getMaxHealth() : 24.0F;
		float health = companion != null ? companion.getHealth() : 0.0F;
		int armor = companion != null ? companion.getArmorValue() : 0;
		int food = companion != null ? companion.getFoodLevel() : 20;
		int animTick = this.minecraft != null && this.minecraft.level != null
				? (int) this.minecraft.level.getGameTime() : 0;

		// Low-HP hearts shake (≤ 6.0F), low-food icons jitter (≤ 6).
		int heartShake = health <= 6.0F ? (animTick / 2) % 2 : 0;
		int hungerJitter = food <= 6 ? (animTick / 2 + 1) % 2 : 0;

		drawIconBar(graphics, xo + BAR_X + heartShake, yo + BAR_Y_ONE, HEART_FULL, HEART_HALF, HEART_EMPTY,
				health, maxHealth);
		graphics.text(this.font, Math.round(health) + "/" + Math.round(maxHealth),
				xo + NUMBER_X, yo + BAR_Y_ONE, HEALTH_COLOR, false);

		drawIconBar(graphics, xo + BAR_X, yo + BAR_Y_TWO, ARMOR_FULL, ARMOR_HALF, ARMOR_EMPTY,
				armor, 20.0F);
		graphics.text(this.font, armor + "/20", xo + NUMBER_X, yo + BAR_Y_TWO, ARMOR_COLOR, false);

		drawIconBar(graphics, xo + BAR_X + hungerJitter, yo + BAR_Y_THREE, FOOD_FULL, FOOD_HALF, FOOD_EMPTY,
				food, 20.0F);
		graphics.text(this.font, food + "/20", xo + NUMBER_X, yo + BAR_Y_THREE, HUNGER_COLOR, false);
	}

	/** Draws a 1px #4A5060 frame around the given exclusive bounds. */
	private static void frameRect(GuiGraphicsExtractor graphics, int left, int top, int right, int bottom) {
		graphics.fill(left, top, right, top + 1, FRAME);
		graphics.fill(left, bottom - 1, right, bottom, FRAME);
		graphics.fill(left, top, left + 1, bottom, FRAME);
		graphics.fill(right - 1, top, right, bottom, FRAME);
	}

	/**
	 * Draws a 10-icon bar: each icon lights up (full / half / empty) as
	 * {@code value} crosses its {@code max / 10} slice.
	 */
	private void drawIconBar(GuiGraphicsExtractor graphics, int x, int y,
			Identifier full, Identifier half, Identifier empty, float value, float max) {
		float slice = max / 10.0F;
		for (int i = 0; i < 10; i++) {
			Identifier sprite = value >= (i + 1) * slice ? full
					: value >= i * slice + slice * 0.5F ? half
					: empty;
			graphics.blitSprite(GuiPipeline.TEXTURED, sprite, x + i * 9, y, 9, 9);
		}
	}
}
