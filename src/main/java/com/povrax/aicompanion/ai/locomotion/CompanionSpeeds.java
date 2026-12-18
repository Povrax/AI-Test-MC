package com.povrax.aicompanion.ai.locomotion;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

/**
 * Single source of truth for companion movement speeds, calibrated against
 * vanilla player physics.
 *
 * <p>Ground speed model (fitted to the measured vanilla player: walk
 * 4.317 m/s, sprint 5.612 m/s): steady-state velocity scales as
 * {@code K * (navigation * MOVEMENT_SPEED)^2} with {@code K ≈ 2.399}
 * (blocks/tick per unit product squared, converted to m/s). Matching the
 * player's sprint therefore requires a movement product of ~0.342 for our
 * {@code 0.3} base attribute — reached by applying a transient
 * {@value #SPRINT_ATTRIBUTE_MULTIPLIER}x attribute multiplier (like the
 * player's own sprint) plus a navigation modifier of {@link #SPRINT_NAV}.
 *
 * <p>All sprint toggles in the mod go through {@link #setSprinting} so the
 * attribute multiplier is always added and removed symmetrically.
 */
public final class CompanionSpeeds {
	/** Navigation modifier for normal walking (vanilla pace). */
	public static final double WALK_NAV = 1.0;

	/** Vanilla player sprint velocity, metres per second. */
	public static final double VANILLA_PLAYER_SPRINT_MS = 5.6;

	/** Transient MOVEMENT_SPEED multiplier while sprinting (1 + 0.25 = 1.25x). */
	public static final double SPRINT_ATTRIBUTE_MULTIPLIER = 1.25;

	/**
	 * Navigation modifier used while sprinting. Combined with the 1.25x
	 * attribute multiplier on the 0.3 base attribute this yields a movement
	 * product of {@code 0.733 * 1.25 * 0.3 = 0.275}. Calibrated empirically
	 * from the speed GameTest (steady-state8.66 m/s at nav 0.912 → scale by
	 * {@code sqrt(target / measured)}); re-apply the same formula if the
	 * measured window drifts.
	 */
	public static final double SPRINT_NAV = 0.733;

	/** Sprinting kicks in beyond this distance from the destination. */
	public static final double SPRINT_START_DISTANCE = 6.0;

	private static final Identifier SPRINT_MODIFIER_ID = Identifier.fromNamespaceAndPath(
			AICompanion.MOD_ID, "sprint_speed");
	private static final AttributeModifier SPRINT_MODIFIER = new AttributeModifier(
			SPRINT_MODIFIER_ID, SPRINT_ATTRIBUTE_MULTIPLIER - 1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);

	private CompanionSpeeds() {
	}

	/**
	 * Toggles the sprint flag together with the transient 1.25x attribute
	 * multiplier. Idempotent — safe to call every tick.
	 */
	public static void setSprinting(CompanionEntity companion, boolean sprinting) {
		AttributeInstance attribute = companion.getAttribute(Attributes.MOVEMENT_SPEED);
		if (attribute != null) {
			if (sprinting && !attribute.hasModifier(SPRINT_MODIFIER_ID)) {
				attribute.addTransientModifier(SPRINT_MODIFIER);
			} else if (!sprinting && attribute.hasModifier(SPRINT_MODIFIER_ID)) {
				attribute.removeModifier(SPRINT_MODIFIER_ID);
			}
		}
		companion.setSprinting(sprinting);
	}

	/** True while the transient sprint multiplier is applied to the companion. */
	public static boolean hasSprintModifier(CompanionEntity companion) {
		AttributeInstance attribute = companion.getAttribute(Attributes.MOVEMENT_SPEED);
		return attribute != null && attribute.hasModifier(SPRINT_MODIFIER_ID);
	}
}
