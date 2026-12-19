package com.povrax.aicompanion.ai.combat;

import java.util.List;
import java.util.function.ToDoubleFunction;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Pure decision math for the tactical combat AI — no world access, fully
 * unit-testable from game tests.
 *
 * <ul>
 *   <li>{@link #decide} picks the combat mode from health, distance and the
 *       attack cooldown (kiting: never trade hits, flee when nearly dead).</li>
 *   <li>{@link #dodgeVector} turns an incoming-arrow test into a sideways
 *       dodge impulse perpendicular to the arrow's flight.</li>
 *   <li>{@link #rotateY} builds the candidate retreat directions around the
 *       companion's "away from threat" vector.</li>
 * </ul>
 */
public final class CombatTactics {
	/** Distance at which a ready attack lands. */
	public static final double ATTACK_RANGE = 2.9;
	/** Distance the companion tries to hold while the attack cooldown runs. */
	public static final double KITE_RANGE = 3.2;
	/** Health ratio at which self-preservation overrides fighting. */
	public static final double FLEE_HEALTH_RATIO = 0.35;
	/** Vanilla creeper explosion radius — 3 blocks of full damage. */
	public static final double CREEPER_BLAST_RADIUS = 3.0;
	/** Above this alignment (0..1) an arrow is considered aimed at the companion. */
	public static final double ARROW_INCOMING_DOT = 0.85;
	/** Sideways impulse applied when dodging. */
	public static final double DODGE_SPEED = 0.55;
	/** Range in which hostiles count as a crowd for centroid kiting (spec item 9). */
	public static final double CROWD_RADIUS = 4.5;
	/** Closest-hostile intercept radius (spec 3B item 4): 4.5 blocks. */
	public static final double NEAREST_HOSTILE_RADIUS = 4.5;
	/** Standard-mob kite ring (spec 3B item 4): vanilla-pace targets (0.23–0.25). */
	public static final double KITE_RING_STANDARD = 3.8;
	/**
	 * Fast / teleporting kite ring (spec 3B item 4, widened by the
	 * 1.21.4 polish item 6): Endermen, baby zombies, vindicators and
	 * spiders all sit at speed >= {@value #FAST_TARGET_SPEED}, so they
	 * force this wider 5.5-block ring.
	 */
	public static final double KITE_RING_FAST = 5.5;
	/** Movement speed at or above which a target counts as fast (spec: 0.28). */
	public static final double FAST_TARGET_SPEED = 0.28;
	/** Escape rays must clear this many blocks (spec 3B item 5): 3.5. */
	public static final double ESCAPE_RAY_LENGTH = 3.5;
	/** Health ratio below which the PvP healing retreat starts (spec 3B item 6): 50%. */
	public static final double HEAL_HEALTH_RATIO = 0.50;
	/**
	 * Phase 6 polish (spec 1.21.4 item 5): below this health the companion
	 * ACTIVELY uses a healing item — splash Healing/Regen at its feet,
	 * drink it, or eat a golden apple — on a rolling 60-tick cooldown.
	 */
	public static final double HEAL_ACTION_RATIO = 0.65;
	/** Sprint-retreat distance while healing (spec 3B item 6): 6.5 blocks. */
	public static final double HEAL_RETREAT_DISTANCE = 6.5;
	/** Spear / trident strike reach (spec 5B item 8). */
	public static final double SPEAR_ATTACK_RANGE = 3.8;
	/** Spear strike pullback sprint distance (spec 5B item 8). */
	public static final double SPEAR_PULLBACK_DISTANCE = 4.5;
	/** Hostiles closer than this force melee (spec 5B item 7). */
	public static final double BOW_MELEE_BREACH = 6.0;
	/** Ranged perimeter: close inside this (spec 5B item 7). */
	public static final double RANGED_MIN = 10.0;
	/** Ranged perimeter: back off beyond this (spec 5B item 7). */
	public static final double RANGED_MAX = 16.0;
	/** Chase speed bands (spec 5B item 8): sprint at/above this, bhop beyond BHOP_DISTANCE. */
	public static final double WALK_BAND = 3.5;
	/** Above this chase distance a fast target gets the sprint+jump bhop chain. */
	/**
	 * Phase 6 polish (spec 1.21.4 item 3): APPROACH starts chaining
	 * sprint-jumps beyond this distance. Was 7.0 with a one-off 35%
	 * charge roll on top — both the band and the roll are gone.
	 */
	public static final double BHOP_DISTANCE = 4.5;
	/** Once-per-engagement chance to run the aggressive bhop charge (spec 5B item 8). */

	/** Full-draw bow velocity (getPowerForTime(20) * 3.0 = 3.0). */
	public static final float ARROW_BASE_SPEED = 3.0F;
	/** Target movement speed at or above which a chase target counts as fast (spec 5B item 8). */
	public static final double FAST_CHASE_SPEED = 0.28;

	/** Tactical mode for the current tick. */
	public enum Mode {
		/** Move in to strike or close the distance with a full cooldown. */
		APPROACH,
		/** Inside striking range with a full cooldown: attack now. */
		ATTACK,
		/** Too close while the cooldown runs: back off toward the safest vector. */
		KITE,
		/** At range with an empty cooldown: hold the ring / strafe. */
		STRAFE,
		/** Low health (or a creeper nearby): run and preserve the companion. */
		FLEE,
		/** No target. */
		HOLD
	}

	private CombatTactics() {
	}

	/**
	 * Chooses the mode for this tick.
	 *
	 * @param healthRatio current health divided by max health
	 * @param distance    distance to the target in blocks
	 * @param attackReady true when the attack cooldown has expired
	 */
	public static Mode decide(double healthRatio, double distance, boolean attackReady) {
		return decide(healthRatio, distance, attackReady, ATTACK_RANGE);
	}

	/**
	 * Overload with a dynamic reach: a trident/spear strikes from
	 * {@link #SPEAR_ATTACK_RANGE} instead of the vanilla {@link #ATTACK_RANGE}.
	 */
	public static Mode decide(double healthRatio, double distance, boolean attackReady, double attackRange) {
		if (healthRatio <= FLEE_HEALTH_RATIO) {
			return Mode.FLEE;
		}
		if (attackReady) {
			return distance <= attackRange ? Mode.ATTACK : Mode.APPROACH;
		}
		return distance < KITE_RANGE ? Mode.KITE : Mode.STRAFE;
	}

	/** Reach for the held weapon: trident/spear 3.8, everything else 2.9. */
	public static double attackRangeFor(net.minecraft.world.item.ItemStack held) {
		return held.getItem() instanceof net.minecraft.world.item.TridentItem
				? SPEAR_ATTACK_RANGE
				: ATTACK_RANGE;
	}

	/** Once-per-engagement aggressive bhop charge roll (spec 5B item 8): 35%. */
	/**
	 * Ballistic lead prediction (round-3 spec item 5): a three-pass
	 * iterative flight-time solve. Each pass re-measures the distance
	 * from the eye to the point the target will occupy at the previous
	 * estimate's flight time, so a fast or vertically moving target
	 * converges instead of being aimed at with a stale {@code t}.
	 * Gravity is the vanilla {@code +0.05 * t^2} blocks of extra aim
	 * height the arrow drops along the way.
	 */
	public static Vec3 predictAimPoint(Vec3 eye, Vec3 targetPos, Vec3 targetVelocityPerTick, double distance) {
		Vec3 aim = targetPos;
		double tFlight = distance / (double) ARROW_BASE_SPEED;
		for (int pass = 0; pass < 3; pass++) {
			tFlight = eye.distanceTo(aim) / (double) ARROW_BASE_SPEED;
			aim = targetPos
					.add(targetVelocityPerTick.scale(tFlight))
					.add(0.0D, 0.05D * tFlight * tFlight, 0.0D);
		}
		return aim;
	}

	/**
	 * Multi-threat shield bisector (spec 5A item 2): averages the unit
	 * directions of at least two threats that lie inside the current
	 * forward 180-degree arc and returns the yaw (degrees) to face them.
	 * Returns {@link Double#NaN} when fewer than two threats qualify.
	 *
	 * @param threats threat positions in world coordinates
	 * @param currentYaw companion yaw, 0 = +Z (south)
	 */
	public static double bisectorYaw(double selfX, double selfZ, double currentYaw, List<Vec3> threats) {
		if (threats.size() < 2) {
			return Double.NaN;
		}
		double fwdX = -Math.sin(Math.toRadians(currentYaw));
		double fwdZ = Math.cos(Math.toRadians(currentYaw));
		double sumX = 0.0D;
		double sumZ = 0.0D;
		int inside = 0;
		for (Vec3 threat : threats) {
			double dx = threat.x - selfX;
			double dz = threat.z - selfZ;
			double len = Math.sqrt(dx * dx + dz * dz);
			if (len < 1.0E-4) {
				continue;
			}
			if ((dx * fwdX + dz * fwdZ) / len >= 0.0D) {
				sumX += dx / len;
				sumZ += dz / len;
				inside++;
			}
		}
		if (inside < 2) {
			return Double.NaN;
		}
		double len = Math.sqrt(sumX * sumX + sumZ * sumZ);
		if (len < 1.0E-4) {
			return Double.NaN;
		}
		return Math.toDegrees(Math.atan2(-sumX, sumZ));
	}

	/**
	 * Returns a horizontal dodge impulse perpendicular to an incoming arrow, or
	 * {@link Vec3#ZERO} when the arrow is not a threat.
	 *
	 * @param arrowVelocity the arrow's current flight vector
	 * @param toCompanion   vector from the arrow toward the companion
	 */
	public static Vec3 dodgeVector(Vec3 arrowVelocity, Vec3 toCompanion) {
		double vx = arrowVelocity.x;
		double vz = arrowVelocity.z;
		double horizontal = Math.sqrt(vx * vx + vz * vz);
		if (horizontal < 1.0E-4) {
			return Vec3.ZERO;
		}
		vx /= horizontal;
		vz /= horizontal;

		double tx = toCompanion.x;
		double tz = toCompanion.z;
		double toLength = Math.sqrt(tx * tx + tz * tz);
		if (toLength < 1.0E-4) {
			return Vec3.ZERO;
		}
		tx /= toLength;
		tz /= toLength;

		if (vx * tx + vz * tz <= ARROW_INCOMING_DOT) {
			return Vec3.ZERO;
		}
		// 90° left of the arrow's flight path: guaranteed no forward component.
		return new Vec3(-vz * DODGE_SPEED, 0.0, vx * DODGE_SPEED);
	}

	/** Rotates a horizontal vector by {@code degrees} around Y. */
	public static Vec3 rotateY(Vec3 vector, double degrees) {
		double radians = Math.toRadians(degrees);
		double cos = Math.cos(radians);
		double sin = Math.sin(radians);
		return new Vec3(vector.x * cos - vector.z * sin, 0.0, vector.x * sin + vector.z * cos);
	}

	/**
	 * XZ centroid of every threat within {@link #CROWD_RADIUS} of
	 * {@code selfPos} (combat spec item 9). Returns {@link Vec3#ZERO} when
	 * no threat is close enough. Retreat vectors aim away from the crowd
	 * centroid instead of the single target when2+ hostiles qualify.
	 */
	public static Vec3 crowdCentroid(Vec3 selfPos, List<Vec3> threatPositions) {
		double sumX = 0.0;
		double sumZ = 0.0;
		int count = 0;
		for (Vec3 position : threatPositions) {
			double dx = position.x - selfPos.x;
			double dz = position.z - selfPos.z;
			if (dx * dx + dz * dz <= CROWD_RADIUS * CROWD_RADIUS) {
				sumX += position.x;
				sumZ += position.z;
				count++;
			}
		}
		if (count == 0) {
			return Vec3.ZERO;
		}
		return new Vec3(sumX / count, selfPos.y, sumZ / count);
	}

	/**
	 * Destination that pulls the companion {@code distance} blocks away from
	 * the crowd centroid on the XZ plane (spec item 6: every strike is
	 * followed by a kite step away from the crowd).
	 */
	public static Vec3 strikeKiteDestination(Vec3 selfPos, Vec3 centroid, double distance) {
		Vec3 away = selfPos.subtract(centroid).multiply(1.0, 0.0, 1.0);
		if (away.lengthSqr() < 1.0E-4) {
			return selfPos;
		}
		return selfPos.add(away.normalize().scale(distance));
	}

	/**
	 * Kite ring for a target with this movement speed / baby flag
	 * (spec 3B item 4): standard vanilla-pace mobs (0.23–0.25) hold
	 * {@value #KITE_RING_STANDARD} blocks; fast or baby mobs (speed >=
	 * {@value #FAST_TARGET_SPEED}, e.g. baby zombies 0.345, Endermen,
	 * spiders 0.30, vindicators 0.35) force the expanded
	 * {@value #KITE_RING_FAST}-block ring (spec 1.21.4 item 6).
	 */
	public static double kiteRingDistance(double movementSpeed, boolean baby) {
		return baby || movementSpeed >= FAST_TARGET_SPEED ? KITE_RING_FAST : KITE_RING_STANDARD;
	}

	/**
	 * Widest safe escape direction (spec 3B item 5): rotates around
	 * {@code away} and returns the candidate whose 3.5-block ray has the
	 * greatest clearance (ties keep the straight-back candidate first);
	 * {@link Vec3#ZERO} when EVERY candidate ray hits lava/fire or a
	 * drop deeper than 3 blocks within the ray length.
	 *
	 * @param clearance per-direction ray clearance in blocks (0..3.5+)
	 */
	public static Vec3 widestEscapeAngle(Vec3 away, double[] angles, ToDoubleFunction<Vec3> clearance) {
		Vec3 best = Vec3.ZERO;
		double bestClearance = -1.0;
		for (double angle : angles) {
			Vec3 dir = rotateY(away, angle);
			double blocks = clearance.applyAsDouble(dir);
			if (blocks >= ESCAPE_RAY_LENGTH && blocks > bestClearance) {
				bestClearance = blocks;
				best = dir;
			}
		}
		return best;
	}

	/**
	 * Can the companion out-run a creeper blast before the fuse pops?
	 * (spec 3B item 6): sprint speed 0.28 blocks/tick over the remaining
	 * fuse — normalized swell climbs 1/tick over ~28 ticks — must carry it
	 * from {@code distance} to at least 4.0 blocks (a 3-block blast plus
	 * one block of margin). False means "escape cannot clear the blast":
	 * raise the shield instead.
	 */
	public static boolean blastEscapeClears(double distance, double swell) {
		double remainingFuseTicks = Math.max(0.0, (1.0 - swell) * 28.0);
		double reachable = distance + 0.28 * remainingFuseTicks;
		return reachable >= 4.0;
	}
	/**
	 * Phase 6 (spec 6 item 5): the closest point of {@code box} that
	 * {@code eye} can actually aim at — each axis clamped independently so
	 * the horizontal crosshair line is projected onto the hitbox. Aiming at
	 * the head (or the feet) of a mob that sits above or below us overshoots
	 * the box; this clamp always lands inside it, which is what makes
	 * elevation-correct strikes work.
	 */
	public static Vec3 closestPointOnBox(AABB box, Vec3 eye) {
		return new Vec3(
				clamp(eye.x, box.minX, box.maxX),
				clamp(eye.y, box.minY, box.maxY),
				clamp(eye.z, box.minZ, box.maxZ));
	}

	/** {@code Mth.clamp} has no double overload in 26.4 — keep it local. */
	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}

}
