package com.povrax.aicompanion.ai.follow;

import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;

/**
 * Phase 6 (spec 6 item 1): the idle wander goal honours the hold order.
 *
 * <p>A seated companion ({@link CompanionEntity#isOrderedToSit()}) and a
 * STAY-ordered companion ({@link CompanionEntity#isStanceStay()}) must
 * "completely prevent walking" — the vanilla stroll goal would otherwise
 * keep shuffling them around the moment the sit goal releases the MOVE
 * flag.
 */
public class StanceStrollGoal extends WaterAvoidingRandomStrollGoal {
	private final CompanionEntity companion;

	public StanceStrollGoal(CompanionEntity companion, double speedModifier) {
		super(companion, speedModifier);
		this.companion = companion;
	}

	@Override
	public boolean canUse() {
		return !this.companion.isMovementLocked() && super.canUse();
	}

	@Override
	public boolean canContinueToUse() {
		return !this.companion.isMovementLocked() && super.canContinueToUse();
	}
}
