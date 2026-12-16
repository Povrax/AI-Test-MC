package com.povrax.aicompanion.ai.follow;

import java.util.EnumSet;

import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.PathType;
import org.jspecify.annotations.Nullable;

/**
 * Distance-aware replacement for vanilla {@code FollowOwnerGoal}:
 *
 * <ul>
 *   <li><b>&gt; 6 blocks</b> from the owner → sprint ({@code setSprinting(true)},
 *       navigation speed 1.55);</li>
 *   <li><b>≤ 4 blocks</b> → walk (speed 1.0); the band in between keeps the
 *       previous mode (hysteresis, no flickering);</li>
 *   <li>failed path computations are written to the debug tracker so
 *       {@code /companion debug dump} shows pathfinding trouble.</li>
 * </ul>
 */
public class CompanionFollowGoal extends Goal {
	private static final double WALK_SPEED = 1.0;
	private static final double SPRINT_SPEED = 1.55;
	private static final double SPRINT_START_DISTANCE = 6.0;
	private static final double WALK_DISTANCE = 4.0;

	private final CompanionEntity companion;
	private final PathNavigation navigation;
	private final float startDistance;
	private final float stopDistance;
	private @Nullable LivingEntity owner;
	private int timeToRecalcPath;
	private float oldWaterCost;
	private boolean sprinting = false;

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
		if (owner == null || this.companion.isOrderedToSit()) {
			return false;
		}
		if (this.companion.unableToMoveToOwner()) {
			return false;
		}
		if (this.companion.distanceToSqr(owner) < (double) this.startDistance * this.startDistance) {
			return false;
		}
		this.owner = owner;
		return true;
	}

	@Override
	public boolean canContinueToUse() {
		return this.owner != null
				&& !this.navigation.isDone()
				&& !this.companion.unableToMoveToOwner()
				&& this.companion.distanceToSqr(this.owner) > (double) this.stopDistance * this.stopDistance;
	}

	@Override
	public boolean requiresUpdateEveryTick() {
		return true;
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
		this.companion.setSprinting(false);
		this.companion.getDebugTracker().setSpeedMode("idle");
	}

	@Override
	public void tick() {
		LivingEntity owner = this.owner;
		if (owner == null) {
			return;
		}
		CompanionDebugTracker tracker = this.companion.getDebugTracker();

		if (this.companion.shouldTryTeleportToOwner()) {
			this.companion.tryToTeleportToOwner();
			return;
		}

		this.companion.getLookControl().setLookAt(owner, 10.0F, this.companion.getMaxHeadXRot());

		if (--this.timeToRecalcPath <= 0) {
			this.timeToRecalcPath = this.adjustedTickDelay(10);
			double distance = this.companion.distanceTo(owner);

			// Hysteresis: sprint only beyond 6 blocks, walk only within 4.
			this.sprinting = this.sprinting ? distance > WALK_DISTANCE : distance > SPRINT_START_DISTANCE;
			double speed = this.sprinting ? SPRINT_SPEED : WALK_SPEED;
			this.companion.setSprinting(this.sprinting);
			tracker.setSpeedMode(this.sprinting ? "sprint" : "walk");
			tracker.setPhase(this.sprinting ? "follow/sprint" : "follow/walk",
					owner.getX(), owner.getY(), owner.getZ());

			if (!this.navigation.moveTo(owner, speed)) {
				tracker.record(this.companion.tickCount, "path",
						"no path to owner at " + owner.blockPosition().toShortString());
			}
		}
	}
}
