package com.povrax.aicompanion.ai.locomotion;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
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
	/**
	 * Horizontal launch speed. Calibrated so a full arc (0.46 impulse, air
	 * boost, landing brake) covers a three-block gap and lands on the target
	 * block centre instead of falling short; also carries the +1 step-up hops
	 * onto adjacent ledges.
	 */
	private static final double JUMP_FORWARD_SPEED = 0.34;
	private static final double JUMP_POWER = 0.46;
	private static final int AIR_BOOST_TICKS = 14;
	private static final int JUMP_COOLDOWN_TICKS = 16;
	private static final int HAZARD_SCAN_INTERVAL = 10;
	private static final double AIR_BOOST_MIN_SPEED = 0.28;

	private int airBoostTicks = 0;
	private int jumpCooldown = 0;
	private int hazardScanCooldown = 0;
	private int lastWaterRecord = -1000;
	private int landingWaitTicks = 0;
	private Vec3 boostHeading = Vec3.ZERO;
	private boolean wasNarrow = false;
	private boolean awaitingLanding = false;
	private boolean leftGroundAfterLaunch = false;

	public void tick(CompanionEntity companion) {
		try {
			if (!companion.isAlive() || companion.isOrderedToSit()) {
				this.airBoostTicks = 0;
				this.wasNarrow = false;
				this.awaitingLanding = false;
				return;
			}

			CompanionDebugTracker tracker = companion.getDebugTracker();
			int tick = companion.tickCount;

			this.maintainAirBoost(companion);

			if (this.jumpCooldown > 0) {
				this.jumpCooldown--;
			}

			this.applyHazardGuardrail(companion, tracker, tick);
			this.assistWater(companion, tracker, tick);

			Vec3 motion = companion.getDeltaMovement();
			double horizontalSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
			boolean moving = companion.getNavigation().isInProgress() || horizontalSpeed > 0.06;

			if (companion.onGround() && this.jumpCooldown == 0 && this.airBoostTicks == 0
					&& !this.awaitingLanding && moving) {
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

	/**
	 * Keeps the parkour momentum alive while airborne and applies the landing
	 * brake: on the first grounded tick after a launch, horizontal velocity is
	 * damped to 0.2× so the companion does not overshoot the landing block.
	 */
	private void maintainAirBoost(CompanionEntity companion) {
		if (this.awaitingLanding) {
			if (companion.onGround()) {
				if (this.leftGroundAfterLaunch) {
					Vec3 motion = companion.getDeltaMovement();
					companion.setDeltaMovement(motion.x * 0.2, motion.y, motion.z * 0.2);
					companion.syncMotion();
					this.awaitingLanding = false;
					this.landingWaitTicks = 0;
					this.airBoostTicks = 0;
					companion.getDebugTracker().record(companion.tickCount, "parkour", "landing brake (0.2x)");
					return;
				}
				// Launch has not left the ground yet: keep waiting, but give up
				// after a few ticks so a blocked launch cannot wedge the layer.
				if (++this.landingWaitTicks > 10) {
					this.awaitingLanding = false;
					this.landingWaitTicks = 0;
					this.airBoostTicks = 0;
				}
			} else {
				this.leftGroundAfterLaunch = true;
				this.landingWaitTicks = 0;
			}
		}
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
		companion.syncMotion();
	}

	/** True when a parkour hop can be launched right now. */
	public boolean canLaunch() {
		return !this.awaitingLanding && this.jumpCooldown <= 0 && this.airBoostTicks <= 0;
	}

	/** Launches a momentum hop along {@code heading}; arms the landing brake. */
	public void launch(CompanionEntity companion, Vec3 heading) {
		companion.setDeltaMovement(heading.x * JUMP_FORWARD_SPEED, JUMP_POWER, heading.z * JUMP_FORWARD_SPEED);
		companion.syncMotion();
		this.boostHeading = new Vec3(heading.x, 0.0, heading.z);
		this.airBoostTicks = AIR_BOOST_TICKS;
		this.jumpCooldown = JUMP_COOLDOWN_TICKS;
		this.awaitingLanding = true;
		this.leftGroundAfterLaunch = false;
		this.landingWaitTicks = 0;
	}

	/**
	 * Universal hazard guardrail with corridor awareness:
	 *
	 * <ul>
	 *   <li>Inside a one-block-wide corridor between hazards the companion is
	 *       centre-aligned to the exact block centre ({@code x+0.5, z+0.5})
	 *       and left to move forward normally — opposing pushes would cancel
	 *       and stall it;</li>
	 *   <li>everywhere else a push fires only inside the contact range
	 *       ({@link HazardScanner#GUARDRAIL_PUSH_DISTANCE}), so merely walking
	 *       near a hazard never fights the movement goals.</li>
	 * </ul>
	 */
	private void applyHazardGuardrail(CompanionEntity companion, CompanionDebugTracker tracker, int tick) {
		BlockPos feet = companion.blockPosition();
		Vec3 nudge = HazardScanner.corridorCenterNudge(companion.level(),
				companion.getX(), companion.getZ(), feet);
		if (nudge.lengthSqr() > 1.0E-8) {
			Vec3 motion = companion.getDeltaMovement();
			companion.setDeltaMovement(motion.x + nudge.x, motion.y, motion.z + nudge.z);
			companion.syncMotion();
			tracker.record(tick, "path", "corridor centre align");
			return;
		}
		Vec3 push = HazardScanner.hazardRepulsion(companion.level(), feet);
		if (push.lengthSqr() < 1.0E-8) {
			return;
		}
		Vec3 motion = companion.getDeltaMovement();
		companion.setDeltaMovement(motion.x + push.x, motion.y, motion.z + push.z);
		companion.syncMotion();
		tracker.record(tick, "parkour", "hazard guardrail push");
	}

	/**
	 * Water assists: dive toward a submerged target, and jump upward out of the
	 * water when colliding with land while swimming toward the target/owner.
	 */
	private void assistWater(CompanionEntity companion, CompanionDebugTracker tracker, int tick) {
		LivingEntity target = companion.getTarget();
		if (target != null && target.isUnderWater() && companion.isInWater()) {
			Vec3 dive = WaterAssist.diveVelocity(companion.position(), target.position());
			if (dive.lengthSqr() > 1.0E-6) {
				companion.setDeltaMovement(dive);
				companion.syncMotion();
				if (tick - this.lastWaterRecord >= 20) {
					this.lastWaterRecord = tick;
					tracker.record(tick, "water", "diving toward submerged target");
				}
			}
		}
		boolean hasDestination = target != null
				|| (companion.getOwner() != null && companion.distanceTo(companion.getOwner()) < 24.0);
		if (WaterAssist.shouldClimb(companion.isInWater(), companion.horizontalCollision, hasDestination)) {
			Vec3 motion = companion.getDeltaMovement();
			companion.setDeltaMovement(motion.x, WaterAssist.SHORE_CLIMB_POWER, motion.z);
			companion.syncMotion();
			if (tick - this.lastWaterRecord >= 20) {
				this.lastWaterRecord = tick;
				tracker.record(tick, "water", "shore climb (0.42 Y)");
			}
		}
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
		// Bridge mode: hard cap horizontal speed at 0.3× and hug the centre line.
		companion.setDeltaMovement(motion.x * 0.3 + nudgeX, motion.y, motion.z * 0.3 + nudgeZ);
		companion.syncMotion();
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
