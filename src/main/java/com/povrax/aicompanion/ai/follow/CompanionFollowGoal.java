package com.povrax.aicompanion.ai.follow;

import java.util.EnumSet;

import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.ai.locomotion.CompanionSpeeds;
import com.povrax.aicompanion.ai.locomotion.CompanionLocomotion;
import com.povrax.aicompanion.ai.locomotion.ParkourDriver;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.pathfinder.PathType;
import org.jspecify.annotations.Nullable;

/**
 * Distance-aware replacement for vanilla {@code FollowOwnerGoal}:
 *
 * <ul>
 *   <li><b>&gt; 6 blocks</b> from the owner → sprint ({@code setSprinting(true)},
 *       navigation speed 1.3 — vanilla player sprint cap);</li>
 *   <li><b>≤ 4 blocks</b> → walk (speed 1.0); the band in between keeps the
 *       previous mode (hysteresis, no flickering);</li>
 *   <li>failed path computations fall back to the {@link ParkourDriver}
 *       multi-hop parkour planner before giving up, and every decision is
 *       written to the debug tracker.</li>
 * </ul>
 */
public class CompanionFollowGoal extends Goal {
	public static final double WALK_SPEED = CompanionSpeeds.WALK_NAV;
	/** Calibrated sprint modifier — matches the vanilla player sprint (~5.6 m/s). */
	public static final double SPRINT_SPEED = CompanionSpeeds.SPRINT_NAV;
	private static final double SPRINT_START_DISTANCE = 6.0;
	private static final double WALK_DISTANCE = 4.0;
	/**
	 * Phase 6 polish (spec 1.21.4 item 3): once the owner sits beyond this
	 * many blocks while the companion is already sprinting, every step is
	 * chained as a 0.42-Y / 0.36-forward sprint-jump instead of a single
	 * hop per chase — the old 7.0 gate made the chain stall at mid range.
	 */
	public static final double BHOP_CHASE_DISTANCE = 5.0;

	private final CompanionEntity companion;
	private final PathNavigation navigation;
	private final float startDistance;
	private final float stopDistance;
	private @Nullable LivingEntity owner;
	private int timeToRecalcPath;
	private float oldWaterCost;
	private boolean sprinting = false;
	/** Throttled hostile scan so combat focus costs one query per 10 ticks. */
	private int hostileScanCooldown = 0;
	private boolean hostileNearby = false;

	public CompanionFollowGoal(CompanionEntity companion, float startDistance, float stopDistance) {
		this.companion = companion;
		this.navigation = companion.getNavigation();
		this.startDistance = startDistance;
		this.stopDistance = stopDistance;
		this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
	}

	@Override
	public boolean canUse() {
		LivingEntity owner = this.companion.getOwner();
		// Phase 6 (spec 6 item 1): sitting AND the STAY stance both hard-stop
		// following — a hold order can never be overridden by this goal.
		if (owner == null || this.companion.isMovementLocked()) {
			return false;
		}
		// Phase 6 (spec 6 item 5): combat focus beats blind following. Even
		// before the target goal latches a mob, a live monster within 8
		// blocks holds the companion in place to fight instead of walking
		// away with its back turned. Passive companions keep following.
		if (this.companion.getTarget() != null || this.companion.isCombatEngaged()
				|| (!this.companion.isPassive() && this.refreshHostileScan())) {
			return false;
		}
		if (this.companion.unableToMoveToOwner()) {
			return false;
		}
		if (this.companion.distanceToSqr(owner) < (double) this.startDistance * this.startDistance) {
			// Close enough: drop any in-flight parkour route.
			this.companion.setParkourRoute(null);
			return false;
		}
		this.owner = owner;
		return true;
	}

	@Override
	public boolean canContinueToUse() {
		if (this.owner == null || this.companion.unableToMoveToOwner()) {
			return false;
		}
		if (this.companion.isMovementLocked()) {
			// Strict hold-order sync (spec item 1 + Phase 6 spec 6 item 1):
			// a seated or STAY-ordered companion NEVER follows, even mid-route.
			return false;
		}
		if (this.companion.getTarget() != null || this.companion.isCombatEngaged()
				|| (!this.companion.isPassive() && this.hostileNearby)) {
			return false;
		}
		if (this.companion.getParkourRoute() != null) {
			// Keep driving the parkour route even while navigation idles.
			return true;
		}
		return !this.navigation.isDone()
				&& this.companion.distanceToSqr(this.owner) > (double) this.stopDistance * this.stopDistance;
	}

	@Override
	public boolean requiresUpdateEveryTick() {
		return true;
	}

	/**
	 * Refreshes (every 10 ticks) whether a live {@link Monster} sits within
	 * 8 blocks of the companion — the signal used to hold a follow path and
	 * fight instead of walking away (Phase 6 spec 6 item 5).
	 */
	private boolean refreshHostileScan() {
		if (this.hostileScanCooldown-- > 0) {
			return this.hostileNearby;
		}
		this.hostileScanCooldown = 10;
		AABB box = this.companion.getBoundingBox().inflate(8.0);
		this.hostileNearby = !this.companion.level().getEntitiesOfClass(
				Monster.class, box,
				m -> m.isAlive() && (Object) m != (Object) this.companion).isEmpty();
		return this.hostileNearby;
	}

	@Override
	public void start() {
		this.timeToRecalcPath = 0;
		this.oldWaterCost = this.companion.getPathfindingMalus(PathType.WATER);
		this.companion.setPathfindingMalus(PathType.WATER, 0.0F);
	}

	@Override
	public void stop() {
		this.owner = null;
		this.navigation.stop();
		this.companion.setPathfindingMalus(PathType.WATER, this.oldWaterCost);
		CompanionSpeeds.setSprinting(this.companion, false);
		this.companion.getDebugTracker().setSpeedMode("idle");
	}

	@Override
	public void tick() {
		LivingEntity owner = this.owner;
		if (owner == null) {
			return;
		}
		// Phase 6 (spec 6 item 1): the hold order wins over an already
		// running route — stop dead instead of finishing the path.
		if (this.companion.isMovementLocked()) {
			this.navigation.stop();
			this.companion.setParkourRoute(null);
			return;
		}
		// Phase 6 (spec 6 item 5f): combat focus beats blind following —
		// never run past a live threat on the way to the owner.
		if (this.companion.getTarget() != null && this.companion.getTarget().isAlive()) {
			return;
		}
		CompanionDebugTracker tracker = this.companion.getDebugTracker();

		if (this.companion.shouldTryTeleportToOwner()) {
			this.companion.tryToTeleportToOwner();
			return;
		}

		this.companion.getLookControl().setLookAt(owner, 10.0F, this.companion.getMaxHeadXRot());

		// Phase 5 (spec 5B item 8) + polish item 3: chasing an owner beyond
		// BHOP_CHASE_DISTANCE while sprinting chains safe sprint+jump hops.
		double chaseDistance = this.companion.distanceTo(owner);
		// Round-2 spec item 4: only hop with runway left AND a body that
		// has finished turning — otherwise node-to-node steering.
		if (chaseDistance > BHOP_CHASE_DISTANCE
				&& chaseDistance >= CompanionLocomotion.BHOP_MIN_DESTINATION_DISTANCE
				&& this.sprinting
				&& CompanionLocomotion.tryBhop(this.companion, 0.42D)) {
			tracker.record(this.companion.tickCount, "follow",
					"bhop toward owner (" + (Math.round(chaseDistance * 10.0) / 10.0) + " blocks)");
		}

		// Active parkour route: execute every tick until arrival or failure.
		if (this.companion.getParkourRoute() != null) {
			double routeDistance = this.companion.distanceTo(owner);
			this.sprinting = this.sprinting ? routeDistance > WALK_DISTANCE : routeDistance > SPRINT_START_DISTANCE;
			double routeSpeed = this.sprinting ? SPRINT_SPEED : WALK_SPEED;
			CompanionSpeeds.setSprinting(this.companion, this.sprinting);
			tracker.setSpeedMode(this.sprinting ? "sprint" : "walk");
			tracker.setPhase("follow/parkour", owner.getX(), owner.getY(), owner.getZ());

			ParkourDriver.Result routeResult = ParkourDriver.execute(this.companion, owner.blockPosition(),
					routeSpeed, tracker);
			if (routeResult == ParkourDriver.Result.IN_PROGRESS) {
				return;
			}
			// ARRIVED or FAILED: fall through to the vanilla attempt below.
			this.timeToRecalcPath = 0;
		}

		if (--this.timeToRecalcPath <= 0) {
			this.timeToRecalcPath = this.adjustedTickDelay(10);
			double distance = this.companion.distanceTo(owner);

			// Hysteresis: sprint only beyond 6 blocks, walk only within 4.
			// Speeds are capped to vanilla player physics (walk 1.0, sprint 1.3).
			this.sprinting = this.sprinting ? distance > WALK_DISTANCE : distance > SPRINT_START_DISTANCE;
			double speed = this.sprinting ? SPRINT_SPEED : WALK_SPEED;
			CompanionSpeeds.setSprinting(this.companion, this.sprinting);
			tracker.setSpeedMode(this.sprinting ? "sprint" : "walk");
			tracker.setPhase(this.sprinting ? "follow/sprint" : "follow/walk",
					owner.getX(), owner.getY(), owner.getZ());

			// Parkour responsiveness: vanilla navigation went idle while the
			// owner is still beyond stopDistance (the path ended short) — try
			// the planner now instead of waiting for the next failed moveTo.
			// execute() is cheap during its retry window and records only on
			// genuine plan attempts, so per-tick checks stay bounded.
			if (this.navigation.isDone() && distance > this.stopDistance) {
				boolean canPlan = this.companion.tickCount >= this.companion.getParkourRetryUntil();
				ParkourDriver.Result idleResult = ParkourDriver.execute(this.companion,
						owner.blockPosition(), speed, tracker);
				if (this.companion.getParkourRoute() != null) {
					return;
				}
				if (idleResult == ParkourDriver.Result.FAILED && canPlan) {
					tracker.record(this.companion.tickCount, "path",
							"no path to owner at " + owner.blockPosition().toShortString());
				}
			}

			boolean moved = this.navigation.moveTo(owner, speed);
			// Cliff case: the owner sits more than three blocks below and vanilla
			// navigation stopped at the edge — search step-down ledges (<= 3 per
			// drop) with the parkour planner instead of freezing up top.
			boolean ownerFarBelow = owner.getY() < this.companion.getY() - 3.0
					&& this.companion.distanceTo(owner) > this.stopDistance * 2.0;
			if (!moved || (ownerFarBelow && this.navigation.isDone())) {
				// Vanilla pathing failed (or dead-ended at a cliff): hand the
				// destination to the parkour planner.
				ParkourDriver.Result result = ParkourDriver.execute(this.companion, owner.blockPosition(),
						speed, tracker);
				if (result == ParkourDriver.Result.FAILED) {
					tracker.record(this.companion.tickCount, "path",
							"no path to owner at " + owner.blockPosition().toShortString());
				}
			}
		}
	}
}
