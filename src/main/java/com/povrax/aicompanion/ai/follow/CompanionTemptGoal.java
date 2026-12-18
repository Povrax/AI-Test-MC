package com.povrax.aicompanion.ai.follow;

import java.util.EnumSet;

import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.ai.locomotion.CompanionSpeeds;
import com.povrax.aicompanion.ai.locomotion.ParkourDriver;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.goal.Goal;

/**
 * Hand-held-food tempt, replacing vanilla {@code TemptGoal} so the companion
 * gains the Phase-1 movement rules:
 *
 * <ul>
 *   <li>detection range of {@value #DETECT_RANGE} blocks for a player holding
 *       food or a cookie (main or off hand);</li>
 *   <li>sprints at {@link CompanionSpeeds} calibration when further than six
 *       blocks away — works for <b>un-tamed</b> companions too (no owner
 *       required, no tame check);</li>
 *   <li>falls back to the multi-hop parkour planner when vanilla pathfinding
 *       reports "no path".</li>
 * </ul>
 */
public final class CompanionTemptGoal extends Goal {
	/** How far away a player may hold food and still get the companion's attention. */
	public static final double DETECT_RANGE = 28.0;
	/** Small slack so the chase does not abort the instant the player steps back. */
	private static final double CONTINUE_RANGE = 32.0;

	private final CompanionEntity companion;
	private ServerPlayer player;
	private int timeToRecalcPath;

	public CompanionTemptGoal(CompanionEntity companion) {
		this.companion = companion;
		this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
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

	@Override
	public boolean canUse() {
		if (this.companion.isMovementLocked()) {
			return false;
		}
		if (!(this.companion.level() instanceof ServerLevel level)) {
			return false;
		}
		ServerPlayer nearest = null;
		double bestDistance = DETECT_RANGE * DETECT_RANGE;
		for (ServerPlayer candidate : level.players()) {
			if (!candidate.isAlive()
					|| (!this.companion.isFood(candidate.getMainHandItem())
							&& !this.companion.isFood(candidate.getOffhandItem()))) {
				continue;
			}
			double distance = this.companion.distanceToSqr(candidate);
			if (distance <= bestDistance) {
				bestDistance = distance;
				nearest = candidate;
			}
		}
		if (nearest == null) {
			return false;
		}
		this.player = nearest;
		return true;
	}

	@Override
	public boolean canContinueToUse() {
		return this.player != null
				&& this.player.isAlive()
				&& !this.companion.isMovementLocked()
				&& (this.companion.isFood(this.player.getMainHandItem())
						|| this.companion.isFood(this.player.getOffhandItem()))
				&& this.companion.distanceToSqr(this.player) <= CONTINUE_RANGE * CONTINUE_RANGE;
	}

	@Override
	public void start() {
		this.timeToRecalcPath = 0;
		this.tracker().record(this.companion.tickCount, "tempt", "smelled held food");
	}

	@Override
	public void stop() {
		this.player = null;
		this.timeToRecalcPath = 0;
		this.companion.getNavigation().stop();
		CompanionSpeeds.setSprinting(this.companion, false);
		this.tracker().setSpeedMode("idle");
	}

	@Override
	public void tick() {
		ServerPlayer player = this.player;
		if (player == null) {
			return;
		}
		this.companion.getLookControl().setLookAt(player, 10.0F, this.companion.getMaxHeadXRot());

		double distance = this.companion.distanceTo(player);
		boolean sprinting = distance > CompanionSpeeds.SPRINT_START_DISTANCE;
		double speed = sprinting ? CompanionSpeeds.SPRINT_NAV : CompanionSpeeds.WALK_NAV;
		// Un-tamed companions sprint too — the tempt chase never checks tame state.
		CompanionSpeeds.setSprinting(this.companion, sprinting);
		this.tracker().setSpeedMode(sprinting ? "sprint" : "walk");

		if (--this.timeToRecalcPath <= 0) {
			this.timeToRecalcPath = this.adjustedTickDelay(10);
			this.tracker().setPhase("tempt/chase", player.getX(), player.getY(), player.getZ());
			// Target above: plan first. Vanilla navigation walks straight
			// into the wall underneath a roof or staircase; the planner's
			// +1 step-up chains (including diagonal neighbours) climb it.
			boolean targetAbove = player.blockPosition().getY() > this.companion.blockPosition().getY();
			boolean moved = false;
			if (!targetAbove) {
				moved = this.companion.getNavigation().moveTo(player, speed);
			}
			if (targetAbove || !moved) {
				ParkourDriver.Result result = ParkourDriver.execute(this.companion, player.blockPosition(),
						speed, this.tracker());
				if (result == ParkourDriver.Result.FAILED) {
					if (targetAbove) {
						// Unreachable within planner bounds: fall back to
						// vanilla so the companion still approaches.
						this.companion.getNavigation().moveTo(player, speed);
					}
					this.tracker().record(this.companion.tickCount, "path",
							"no path to tempted player at " + player.blockPosition().toShortString());
				}
			}
		}
	}
}
