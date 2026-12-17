package com.povrax.aicompanion.client.screen;

import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.inventory.CompanionMenu;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.social.EntityPortraitWidget;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;

/**
 * Companion inventory GUI (spec item 8): a 3D entity preview on the left,
 * 4 armor slots, main-hand / off-hand slots, the 27-slot backpack, and a
 * live Health / Armor / Hunger stat row (spec item 9).
 *
 * <p>Slot widgets come from {@link AbstractContainerScreen} automatically —
 * this class only draws the panel, the portrait and the stats.
 */
public class CompanionInventoryScreen extends AbstractContainerScreen<CompanionMenu> {
	private static final Identifier HEART_FULL = Identifier.withDefaultNamespace("hud/heart/full");
	private static final Identifier ARMOR_FULL = Identifier.withDefaultNamespace("hud/armor_full");
	private static final Identifier FOOD_FULL = Identifier.withDefaultNamespace("hud/food_full");

	public CompanionInventoryScreen(CompanionMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, 290, 110);
		this.titleLabelX = 8;
		this.titleLabelY = 4;
	}

	@Override
	public void extractLabels(GuiGraphicsExtractor graphics) {
		// Only our own title — no vanilla player-inventory caption on this
		// companion-only screen.
		graphics.text(this.font, this.title, this.titleLabelX, this.titleLabelY,
				net.minecraft.util.CommonColors.DARK_GRAY, false);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
		int xo = this.leftPos;
		int yo = this.topPos;

		// Panel background.
		graphics.fill(xo, yo, xo + this.imageWidth, yo + this.imageHeight, 0xF0101020);
		graphics.fill(xo + 1, yo + 1, xo + this.imageWidth - 1, yo + this.imageHeight - 1, 0xE0282840);

		// 3D entity preview on the left (spec item 8): rotates toward the mouse.
		CompanionEntity companion = this.menu.getCompanion();
		if (companion != null && companion.isAlive()) {
			EntityPortraitWidget.extractEntityInInventoryFollowsMouse(
					graphics, xo + 8, yo + 14, xo + 78, yo + 86, 34.0F, 0.0625F, companion);
		}

		// Live stat row: Health / Armor / Hunger icons + values (spec item 9).
		int statY = yo + this.imageHeight - 16;
		float maxHealth = companion != null ? companion.getMaxHealth() : 24.0F;
		float health = companion != null ? companion.getHealth() : 0.0F;
		int armor = companion != null ? companion.getArmorValue() : 0;
		int food = companion != null ? companion.getFoodLevel() : 20;

		graphics.blitSprite(GuiPipeline.TEXTURED, HEART_FULL, xo + 8, statY, 9, 9);
		graphics.text(this.font, Math.round(health) + "/" + Math.round(maxHealth),
				xo + 19, statY, 0xFF5555, false);

		graphics.blitSprite(GuiPipeline.TEXTURED, ARMOR_FULL, xo + 74, statY, 9, 9);
		graphics.text(this.font, String.valueOf(armor), xo + 85, statY, 0xAAAAAA, false);

		graphics.blitSprite(GuiPipeline.TEXTURED, FOOD_FULL, xo + 120, statY, 9, 9);
		graphics.text(this.font, String.valueOf(food) + "/20", xo + 131, statY, 0xFFAA00, false);
	}
}
