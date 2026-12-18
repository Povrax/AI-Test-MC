package com.povrax.aicompanion.ai.cookie;

import java.util.EnumSet;

import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.ai.locomotion.CompanionSpeeds;
import com.povrax.aicompanion.ai.locomotion.ParkourDriver;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Fetches a dropped test cookie: runs at priority2 (between sit and follow)
 * with MOVE|LOOK only, so an active combat goal (priority4) always wins.
 * Navigation goes through the standard path first and falls back to the
 * {@link ParkourDriver} parkour planner, mirroring {@code CompanionFollowGoal}.
 */
public final class CookieFetchGoal extends Goal {
	private static final double WALK_SPEED = CompanionSpeeds.WALK_NAV;
	private static final double SPRINT_SPEED = CompanionSpeeds.SPRINT_NAV;
	private static final double REACHED_DISTANCE = 1.5;

	private final CompanionEntity companion;
	private ItemEntity cookie;
	private int timeToRecalcPath;

	public CookieFetchGoal(CompanionEntity companion) {
		this.companion = companion;
		this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
	}

	/**
	 * Resolved at call time: goals are constructed from the {@code Mob}
	 * constructor via {@code registerGoals()}, which runs BEFORE this entity's
	 * field initializers — a tracker captured in the constructor would be null
	 * and every record would throw an NPE that freezes the goal selector.
	 */
	private CompanionDebugTracker tracker() {
		return this.companion.getDebugTracker();
	}

	@Override
	public boolean requiresUpdateEveryTick() {
		return true;
	}

	/**
	 * Owner distance beyond which an already-free companion is treated as
	 * "actively chasing a distant owner" and the fetch waits (round-2
	 * spec item 2). A STAY/SIT companion is never chasing, so the override
	 * always applies there.
	 */
	private static final double OWNER_CHASE_DEFERRAL_DISTANCE = 16.0D;

	@Override
	public boolean canUse() {
		// Round-2 spec item 2: a glinted TestCookie within the 32-block
		// detection radius overrides STAY/SIT — the old movement-lock
		// early-return is gone; the hold is released in start() and
		// restored in stop(), so the stance itself never changes.
		this.cookie = TestCookie.findNearby(this.companion.level(), this.companion.blockPosition(),
				TestCookie.DETECTION_RADIUS);
		if (this.cookie == null) {
			return false;
		}
		if (this.companion.isCombatEngaged()) {
			return false;
		}
		LivingEntity owner = this.companion.getOwner();
		return this.companion.isMovementLocked() || owner == null
				|| this.companion.distanceTo(owner) <= OWNER_CHASE_DEFERRAL_DISTANCE;
	}

	@Override
	public boolean canContinueToUse() {
		return this.cookie != null && this.cookie.isAlive() && TestCookie.isTestCookie(this.cookie.getItem());
	}

	@Override
	public void start() {
		this.timeToRecalcPath = 0;
		// Round-2 spec item 2: walk the STAY/SIT hold open for the fetch.
		this.companion.releaseSitHold(false);
		this.tracker().record(this.companion.tickCount, "cookie", "chasing test cookie");
	}

	@Override
	public void stop() {
		// Round-2 spec item 2: the previous STAY/SIT stance comes back as
		// soon as the fetch ends (collected, lost, or interrupted).
		this.companion.restoreSitHold();
		this.cookie = null;
		this.timeToRecalcPath = 0;
		this.companion.getNavigation().stop();
	}

	@Override
	public void tick() {
		if (this.cookie == null || !this.cookie.isAlive()) {
			return;
		}
		this.companion.getLookControl().setLookAt(this.cookie, 10.0F, this.companion.getMaxHeadXRot());
		BlockPos destination = this.cookie.blockPosition();
		Vec3 delta = new Vec3(destination.getX() + 0.5 - this.companion.getX(),
				0.0, destination.getZ() + 0.5 - this.companion.getZ());
		double distance = Math.sqrt(delta.x * delta.x + delta.z * delta.z);

		if (distance <= REACHED_DISTANCE
				&& Math.abs(destination.getY() + 0.5 - this.companion.getY()) <= REACHED_DISTANCE + 0.5) {
			this.cookie.discard();
			this.tracker().record(this.companion.tickCount, "cookie", "cookie collected");
			return;
		}

		boolean sprinting = distance > 6.0;
		double speed = sprinting ? SPRINT_SPEED : WALK_SPEED;
		CompanionSpeeds.setSprinting(this.companion, sprinting);
		this.tracker().setSpeedMode(sprinting ? "sprint" : "walk");

		if (--this.timeToRecalcPath <= 0) {
			this.timeToRecalcPath = 10;
			this.tracker().setPhase("fetch/cookie", destination.getX() + 0.5, destination.getY(),
					destination.getZ() + 0.5);
			// Target above: plan first. Vanilla navigation walks straight
			// into the wall underneath a roof or staircase; the planner's
			// +1 step-up chains (including diagonal neighbours) climb it.
			boolean targetAbove = destination.getY() > this.companion.blockPosition().getY();
			boolean moved = false;
			if (!targetAbove) {
				moved = this.companion.getNavigation().moveTo(destination.getX() + 0.5, destination.getY(),
						destination.getZ() + 0.5, speed);
			}
			if (targetAbove || !moved) {
				ParkourDriver.Result result = ParkourDriver.execute(this.companion, destination, speed, this.tracker());
				if (result == ParkourDriver.Result.FAILED) {
					if (targetAbove) {
						// Unreachable within planner bounds: fall back to
						// vanilla so the companion still approaches.
						this.companion.getNavigation().moveTo(destination.getX() + 0.5, destination.getY(),
								destination.getZ() + 0.5, speed);
					}
					this.tracker().record(this.companion.tickCount, "path",
							"no path to cookie at " + destination.toShortString());
				}
			}
		}
	}
}
