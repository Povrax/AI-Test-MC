package com.povrax.aicompanion.ai.combat;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;

import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.ai.locomotion.CompanionSpeeds;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.ai.locomotion.WaterAssist;
import com.povrax.aicompanion.entity.CompanionEntity;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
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
	private static final double[] KITE_ANGLES = {0.0, 45.0, -45.0, 90.0, -90.0};
	/** Bow-draw awareness radius (spec 3B item 6): archers inside are watched. */
	private static final double ARCHER_AWARENESS_RANGE = 16.0;
	/** Raise the shield this many ticks before an arrow lands (spec 3B item 6). */
	private static final int SHIELD_IMPACT_LEAD_TICKS = 8;
	/** Rhythmic counter window (spec 4A item 5): shield drops for 15 ticks (14-16) after a block. */
	public static final int SHIELD_COUNTER_WINDOW_TICKS = 15;
	/** Raise when a melee enemy can strike within this many ticks (spec 4A item 5): 4. */
	public static final int ENEMY_STRIKE_LEAD_TICKS = 4;
	/** Vanilla melee attack cycle (spec 4A item 5): 20 ticks / 1.0 s. */
	public static final int ENEMY_STRIKE_INTERVAL_TICKS = 20;
	/** Melee emergency shield range (spec 3B item 6): 2.4 blocks. */
	private static final double MELEE_SHIELD_RANGE = 2.4;
	/** Creeper emergency shield range (spec 3B item 6): 3.5 blocks. */
	private static final double BLAST_SHIELD_RANGE = 3.5;
	/** Raise the shield when the fuse is already this hot (spec: > 0.70). */
	private static final float BLAST_SHIELD_SWELL = 0.70F;
	/** Sprint blocks/tick used by the blast-escape math (calibrated vanilla sprint). */
	private static final double SPRINT_BLOCKS_PER_TICK = 0.28;
	/** Healing retreat window (spec 3B item 6): 80 ticks of cover. */
	private static final int HEAL_RETREAT_TICKS = 80;
	private static final int ATTACK_COOLDOWN_TICKS = 20;
	private static final int FLEE_DURATION_TICKS = 100;
	private static final int FLEE_REPATH_INTERVAL = 40;
	/** Multi-projectile matrix dodge re-evaluates every 3 ticks (spec item 8). */
	public static final int DODGE_COOLDOWN_TICKS = 3;
	/** Creeper scan radius: creeps inside are watched for swell (spec item 5). */
	public static final double CREEPER_SCAN_RANGE = 7.0;
	/**
	 * Tactical retreat distance while a creep's fuse burns (spec item 5):
	 * hold 6.0 blocks until the swell drops back to zero.
	 */
	public static final double CREEPER_FLEE_DISTANCE = 6.0;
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
	/** True while the current flee is driven by a creeper fuse (spec item 5). */
	private boolean fleeFromCreeper = false;
	/** Ticks until the next deep-target disengage is allowed (spec item 4). */
	private int deepIgnoreUntil = 0;
	/** One healing attempt per fight (spec 3B item 6). */
	private boolean healingAttempted = false;
	/** True while the sub-50% healing retreat runs (spec 3B item 6). */
	private boolean healingRetreat = false;
	/** Ticks left in the post-block shield counter window (spec 4A item 5). */
	private int shieldCooldownTicks = 0;
	/** Ticks until the current target's next melee strike (spec 4A item 5). */
	private int enemyStrikeTimer = 0;
	/** Previous hurtTime, used to spot fresh blows (spec 4A item 5). */
	private int lastHurtTime = 0;
	/** Whether the previous tick shielded against a creeper blast (spec 4A item 5). */
	private boolean lastBlastShielding = false;
	/** Previous arrow impact estimate, used to spot a deflection (spec 4A item 5). */
	private double lastArrowImpact = Double.MAX_VALUE;
	/** Throttle for the lava-barrier disengage record (spec 4A item 4). */
	private int lastLavaDropTick = -1000;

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
		this.fleeFromCreeper = false;
		this.healingAttempted = false;
		this.healingRetreat = false;
		this.shieldCooldownTicks = 0;
		this.enemyStrikeTimer = 0;
		this.lastHurtTime = this.companion.hurtTime;
		this.lastBlastShielding = false;
		this.lastArrowImpact = Double.MAX_VALUE;
		// lastLavaDropTick deliberately NOT reset: combat restarts every
		// time the target is re-acquired, and a reset would defeat the
		// 20-tick record throttle.
		LivingEntity target = this.companion.getTarget();
		this.getTracker().record(this.companion.tickCount, "combat",
				"engaging " + (target != null ? target.getName().getString() : "target"));
	}

	@Override
	public void stop() {
		this.companion.setAggressive(false);
		this.companion.getNavigation().stop();
		CompanionSpeeds.setSprinting(this.companion, false);
		// Never leave a raised shield dangling after the fight (spec 3B item 6).
		if (this.companion.isUsingItem()) {
			this.companion.stopUsingItem();
		}
		this.getTracker().record(this.companion.tickCount, "combat", "disengaged");
	}

	@Override
	public void tick() {
		try {
			this.tickTactics();
			// Shield pass (spec 3B item 6) runs after every tactics path,
			// including the early returns (dodge / aquatic disengage).
			this.updateShield();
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

		// --- Aquatic engagement rules (spec item 4). ---
		if (this.companion.isInWater()) {
			LivingEntity surfaceHostile = this.nearestSurfaceThreat(WaterAssist.SURFACE_THREAT_RADIUS);
			if (surfaceHostile != null) {
				// Surface hit-and-kite: fight at the waterline
				// (ATTACK_RANGE 2.9) and never dive while a hostile sits
				// at/near the surface.
				if (target.isUnderWater() && surfaceHostile != target) {
					this.companion.setTarget(surfaceHostile);
					target = surfaceHostile;
					tracker.record(tick, "water", "surface threat — engaging at the waterline (no dive)");
				}
			} else if (WaterAssist.isDeepTarget(this.companion.getY(), target.getY())
					&& tick >= this.deepIgnoreUntil) {
				// Deep target with no surface threat: disengage, record it,
				// then roll 70% shore / 30% treading (spec item 4).
				this.companion.setTarget(null);
				tracker.record(tick, "combat", "deep target ignored — not a threat");
				this.deepIgnoreUntil = tick + 40;
				if (this.companion.getRandom().nextFloat() < WaterAssist.SHORE_CHANCE) {
					Vec3 shore = this.findNearestShore();
					if (shore != null) {
						this.companion.getNavigation().moveTo(shore.x, shore.y, shore.z, 1.0);
						tracker.record(tick, "water", "deep target — 70%: making for dry shore");
					} else {
						tracker.record(tick, "water", "deep target — no shore found, treading");
					}
				} else {
					tracker.record(tick, "water", "deep target — 30%: treading water");
				}
				return;
			}
		}

		// Lava-barrier target disengage (spec 4A item 4): when the target
		// sits across an uncrossable lava/fire barrier and no path reaches
		// it, drop the target instead of staring at the lava edge. Runs
		// every tick so the nearest-attackable goal cannot keep a stale
		// target alive between checks.
		if (HazardScanner.isLavaBarrierBetween(this.companion.level(),
				this.companion.position(), target.position())
				&& !this.hasClearPathTo(target)) {
			this.companion.setTarget(null);
			if (tick - this.lastLavaDropTick >= 20) {
				this.lastLavaDropTick = tick;
				tracker.record(tick, "combat", "target across a lava barrier — disengaged");
			}
			return;
		}

		// --- Closest-hostile intercept (spec 3B item 4): always prioritize
		// the nearest hostile within 4.5 blocks so flankers are cut off
		// before they strike from behind. ---
		LivingEntity flanker = this.nearestHostileWithin(CombatTactics.NEAREST_HOSTILE_RADIUS);
		if (flanker != null && flanker != target
				&& this.companion.distanceToSqr(flanker) < this.companion.distanceToSqr(target)) {
			this.companion.setTarget(flanker);
			target = flanker;
			tracker.record(tick, "combat",
					"intercepting nearest flanker (" + flanker.getName().getString() + ")");
		}

		double distance = this.companion.distanceTo(target);
		double healthRatio = this.companion.getHealth() / this.companion.getMaxHealth();

		// --- PvP healing retreat (spec 3B item 6): below 50% health,
		// sprint to cover 6.5 blocks away and heal from the inventory
		// (splash potion at the feet / golden apple / potion / food)
		// before re-engaging. ---
		if (healthRatio < CombatTactics.HEAL_HEALTH_RATIO && !this.healingAttempted) {
			this.healingAttempted = true;
			this.healingRetreat = true;
			if (this.fleeTicks <= 0) {
				this.fleeTicks = HEAL_RETREAT_TICKS;
				this.fleeRepathCooldown = 0;
			}
			tracker.record(tick, "heal", "health " + (int) Math.round(healthRatio * 100.0)
					+ "% — healing retreat (6.5 blocks)");
			this.tryHeal(tracker, tick);
		}
		if (this.healingRetreat && (healthRatio >= CombatTactics.HEAL_HEALTH_RATIO
				|| this.fleeTicks <= 0)) {
			// Healed (or the cover window expired): back to the fight.
			this.healingRetreat = false;
			this.fleeTicks = 0;
			tracker.record(tick, "heal", "healing done — re-engaging");
		}

		// --- Self-preservation: low HP, or a creep whose fuse is burning. ---
		Creeper creeper = this.nearestCreeper(CREEPER_SCAN_RANGE);
		// Creeper fuse cycle (spec item 5, swell-only contract): flee ONLY
		// while swell > 0.05; an unprimed creep in range is a normal
		// APPROACH/ATTACK, and the fight re-engages once swell == 0.
		boolean fuseBurning = creeper != null && creeper.getSwelling(1.0F) > 0.05F;
		boolean creeperThreat = fuseBurning;
		if (this.fleeFromCreeper && !creeperThreat && healthRatio > CombatTactics.FLEE_HEALTH_RATIO) {
			// Fuse went cold: drop the creeper flee and re-engage (spec item 5).
			this.fleeTicks = 0;
			this.fleeFromCreeper = false;
			tracker.record(tick, "flee", "creeper fuse cold — re-engaging");
		}
		if (healthRatio <= CombatTactics.FLEE_HEALTH_RATIO || creeperThreat) {
			if (this.fleeTicks <= 0) {
				this.fleeTicks = FLEE_DURATION_TICKS;
				this.fleeRepathCooldown = 0;
				this.fleeFromCreeper = creeperThreat;
				String reason = creeperThreat ? "creeper fuse burning" : "health critical ("
						+ (int) Math.round(healthRatio * 100.0) + "%)";
				tracker.record(tick, "flee", reason + " — escaping");
			}
		} else if (this.fleeTicks > 0) {
			this.fleeTicks--;
			if (this.fleeTicks == 0) {
				this.fleeFromCreeper = false;
			}
		}

		CombatTactics.Mode mode = this.fleeTicks > 0
				? CombatTactics.Mode.FLEE
				: CombatTactics.decide(healthRatio, distance, this.attackCooldown <= 0);

		// Bow-draw awareness (spec 3B item 6): while a nearby archer
		// (skeleton / stray / bogged / pillager) actively draws, keep
		// lateral motion active instead of closing in a straight line.
		if (mode != CombatTactics.Mode.FLEE && mode != CombatTactics.Mode.ATTACK
				&& this.nearestDrawingArcher(ARCHER_AWARENESS_RANGE) != null) {
			mode = CombatTactics.Mode.STRAFE;
			recordModeThrottled(tracker, tick, "bow draw — strafing laterally");
		}

		tracker.setPhase("combat/" + mode.name().toLowerCase(Locale.ROOT),
				target.getX(), target.getY(), target.getZ());

		switch (mode) {
			case FLEE -> this.tickFlee(target, creeperThreat, tracker, tick);
			case ATTACK -> this.tickAttack(target, tracker, tick);
			case APPROACH -> {
				tracker.setSpeedMode("sprint");
				CompanionSpeeds.setSprinting(this.companion, true);
				this.moveToTarget(target, APPROACH_SPEED);
			}
			case KITE -> {
				// Sprint-kiting on the (possibly expanded) ring (spec 3B
				// item 4); the sprint drops right before the next strike.
				tracker.setSpeedMode("sprint");
				CompanionSpeeds.setSprinting(this.companion, true);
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

	private void tickAttack(LivingEntity target, CompanionDebugTracker tracker, int tick) {
		tracker.setSpeedMode("walk");
		// Reset the sprint right before the strike (spec 3B item 4).
		CompanionSpeeds.setSprinting(this.companion, false);
		// Aim at the hitbox centre (spec 3B item 4): low 0.98-block baby
		// hitboxes must never be missed by a feet-level aim.
		Vec3 aimPoint = target.getBoundingBox().getCenter();
		this.companion.getLookControl().setLookAt(aimPoint.x, aimPoint.y, aimPoint.z, 30.0F, 30.0F);
		double reach = this.companion.position().distanceTo(aimPoint);
		if (reach <= CombatTactics.ATTACK_RANGE && this.companion.getSensing().hasLineOfSight(target)) {
			// Lower the shield immediately to counter-attack (spec 3B item 6).
			if (this.companion.isUsingItem()) {
				this.companion.stopUsingItem();
			}
			this.companion.swingForAttack(InteractionHand.MAIN_HAND);
			this.companion.doHurtTarget(getServerLevel(this.companion), target);
			this.attackCooldown = ATTACK_COOLDOWN_TICKS;
			// Hunger (spec item 9): landing a blow burns exhaustion.
			this.companion.getFoodData().addExhaustion(0.1F);
			tracker.record(tick, "attack", "struck " + target.getName().getString() + " — pulling back");
			this.sweepClusterKnockback(tracker, tick);
			// Post-strike kite (spec item 6): after every strike, pull away
			// from the crowd centroid instead of holding position. Fast /
			// baby targets get full sprint-kiting immediately (spec 3B item 4).
			this.kiteAwayFromCrowd(target, tracker, tick);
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
		Level level = this.companion.level();
		Vec3 feetCentre = Vec3.atCenterOf(this.companion.blockPosition());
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
		boolean confined = HazardScanner.isConfinedTunnel(level,
				this.companion.blockPosition(), away);
		if (--this.strafeFlipCooldown <= 0) {
			this.strafeFlipCooldown = STRAFE_FLIP_INTERVAL;
			this.strafeSign = -this.strafeSign;
		}

		// Hazard-safe 360° breakout (spec 3B item 5): every candidate
		// retreat vector is ray-checked 3.5 blocks ahead; directions that
		// lead toward lava/fire or off a >3-block drop are strictly
		// rejected. When NO direction survives the ray, hold position.
		double[] candidateAngles = confined ? new double[] {0.0} : KITE_ANGLES;
		Vec3 primary = CombatTactics.widestEscapeAngle(away, candidateAngles,
				dir -> HazardScanner.escapeRayClearance(level, feetCentre, dir));
		if (primary.equals(Vec3.ZERO)) {
			tracker.record(tick, "hazard", "breakout blocked — every escape ray hits a hazard");
			return;
		}

		double ring = this.kiteRingDistance();
		double radius = kiting ? ring : Math.max(3.6, Math.min(6.0, distance));
		recordModeThrottled(tracker, tick, (kiting ? "retreat" : "strafe")
				+ " ring r=" + Math.round(radius * 10.0) / 10.0);

		// Score each candidate destination, then try the best, then the runner-up.
		double bestScore = Double.MAX_VALUE;
		double secondScore = Double.MAX_VALUE;
		Vec3 bestDir = away;
		Vec3 secondDir = away;
		if (kiting) {
			for (double angle : candidateAngles) {
				Vec3 dir = CombatTactics.rotateY(away, angle);
				if (HazardScanner.escapeRayClearance(level, feetCentre, dir)
						< CombatTactics.ESCAPE_RAY_LENGTH) {
					continue; // strictly rejected (spec 3B item 5)
				}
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
				if (HazardScanner.escapeRayClearance(level, feetCentre, dir)
						< CombatTactics.ESCAPE_RAY_LENGTH) {
					continue; // strictly rejected (spec 3B item 5)
				}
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
			// Creeper swell kiting (spec item 6) runs further out than a
			// health flee; the healing retreat (spec 3B item 6) backs off
			// exactly 6.5 blocks away from the hostiles.
			double[] ranges = creeperThreat
					? new double[] {CREEPER_FLEE_DISTANCE, 14.0}
					: this.healingRetreat
							? new double[] {CombatTactics.HEAL_RETREAT_DISTANCE, 14.0}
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
		AbstractArrow nearest = this.nearestIncomingArrow();
		if (nearest == null) {
			return false;
		}
		Level level = this.companion.level();
		double nearestDist = nearest.distanceToSqr(this.companion);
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

	/**
	 * Nearest {@link AbstractArrow} whose velocity ray clips the companion's
	 * body box inflated by 0.6 — shared by the matrix dodge and the shield
	 * timing pass (spec 3B item 6).
	 */
	private @Nullable AbstractArrow nearestIncomingArrow() {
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
		return nearest;
	}

	/** Ticks until an arrow at its current speed reaches the companion. */
	private double arrowImpactTicks(AbstractArrow arrow) {
		double speed = arrow.getDeltaMovement().length();
		if (speed < 1.0E-4) {
			return Double.MAX_VALUE;
		}
		return arrow.position().distanceTo(this.companion.position()) / speed;
	}

	/**
	 * Shield pass (spec 3B item 6): raises the shield for an inbound arrow
	 * right before impact, for a hot creeper blast that escape cannot
	 * clear, and for a melee strike incoming inside 2.4 blocks — then
	 * lowers it so the companion can counter-attack.
	 */
	private void updateShield() {
		InteractionHand hand = this.shieldHand();
		if (hand == null) {
			if (this.companion.isUsingItem()) {
				this.companion.stopUsingItem();
			}
			return;
		}
		CompanionDebugTracker tracker = this.getTracker();
		int tick = this.companion.tickCount;

		// Rhythmic timers (spec 4A item 5): decay first.
		if (this.shieldCooldownTicks > 0) {
			this.shieldCooldownTicks--;
		}
		if (this.enemyStrikeTimer > 0) {
			this.enemyStrikeTimer--;
		}

		// A fresh blow restarts the enemy's 20-tick attack cycle; a
		// BLOCKED hit additionally opens the 15-tick counter window — the
		// shield drops so the companion lands strikes before re-raising
		// for the next incoming blow.
		int hurt = this.companion.hurtTime;
		if (hurt > 0 && this.lastHurtTime == 0) {
			this.enemyStrikeTimer = ENEMY_STRIKE_INTERVAL_TICKS;
			if (this.companion.isBlocking()) {
				this.shieldCooldownTicks = SHIELD_COUNTER_WINDOW_TICKS;
				tracker.record(tick, "shield",
						"blocked a blow — counter window (" + SHIELD_COUNTER_WINDOW_TICKS + " ticks)");
			}
		}
		this.lastHurtTime = hurt;

		// Creeper blast just cleared (fled / expired / died): deflected —
		// take the counter window before re-raising.
		boolean blastWants = this.blastShieldWants();
		if (!blastWants && this.lastBlastShielding) {
			this.shieldCooldownTicks = SHIELD_COUNTER_WINDOW_TICKS;
			tracker.record(tick, "shield",
					"blast deflected — counter window (" + SHIELD_COUNTER_WINDOW_TICKS + " ticks)");
		}
		this.lastBlastShielding = blastWants;

		// Incoming arrow reached the shield (or vanished while we blocked):
		// deflected — take the counter window.
		AbstractArrow arrow = this.nearestIncomingArrow();
		double impact = arrow == null ? Double.MAX_VALUE : this.arrowImpactTicks(arrow);
		if (this.lastArrowImpact <= 1.0 && impact > 1.0 && this.companion.isUsingItem()) {
			this.shieldCooldownTicks = SHIELD_COUNTER_WINDOW_TICKS;
			tracker.record(tick, "shield",
					"arrow deflected — counter window (" + SHIELD_COUNTER_WINDOW_TICKS + " ticks)");
		}
		this.lastArrowImpact = impact;

		// Counter window: the shield stays DOWN so counter-strikes land.
		if (this.shieldCooldownTicks > 0) {
			if (this.companion.isUsingItem()) {
				this.companion.stopUsingItem();
			}
			return;
		}

		// Raise conditions (spec 3B item 6), synchronized with the enemy's
		// attack cycle (spec 4A item 5).
		if (arrow != null && impact <= SHIELD_IMPACT_LEAD_TICKS) {
			this.raiseShield(hand, tracker, tick, "arrow inbound — shield up");
			return;
		}
		if (blastWants) {
			this.raiseShield(hand, tracker, tick, "creeper blast — shield up");
			return;
		}
		LivingEntity melee = this.nearestHostileWithin(MELEE_SHIELD_RANGE);
		if (melee != null && shieldRaiseReady(this.enemyStrikeTimer, this.shieldCooldownTicks)) {
			this.raiseShield(hand, tracker, tick, "enemy strike imminent — shield up");
			return;
		}
		if (this.companion.isUsingItem()) {
			this.companion.stopUsingItem();
			tracker.record(tick, "shield", "threat cleared — shield down");
		}
	}

	/**
	 * The creeper-blast raise condition (spec 3B item 6 + 4A item 5): a
	 * hot fuse inside blast range that the companion cannot out-run.
	 */
	private boolean blastShieldWants() {
		Creeper creeper = this.nearestCreeper(BLAST_SHIELD_RANGE);
		return creeper != null && creeper.getSwelling(1.0F) > BLAST_SHIELD_SWELL
				&& !CombatTactics.blastEscapeClears(this.companion.distanceTo(creeper),
						creeper.getSwelling(1.0F));
	}

	/**
	 * Rhythm gate (spec 4A item 5): the shield may rise only outside the
	 * post-block counter window and when the melee enemy's next strike
	 * lands within {@value #ENEMY_STRIKE_LEAD_TICKS} ticks.
	 */
	public static boolean shieldRaiseReady(int enemyStrikeIn, int counterWindowLeft) {
		return counterWindowLeft <= 0 && enemyStrikeIn <= ENEMY_STRIKE_LEAD_TICKS;
	}

	/**
	 * True when a path actually reaches the target (spec 4A item 4):
	 * mirrors vanilla {@code TargetGoal}'s end-node proximity test
	 * (&le; 2.25 blocks&sup2;) so a partial path stalling at the lava
	 * edge counts as "no path".
	 */
	private boolean hasClearPathTo(LivingEntity target) {
		// 48-block cap: straight runs stay well under it, while any detour
		// around a long lava strip exceeds it and is rejected.
		Path path = this.companion.getNavigation().createPath(target.blockPosition(), 0, 48);
		if (path == null || path.getEndNode() == null) {
			return false;
		}
		Node end = path.getEndNode();
		double dx = end.x - target.getBlockX();
		double dz = end.z - target.getBlockZ();
		return dx * dx + dz * dz <= 2.25;
	}

	/** Hand holding a usable shield, or null (spec 3B item 6: OFFHAND or MAINHAND). */
	private @Nullable InteractionHand shieldHand() {
		if (this.companion.getItemInHand(InteractionHand.OFF_HAND).getItem() instanceof ShieldItem) {
			return InteractionHand.OFF_HAND;
		}
		if (this.companion.getItemInHand(InteractionHand.MAIN_HAND).getItem() instanceof ShieldItem) {
			return InteractionHand.MAIN_HAND;
		}
		return null;
	}

	private void raiseShield(InteractionHand hand, CompanionDebugTracker tracker, int tick, String reason) {
		if (!this.companion.isUsingItem()) {
			this.companion.startUsingItem(hand);
			tracker.record(tick, "shield", reason);
		}
	}

	/**
	 * Inventory heal for the PvP retreat (spec 3B item 6), in priority
	 * order: Splash Potion of Healing thrown straight down at the feet
	 * (pitch 90), golden / enchanted golden apple effects, a drinkable
	 * healing potion, then any food item.
	 */
	private void tryHeal(CompanionDebugTracker tracker, int tick) {
		SimpleContainer inventory = this.companion.getInventory();
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (stack.isEmpty()) {
				continue;
			}
			if (stack.is(Items.SPLASH_POTION) && isHealingPotion(stack)) {
				this.throwHealingSplash(stack);
				stack.shrink(1);
				tracker.record(tick, "heal", "splash healing potion — thrown at feet (pitch 90)");
				return;
			}
		}
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			boolean golden = stack.is(Items.GOLDEN_APPLE);
			boolean enchanted = stack.is(Items.ENCHANTED_GOLDEN_APPLE);
			if (!golden && !enchanted) {
				continue;
			}
			this.companion.addEffect(new MobEffectInstance(MobEffects.REGENERATION,
					enchanted ? 400 : 100, 1));
			this.companion.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 2400, 1));
			if (enchanted) {
				this.companion.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 200, 0));
			}
			stack.shrink(1);
			tracker.record(tick, "heal", (enchanted ? "enchanted golden apple" : "golden apple")
					+ " consumed — re-engaging after cover");
			return;
		}
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (stack.is(Items.POTION) && isHealingPotion(stack)) {
				this.companion.addEffect(new MobEffectInstance(MobEffects.INSTANT_HEALTH, 1, 0));
				stack.shrink(1);
				tracker.record(tick, "heal", "healing potion consumed");
				return;
			}
		}
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			FoodProperties food = stack.get(DataComponents.FOOD);
			if (food == null) {
				continue;
			}
			this.companion.getFoodData().setFoodLevel(
					Math.min(20, this.companion.getFoodData().getFoodLevel() + food.nutrition()));
			this.companion.getFoodData().setSaturation(Math.min(
					(float) this.companion.getFoodData().getFoodLevel(),
					this.companion.getFoodData().getSaturation() + food.saturation()));
			stack.shrink(1);
			tracker.record(tick, "heal", "ate food — cover before re-engaging");
			return;
		}
		tracker.record(tick, "heal", "no healing items — retreating to cover");
	}

	/** Throws a copy of the splash potion straight down at the feet (pitch 90). */
	private void throwHealingSplash(ItemStack stack) {
		Level level = this.companion.level();
		ThrownSplashPotion potion = new ThrownSplashPotion(level, this.companion,
				stack.copyWithCount(1));
		// Pitch straight down (spec: pitch = 90.0F) so it pops at the feet.
		potion.shootFromRotation(this.companion, 90.0F, this.companion.getYRot(), 0.0F, 0.6F, 1.0F);
		level.addFreshEntity(potion);
	}

	/** True when the stack carries a Potion of Healing contents. */
	private static boolean isHealingPotion(ItemStack stack) {
		PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
		return contents != null && contents.is(Potions.HEALING);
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
		List<Vec3> positions = new ArrayList<>();
		for (LivingEntity entity : this.collectThreats(CombatTactics.CROWD_RADIUS)) {
			positions.add(entity.position());
		}
		return positions;
	}

	/**
	 * Unified hostile predicate (spec 3B item 4): ANY living entity whose
	 * target is this companion, ANY {@link Monster} (zombies, zombie
	 * villagers, drowned, husks, spiders, skeletons, creepers,
	 * vindicators, ...) or the current target counts as a hostile threat —
	 * neutral/angry mobs (zombified piglins, hoglins, slimes, ...) that
	 * turn on the companion are never ignored.
	 */
	private boolean isHostile(LivingEntity entity) {
		if (!entity.isAlive() || entity == this.companion) {
			return false;
		}
		if (entity == this.companion.getTarget()) {
			return true;
		}
		if (entity instanceof Monster) {
			return true;
		}
		return entity instanceof Mob mob && mob.getTarget() == this.companion;
	}

	/**
	 * Hostile entities (the target plus mobs hunting this companion) within
	 * {@code radius} blocks — the crowd pool for centroid kiting.
	 */
	private List<LivingEntity> collectThreats(double radius) {
		AABB box = this.companion.getBoundingBox().inflate(radius);
		List<LivingEntity> threats = new ArrayList<>();
		for (LivingEntity entity : this.companion.level().getEntitiesOfClass(LivingEntity.class, box,
				this::isHostile)) {
			threats.add(entity);
		}
		return threats;
	}

	/** Nearest unified-hostile inside {@code radius}, or null (spec 3B item 4). */
	private @Nullable LivingEntity nearestHostileWithin(double radius) {
		AABB box = this.companion.getBoundingBox().inflate(radius);
		LivingEntity nearest = null;
		double nearestDistance = radius * radius;
		for (LivingEntity entity : this.companion.level().getEntitiesOfClass(LivingEntity.class, box,
				this::isHostile)) {
			double distance = this.companion.distanceToSqr(entity);
			if (distance <= nearestDistance) {
				nearestDistance = distance;
				nearest = entity;
			}
		}
		return nearest;
	}

	/**
	 * Nearest archer actively drawing a bow/crossbow within
	 * {@value #ARCHER_AWARENESS_RANGE} blocks (spec 3B item 6): skeletons,
	 * strays, boggeds and pillagers mid-draw keep the companion strafing.
	 */
	private @Nullable LivingEntity nearestDrawingArcher(double radius) {
		AABB box = this.companion.getBoundingBox().inflate(radius);
		LivingEntity nearest = null;
		double nearestDistance = radius * radius;
		for (LivingEntity entity : this.companion.level().getEntitiesOfClass(LivingEntity.class, box,
				candidate -> candidate.isAlive() && candidate != this.companion
						&& candidate.isUsingItem()
						&& (candidate.getUseItem().getItem() instanceof BowItem
								|| candidate.getUseItem().getItem() instanceof CrossbowItem))) {
			double distance = this.companion.distanceToSqr(entity);
			if (distance <= nearestDistance) {
				nearestDistance = distance;
				nearest = entity;
			}
		}
		return nearest;
	}

	/**
	 * Nearest hostile at/near the water surface within {@code radius} blocks
	 * (spec item 4): enemies underwater never count as surface threats.
	 */
	private @Nullable LivingEntity nearestSurfaceThreat(double radius) {
		AABB box = this.companion.getBoundingBox().inflate(radius);
		LivingEntity nearest = null;
		double nearestDistance = radius * radius;
		for (LivingEntity entity : this.companion.level().getEntitiesOfClass(LivingEntity.class, box,
				candidate -> this.isHostile(candidate) && !candidate.isUnderWater())) {
			double distance = this.companion.distanceToSqr(entity);
			if (distance <= nearestDistance) {
				nearestDistance = distance;
				nearest = entity;
			}
		}
		return nearest;
	}

	/**
	 * Post-strike kite (spec item 6): navigation target that pulls the
	 * companion away from the crowd centroid after every strike.
	 */
	private void kiteAwayFromCrowd(LivingEntity target, CompanionDebugTracker tracker, int tick) {
		List<LivingEntity> crowd = this.collectThreats(6.0);
		if (crowd.isEmpty()) {
			return;
		}
		List<Vec3> positions = new ArrayList<>(crowd.size());
		for (LivingEntity hostile : crowd) {
			positions.add(hostile.position());
		}
		Vec3 centroid = CombatTactics.crowdCentroid(this.companion.position(), positions);
		if (centroid.equals(Vec3.ZERO)) {
			return;
		}
		double ring = CombatTactics.kiteRingDistance(
				target.getAttributeValue(Attributes.MOVEMENT_SPEED), target.isBaby());
		Vec3 destination = CombatTactics.strikeKiteDestination(this.companion.position(), centroid, ring);
		this.companion.getNavigation().moveTo(destination.x, destination.y, destination.z, FLEE_SPEED);
		// Fast / baby targets get full sprint-kiting immediately after the
		// strike (spec 3B item 4).
		if (ring == CombatTactics.KITE_RING_FAST) {
			CompanionSpeeds.setSprinting(this.companion, true);
		}
		tracker.record(tick, "combat", "post-strike kite away from crowd centroid"
				+ (ring == CombatTactics.KITE_RING_FAST ? " (fast target — sprint)" : ""));
	}

	/** Dynamic kite ring for the current target (spec 3B item 4). */
	private double kiteRingDistance() {
		LivingEntity target = this.companion.getTarget();
		if (target == null) {
			return CombatTactics.KITE_RING_STANDARD;
		}
		return CombatTactics.kiteRingDistance(
				target.getAttributeValue(Attributes.MOVEMENT_SPEED), target.isBaby());
	}

	/**
	 * Nearest dry standing spot within 16 blocks for the 70% deep-target
	 * shore roll (spec item 4): a safe floor whose stand-up cell is neither
	 * water nor blocked.
	 */
	private @Nullable Vec3 findNearestShore() {
		Level level = this.companion.level();
		int originY = net.minecraft.util.Mth.floor(this.companion.getY());
		for (int radius = 2; radius <= 16; radius++) {
			for (int step = 0; step < 24; step++) {
				double angle = step * Math.PI / 12.0;
				int x = net.minecraft.util.Mth.floor(this.companion.getX() + Math.cos(angle) * radius);
				int z = net.minecraft.util.Mth.floor(this.companion.getZ() + Math.sin(angle) * radius);
				for (int dy = -3; dy <= 5; dy++) {
					BlockPos floorPos = new BlockPos(x, originY + dy, z);
					if (!HazardScanner.isSafeFloor(level, floorPos)) {
						continue;
					}
					BlockPos standPos = floorPos.above();
					if (!level.getBlockState(standPos).getFluidState().isEmpty()) {
						continue;
					}
					if (!HazardScanner.isPassable(level, standPos)
							|| !HazardScanner.isPassable(level, standPos.above())) {
						continue;
					}
					return Vec3.atCenterOf(standPos);
				}
			}
		}
		return null;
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
