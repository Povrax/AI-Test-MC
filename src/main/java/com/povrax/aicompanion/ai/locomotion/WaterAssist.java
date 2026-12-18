package com.povrax.aicompanion.ai.locomotion;

import net.minecraft.world.phys.Vec3;

/**
 * Pure water-movement math: diving toward a submerged target and the shore
 * climb impulse. Kept side-effect free so game tests can pin the behaviour.
 */
public final class WaterAssist {
	/** Upward Y impulse applied when swimming into land (vanilla jump power). */
	public static final double SHORE_CLIMB_POWER = 0.42;
	/**
	 * Horizontal swim speed toward a submerged target, blocks/tick — capped
	 * to vanilla player swim physics (spec 3B item 5): 0.12.
	 */
	public static final double DIVE_HORIZONTAL_SPEED = 0.12;
	/** Vertical dive speed cap, blocks/tick (spec 3B item 5): 0.14. */
	private static final double DIVE_VERTICAL_SPEED = 0.14;

	// --- Aquatic survival (spec item 4) ---
	/** Below this air supply the companion aborts dives and swims up. */
	public static final int AIR_DIVE_CANCEL = 90;
	/** Air supply that must be regained before diving resumes. */
	public static final int AIR_ASCEND_UNTIL = 240;
	/**
	 * Vertical swim-up speed while surfacing for air — the same vanilla
	 * player vertical swim cap (spec 3B item 5): 0.14.
	 */
	public static final double SURFACE_ASCENT_SPEED = 0.14;
	/** A target deeper than this below the companion is ignored (spec: 3.5). */
	public static final double DEEP_TARGET_DROP = 3.5;
	/** Hostiles this close at the surface keep the companion engaged (spec: 5.0). */
	public static final double SURFACE_THREAT_RADIUS = 5.0;
	/** Probability of making for dry shore after ignoring a deep target (spec: 70%). */
	public static final double SHORE_CHANCE = 0.70;

	private WaterAssist() {
	}

	/** True when the companion must cancel a dive and swim for air (spec item 4). */
	public static boolean needsAir(int airSupply) {
		return airSupply < AIR_DIVE_CANCEL;
	}

	/** True once the low-oxygen ascent may stop (spec item 4). */
	public static boolean airRestored(int airSupply) {
		return airSupply >= AIR_ASCEND_UNTIL;
	}

	/** True when the target hangs deep below the companion (spec item 4). */
	public static boolean isDeepTarget(double selfY, double targetY) {
		return selfY - targetY > DEEP_TARGET_DROP;
	}

	/**
	 * True when a hostile sits at or near the surface within
	 * {@value #SURFACE_THREAT_RADIUS} blocks — the companion must not dive
	 * while one is around (spec item 4).
	 */
	public static boolean isSurfaceThreat(double selfX, double selfY, double selfZ,
			double threatX, double threatY, double threatZ, boolean threatUnderWater) {
		if (threatUnderWater) {
			return false;
		}
		double dx = threatX - selfX;
		double dy = threatY - selfY;
		double dz = threatZ - selfZ;
		return dx * dx + dy * dy + dz * dz <= SURFACE_THREAT_RADIUS * SURFACE_THREAT_RADIUS;
	}

	/**
	 * True when the companion should swim up for air: it is in water with a
	 * low air supply, or still below {@value #AIR_ASCEND_UNTIL} air after a
	 * low-oxygen ascent started (spec item 4).
	 */
	public static boolean shouldAscendForAir(boolean inWater, int airSupply, boolean ascendingForAir) {
		if (!inWater) {
			return false;
		}
		return ascendingForAir ? !airRestored(airSupply) : needsAir(airSupply);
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
