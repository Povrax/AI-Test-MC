package com.povrax.aicompanion.ai.locomotion;

import net.minecraft.world.phys.Vec3;

/**
 * Pure water-movement math: diving toward a submerged target and the shore
 * climb impulse. Kept side-effect free so game tests can pin the behaviour.
 */
public final class WaterAssist {
	/** Upward Y impulse applied when swimming into land (vanilla jump power). */
	public static final double SHORE_CLIMB_POWER = 0.42;
	/** Horizontal swim speed toward a submerged target, blocks/tick. */
	public static final double DIVE_HORIZONTAL_SPEED = 0.2;
	/** Vertical dive/climb speed cap, blocks/tick. */
	private static final double DIVE_VERTICAL_SPEED = 0.15;

	private WaterAssist() {
	}

	/**
	 * True when the companion should hop up onto land: swimming, physically
	 * colliding with a block, and actually heading somewhere (a target or its
	 * owner).
	 */
	public static boolean shouldClimb(boolean inWater, boolean horizontalCollision, boolean hasDestination) {
		return inWater && horizontalCollision && hasDestination;
	}

	/**
	 * Velocity that dives toward a submerged target: horizontal direct pursuit
	 * plus a clamped vertical component that descends when the target is below
	 * and ascends when it is above.
	 */
	public static Vec3 diveVelocity(Vec3 self, Vec3 target) {
		double dx = target.x - self.x;
		double dy = target.y - self.y;
		double dz = target.z - self.z;
		double horizontal = Math.sqrt(dx * dx + dz * dz);
		double vertical = Math.max(-DIVE_VERTICAL_SPEED, Math.min(DIVE_VERTICAL_SPEED, dy));
		if (horizontal < 1.0E-4) {
			return new Vec3(0.0, vertical, 0.0);
		}
		return new Vec3(dx / horizontal * DIVE_HORIZONTAL_SPEED, vertical, dz / horizontal * DIVE_HORIZONTAL_SPEED);
	}
}
