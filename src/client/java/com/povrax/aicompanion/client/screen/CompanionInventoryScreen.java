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
 * Companion inventory GUI (spec 5A item 5 + Phase 6 spec 6 items 1-2): a
 * dark-slate 284x234 panel with zero gaps between the two columns.
 *
 * <ul>
 *   <li>Left column — framed 3D preview (#14161C box, y=14..104), the 4
 *       armor slots and the 2 hand slots.</li>
 *   <li>Right column — the 9x3 backpack (x=120..280, y=14..68) above the
 *       inset stats card (y=72..106) grouping the 10-icon Health / Armor /
 *       Hunger bars with their exact numbers.</li>
 *   <li>Two full-width button rows below both columns (y=108..122 and
 *       y=124..138): Follow&harr;Stay + the 3-way combat stance on row 1,
 *       Pickup + Auto-equip toggles on row 2.</li>
 *   <li>Bottom — the player's 9x3 + hotbar on vanilla spacing from
 *       y=150 (hotbar y=208, ending at 224 inside the 234 panel).</li>
 * </ul>
 *
 * <p>Colors: {@code #1E2028} panel fill, {@code #3A3F4B} border,
 * {@code #14161C} slot / preview / card interiors, {@code #4A5060} 1px
 * frames. Hearts shake while health &le; 6 and the hunger icons jitter
 * while food &le; 6.
 *
 * <p><b>Immediate feedback (spec 6 item 1):</b> every button writes an
 * optimistic pending label the moment it is clicked, so the text flips
 * before the server round-trip lands. The pending value is dropped as
 * soon as the synced entity data agrees (or after 20 game ticks), so the
 * label can never disagree with the real state for long.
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

	/** Dark-slate panel (spec 5A item 5 + Phase 6 height). */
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

	/** Two full-width button rows below the columns (spec 6 item 1). */
	private static final int BUTTON_HEIGHT = 14;
	private static final int BUTTON_ROW_ONE_Y = 108;
	private static final int BUTTON_ROW_TWO_Y = 124;
	private static final int BUTTON_LEFT_X = 6;
	private static final int BUTTON_RIGHT_X = 144;
	private static final int BUTTON_WIDTH = 134;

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

	/** Ticks an optimistic label is trusted before the sync must arrive. */
	private static final long PENDING_TIMEOUT_TICKS = 20L;

	private Button followButton;
	private Button modeButton;
	private Button pickupButton;
	private Button autoEquipButton;

	/** Optimistic state written on click, {@code -1} when settled. */
	private int pendingStance = -1;
	private int pendingMode = -1;
	private int pendingPickup = -1;
	private int pendingAutoEquip = -1;
	private long pendingSince;

	public CompanionInventoryScreen(CompanionMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, 284, 234);
		this.titleLabelX = 8;
		this.titleLabelY = 4;
		this.inventoryLabelX = 8;
		// Caption sits between button row 2 (ends y=138) and the player
		// grid (y=150): 140 + 9px font ends at 149.
		this.inventoryLabelY = 140;
	}

	@Override
	protected void init() {
		super.init();
		this.followButton = this.addRenderableWidget(Button.builder(this.followLabel(), button -> {
			if (this.menu != null) {
				this.pendingStance = this.stanceLabel() == CompanionEntity.STANCE_FOLLOW
						? CompanionEntity.STANCE_STAY : CompanionEntity.STANCE_FOLLOW;
				this.markPending();
				ClientPlayNetworking.send(new CompanionNetwork.ToggleFollowPayload(this.menu.getEntityId()));
			}
		}).bounds(this.leftPos + BUTTON_LEFT_X, this.topPos + BUTTON_ROW_ONE_Y,
				BUTTON_WIDTH, BUTTON_HEIGHT).build());
		this.modeButton = this.addRenderableWidget(Button.builder(this.modeLabel(), button -> {
			if (this.menu != null) {
				this.pendingMode = (this.modeLabelValue() + 1) % CompanionEntity.COMBAT_MODE_COUNT;
				this.markPending();
				ClientPlayNetworking.send(new CompanionNetwork.ToggleCombatModePayload(this.menu.getEntityId()));
			}
		}).bounds(this.leftPos + BUTTON_RIGHT_X, this.topPos + BUTTON_ROW_ONE_Y,
				BUTTON_WIDTH, BUTTON_HEIGHT).build());
		this.pickupButton = this.addRenderableWidget(Button.builder(this.pickupLabel(), button -> {
			if (this.menu != null) {
				this.pendingPickup = this.pickupOn() ? 0 : 1;
				this.markPending();
				ClientPlayNetworking.send(new CompanionNetwork.ToggleSettingPayload(
						this.menu.getEntityId(), CompanionEntity.SETTING_PICKUP));
			}
		}).bounds(this.leftPos + BUTTON_LEFT_X, this.topPos + BUTTON_ROW_TWO_Y,
				BUTTON_WIDTH, BUTTON_HEIGHT).build());
		this.autoEquipButton = this.addRenderableWidget(Button.builder(this.autoEquipLabel(), button -> {
			if (this.menu != null) {
				this.pendingAutoEquip = this.autoEquipOn() ? 0 : 1;
				this.markPending();
				ClientPlayNetworking.send(new CompanionNetwork.ToggleSettingPayload(
						this.menu.getEntityId(), CompanionEntity.SETTING_AUTO_EQUIP));
			}
		}).bounds(this.leftPos + BUTTON_RIGHT_X, this.topPos + BUTTON_ROW_TWO_Y,
				BUTTON_WIDTH, BUTTON_HEIGHT).build());
	}

	private void markPending() {
		this.pendingSince = this.currentGameTime();
	}

	private long currentGameTime() {
		return this.minecraft != null && this.minecraft.level != null
				? this.minecraft.level.getGameTime() : 0L;
	}

	private boolean pendingFresh() {
		return this.currentGameTime() - this.pendingSince < PENDING_TIMEOUT_TICKS;
	}

	private CompanionEntity companion() {
		return this.menu != null ? this.menu.getCompanion() : null;
	}

	/** Current movement stance, preferring a fresh optimistic click. */
	private int stanceLabel() {
		CompanionEntity companion = this.companion();
		int actual = companion != null ? companion.getStance() : CompanionEntity.STANCE_FOLLOW;
		if (this.pendingStance >= 0 && this.pendingFresh() && actual != this.pendingStance) {
			return this.pendingStance;
		}
		this.pendingStance = -1;
		return actual;
	}

	/** Current combat mode, preferring a fresh optimistic click. */
	private int modeLabelValue() {
		CompanionEntity companion = this.companion();
		int actual = companion != null ? companion.getCombatMode() : CompanionEntity.COMBAT_MODE_AGGRESSIVE;
		if (this.pendingMode >= 0 && this.pendingFresh() && actual != this.pendingMode) {
			return this.pendingMode;
		}
		this.pendingMode = -1;
		return actual;
	}

	private boolean pickupOn() {
		CompanionEntity companion = this.companion();
		boolean actual = companion == null || companion.isPickupEnabled();
		if (this.pendingPickup >= 0 && this.pendingFresh()
				&& actual != (this.pendingPickup == 1)) {
			return this.pendingPickup == 1;
		}
		this.pendingPickup = -1;
		return actual;
	}

	private boolean autoEquipOn() {
		CompanionEntity companion = this.companion();
		boolean actual = companion == null || companion.isAutoEquipEnabled();
		if (this.pendingAutoEquip >= 0 && this.pendingFresh()
				&& actual != (this.pendingAutoEquip == 1)) {
			return this.pendingAutoEquip == 1;
		}
		this.pendingAutoEquip = -1;
		return actual;
	}

	/**
	 * Action label (spec 5A item 5 + Phase 6 spec 6 item 1): shows the
	 * CURRENT stance — "Stay" while held (seated or STAY), "Follow" otherwise.
	 */
	private Component followLabel() {
		// Round-2 spec item 1: a seated companion (STANCE_SIT) still reads
		// "Stay" — the button keeps toggling STAY &harr; FOLLOW only.
		int stance = this.stanceLabel();
		boolean holding = stance == CompanionEntity.STANCE_STAY
				|| stance == CompanionEntity.STANCE_SIT;
		return Component.literal(holding ? "Stay" : "Follow");
	}

	/** Three-way combat stance label (spec 6 item 1). */
	private Component modeLabel() {
		return Component.literal(switch (this.modeLabelValue()) {
			case CompanionEntity.COMBAT_MODE_PASSIVE -> "Passive";
			case CompanionEntity.COMBAT_MODE_NEUTRAL -> "Neutral";
			default -> "Aggressive";
		});
	}

	/** Ground-pickup toggle label (spec 6 item 2). */
	private Component pickupLabel() {
		return Component.literal(this.pickupOn() ? "Pickup: ON" : "Pickup: OFF");
	}

	/** Best-gear auto-equip toggle label (spec 6 item 2). */
	private Component autoEquipLabel() {
		return Component.literal(this.autoEquipOn() ? "Auto-equip: ON" : "Auto-equip: OFF");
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

		// Framed 3D preview box (6,14)-(76,104) with #14161C interior.
		graphics.fill(xo + 6, yo + 14, xo + 76, yo + 104, INSET_FILL);
		frameRect(graphics, xo + 6, yo + 14, xo + 76, yo + 104);

		CompanionEntity companion = this.menu.getCompanion();
		if (companion != null && companion.isAlive()) {
			EntityPortraitWidget.extractEntityInInventoryFollowsMouse(
					graphics, xo + 8, yo + 16, xo + 74, yo + 102, 46.0F, 0.0625F, companion);
		}

		// Inset stats card (120,72)-(280,106) grouping the three bars.
		graphics.fill(xo + CARD_X, yo + CARD_Y, xo + CARD_RIGHT, yo + CARD_BOTTOM, INSET_FILL);
		frameRect(graphics, xo + CARD_X, yo + CARD_Y, xo + CARD_RIGHT, yo + CARD_BOTTOM);

		// Every button label tracks the CURRENT state every frame — plus the
		// optimistic pending value written on click (spec 6 item 1).
		if (this.followButton != null) {
			this.followButton.setMessage(this.followLabel());
		}
		if (this.modeButton != null) {
			this.modeButton.setMessage(this.modeLabel());
		}
		if (this.pickupButton != null) {
			this.pickupButton.setMessage(this.pickupLabel());
		}
		if (this.autoEquipButton != null) {
			this.autoEquipButton.setMessage(this.autoEquipLabel());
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

		// Phase 6 (spec 6 item 7b): the armor readout is clamped to the
		// vanilla 0..20 armor-point scale so it can never render "30/20".
		int armorDisplay = Math.max(0, Math.min(armor, 20));
		drawIconBar(graphics, xo + BAR_X, yo + BAR_Y_TWO, ARMOR_FULL, ARMOR_HALF, ARMOR_EMPTY,
				armorDisplay, 20.0F);
		graphics.text(this.font, armorDisplay + "/20", xo + NUMBER_X, yo + BAR_Y_TWO, ARMOR_COLOR, false);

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
