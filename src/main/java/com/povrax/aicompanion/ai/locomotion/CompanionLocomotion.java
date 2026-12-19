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
	 * Launch speeds scaled to the gap being cleared. A single 0.40 value
	 * overshot one-block gaps and floating step-up blocks, so each gap class
	 * gets its own speed: 1 block 0.24, 2 blocks 0.32, 3 blocks 0.40 (the
	 * three-block value clears cleanly through the engine's 0.91 per-tick
	 * air drag), and +1 step-up hops 0.22 with no boost and no brake.
	 */
	public static final double JUMP_SPEED_GAP_1 = 0.24;
	public static final double JUMP_SPEED_GAP_2 = 0.32;
	public static final double JUMP_SPEED_GAP_3 = 0.40;
	public static final double JUMP_SPEED_STEP_UP = 0.22;
	/**
	 * Round-3 spec item 4: a gap jump may only launch once the companion
	 * stands within this many blocks of the takeoff block's outer edge
	 * along the heading — walk to the lip first. Firing from mid-block
	 * launched the jump too early and sailed into the near wall.
	 */
	public static final double TAKEOFF_LIP_DISTANCE = 0.45;
	/** Round-3 spec item 4: per-tick forward push while walking to the lip. */
	private static final double WALK_TO_LIP_SPEED = 0.12D;
	/**
	 * Phase 6 polish (spec 1.21.4 item 3): forward component of a
	 * deliberate sprint-jump. The launch is the vanilla shape — 0.42 Y
	 * plus 0.36 blocks/tick of horizontal — so chained hops actually
	 * cover ground instead of stalling at the sprint ceiling.
	 */
	/**
	 * Round-3 spec item 8: deliberate sprint-jump forward speed, raised
	 * into the 0.36-0.39 band at 0.375 so chained hops cover ground
	 * without leaving the vanilla sprint envelope.
	 */
	public static final double BHOP_FORWARD_SPEED = 0.375D;
	/** Round-3 spec item 8: chain-bhop forward speed under a 2-block ceiling. */
	public static final double HEAD_HIT_MAX_SPEED = 0.462D;
	/**
	 * Ticks after a deliberate sprint-jump during which
	 * {@link #clampSprintSpeed} stays out of the way. The launch tick
	 * itself still counts as "on the ground", so without this window the
	 * ceiling would instantly trim the 0.36 forward back to 0.34.
	 */
	private static final int BHOP_GRACE_TICKS = 12;
	private static final double JUMP_POWER = 0.46;
	/**
	 * Ascending gap jumps (rise >= 1 onto a platform) need more vertical
	 * impulse than a flat gap (spec item 3): 0.52 clears the +1 landing
	 * where 0.46 does not, with a 0.32 horizontal floor.
	 */
	public static final double ASCENDING_JUMP_POWER = 0.52;
	public static final double MIN_ASCENDING_SPEED = 0.32;
	/**
	 * Air-boost duration scaled to the gap (spec item 2): a 1-block jump
	 * gets 5 boost ticks so it can never stretch into a 2-block jump,
	 * 2 blocks → 10, 3 blocks → 14.
	 */
	public static final int AIR_BOOST_TICKS_GAP_1 = 5;
	public static final int AIR_BOOST_TICKS_GAP_2 = 10;
	public static final int AIR_BOOST_TICKS_GAP_3 = 14;
	private static final int JUMP_COOLDOWN_TICKS = 16;
	/** Long cooldown after the wall-loop guard fires (two stuck jumps). */
	private static final int STUCK_JUMP_COOLDOWN_TICKS = 40;
	private static final int HAZARD_SCAN_INTERVAL = 10;
	private static final double AIR_BOOST_MIN_SPEED = 0.28;

	/** Launch speed for a gap of {@code gapLength} blocks (clamped to 1..3). */
	public static double jumpSpeedFor(int gapLength) {
		if (gapLength <= 1) {
			return JUMP_SPEED_GAP_1;
		}
		if (gapLength == 2) {
			return JUMP_SPEED_GAP_2;
		}
		return JUMP_SPEED_GAP_3;
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 10a): launch speed for a gap whose
	 * landing really sits {@code euclideanDistance} blocks away. Straight
	 * gaps (euclid == Chebyshev gap) keep the calibrated ladder above;
	 * diagonal hops scale up by the euclid/gap ratio and clamp to
	 * [{@value #DIAGONAL_JUMP_SPEED_MIN}, {@value #DIAGONAL_JUMP_SPEED_MAX}].
	 */
	public static double jumpSpeedFor(int gapLength, double euclideanDistance) {
		double base = jumpSpeedFor(gapLength);
		if (gapLength < 1 || euclideanDistance <= gapLength + 1.0E-3) {
			return base;
		}
		double scaled = base * (euclideanDistance / gapLength);
		return Math.max(DIAGONAL_JUMP_SPEED_MIN, Math.min(DIAGONAL_JUMP_SPEED_MAX, scaled));
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 10a): diagonal jumps are scaled to
	 * the TRUE Euclidean distance hypot(dx, dz) instead of the Chebyshev
	 * gap count — a (2,2) hop covers 2.83 blocks, not 2 — and clamped to
	 * the 0.34..0.42 band.
	 */
	public static final double DIAGONAL_JUMP_SPEED_MIN = 0.34D;
	public static final double DIAGONAL_JUMP_SPEED_MAX = 0.42D;

	/**
	 * Air-boost ticks for a gap jump of {@code gapLength} blocks (spec item 2):
	 * 5 / 10 / 14 for gaps 1 / 2 / 3 — a one-block jump stays a one-block
	 * jump instead of being inflated by a long boost.
	 */
	public static int airBoostTicksFor(int gapLength) {
		if (gapLength <= 1) {
			return AIR_BOOST_TICKS_GAP_1;
		}
		if (gapLength == 2) {
			return AIR_BOOST_TICKS_GAP_2;
		}
		return AIR_BOOST_TICKS_GAP_3;
	}

	/**
	 * Gap length implied by a jump node's centre distance: straight jumps
	 * span (gap + 1) blocks, diagonal ones √2 × (gap + 1). The thresholds sit
	 * between those families with margin for where the companion stands
	 * inside the takeoff block (never undershoots a three-block gap).
	 */
	public static int estimateGapLength(double centreDistance) {
		if (centreDistance <= 2.5) {
			return 1;
		}
		return centreDistance <= 3.4 ? 2 : 3;
	}

	/**
	 * The landing brake belongs to real gap jumps only: braking on a 0-block
	 * step-up hop dumps momentum into a crawl and drags the companion
	 * backward off ledges. Only gaps of at least one block brake.
	 */
	public static boolean landingBrakeApplies(int gapLength) {
		return gapLength >= 1;
	}

	/**
	 * Round-3 spec item 4: distance along {@code heading} from
	 * {@code (x, z)} to the outer edge of the takeoff block
	 * {@code feet} — the ray exit distance through the block's square
	 * cross-section. Zero or negative means the companion already
	 * stands on or past the lip.
	 */
	public static double takeoffLipDistance(BlockPos feet, double x, double z, Vec3 heading) {
		double hx = heading.x;
		double hz = heading.z;
		double length = Math.hypot(hx, hz);
		if (length < 1.0E-4) {
			return Double.MAX_VALUE;
		}
		hx /= length;
		hz /= length;
		double exit = Double.MAX_VALUE;
		if (hx > 1.0E-4) {
			exit = Math.min(exit, (feet.getX() + 1 - x) / hx);
		} else if (hx < -1.0E-4) {
			exit = Math.min(exit, (x - feet.getX()) / -hx);
		}
		if (hz > 1.0E-4) {
			exit = Math.min(exit, (feet.getZ() + 1 - z) / hz);
		} else if (hz < -1.0E-4) {
			exit = Math.min(exit, (z - feet.getZ()) / -hz);
		}
		return exit;
	}

	/** True when the companion stands on the launch lip (spec item 4). */
	public static boolean atTakeoffLip(BlockPos feet, double x, double z, Vec3 heading) {
		return takeoffLipDistance(feet, x, z, heading) <= TAKEOFF_LIP_DISTANCE;
	}

	/**
	 * Round-3 spec item 4: gentle forward push toward the lip while the
	 * launch is still gated. Path nodes sit at block centres, so without
	 * it the companion can stall a few centimetres short of the
	 * 0.45-block window and never jump at all.
	 */
	private static void walkToTakeoffLip(CompanionEntity companion, Vec3 heading) {
		if (companion.isMovementLocked()) {
			return;
		}
		double length = Math.hypot(heading.x, heading.z);
		if (length < 1.0E-4) {
			return;
		}
		double scale = WALK_TO_LIP_SPEED / length;
		Vec3 motion = companion.getDeltaMovement();
		companion.setDeltaMovement(motion.x + heading.x * scale, motion.y, motion.z + heading.z * scale);
	}

	private int airBoostTicks = 0;
	private int jumpCooldown = 0;
	private int hazardScanCooldown = 0;
	private int lastWaterRecord = -1000;
	private int lastBrakeRecord = -1000;
	/** True while a low-oxygen ascent is running until air reaches 240 (spec item 4). */
	private boolean surfacingForAir = false;
	private int landingWaitTicks = 0;
	private Vec3 boostHeading = Vec3.ZERO;
	private boolean wasNarrow = false;
	private boolean awaitingLanding = false;
	private boolean leftGroundAfterLaunch = false;
	/** True only for real gap jumps — step-up hops land without braking. */
	private boolean brakeOnLanding = true;
	/** Air-boost floor for the current launch (never above its launch speed). */
	private double boostFloor = AIR_BOOST_MIN_SPEED;
	/** Takeoff block and height of the previous launch (wall-loop guard). */
	private BlockPos lastJumpBlock;
	private double lastJumpY;
	/** Consecutive launches from the same block without any Y-progress. */
	private int stuckJumpCount;
	/** Ticks left in the deliberate-sprint-jump grace window (spec item 3). */
	private int bhopGraceTicks = 0;

	/** Opens the sprint-ceiling grace window after a deliberate jump. */
	public void noteBhopLaunch() {
		this.bhopGraceTicks = BHOP_GRACE_TICKS;
	}

	/** True while a deliberate sprint-jump must keep its full speed. */
	public boolean isBhopGraceActive() {
		return this.bhopGraceTicks > 0;
	}

	public void tick(CompanionEntity companion) {
		try {
			if (this.bhopGraceTicks > 0) {
				this.bhopGraceTicks--;
			}
			if (!companion.isAlive() || companion.isMovementLocked()) {
				this.airBoostTicks = 0;
				this.wasNarrow = false;
				this.awaitingLanding = false;
				if (companion.isAlive()) {
					// Ordered to sit: drop the auto-sneak shift key only —
					// the entity's own applyEmotePose() owns the SITTING
					// pose and must not be overridden here.
					companion.setShiftKeyDown(false);
				}
				return;
			}

			CompanionDebugTracker tracker = companion.getDebugTracker();
			int tick = companion.tickCount;

			this.maintainAirBoost(companion);

			// Phase 6 (spec 6 item 5): authentic vanilla sprint. The player
			// tops out at 5.6 m/s (0.28 blocks/tick); nav-driven ground
			// motion above the 0.34 ceiling is the "hyper-speed" glitch, so
			// it is trimmed back every tick. Deliberate gap jumps keep their
			// calibrated launch speeds (airBoostTicks > 0) and airborne
			// momentum from dodges or knockback is left alone.
			this.clampSprintSpeed(companion);

			if (this.jumpCooldown > 0) {
				this.jumpCooldown--;
			}

			this.assistWater(companion, tracker, tick);
			this.applyHazardBrake(companion, tracker, tick);

			Vec3 motion = companion.getDeltaMovement();
			double horizontalSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
			boolean moving = companion.getNavigation().isInProgress() || horizontalSpeed > 0.06;

			// Hunger (spec item 9): sprinting on the ground burns exhaustion.
			if (companion.isSprinting() && companion.onGround()) {
				companion.getFoodData().addExhaustion(0.03F);
			}

			// Phase 5 (spec 5B item 9) + round-2 spec item 5: vanilla
			// 0.2x move slowdown while ANY item is in use — eating,
			// drinking, drawing a bow or charging a crossbow all crawl
			// at the same rate the player does. Both the input fields and
			// the horizontal delta are scaled once per tick — they are
			// re-generated every tick, so this never compounds.
			if (companion.isConsuming() || companion.isUsingItem()) {
				companion.xxa *= 0.2F;
				companion.zza *= 0.2F;
				Vec3 slowed = companion.getDeltaMovement();
				companion.setDeltaMovement(slowed.x * 0.2D, slowed.y, slowed.z * 0.2D);
			}

			this.updateAutoSneak(companion, motion, horizontalSpeed);

			if (companion.onGround() && this.jumpCooldown == 0 && this.airBoostTicks == 0
					&& !this.awaitingLanding && moving && !companion.isParkourThreatened()) {
				Vec3 heading = pickHeading(companion, motion, horizontalSpeed);
				BlockPos feet = companion.blockPosition();

				HazardScanner.GapResult gap = HazardScanner.scanGap(companion.level(), feet, heading);
				if (gap.jump()) {
					if (landingBrakeApplies(gap.gapLength())) {
						// Round-3 spec item 4: launch only from the lip — the
						// takeoff block's outer edge must be within 0.45
						// blocks along the heading. From further back the
						// companion walks to the lip first (gentle nudge),
						// then the launch fires at the exact gap speed.
						if (atTakeoffLip(feet, companion.getX(), companion.getZ(), heading)) {
							// Aim straight at the landing block's centre (x+0.5,
							// z+0.5): diagonal approaches must not keep their
							// raw motion heading and miss the landing column.
							// Phase 6 polish (spec 1.21.4 item 10a): pass the true
							// Euclidean takeoff->landing distance so diagonal hops
							// scale their horizontal speed to hypot(dx, dz).
							double euclidean = Math.hypot(
									gap.landing().getX() - feet.getX(),
									gap.landing().getZ() - feet.getZ());
							this.launch(companion,
									headingTowardLanding(companion, gap.landing(), heading),
									gap.gapLength(), false, euclidean);
							tracker.record(tick, "parkour",
									"gap jump (" + gap.gapLength() + " blocks) -> " + gap.landing().toShortString());
						} else {
							walkToTakeoffLip(companion, heading);
						}
					} else {
						// +1 step-up: aim straight at the ledge centre (kills
						// lateral strafe velocity) — no boost, no landing brake.
						this.launchStepUp(companion, headingTowardLanding(companion, gap.landing(), heading));
						tracker.record(tick, "parkour", "step-up hop -> " + gap.landing().toShortString());
					}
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
	 * brake on real gap jumps: on the first grounded tick after a gap launch,
	 * horizontal velocity is damped to 0.2× so the companion does not
	 * overshoot the landing block. +1 step-up hops are exempt (see
	 * {@link #landingBrakeApplies(int)}) — they must keep their momentum.
	 */
	/** Vanilla player sprint speed (blocks/tick) = 5.6 m/s. */
	private static final double SPRINT_SPEED_CEILING = 0.34;

	/**
	 * Phase 6 (spec 6 item 5): keeps sprinting inside the vanilla player
	 * envelope. Anything a sprinting, pathfinding companion accumulates
	 * above 0.34 blocks/tick on the ground is trimmed back to that ceiling
	 * once per tick — the 5.6 m/s sprint stays authentic and the
	 * villager-like hyper-speed glitch cannot build up. Parkour launches
	 * and airborne momentum are deliberately excluded.
	 */
	private void clampSprintSpeed(CompanionEntity companion) {
		if (this.airBoostTicks > 0 || this.awaitingLanding || this.bhopGraceTicks > 0) {
			return; // deliberate parkour / sprint-jump launch keeps its speed
		}
		if (!companion.onGround() || !companion.getNavigation().isInProgress()) {
			return; // airborne momentum (dodge, knockback) is left alone
		}
		Vec3 motion = companion.getDeltaMovement();
		double horizontal = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
		if (horizontal <= SPRINT_SPEED_CEILING) {
			return;
		}
		double scale = SPRINT_SPEED_CEILING / horizontal;
		companion.setDeltaMovement(motion.x * scale, motion.y, motion.z * scale);
	}

	private void maintainAirBoost(CompanionEntity companion) {
		if (this.awaitingLanding) {
			if (companion.onGround()) {
				if (this.leftGroundAfterLaunch) {
					if (this.brakeOnLanding) {
						// Phase 6 polish (spec 1.21.4 item 10c): the 0.2x brake
						// fires ONLY when the companion came down inside the
						// landing block's interior (0.25..0.75 of X and Z). An
						// edge landing keeps its momentum instead of being
						// snapped into the block centre — which is exactly what
						// stalled 90-degree L-turns over lava pressure plates.
						if (insideLandingInterior(companion)) {
							Vec3 motion = companion.getDeltaMovement();
							companion.setDeltaMovement(motion.x * 0.2, motion.y, motion.z * 0.2);
							companion.syncMotion();
							companion.getDebugTracker().record(companion.tickCount,
									"parkour", "landing brake (0.2x)");
						} else {
							companion.getDebugTracker().record(companion.tickCount,
									"parkour", "landing edge contact — brake skipped");
						}
					}
					this.awaitingLanding = false;
					this.landingWaitTicks = 0;
					this.airBoostTicks = 0;
					this.brakeOnLanding = true;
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
		double speed = Math.max(this.boostFloor, Math.sqrt(motion.x * motion.x + motion.z * motion.z));
		companion.setDeltaMovement(this.boostHeading.x * speed, motion.y, this.boostHeading.z * speed);
		companion.syncMotion();
	}

	/** True when a parkour hop can be launched right now. */
	public boolean canLaunch() {
		return !this.awaitingLanding && this.jumpCooldown <= 0 && this.airBoostTicks <= 0;
	}

	/**
	 * Launches a momentum gap-jump along {@code heading} with the speed
	 * scaled to {@code gapLength}; arms the landing brake.
	 */
	public void launch(CompanionEntity companion, Vec3 heading, int gapLength) {
		this.launch(companion, heading, gapLength, false);
	}

	/**
	 * Ascending gap jump (spec item 3): a jump that rises onto a platform
	 * launches with ASCENDING_JUMP_POWER vertically and at least
	 * MIN_ASCENDING_SPEED of horizontal impulse.
	 */
	public void launch(CompanionEntity companion, Vec3 heading, int gapLength, boolean ascending) {
		this.launch(companion, heading, gapLength, ascending, -1.0D);
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 10a): gap launch that knows the
	 * landing's true Euclidean distance, so a diagonal air-island hop gets
	 * the horizontal speed it actually needs.
	 */
	public void launch(CompanionEntity companion, Vec3 heading, int gapLength, boolean ascending,
			double euclideanDistance) {
		double speed = jumpSpeedFor(gapLength, euclideanDistance);
		if (ascending) {
			speed = Math.max(speed, MIN_ASCENDING_SPEED);
		}
		this.doLaunch(companion, heading, speed, gapLength, true,
				ascending ? ASCENDING_JUMP_POWER : JUMP_POWER);
	}

	/**
	 * Launches a +1 step-up hop along {@code heading}: no air boost and no
	 * landing brake, so momentum survives onto the ledge. The caller aims the
	 * heading straight at the ledge, which cancels lateral strafe velocity.
	 */
	public void launchStepUp(CompanionEntity companion, Vec3 heading) {
		this.doLaunch(companion, heading, JUMP_SPEED_STEP_UP, 0, false, JUMP_POWER);
	}

	private void doLaunch(CompanionEntity companion, Vec3 heading, double launchSpeed, int gapLength,
			boolean gapJump, double verticalPower) {
		companion.setDeltaMovement(heading.x * launchSpeed, verticalPower, heading.z * launchSpeed);
		companion.syncMotion();
		this.boostHeading = new Vec3(heading.x, 0.0, heading.z);
		// The boost never floors above this launch's own speed: a 0.24
		// one-block jump must not be inflated back to the old 0.28 minimum.
		this.boostFloor = Math.min(AIR_BOOST_MIN_SPEED, launchSpeed);
		this.airBoostTicks = gapJump ? airBoostTicksFor(gapLength) : 0;
		this.jumpCooldown = JUMP_COOLDOWN_TICKS;
		this.awaitingLanding = true;
		this.brakeOnLanding = gapJump;
		this.leftGroundAfterLaunch = false;
		this.landingWaitTicks = 0;
		// Hunger (spec item 9): every jump burns a little exhaustion.
		companion.getFoodData().addExhaustion(0.2F);
		this.noteJumpAttempt(companion);
	}

	/**
	 * Wall-loop guard: a second launch from the same block without any
	 * Y-progress means the companion is bouncing against an obstacle it
	 * cannot clear. Arm the long cooldown, drop the active route (and the
	 * planner retry window) so vanilla pathing gets a turn instead of the
	 * companion looping the same doomed jump forever.
	 */
	private void noteJumpAttempt(CompanionEntity companion) {
		BlockPos block = companion.blockPosition();
		double y = companion.getY();
		if (block.equals(this.lastJumpBlock) && y <= this.lastJumpY + 0.5) {
			this.stuckJumpCount++;
		} else {
			this.stuckJumpCount = 1;
		}
		this.lastJumpBlock = block;
		this.lastJumpY = y;
		if (this.stuckJumpCount >= 2) {
			this.stuckJumpCount = 0;
			this.jumpCooldown = STUCK_JUMP_COOLDOWN_TICKS;
			companion.setParkourRoute(null);
			companion.setParkourRetryUntil(companion.tickCount + STUCK_JUMP_COOLDOWN_TICKS);
			companion.getDebugTracker().record(companion.tickCount, "parkour",
					"jump loop broken at " + block.toShortString() + " (no Y progress)");
		}
	}

	/**
	 * Water assists: dive toward a submerged target, and jump upward out of the
	 * water when colliding with land while swimming toward the target/owner.
	 */
	private void assistWater(CompanionEntity companion, CompanionDebugTracker tracker, int tick) {
		if (!companion.isInWater()) {
			this.surfacingForAir = false;
		}
		// Low-oxygen ascent (spec item 4): cancel the dive and swim up at
		// the vanilla vertical swim cap (0.14) until air is back to 240.
		if (WaterAssist.shouldAscendForAir(companion.isInWater(), companion.getAirSupply(), this.surfacingForAir)) {
			this.surfacingForAir = !WaterAssist.airRestored(companion.getAirSupply());
			Vec3 breathMotion = companion.getDeltaMovement();
			companion.setDeltaMovement(breathMotion.x, WaterAssist.SURFACE_ASCENT_SPEED, breathMotion.z);
			companion.syncMotion();
			if (tick - this.lastWaterRecord >= 20) {
				this.lastWaterRecord = tick;
				tracker.record(tick, "water",
						"low oxygen — surfacing (vy 0.14, air " + companion.getAirSupply() + ")");
			}
			return;
		}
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

	/**
	 * Lava/fire edge brake (spec item 3): when the current velocity projects
	 * into a {@code LAVA}/{@code FIRE} block within 0.6 blocks ahead and the
	 * companion is not inside a hazard corridor, the horizontal velocity is
	 * damped to ×0.1 and whatever still points at the hazard face is zeroed
	 * out. This stops food-tempted walks (and careless strolls) from stepping
	 * into the danger block.
	 */
	private void applyHazardBrake(CompanionEntity companion, CompanionDebugTracker tracker, int tick) {
		Vec3 velocity = companion.getDeltaMovement();
		double horizontal = Math.sqrt(velocity.x * velocity.x + velocity.z * velocity.z);
		if (horizontal < 1.0E-4) {
			return;
		}
		double dirX = velocity.x / horizontal;
		double dirZ = velocity.z / horizontal;
		BlockPos probe = BlockPos.containing(
				companion.getX() + dirX * 0.6,
				companion.getY() + 0.1,
				companion.getZ() + dirZ * 0.6);
		boolean hazardAhead = HazardScanner.isHazardBlock(companion.level().getBlockState(probe))
				|| HazardScanner.isHazardBlock(companion.level().getBlockState(probe.above()));
		if (!hazardAhead) {
			return;
		}
		if (HazardScanner.isHazardCorridor(companion.level(), companion.blockPosition())) {
			// Confined corridors are handled by the balance/repulsion layer.
			return;
		}
		companion.setDeltaMovement(dampTowardHazard(velocity, dirX, dirZ));
		companion.syncMotion();
		if (tick - this.lastBrakeRecord >= 10) {
			this.lastBrakeRecord = tick;
			tracker.record(tick, "hazard", "lava/fire edge brake (0.1x)");
		}
	}

	/**
	 * Pure brake math (spec item 3): ×0.1 horizontal damp plus removal of
	 * the component that still points into the hazard face. Exposed so game
	 * tests can pin the behaviour without a live hazard scan.
	 */
	public static Vec3 dampTowardHazard(Vec3 velocity, double faceDirX, double faceDirZ) {
		double x = velocity.x * 0.1;
		double z = velocity.z * 0.1;
		double forward = x * faceDirX + z * faceDirZ;
		if (forward > 0.0) {
			x -= faceDirX * forward;
			z -= faceDirZ * forward;
		}
		return new Vec3(x, velocity.y, z);
	}

	/** Slows the companion and steers it to the centre of a one-block path. */
	/**
	 * Phase 6 polish (spec 1.21.4 item 10c): true when the companion sits
	 * inside the landing block's interior — X and Z both in [0.25, 0.75]
	 * of the block — i.e. squarely on the landing instead of on its edge.
	 */
	private static boolean insideLandingInterior(CompanionEntity companion) {
		double fractionX = companion.getX() - Math.floor(companion.getX());
		double fractionZ = companion.getZ() - Math.floor(companion.getZ());
		return fractionX >= 0.25D && fractionX <= 0.75D
				&& fractionZ >= 0.25D && fractionZ <= 0.75D;
	}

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
		// Phase 6 polish (spec 1.21.4 item 10c): during a 90-degree
		// L-turn (the classic lava pressure-plate corner) the centre-line
		// nudge fights the turn and stalls the corner — damp it hard
		// whenever it points AGAINST the direction actually travelled.
		double motionLength = Math.hypot(motion.x, motion.z);
		double nudgeLength = Math.hypot(nudgeX, nudgeZ);
		if (motionLength > 1.0E-3 && nudgeLength > 1.0E-3
				&& (motion.x * nudgeX + motion.z * nudgeZ) < 0.0D) {
			nudgeX *= 0.25D;
			nudgeZ *= 0.25D;
		}
		// Bridge mode: damp horizontal speed to 0.65x (a gentle hold, not a
		// crawl) and hug the centre line. Hazard corridors bypass the
		// damping (spec item 1): the centre-line nudge still applies, but
		// 1-block corridor routing must never be slowed by bridge mode.
		double damp = HazardScanner.isHazardCorridor(companion.level(), companion.blockPosition())
				? 1.0 : 0.65;
		companion.setDeltaMovement(motion.x * damp + nudgeX, motion.y, motion.z * damp + nudgeZ);
		companion.syncMotion();
	}

	/**
	 * Player-style auto-sneak: hold the shift key while traversing a narrow
	 * bridge or standing on a hazard edge (inside the hard buffer), release
	 * it otherwise. Only the key is touched here — the entity's own
	 * applyEmotePose() turns it into Pose.CROUCHING so sitting and emote
	 * poses always win, and the key syncs to the client for the render-state
	 * {@code crouching} flag. Mid-hop the current state is kept; the next
	 * grounded tick recomputes.
	 */
	private void updateAutoSneak(CompanionEntity companion, Vec3 motion, double horizontalSpeed) {
		if (!companion.onGround()) {
			return;
		}
		BlockPos feet = companion.blockPosition();
		Vec3 heading = pickHeading(companion, motion, horizontalSpeed);
		boolean narrow = HazardScanner.isNarrowPath(companion.level(), feet, heading);
		boolean hazardEdge = HazardScanner.isWithinHazardBuffer(companion.level(), feet);
		companion.setShiftKeyDown(narrow || hazardEdge);
	}

	/**
	 * Horizontal unit vector pointing at the centre of the hop's landing
	 * column. Used for step-up hops so the launch straightens onto the ledge
	 * and carries no lateral (strafe) velocity component.
	 */
	private static Vec3 headingTowardLanding(CompanionEntity companion, BlockPos landing, Vec3 fallback) {
		double dx = landing.getX() + 0.5 - companion.getX();
		double dz = landing.getZ() + 0.5 - companion.getZ();
		double length = Math.sqrt(dx * dx + dz * dz);
		if (length < 1.0E-4) {
			double fallbackLength = Math.sqrt(fallback.x * fallback.x + fallback.z * fallback.z);
			return fallbackLength < 1.0E-4 ? new Vec3(0.0, 0.0, 0.0)
					: new Vec3(fallback.x / fallbackLength, 0.0, fallback.z / fallbackLength);
		}
		return new Vec3(dx / length, 0.0, dz / length);
	}

	// ------------------------------------------------------------------
	// Phase 5 (spec 5B item 8): sprint + jump bhop chain
	// ------------------------------------------------------------------

	/**
	 * Grounded 0.42-style bhop with hazard gates (spec 5B item 8): refuses
	 * the hop when the headroom, the landing column, the floor or the
	 * vertical below are unsafe (never lava / never the void). Returns true
	 * when the vertical impulse was applied.
	 */
	/**
	 * Round-2 spec item 4: the body yaw must be stable to within this many
	 * degrees of the hop heading. A hop launched mid-turn keeps the old
	 * heading while the body snaps around — that is the visible drift/spin.
	 */
	public static final float BHOP_MAX_YAW_DELTA = 20.0F;
	/**
	 * Round-2 spec item 4: the bhop only makes sense while there is still
	 * runway left — closer than this to the destination the companion
	 * steers node-to-node instead of hopping.
	 */
	public static final double BHOP_MIN_DESTINATION_DISTANCE = 5.5D;

	/** Shortest signed turn from {@code from} to {@code to}, in degrees. */
	public static float shortestAngleDegrees(float from, float to) {
		return ((to - from) % 360.0F + 540.0F) % 360.0F - 180.0F;
	}

	public static boolean tryBhop(CompanionEntity companion, double power) {
		if (!companion.onGround() || companion.getDeltaMovement().y > 0.01D) {
			return false;
		}
		Vec3 motion = companion.getDeltaMovement();
		Vec3 heading;
		if (motion.x * motion.x + motion.z * motion.z > 0.0025D) {
			heading = new Vec3(motion.x, 0.0D, motion.z).normalize();
		} else {
			// Round-2: a stationary body LOOKS at its target, so falling
			// back to the look vector launches the hop straight at the
			// thing being fled — which cancels the retreat outright (the
			// 0.36 forward impulse beats the navigation's walk). Follow
			// the PATH's destination instead; the look direction only
			// remains as a last resort when no path is set.
			heading = null;
			BlockPos pathTarget = companion.getNavigation().getTargetPos();
			if (pathTarget != null) {
				double tx = pathTarget.getX() + 0.5D - companion.getX();
				double tz = pathTarget.getZ() + 0.5D - companion.getZ();
				if (tx * tx + tz * tz > 0.1225D) {
					heading = new Vec3(tx, 0.0D, tz).normalize();
				} else {
					// The path has already delivered us: there is no runway
					// left, and dropping to the look vector here would aim
					// the launch at whatever the head last rested on — in a
					// retreat that is the threat itself.
					return false;
				}
			}
			if (heading == null) {
				Vec3 look = companion.getLookAngle();
				double horizontal = Math.sqrt(look.x * look.x + look.z * look.z);
				if (horizontal < 0.05D) {
					return false;
				}
				heading = new Vec3(look.x, 0.0D, look.z).normalize();
			}
		}
		// Round-2 spec item 4: no hop while the body is still swinging.
		// With the gate open the launch follows the body instead of the
		// path, so the companion lands facing where it was already going
		// and never skids sideways out of the turn.
		float headingYaw = (float) Math.toDegrees(Math.atan2(-heading.x, heading.z));
		if (Math.abs(shortestAngleDegrees(companion.getYRot(), headingYaw)) >= BHOP_MAX_YAW_DELTA) {
			return false;
		}
		// Round-3 spec item 8: low-ground ban — never hop at a target that
		// stands 0.40+ blocks higher; the launch would only batter the
		// underside of their platform.
		var bhopTarget = companion.getTarget();
		if (bhopTarget != null && bhopTarget.getY() >= companion.getY() + 0.40D) {
			return false;
		}
		BlockPos feet = companion.blockPosition();
		BlockPos ahead = feet.offset((int) Math.round(heading.x), 0, (int) Math.round(heading.z));
		BlockPos landing = feet.offset((int) Math.round(heading.x * 2.0D), 0, (int) Math.round(heading.z * 2.0D));
		var level = companion.level();
		// Headroom at take-off + above the landing column.
		if (!HazardScanner.isPassable(level, feet.above()) || !HazardScanner.isPassable(level, ahead.above())) {
			return false;
		}
		// Round-3 spec item 8: a 2-block ceiling (feet and head passable,
		// the block above the head solid) turns the hop into a head-hit
		// chain — the launch then keeps HEAD_HIT_MAX_SPEED so the bounce
		// still covers ground instead of stalling under the roof.
		boolean lowCeiling = !HazardScanner.isPassable(level, feet.above(2))
				&& HazardScanner.isPassable(level, feet)
				&& HazardScanner.isPassable(level, feet.above());
		if (!HazardScanner.isPassable(level, landing) || !HazardScanner.isPassable(level, landing.above())) {
			return false;
		}
		// Safe floor + no void drop + never hop into buffered hazard (lava).
		if (!HazardScanner.isSafeFloor(level, landing.below())
				|| HazardScanner.isVoidBelow(level, landing, 3)
				|| HazardScanner.isBufferedHazardBlock(level.getBlockState(landing))) {
			return false;
		}
		// Phase 6 (spec 6 item 5): a bhop is always a TRUE sprint jump —
		// never a slow walk-jump. Sprinting is re-asserted right at take-off
		// so the 1.25x attribute modifier is live for the whole arc.
		CompanionSpeeds.setSprinting(companion, true);
		// Phase 6 polish (spec 1.21.4 item 3): the launch is the vanilla
		// sprint-jump shape — 0.42 Y + 0.36 forward — and the sprint
		// ceiling is suspended for BHOP_GRACE_TICKS so the deliberate
		// jump is never throttled back down to the walking band.
		double forward = Math.max(BHOP_FORWARD_SPEED, Math.sqrt(motion.x * motion.x + motion.z * motion.z));
		if (lowCeiling) {
			forward = Math.max(forward, HEAD_HIT_MAX_SPEED);
		}
		companion.setDeltaMovement(heading.x * forward, power, heading.z * forward);
		companion.syncMotion();
		companion.noteBhopLaunch();
		return true;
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
