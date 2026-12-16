package com.povrax.aicompanion.ai.locomotion;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * Post-tick locomotion controller: runs after goals and physics each server
 * tick and adds the parkour layer on top of vanilla pathfinding.
 *
 * <ul>
 *   <li><b>Gap jumping</b> — scans 1–4 blocks ahead for gaps or hazardous floors
 *       (lava, cactus, void) and launches a momentum jump across when the
 *       landing is safe.</li>
 *   <li><b>Air boost</b> — re-applies the jump heading while airborne so the
 *       arc clears the gap even though navigation keeps steering.</li>
 *   <li><b>Narrow bridge traversal</b> — detects one-block paths over danger,
 *       slows the companion down and nudges it toward the block centre.</li>
 *   <li><b>Hazard sampling</b> — periodically scores the surroundings into the
 *       debug tracker for the HUD and dump.</li>
 * </ul>
 *
 * <p>Horizontal impulses survive between ticks because vanilla {@code MoveControl}
 * only drives the {@code xx/z} input fields — it never overwrites the delta
 * movement directly.
 */
public final class CompanionLocomotion {
	private static final double JUMP_FORWARD_SPEED = 0.32;
	private static final double JUMP_POWER = 0.46;
	private static final int AIR_BOOST_TICKS = 14;
	private static final int JUMP_COOLDOWN_TICKS = 16;
	private static final int HAZARD_SCAN_INTERVAL = 10;
	private static final double AIR_BOOST_MIN_SPEED = 0.28;

	private int airBoostTicks = 0;
	private int jumpCooldown = 0;
	private int hazardScanCooldown = 0;
	private Vec3 boostHeading = Vec3.ZERO;
	private boolean wasNarrow = false;

	public void tick(CompanionEntity companion) {
		try {
			if (!companion.isAlive() || companion.isOrderedToSit()) {
				this.airBoostTicks = 0;
				this.wasNarrow = false;
				return;
			}

			CompanionDebugTracker tracker = companion.getDebugTracker();
			int tick = companion.tickCount;

			this.maintainAirBoost(companion);

			if (this.jumpCooldown > 0) {
				this.jumpCooldown--;
			}

			Vec3 motion = companion.getDeltaMovement();
			double horizontalSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
			boolean moving = companion.getNavigation().isInProgress() || horizontalSpeed > 0.06;

			if (companion.onGround() && this.jumpCooldown == 0 && this.airBoostTicks == 0 && moving) {
				Vec3 heading = pickHeading(companion, motion, horizontalSpeed);
				BlockPos feet = companion.blockPosition();

				HazardScanner.GapResult gap = HazardScanner.scanGap(companion.level(), feet, heading);
				if (gap.jump()) {
					this.launch(companion, heading);
					tracker.record(tick, "parkour",
							"gap jump (" + gap.gapLength() + " blocks) -> " + gap.landing().toShortString());
				} else if (HazardScanner.isNarrowPath(companion.level(), feet, heading)) {
					this.balanceOnNarrowPath(companion, motion, tracker, tick);
				} else if (this.wasNarrow) {
					this.wasNarrow = false;
				}
			}

			if (--this.hazardScanCooldown <= 0) {
				this.hazardScanCooldown = HAZARD_SCAN_INTERVAL;
				double score = HazardScanner.scoreArea(companion.level(), companion.blockPosition(), 2);
				tracker.setHazardScore((float) score);
			}
		} catch (Exception error) {
			companion.getDebugTracker().recordError(companion.tickCount, error);
			AICompanion.LOGGER.error("Companion locomotion tick failed", error);
		}
	}

	/** Keeps the parkour momentum alive while airborne. */
	private void maintainAirBoost(CompanionEntity companion) {
		if (this.airBoostTicks <= 0) {
			return;
		}
		if (companion.onGround()) {
			this.airBoostTicks = 0;
			return;
		}
		this.airBoostTicks--;
		Vec3 motion = companion.getDeltaMovement();
		double speed = Math.max(AIR_BOOST_MIN_SPEED, Math.sqrt(motion.x * motion.x + motion.z * motion.z));
		companion.setDeltaMovement(this.boostHeading.x * speed, motion.y, this.boostHeading.z * speed);
		companion.hurtMarked = true;
	}

	private void launch(CompanionEntity companion, Vec3 heading) {
		companion.setDeltaMovement(heading.x * JUMP_FORWARD_SPEED, JUMP_POWER, heading.z * JUMP_FORWARD_SPEED);
		companion.hurtMarked = true;
		this.boostHeading = new Vec3(heading.x, 0.0, heading.z);
		this.airBoostTicks = AIR_BOOST_TICKS;
		this.jumpCooldown = JUMP_COOLDOWN_TICKS;
	}

	/** Slows the companion and steers it to the centre of a one-block path. */
	private void balanceOnNarrowPath(CompanionEntity companion, Vec3 motion, CompanionDebugTracker tracker, int tick) {
		if (!this.wasNarrow) {
			this.wasNarrow = true;
			tracker.record(tick, "path", "narrow path — balancing to centre");
		}
		BlockPos floor = companion.blockPosition().below();
		double centerX = floor.getX() + 0.5;
		double centerZ = floor.getZ() + 0.5;
		double nudgeX = clamp(centerX - companion.getX(), -0.08, 0.08);
		double nudgeZ = clamp(centerZ - companion.getZ(), -0.08, 0.08);
		companion.setDeltaMovement(motion.x * 0.8 + nudgeX, motion.y, motion.z * 0.8 + nudgeZ);
		companion.hurtMarked = true;
	}

	/** Heading for scans: current movement, falling back to the look direction. */
	private static Vec3 pickHeading(CompanionEntity companion, Vec3 motion, double horizontalSpeed) {
		if (horizontalSpeed > 0.05) {
			return new Vec3(motion.x, 0.0, motion.z).normalize();
		}
		Vec3 look = companion.getLookAngle();
		double lookHorizontal = Math.sqrt(look.x * look.x + look.z * look.z);
		if (lookHorizontal > 0.05) {
			return new Vec3(look.x, 0.0, look.z).normalize();
		}
		double yawRadians = Math.toRadians(companion.getYRot());
		return new Vec3(-Math.sin(yawRadians), 0.0, Math.cos(yawRadians));
	}

	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}
}
