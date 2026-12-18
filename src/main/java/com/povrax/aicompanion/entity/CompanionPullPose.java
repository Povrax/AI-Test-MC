package com.povrax.aicompanion.entity;

import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;

/**
 * Phase 6 polish (spec 1.21.4 item 8): the third-person pull-pose decision.
 * It lives in the COMMON source set (the renderer is client-only and never
 * loads on the game-test server) so the GameTest suite can assert exactly
 * which {@code HumanoidModel.ArmPose} the renderer will pick.
 */
public enum CompanionPullPose {
	/** Nothing is being drawn — plain empty / item pose. */
	NONE,
	/** Bow at full draw: {@code HumanoidModel.ArmPose.BOW_AND_ARROW}. */
	BOW,
	/** Crossbow mid-charge: {@code HumanoidModel.ArmPose.CROSSBOW_CHARGE}. */
	CROSSBOW_CHARGE,
	/** Crossbow loaded (charging done or simply carried loaded): CROSSBOW_HOLD. */
	CROSSBOW_HOLD;

	/**
	 * @param usingItem the companion currently has a use-item running
	 * @param useItem   that use-item stack (empty when not using)
	 * @param mainHand  the main-hand stack
	 */
	public static CompanionPullPose of(boolean usingItem, ItemStack useItem, ItemStack mainHand) {
		if (!usingItem) {
			// A loaded crossbow that is not being charged still reads as
			// "ready" in third person.
			return mainHand.getItem() instanceof CrossbowItem && CrossbowItem.isCharged(mainHand)
					? CROSSBOW_HOLD
					: NONE;
		}
		if (useItem.getItem() instanceof BowItem) {
			return BOW;
		}
		if (useItem.getItem() instanceof CrossbowItem) {
			return CrossbowItem.isCharged(mainHand) ? CROSSBOW_HOLD : CROSSBOW_CHARGE;
		}
		return NONE;
	}
}
