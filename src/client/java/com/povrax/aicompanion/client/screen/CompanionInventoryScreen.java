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
 * Companion inventory GUI (spec item 8 + 3B item 3 + 4A item 2): a 3D
 * entity preview on the left, the companion's 4 armor slots, main-hand /
 * off-hand, the 27-slot backpack, the player's 36 inventory slots
 * (9 x 3 + hotbar), full 10-icon Health / Armor / Hunger bars with exact
 * numbers ({@code 24/24}, {@code X/20}, {@code 20/20}), and the Follow /
 * Stay toggle button.
 *
 * <p>Authentic vanilla light-gray theme (spec 4A item 2): {@code #C6C6C6}
 * panel fill with a 2px {@code #FFFFFF} top/left bevel, 2px
 * {@code #555555} bottom/right bevel and a {@code #000000} outer border.
 * Every slot is a crisp dark-gray frame — {@code #8B8B8B} interior with a
 * {@code #373737} top/left inner shadow and {@code #FFFFFF} bottom/right
 * inner highlight.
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

	/** Vanilla light-gray panel colors (spec 4A item 2). */
	private static final int PANEL_FILL = 0xFFC6C6C6;
	private static final int PANEL_LIGHT = 0xFFFFFFFF;
	private static final int PANEL_DARK = 0xFF555555;
	private static final int PANEL_BORDER = 0xFF000000;

	/** Crisp dark-gray slot frames (spec 4A item 2): interior + inner bevel. */
	private static final int SLOT_INTERIOR = 0xFF8B8B8B;
	private static final int SLOT_SHADOW = 0xFF373737;
	private static final int SLOT_HIGHLIGHT = 0xFFFFFFFF;

	/** Stat bar rows below the companion section (spec 3B item 3). */
	private static final int STAT_ROW_ONE = 114;
	private static final int STAT_ROW_TWO = 126;

	/** Follow / Stay toggle (spec 4A item 2), below the portrait. */
	private static final int FOLLOW_BUTTON_X = 84;
	private static final int FOLLOW_BUTTON_Y = 94;
	private static final int FOLLOW_BUTTON_WIDTH = 96;
	private static final int FOLLOW_BUTTON_HEIGHT = 16;

	private Button followButton;

	public CompanionInventoryScreen(CompanionMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, 290, 230);
		this.titleLabelX = 8;
		this.titleLabelY = 4;
		this.inventoryLabelX = 8;
		this.inventoryLabelY = 138;
	}

	@Override
	protected void init() {
		super.init();
		this.followButton = this.addRenderableWidget(Button.builder(this.followLabel(), button -> {
			if (this.menu != null) {
				ClientPlayNetworking.send(new CompanionNetwork.ToggleFollowPayload(this.menu.getEntityId()));
			}
		}).bounds(this.leftPos + FOLLOW_BUTTON_X, this.topPos + FOLLOW_BUTTON_Y,
				FOLLOW_BUTTON_WIDTH, FOLLOW_BUTTON_HEIGHT).build());
	}

	/**
	 * Action label (spec 4A item 2): shows what the click will do — a
	 * staying (seated) companion offers "Follow", a following one "Stay".
	 */
	private Component followLabel() {
		CompanionEntity companion = this.menu != null ? this.menu.getCompanion() : null;
		return Component.literal(companion != null && companion.isOrderedToSit() ? "Follow" : "Stay");
	}

	@Override
	public void extractLabels(GuiGraphicsExtractor graphics) {
		// Our title plus the player-inventory caption above its slot rows —
		// no vanilla captions anywhere else on this screen.
		graphics.text(this.font, this.title, this.titleLabelX, this.titleLabelY,
				net.minecraft.util.CommonColors.DARK_GRAY, false);
		graphics.text(this.font, this.playerInventoryTitle, this.inventoryLabelX, this.inventoryLabelY,
				net.minecraft.util.CommonColors.DARK_GRAY, false);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
		int xo = this.leftPos;
		int yo = this.topPos;

		// Authentic vanilla light-gray panel (spec 4A item 2): black outer
		// border, 2px white top/left bevel, 2px #555 bottom/right bevel,
		// #C6C6C6 fill.
		graphics.fill(xo, yo, xo + this.imageWidth, yo + this.imageHeight, PANEL_BORDER);
		graphics.fill(xo + 1, yo + 1, xo + this.imageWidth - 1, yo + this.imageHeight - 1, PANEL_FILL);
		graphics.fill(xo + 1, yo + 1, xo + this.imageWidth - 1, yo + 3, PANEL_LIGHT);
		graphics.fill(xo + 1, yo + 1, xo + 3, yo + this.imageHeight - 1, PANEL_LIGHT);
		graphics.fill(xo + 1, yo + this.imageHeight - 3, xo + this.imageWidth - 1, yo + this.imageHeight - 1,
				PANEL_DARK);
		graphics.fill(xo + this.imageWidth - 3, yo + 1, xo + this.imageWidth - 1, yo + this.imageHeight - 1,
				PANEL_DARK);

		// 3D entity preview on the left (spec item 8): rotates toward the mouse.
		CompanionEntity companion = this.menu.getCompanion();
		if (companion != null && companion.isAlive()) {
			EntityPortraitWidget.extractEntityInInventoryFollowsMouse(
					graphics, xo + 8, yo + 14, xo + 78, yo + 86, 34.0F, 0.0625F, companion);
		}

		// Follow / Stay button keeps its label in sync with the entity state
		// (the server may flip it while this screen is open).
		if (this.followButton != null) {
			this.followButton.setMessage(this.followLabel());
		}

		// Crisp dark-gray slot frames for EVERY bound slot: the companion's
		// 33 and the player's 36 (spec 4A item 2).
		for (Slot slot : this.menu.slots) {
			int sx = xo + slot.x;
			int sy = yo + slot.y;
			graphics.fill(sx, sy, sx + 16, sy + 16, SLOT_INTERIOR);
			graphics.fill(sx, sy, sx + 16, sy + 1, SLOT_SHADOW);
			graphics.fill(sx, sy, sx + 1, sy + 16, SLOT_SHADOW);
			graphics.fill(sx, sy + 15, sx + 16, sy + 16, SLOT_HIGHLIGHT);
			graphics.fill(sx + 15, sy, sx + 16, sy + 16, SLOT_HIGHLIGHT);
		}

		// Full 10-icon stat bars + exact numbers (spec 3B item 3):
		// 24/24 HP, X/20 Armor, 20/20 Hunger.
		float maxHealth = companion != null ? companion.getMaxHealth() : 24.0F;
		float health = companion != null ? companion.getHealth() : 0.0F;
		int armor = companion != null ? companion.getArmorValue() : 0;
		int food = companion != null ? companion.getFoodLevel() : 20;

		drawIconBar(graphics, xo + 8, yo + STAT_ROW_ONE, HEART_FULL, HEART_HALF, HEART_EMPTY,
				health, maxHealth);
		graphics.text(this.font, Math.round(health) + "/" + Math.round(maxHealth),
				xo + 102, yo + STAT_ROW_ONE, 0xFF5555, false);

		drawIconBar(graphics, xo + 150, yo + STAT_ROW_ONE, ARMOR_FULL, ARMOR_HALF, ARMOR_EMPTY,
				armor, 20.0F);
		graphics.text(this.font, armor + "/20", xo + 244, yo + STAT_ROW_ONE, 0xAAAAAA, false);

		drawIconBar(graphics, xo + 8, yo + STAT_ROW_TWO, FOOD_FULL, FOOD_HALF, FOOD_EMPTY,
				food, 20.0F);
		graphics.text(this.font, food + "/20", xo + 102, yo + STAT_ROW_TWO, 0xFFAA00, false);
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
