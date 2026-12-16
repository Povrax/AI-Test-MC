package com.povrax.aicompanion.ai.combat;

import java.util.EnumSet;
import java.util.Locale;

import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.ai.locomotion.CompanionSpeeds;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Tactical replacement for {@code MeleeAttackGoal}. The companion:
 *
 * <ul>
 *   <li><b>kites</b> — only enters striking range with a full attack cooldown,
 *       then immediately backs off to a ring distance;</li>
 *   <li><b>steers with context</b> — every retreat/hold candidate is scored
 *       against nearby hazards (lava, void, cactus, ...) so it never backs into
 *       danger and happily steps onto a thin safe path instead;</li>
 *   <li><b>dodges arrows</b> — incoming {@link AbstractArrow}s are sidestepped
 *       with an impulse perpendicular to their flight;</li>
 *   <li><b>self-preserves</b> — below 35% health (or when a creeper closes in)
 *       it stops trading hits and flees along the safest escape vector.</li>
 * </ul>
 */
public class CompanionCombatGoal extends Goal {
	/** Combat speeds stay inside the calibrated vanilla-player envelope. */
	public static final double APPROACH_SPEED = CompanionSpeeds.SPRINT_NAV;
	public static final double RING_SPEED = CompanionSpeeds.WALK_NAV;
	public static final double FLEE_SPEED = CompanionSpeeds.SPRINT_NAV;
	private static final double KITE_RING_DISTANCE = 3.8;
	private static final double[] KITE_ANGLES = {0.0, 45.0, -45.0, 90.0, -90.0};
	private static final int ATTACK_COOLDOWN_TICKS = 20;
	private static final int FLEE_DURATION_TICKS = 100;
	private static final int FLEE_REPATH_INTERVAL = 40;
	private static final int DODGE_COOLDOWN_TICKS = 12;
	private static final int STRAFE_FLIP_INTERVAL = 40;
	private static final int MODE_RECORD_INTERVAL = 10;
	private static final long CAN_USE_CHECK_INTERVAL = 20L;

	private final CompanionEntity companion;
	private int attackCooldown = 0;
	private int fleeTicks = 0;
	private int fleeRepathCooldown = 0;
	private int dodgeCooldown = 0;
	private int strafeFlipCooldown = 0;
	private int strafeSign = 1;
	private int lastModeRecordTick = -1000;
	private long lastCanUseCheck = 0L;

	public CompanionCombatGoal(CompanionEntity companion) {
		this.companion = companion;
		this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
	}

	@Override
	public boolean canUse() {
		long time = this.companion.level().getGameTime();
		if (time - this.lastCanUseCheck < CAN_USE_CHECK_INTERVAL) {
			return false;
		}
		this.lastCanUseCheck = time;
		LivingEntity target = this.companion.getTarget();
		return target != null && target.isAlive();
	}

	@Override
	public boolean canContinueToUse() {
		LivingEntity target = this.companion.getTarget();
		return target != null && target.isAlive();
	}

	@Override
	public boolean requiresUpdateEveryTick() {
		return true;
	}

	@Override
	public void start() {
		this.companion.setAggressive(true);
		this.attackCooldown = 0;
		this.fleeTicks = 0;
		this.fleeRepathCooldown = 0;
		LivingEntity target = this.companion.getTarget();
		this.getTracker().record(this.companion.tickCount, "combat",
				"engaging " + (target != null ? target.getName().getString() : "target"));
	}

	@Override
	public void stop() {
		this.companion.setAggressive(false);
		this.companion.getNavigation().stop();
		CompanionSpeeds.setSprinting(this.companion, false);
		this.getTracker().record(this.companion.tickCount, "combat", "disengaged");
	}

	@Override
	public void tick() {
		try {
			this.tickTactics();
		} catch (Exception error) {
			this.getTracker().recordError(this.companion.tickCount, error);
			throw error;
		}
	}

	private void tickTactics() {
		LivingEntity target = this.companion.getTarget();
		if (target == null || !target.isAlive()) {
			return;
		}
		CompanionDebugTracker tracker = this.getTracker();
		int tick = this.companion.tickCount;

		// --- Projectile evasion runs in every mode. ---
		if (this.dodgeCooldown > 0) {
			this.dodgeCooldown--;
		}
		if (this.dodgeCooldown == 0 && this.tryDodgeArrow(tracker, tick)) {
			return;
		}

		double distance = this.companion.distanceTo(target);
		double healthRatio = this.companion.getHealth() / this.companion.getMaxHealth();

		// --- Self-preservation: low HP or a creeper closing in. ---
		boolean creeperClose = this.creeperWithin(6.0);
		if (healthRatio <= CombatTactics.FLEE_HEALTH_RATIO || creeperClose) {
			if (this.fleeTicks <= 0) {
				this.fleeTicks = FLEE_DURATION_TICKS;
				this.fleeRepathCooldown = 0;
				String reason = creeperClose ? "creeper nearby" : "health critical ("
						+ (int) Math.round(healthRatio * 100.0) + "%)";
				tracker.record(tick, "flee", reason + " — escaping");
			}
		} else if (this.fleeTicks > 0) {
			this.fleeTicks--;
		}

		CombatTactics.Mode mode = this.fleeTicks > 0
				? CombatTactics.Mode.FLEE
				: CombatTactics.decide(healthRatio, distance, this.attackCooldown <= 0);

		tracker.setPhase("combat/" + mode.name().toLowerCase(Locale.ROOT),
				target.getX(), target.getY(), target.getZ());

		switch (mode) {
			case FLEE -> this.tickFlee(target, tracker, tick);
			case ATTACK -> this.tickAttack(target, distance, tracker, tick);
			case APPROACH -> {
				tracker.setSpeedMode("sprint");
				CompanionSpeeds.setSprinting(this.companion, true);
				this.moveToTarget(target, APPROACH_SPEED);
			}
			case KITE -> {
				tracker.setSpeedMode("walk");
				CompanionSpeeds.setSprinting(this.companion, false);
				this.tickRing(target, distance, tracker, tick, true);
			}
			case STRAFE -> {
				tracker.setSpeedMode("walk");
				CompanionSpeeds.setSprinting(this.companion, false);
				this.tickRing(target, distance, tracker, tick, false);
			}
			default -> {
			}
		}

		if (this.attackCooldown > 0) {
			this.attackCooldown--;
		}
		this.companion.getLookControl().setLookAt(target, 30.0F, 30.0F);
	}

	private void tickAttack(LivingEntity target, double distance, CompanionDebugTracker tracker, int tick) {
		tracker.setSpeedMode("walk");
		CompanionSpeeds.setSprinting(this.companion, false);
		if (distance <= CombatTactics.ATTACK_RANGE && this.companion.getSensing().hasLineOfSight(target)) {
			this.companion.swingForAttack(InteractionHand.MAIN_HAND);
			this.companion.doHurtTarget(getServerLevel(this.companion), target);
			this.attackCooldown = ATTACK_COOLDOWN_TICKS;
			tracker.record(tick, "attack", "struck " + target.getName().getString() + " — pulling back");
		} else {
			this.moveToTarget(target, APPROACH_SPEED);
		}
	}

	/**
	 * Kiting / holding the ring: candidate directions around the "away from
	 * threat" vector are scored for hazards and the safest one wins.
	 *
	 * @param kiting true when the cooldown is still running (back off to the ring),
	 *               false when holding at the current radius (strafe drift)
	 */
	private void tickRing(LivingEntity target, double distance, CompanionDebugTracker tracker, int tick, boolean kiting) {
		Vec3 away = this.awayVector(target);
		if (--this.strafeFlipCooldown <= 0) {
			this.strafeFlipCooldown = STRAFE_FLIP_INTERVAL;
			this.strafeSign = -this.strafeSign;
		}

		double radius = kiting ? KITE_RING_DISTANCE : Math.max(3.6, Math.min(6.0, distance));
		recordModeThrottled(tracker, tick, (kiting ? "retreat" : "strafe")
				+ " ring r=" + Math.round(radius * 10.0) / 10.0);

		// Score each candidate destination, then try the best, then the runner-up.
		double bestScore = Double.MAX_VALUE;
		double secondScore = Double.MAX_VALUE;
		Vec3 bestDir = away;
		Vec3 secondDir = away;
		if (kiting) {
			for (double angle : KITE_ANGLES) {
				Vec3 dir = CombatTactics.rotateY(away, angle);
				double score = this.scoreDestination(target, dir, radius);
				if (score < bestScore) {
					secondScore = bestScore;
					secondDir = bestDir;
					bestScore = score;
					bestDir = dir;
				} else if (score < secondScore) {
					secondScore = score;
					secondDir = dir;
				}
			}
		} else {
			Vec3[] candidates = {
					CombatTactics.rotateY(away, 35.0 * this.strafeSign),
					CombatTactics.rotateY(away, -35.0 * this.strafeSign),
					away
			};
			for (Vec3 dir : candidates) {
				double score = this.scoreDestination(target, dir, radius);
				if (score < bestScore) {
					secondScore = bestScore;
					secondDir = bestDir;
					bestScore = score;
					bestDir = dir;
				} else if (score < secondScore) {
					secondScore = score;
					secondDir = dir;
				}
			}
		}

		if (!this.moveToRingPoint(target, bestDir, radius) && secondDir != bestDir) {
			this.moveToRingPoint(target, secondDir, radius);
		}
	}

	private double scoreDestination(LivingEntity target, Vec3 dir, double radius) {
		Vec3 point = target.position().add(dir.scale(radius));
		BlockPos pointBlock = BlockPos.containing(point.x, this.companion.getY(), point.z);
		return HazardScanner.scoreArea(this.companion.level(), pointBlock, 1);
	}

	private boolean moveToRingPoint(LivingEntity target, Vec3 dir, double radius) {
		Vec3 point = target.position().add(dir.scale(radius));
		return this.companion.getNavigation().moveTo(point.x, this.companion.getY(), point.z, RING_SPEED);
	}

	private void tickFlee(LivingEntity target, CompanionDebugTracker tracker, int tick) {
		tracker.setSpeedMode("sprint");
		CompanionSpeeds.setSprinting(this.companion, true);

		boolean needsPath = this.fleeRepathCooldown <= 0 || this.companion.getNavigation().isDone();
		if (needsPath) {
			this.fleeRepathCooldown = FLEE_REPATH_INTERVAL;
			Vec3 away = this.awayVector(target);
			BlockPos origin = this.companion.blockPosition();
			Vec3 escapeDir = HazardScanner.safestEscapeDir(this.companion.level(), origin, away);

			boolean reached = false;
			for (double range : new double[] {14.0, 7.0}) {
				BlockPos destination = origin.offset(
						(int) Math.round(escapeDir.x * range), 0, (int) Math.round(escapeDir.z * range));
					if (this.companion.getNavigation().moveTo(destination.getX(), destination.getY(), destination.getZ(), FLEE_SPEED)) {
					reached = true;
					if (tick - this.lastModeRecordTick >= MODE_RECORD_INTERVAL) {
						this.lastModeRecordTick = tick;
						tracker.record(tick, "flee", "escape vector -> " + destination.toShortString());
					}
					break;
				}
			}
			if (!reached) {
				tracker.record(tick, "flee", "cornered — no escape path");
			}
		}
	}

	/** Fires an impulse perpendicular to any incoming arrow; true when one was dodged. */
	private boolean tryDodgeArrow(CompanionDebugTracker tracker, int tick) {
		AABB box = this.companion.getBoundingBox().inflate(7.0);
		Vec3 threatPoint = this.companion.position().add(0.0, this.companion.getBbHeight() * 0.6, 0.0);
		for (AbstractArrow arrow : this.companion.level().getEntitiesOfClass(AbstractArrow.class, box,
				incoming -> incoming.isAlive() && incoming.getOwner() != this.companion)) {
			Vec3 toCompanion = threatPoint.subtract(arrow.position());
			Vec3 dodge = CombatTactics.dodgeVector(arrow.getDeltaMovement(), toCompanion);
			if (dodge.lengthSqr() > 1.0E-6) {
				Vec3 motion = this.companion.getDeltaMovement();
				double popUp = this.companion.onGround() ? 0.35 : Math.max(motion.y, 0.0);
				this.companion.setDeltaMovement(dodge.x, popUp, dodge.z);
				this.companion.syncMotion();
				this.dodgeCooldown = DODGE_COOLDOWN_TICKS;
				tracker.record(tick, "dodge", "sidestepped incoming arrow");
				return true;
			}
		}
		return false;
	}

	private boolean creeperWithin(double range) {
		AABB box = this.companion.getBoundingBox().inflate(range);
		return !this.companion.level().getEntitiesOfClass(Creeper.class, box, candidate -> candidate.isAlive()).isEmpty();
	}

	private void moveToTarget(LivingEntity target, double speed) {
		if (!this.companion.getNavigation().moveTo(target, speed)) {
			this.getTracker().record(this.companion.tickCount, "path",
					"no path to target at " + target.blockPosition().toShortString());
		}
	}

	/** Horizontal unit vector pointing directly away from the target. */
	private Vec3 awayVector(LivingEntity target) {
		Vec3 away = this.companion.position().subtract(target.position());
		away = new Vec3(away.x, 0.0, away.z);
		if (away.lengthSqr() < 1.0E-6) {
			double yawRadians = Math.toRadians(this.companion.getYRot());
			return new Vec3(-Math.sin(yawRadians), 0.0, Math.cos(yawRadians));
		}
		return away.normalize();
	}

	private void recordModeThrottled(CompanionDebugTracker tracker, int tick, String message) {
		if (tick - this.lastModeRecordTick >= MODE_RECORD_INTERVAL) {
			this.lastModeRecordTick = tick;
			tracker.record(tick, "combat", message);
		}
	}

	private CompanionDebugTracker getTracker() {
		return this.companion.getDebugTracker();
	}
}
