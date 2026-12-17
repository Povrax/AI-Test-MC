package com.povrax.aicompanion.ai.combat;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;

import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.ai.locomotion.CompanionSpeeds;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.Level;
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
	/** Multi-projectile matrix dodge re-evaluates every 3 ticks (spec item 8). */
	public static final int DODGE_COOLDOWN_TICKS = 3;
	/** Creeper scan radius: creeps inside are watched for swell (spec item 6). */
	public static final double CREEPER_SCAN_RANGE = 7.0;
	/** A creep closer than this always kites, even cold (spec item 6). */
	public static final double CREEPER_TOO_CLOSE = 3.2;
	/** Tactical retreat distance while a creep is swelling or too close (spec item 6). */
	public static final double CREEPER_FLEE_DISTANCE = 7.5;
	/** Cluster radius for the strike knockback sweep (spec item 9). */
	public static final double CLUSTER_RADIUS = 2.8;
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

		// --- Self-preservation: low HP, or a creeper swelling/too close. ---
		Creeper creeper = this.nearestCreeper(CREEPER_SCAN_RANGE);
		// Creeper swell kiting (spec item 6): flee ONLY while the creep is
		// primed (swelling > 0.05) or inside the 3.2-block too-close ring;
		// a cold creep in range is a normal APPROACH/ATTACK.
		boolean creeperThreat = creeper != null
				&& (creeper.getSwelling(1.0F) > 0.05F
						|| this.companion.distanceTo(creeper) <= CREEPER_TOO_CLOSE);
		if (healthRatio <= CombatTactics.FLEE_HEALTH_RATIO || creeperThreat) {
			if (this.fleeTicks <= 0) {
				this.fleeTicks = FLEE_DURATION_TICKS;
				this.fleeRepathCooldown = 0;
				String reason = creeperThreat ? "creeper nearby" : "health critical ("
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
			case FLEE -> this.tickFlee(target, creeperThreat, tracker, tick);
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
			this.sweepClusterKnockback(tracker, tick);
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
		// Crowd centroid kiting (spec item 9): with 2+ hostiles inside the
		// crowd radius the retreat aims away from their centroid instead of
		// the single target.
		List<Vec3> threats = this.collectThreatPositions();
		if (threats.size() >= 2) {
			Vec3 centroid = CombatTactics.crowdCentroid(this.companion.position(), threats);
			Vec3 fromCrowd = this.companion.position().subtract(centroid).multiply(1.0, 0.0, 1.0);
			if (centroid.lengthSqr() > 1.0E-4 && fromCrowd.lengthSqr() > 1.0E-4) {
				away = fromCrowd.normalize();
			}
		}
		// Confined cave tunnel (spec item 10): suppress the angled strafe
		// candidates and retreat strictly straight back along the axis.
		boolean confined = HazardScanner.isConfinedTunnel(this.companion.level(),
				this.companion.blockPosition(), away);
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
			double[] angles = confined ? new double[] {0.0} : KITE_ANGLES;
			for (double angle : angles) {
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
			Vec3[] candidates = confined
					? new Vec3[] {away}
					: new Vec3[] {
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

	private void tickFlee(LivingEntity target, boolean creeperThreat, CompanionDebugTracker tracker, int tick) {
		tracker.setSpeedMode("sprint");
		CompanionSpeeds.setSprinting(this.companion, true);

		boolean needsPath = this.fleeRepathCooldown <= 0 || this.companion.getNavigation().isDone();
		if (needsPath) {
			this.fleeRepathCooldown = FLEE_REPATH_INTERVAL;
			Vec3 away = this.awayVector(target);
			BlockPos origin = this.companion.blockPosition();
			// Confined cave tunnel (spec item 10): retreat strictly straight
			// back along the tunnel axis - angled escape candidates slam walls.
			Vec3 escapeDir = HazardScanner.isConfinedTunnel(this.companion.level(), origin, away)
					? away
					: HazardScanner.safestEscapeDir(this.companion.level(), origin, away);
			// Creeper swell kiting (spec item 6) runs further out than a health flee.
			double[] ranges = creeperThreat
					? new double[] {CREEPER_FLEE_DISTANCE, 14.0}
					: new double[] {14.0, 7.0};

			boolean reached = false;
			for (double range : ranges) {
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

	/**
	 * Multi-projectile matrix dodge (combat spec item 8): evaluates EVERY
	 * arrow inside 10 blocks every DODGE_COOLDOWN_TICKS (3) ticks by
	 * projecting its velocity ray against the body box inflated by 0.6,
	 * then sidesteps +/-90 degrees relative to the nearest threat along the
	 * safest validated landing.
	 */
	private boolean tryDodgeArrow(CompanionDebugTracker tracker, int tick) {
		if (this.dodgeCooldown > 0) {
			return false;
		}
		this.dodgeCooldown = DODGE_COOLDOWN_TICKS;
		Level level = this.companion.level();
		AABB scan = this.companion.getBoundingBox().inflate(10.0);
		AABB dangerZone = this.companion.getBoundingBox().inflate(0.6);
		AbstractArrow nearest = null;
		double nearestDist = Double.MAX_VALUE;
		for (AbstractArrow arrow : level.getEntitiesOfClass(AbstractArrow.class, scan,
				incoming -> incoming.isAlive() && incoming.getOwner() != this.companion)) {
			Vec3 velocity = arrow.getDeltaMovement();
			if (velocity.lengthSqr() < 1.0E-4) {
				continue;
			}
			Vec3 rayEnd = arrow.position().add(velocity.scale(40.0));
			if (dangerZone.clip(arrow.position(), rayEnd).isEmpty()) {
				continue;
			}
			double dist = arrow.distanceToSqr(this.companion);
			if (dist < nearestDist) {
				nearestDist = dist;
				nearest = arrow;
			}
		}
		if (nearest == null) {
			return false;
		}
		Vec3 velocity = nearest.getDeltaMovement();
		double horizontal = Math.hypot(velocity.x, velocity.z);
		if (horizontal < 1.0E-4) {
			return false;
		}
		Vec3 forward = new Vec3(velocity.x / horizontal, 0.0, velocity.z / horizontal);
		Vec3 left = new Vec3(-forward.z, 0.0, forward.x).scale(CombatTactics.DODGE_SPEED);
		Vec3 right = new Vec3(forward.z, 0.0, -forward.x).scale(CombatTactics.DODGE_SPEED);
		Vec3 best = null;
		double bestScore = Double.MAX_VALUE;
		for (Vec3 dodge : new Vec3[] {left, right}) {
			if (!isSafeDodgeLanding(level, this.companion.position(), dodge)) {
				continue;
			}
			BlockPos feet = dodgeFeet(this.companion.position(), dodge);
			double score = HazardScanner.scoreArea(level, feet, 1);
			if (score < bestScore) {
				bestScore = score;
				best = dodge;
			}
		}
		if (best == null) {
			// Both sides unsafe: never sidestep into lava, cactus, powder
			// snow or off a cliff - stay put and keep the cooldown.
			return false;
		}
		double popUp = this.companion.onGround() ? 0.35 : Math.max(this.companion.getDeltaMovement().y, 0.0);
		this.companion.setDeltaMovement(best.x, popUp, best.z);
		this.companion.syncMotion();
		tracker.record(tick, "dodge",
				"matrix dodge " + (best == left ? "left" : "right") + " of "
						+ Math.round(Math.sqrt(nearestDist)) + "-block arrow");
		return true;
	}

	/**
	 * Dodge landing validation (combat spec item 8): solid safe floor under
	 * the landing 1.5 blocks along the dodge, passable feet + headroom, no
	 * buffered hazard block, and no drop deeper than 3 blocks.
	 */
	public static boolean isSafeDodgeLanding(Level level, Vec3 from, Vec3 dodgeDir) {
		BlockPos feet = dodgeFeet(from, dodgeDir);
		return HazardScanner.isSafeFloor(level, feet.below())
				&& HazardScanner.isPassable(level, feet)
				&& HazardScanner.isPassable(level, feet.above())
				&& !HazardScanner.isBufferedHazardBlock(level.getBlockState(feet))
				&& !HazardScanner.isVoidBelow(level, feet, 3);
	}

	/** Landing feet block for a dodge candidate: 1.5 blocks along the dodge. */
	private static BlockPos dodgeFeet(Vec3 from, Vec3 dodgeDir) {
		Vec3 landing = from.add(dodgeDir.x * 1.5, 0.0, dodgeDir.z * 1.5);
		return BlockPos.containing(landing.x, from.y, landing.z);
	}

	/** Nearest live creeper within {@code range}, or null (spec item 6). */
	private Creeper nearestCreeper(double range) {
		AABB box = this.companion.getBoundingBox().inflate(range);
		Creeper nearest = null;
		double nearestDist = range * range;
		for (Creeper creeper : this.companion.level().getEntitiesOfClass(Creeper.class, box,
				candidate -> candidate.isAlive())) {
			double dist = this.companion.distanceToSqr(creeper);
			if (dist < nearestDist) {
				nearestDist = dist;
				nearest = creeper;
			}
		}
		return nearest;
	}

	/**
	 * Positions of every hostile inside the crowd radius: the target plus
	 * mobs hunting this companion (combat spec item 9).
	 */
	private List<Vec3> collectThreatPositions() {
		AABB box = this.companion.getBoundingBox().inflate(CombatTactics.CROWD_RADIUS);
		LivingEntity target = this.companion.getTarget();
		List<Vec3> positions = new ArrayList<>();
		for (LivingEntity entity : this.companion.level().getEntitiesOfClass(LivingEntity.class, box)) {
			if (!entity.isAlive() || entity == this.companion) {
				continue;
			}
			boolean hostile = entity == target
					|| (entity instanceof Mob mob && mob.getTarget() == this.companion);
			if (hostile) {
				positions.add(entity.position());
			}
		}
		return positions;
	}

	/**
	 * Cluster knockback sweep (combat spec item 9): when the blow lands
	 * while 2+ hostiles crowd within CLUSTER_RADIUS, shove the secondary
	 * hostiles in front of the companion outward with 0.35 horizontal
	 * velocity and a 0.15 Y lift.
	 */
	private void sweepClusterKnockback(CompanionDebugTracker tracker, int tick) {
		AABB box = this.companion.getBoundingBox().inflate(CLUSTER_RADIUS);
		Vec3 look = this.companion.getLookAngle();
		double fx = look.x;
		double fz = look.z;
		double forwardLength = Math.hypot(fx, fz);
		if (forwardLength < 1.0E-4) {
			return;
		}
		fx /= forwardLength;
		fz /= forwardLength;
		int clusterSize = 1; // the struck target itself
		int swept = 0;
		for (LivingEntity entity : this.companion.level().getEntitiesOfClass(LivingEntity.class, box,
				candidate -> candidate.isAlive() && candidate != this.companion
						&& candidate != this.companion.getTarget())) {
			clusterSize++;
			double dx = entity.getX() - this.companion.getX();
			double dz = entity.getZ() - this.companion.getZ();
			double length = Math.hypot(dx, dz);
			if (length < 1.0E-4) {
				continue;
			}
			// Only hostiles in front of the companion get swept.
			if ((dx / length) * fx + (dz / length) * fz <= 0.0) {
				continue;
			}
			entity.setDeltaMovement(entity.getDeltaMovement().add(
					(dx / length) * 0.35, 0.15, (dz / length) * 0.35));
			swept++;
		}
		if (clusterSize >= 2 && swept > 0) {
			tracker.record(tick, "attack", "cluster sweep hit " + swept + " of " + clusterSize);
		}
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
