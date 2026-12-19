package com.povrax.aicompanion.ai.combat;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.ai.equipment.GearScoring;
import com.povrax.aicompanion.ai.locomotion.CompanionSpeeds;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.ai.locomotion.WaterAssist;
import com.povrax.aicompanion.ai.locomotion.CompanionLocomotion;
import com.povrax.aicompanion.entity.CompanionEntity;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enderman;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.hurtingprojectile.Fireball;
import net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.item.TridentItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MaceItem;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownLingeringPotion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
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
	/** Round-3 spec item 5: skeleton draw ticks at which the release is imminent. */
	public static final int ARCHER_DRAW_RELEASE_TICKS = 10;
	/** Raise the shield this many ticks before an arrow lands (spec 3B item 6). */
	/**
	 * Round-2 spec item 6: the shield may only go up when an inbound
	 * arrow lands within this many ticks — anything further out is a
	 * waste of the block window and keeps the companion passive.
	 */
	/** Round-3 spec item 5: raise the shield 6 ticks before impact. */
	public static final int SHIELD_IMPACT_LEAD_TICKS = 6;
	/** Rhythmic counter window (spec 4A item 5): shield drops for 15 ticks (14-16) after a block. */
	public static final int SHIELD_COUNTER_WINDOW_TICKS = 15;
	/** Raise when a melee enemy can strike within this many ticks (spec 4A item 5): 4. */
	public static final int ENEMY_STRIKE_LEAD_TICKS = 4;
	/** Vanilla melee attack cycle (spec 4A item 5): 20 ticks / 1.0 s. */
	public static final int ENEMY_STRIKE_INTERVAL_TICKS = 20;
	/**
	 * Melee emergency shield range (spec 3B item 6), widened from 2.4 to
	 * 3.0 blocks in Phase 6 (spec 6 item 5) so the shield starts rising the
	 * moment a melee mob steps into its own attack reach instead of waiting
	 * until it is already swinging.
	 */
	private static final double MELEE_SHIELD_RANGE = 3.0;
	/** A primed/closing Creeper outranks every other threat this close. */
	public static final double CREEPER_PRIORITY_RANGE = 8.0;
	/** Ranged attacker within this range triggers cover positioning. */
	public static final double COVER_SCAN_RANGE = 14.0;
	/** Melee blocker that may be positioned between us and the archer. */
	public static final double COVER_BLOCKER_RANGE = 9.0;
	/** Horizontal reach of an incoming fireball that forces a dodge. */
	public static final double FIREBALL_DODGE_RANGE = 6.0;
	/** Mace aerial slam: launch cooldown and minimum fall for a smash. */
	public static final int MACE_SLAM_COOLDOWN = 60;
	/**
	 * Phase 6 polish (spec 1.21.4 item 9a): the reach window in which a
	 * DESCENDING mace blow still earns the vanilla smash bonus — closer
	 * than 3.8 blocks and straight down onto a target below.
	 */
	public static final double MACE_DROP_SMASH_RANGE = 3.8;
	/** Trident ranged finisher: throw range and reload delay. */
	public static final double TRIDENT_THROW_MIN = 6.0;
	public static final double TRIDENT_THROW_MAX = 20.0;
	public static final int TRIDENT_THROW_COOLDOWN = 80;
	/**
	 * Phase 6 polish (spec 1.21.4 item 9): no hostile may sit closer than
	 * this while the main hand is busy on a trident throw.
	 */
	public static final double TRIDENT_SAFETY_RANGE = 5.0;
	/** Creeper emergency shield range (spec 5A item 2): widened to 6.5 blocks. */
	private static final double BLAST_SHIELD_RANGE = 6.5;
	/**
	 * Phase 6 polish (spec 1.21.4 item 4): the strict Creeper defence
	 * radius. Inside it a fuse above {@value #CREEPER_FUSE_HOT_SWELL} (or
	 * an already-ignited creeper) forbids every melee answer — no swing,
	 * no Mace slam, no shield drop — until the fuse is out.
	 */
	public static final double CREEPER_DEFENCE_RANGE = 5.5;
	/** Round-3 spec item 7: swell above this inside CREEPER_DEFENCE_RANGE forbids melee. */
	public static final float CREEPER_MELEE_SWELL = 0.45F;
	/** Round-3 spec item 7: never present a shield to an axe inside this range (100-tick stun). */
	public static final double AXE_SHIELD_STUN_RANGE = 3.6;
	/** Round-3 spec item 7: backward S-tap held after a creeper strike. */
	public static final int CREEPER_S_TAP_TICKS = 4;
	/** Round-3 spec item 7: sprint-reset (W-tap) held after every strike. */
	public static final int W_TAP_TICKS = 2;
	/** Fuse progress at which the strict defence latches (spec item 4). */
	private static final float CREEPER_FUSE_HOT_SWELL = 0.15F;
	/** Arrows landing inside this many ticks always win the shield (spec item 4). */
	private static final double URGENT_ARROW_IMPACT_TICKS = 10.0D;
	/** Latched while a creeper fuse inside the defence range is still live. */
	private boolean creeperDefenceHold = false;
	/** Raise the shield when the fuse is this hot (spec 5A item 2): > 0.65. */
	private static final float BLAST_SHIELD_SWELL = 0.65F;
	/** Shield stays raised this long after an arrow passes/strikes (spec 5A item 2). */
	/**
	 * Round-2 spec item 6: no post-deflection hold at all — the shield
	 * drops the instant the arrow is gone so the companion can rush the
	 * skeleton instead of standing behind an empty block.
	 */
	private static final int ARROW_HOLD_TICKS = 0;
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
	/** Vanilla thrown-potion gravity, blocks/tick^2 (spec 6 item 4). */
	private static final double POTION_GRAVITY = 0.05D;
	/** Horizontal launch speed of a mortar throw, blocks/tick (spec 6 item 4). */
	private static final double POTION_THROW_SPEED = 0.9D;
	/** A 4-block splash must never reach the thrower — stay this far out (spec 6 item 4). */
	private static final double OFFENSIVE_POTION_MIN_DISTANCE = 6.0D;
	/** Ticks between offensive mortar throws (spec 6 item 4). */
	private static final int OFFENSIVE_POTION_COOLDOWN = 100;
	/**
	 * Strategic self-buff priority (spec 6 item 4): Strength first, then
	 * Speed, Jump Boost, Resistance, Turtle Master, Fire Resistance.
	 */
	private static final String[] BUFF_POTION_PRIORITY = {
			"strength", "swiftness", "speed", "leaping", "jump_boost",
			"resistance", "turtle_master", "fire_resistance"
	};
	/** Full-draw crossbow arrow velocity (CrossbowItem#ARROW_POWER). */
	private static final float CROSSBOW_ARROW_POWER = 3.15F;
	/** Ticks the companion slides sideways before it gives up on a shot (spec 6 item 3). */
	private static final int LINE_OF_FIRE_GIVE_UP_TICKS = 60;
	/** Round-2 spec item 5: a draw past this range is never worth holding. */
	private static final double RANGED_DRAW_MAX_DISTANCE = 18.0D;
	/** Round-2 spec item 5: ticks behind cover before the draw is dropped. */
	private static final int RANGED_DRAW_COVER_TICKS = 40;
	/** Round-2 spec item 5: yaw turn ceiling while aiming (deg/tick). */
	/** Round-3 spec item 5: lead-aim yaw cap raised 18 -> 25 degrees. */
	public static final float AIM_MAX_YAW_PER_TICK = 25.0F;
	/** Cluster radius for the strike knockback sweep (spec item 9). */
	public static final double CLUSTER_RADIUS = 2.8;
	private static final int STRAFE_FLIP_INTERVAL = 40;
	private static final int MODE_RECORD_INTERVAL = 10;
	/**
	 * Round-3 spec item 3: was 20L (a full second). Whenever a target
	 * died or switched, the goal had to wait out this window before it
	 * could re-engage — the companion neither shielded nor attacked for
	 * exactly one second. Now a fast re-check: every 2 ticks idle, and
	 * every tick while a fight is still live (see {@link #canUse()}).
	 */
	public static final long CAN_USE_CHECK_INTERVAL = 2L;

	/** Round-3 spec item 3: immediate target-swap scan radius (blocks). */
	public static final double TARGET_SWAP_RADIUS = 16.0;

	private final CompanionEntity companion;
	private int attackCooldown = 0;
	/** Round-3 spec item 7: ticks left in the W-tap sprint reset. */
	private int wTapTicks = 0;
	/** Round-3 spec item 7: ticks left in the backward S-tap after a creeper hit. */
	private int sTapTicks = 0;
	/** Round-3 spec item 7: a backpack axe swapped into the main hand for one shield-stun tick. */
	private boolean axeStunSwap = false;
	private int axeStunSwapSlot = -1;
	private int fleeTicks = 0;
	private int fleeRepathCooldown = 0;
	/**
	 * Round-2 spec item 4: horizontal runway to the escape destination the
	 * companion last steered toward — the flee bhop needs 5.5+ blocks of
	 * it, otherwise the retreat steers node-to-node.
	 */
	private double fleeDestinationDistance = 14.0D;
	/** Round-2 spec item 5: consecutive ticks the current draw lost LOS. */
	private int drawCoverTicks = 0;
	private int dodgeCooldown = 0;
	private int strafeFlipCooldown = 0;
	private int strafeSign = 1;
	private int lastModeRecordTick = -1000;
	private long lastCanUseCheck = 0L;
	/** True while the current flee is driven by a creeper fuse (spec item 5). */
	private boolean fleeFromCreeper = false;
	/** Ticks until the next deep-target disengage is allowed (spec item 4). */
	private int deepIgnoreUntil = 0;
	/** Rolling window that re-arms the sub-50% cover retreat (spec 1.21.4 item 5). */
	private int healCooldownTicks = 0;
	/** Rolling window for the proactive sub-65% self-care use (spec item 5). */
	private int selfCareCooldownTicks = 0;
	/** Phase 6 polish (spec 1.21.4 item 5): self-care repeats every 60 ticks. */
	private static final int SELF_CARE_COOLDOWN_TICKS = 60;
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
	/** Tick until which the shield holds after an arrow passes (spec 5A item 2). */
	private int arrowHoldUntil = -1000;
	/** Bow draw start tick, -1 when not drawing (spec 5B item 7). */
	private int bowDrawStartTick = -1;
	/**
	 * Phase 6 polish (spec 1.21.4 item 7a): latched by the crit hop.
	 * The hop is what CREATES the falling blow, but {@code fallDistance}
	 * only starts accumulating on the first descending tick — which is
	 * exactly the tick the strike lands on, so the vanilla
	 * {@code fallDistance > 0} guard always rejected the very blow the
	 * hop was thrown for. Latched so the hop's own landing always crits.
	 */
	/** Last block Y the fleeing body stood on — a mid-hop blockPosition() lies. */
	private int fleeGroundY = Integer.MIN_VALUE;

	private boolean critHopPending = false;
	/** Rolling window for the proactive golden-apple eat (spec 1.21.4 item 5). */
	private int gappleCooldownTicks = 0;
	/** Ticks spent sliding for a clear line of fire (spec 6 item 3). */
	private int lineOfFireBlockedTicks = 0;
	/** Which side of the target the reposition slide hugs (spec 6 item 3). */
	private int lineOfFireSide = 1;
	/** Ticks until the next offensive potion throw is allowed (spec 6 item 4). */
	private int potionThrowCooldown = 0;
	/** Rolling window that re-arms the buff drink (spec 1.21.4 item 5). */
	private int buffCooldownTicks = 0;
	/** Rolling window that re-arms the fire-resistance drink (spec item 5). */
	private int fireResistanceCooldownTicks = 0;
	/** Throttle for the potion inventory scan (spec 6 item 4). */
	private int potionScanCooldown = 0;
	/** Re-evaluates the archer cover line every 10 ticks (spec 6 item 5). */
	private int coverScanCooldown = 0;
	/** Cover repositions before the goal gives up and fights in the open. */
	private int coverAttempts = 0;
	/** Ticks until the next mace aerial slam may launch (spec 6 item 6). */
	private int maceSlamCooldown = 0;
	/** Ticks until the next trident ranged finisher may be thrown. */
	private int tridentThrowCooldown = 0;

	public CompanionCombatGoal(CompanionEntity companion) {
		this.companion = companion;
		this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
	}

	@Override
	public boolean canUse() {
		long time = this.companion.level().getGameTime();
		// Round-3 spec item 3: re-check every tick while combat is live so
		// a fresh target is picked up on the very next tick, never a
		// second later.
		long interval = this.companion.isCombatEngaged() ? 1L : CAN_USE_CHECK_INTERVAL;
		if (time - this.lastCanUseCheck < interval) {
			return false;
		}
		this.lastCanUseCheck = time;
		if (this.companion.isPassive()) {
			return false;
		}
		LivingEntity target = this.companion.getTarget();
		if (target == null || !target.isAlive()) {
			return false;
		}
		// Phase 6 (spec 6 item 1): NEUTRAL only ever fights a live threat —
		// something that is hunting this companion or its owner right now.
		return !this.companion.isNeutral() || this.companion.isNeutralThreat(target);
	}

	@Override
	public boolean canContinueToUse() {
		if (this.companion.isPassive()) {
			return false;
		}
		LivingEntity target = this.companion.getTarget();
		if (target == null || !target.isAlive()) {
			// Round-3 spec item 3: stay in the goal across a target swap —
			// tickTactics() re-acquires on this same tick, so combat never
			// drops out and then waits for the canUse interval.
			LivingEntity next = this.nearestHostileWithin(TARGET_SWAP_RADIUS);
			return next != null
					&& (!this.companion.isNeutral() || this.companion.isNeutralThreat(next));
		}
		return !this.companion.isNeutral() || this.companion.isNeutralThreat(target);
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
		this.healingRetreat = false;
		this.shieldCooldownTicks = 0;
		this.enemyStrikeTimer = 0;
		this.lastHurtTime = this.companion.hurtTime;
		this.lastBlastShielding = false;
		this.lastArrowImpact = Double.MAX_VALUE;
		this.arrowHoldUntil = -1000;
		this.bowDrawStartTick = -1;
		// healCooldownTicks / selfCareCooldownTicks / gappleCooldownTicks /
		// buffCooldownTicks / fireResistanceCooldownTicks deliberately NOT
		// reset: spec 1.21.4 item 5 makes them a rolling 60-tick window,
		// and re-arming them on every re-acquire would recreate the
		// once-per-fight latch the spec removes.
		this.lineOfFireBlockedTicks = 0;
		this.lineOfFireSide = 1;
		this.potionThrowCooldown = 0;
		this.potionScanCooldown = 0;
		this.coverScanCooldown = 0;
		this.coverAttempts = 0;
		this.maceSlamCooldown = 0;
		this.tridentThrowCooldown = 0;
		this.critHopPending = false;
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
		// Never leave a raised shield or a half-drawn bow dangling (spec 3B item 6).
		if (this.companion.isUsingItem()) {
			this.companion.stopUsingItem();
		}
		this.bowDrawStartTick = -1;
		this.getTracker().record(this.companion.tickCount, "combat", "disengaged");
	}

	@Override
	public void tick() {
		try {
			// Spec 5A item 3: latch the engagement so parkour stays frozen
			// even while the target reference flickers between ticks.
			this.companion.markCombatEngaged();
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
		CompanionDebugTracker tracker = this.getTracker();
		int tick = this.companion.tickCount;
		// Round-3 spec item 7: spacing taps run every tick of the fight —
		// the W-tap holds the sprint reset for 2 ticks after a strike, the
		// S-tap walks the companion 4 ticks backward off a struck creeper,
		// and a shield-stun axe goes straight back into the backpack. A
		// live retreat owns the movement: both taps are zeroed the moment
		// fleeing starts so they can never fight the escape vector.
		if (this.fleeTicks > 0) {
			this.wTapTicks = 0;
			this.sTapTicks = 0;
		}
		if (this.wTapTicks > 0) {
			this.wTapTicks--;
			this.companion.setSprinting(false);
		}
		if (this.sTapTicks > 0) {
			this.sTapTicks--;
			// Push strictly AWAY from the threat — the look vector flips
			// the instant the companion turns and would drag it back in.
			LivingEntity threat = this.companion.getTarget();
			Vec3 away = threat != null
					? this.companion.position().subtract(threat.position())
					: this.companion.getLookAngle();
			double awayLength = Math.hypot(away.x, away.z);
			if (awayLength > 1.0E-3D) {
				Vec3 stepBack = this.companion.getDeltaMovement();
				this.companion.setDeltaMovement(
						stepBack.x + away.x / awayLength * 0.22D,
						stepBack.y,
						stepBack.z + away.z / awayLength * 0.22D);
			}
		}
		if (this.axeStunSwap) {
			this.finishAxeShieldStun();
		}
		LivingEntity target = this.companion.getTarget();
		if (target == null || !target.isAlive()) {
			// Round-3 spec item 3: acquire the next hostile on the EXACT
			// tick the current target dies or clears — no stall, no
			// dropping out of CompanionCombatGoal.
			LivingEntity next = this.nearestHostileWithin(TARGET_SWAP_RADIUS);
			if (next == null || (this.companion.isNeutral()
					&& !this.companion.isNeutralThreat(next))) {
				return;
			}
			this.companion.setTarget(next);
			target = next;
			tracker.record(tick, "combat", "switched to " + next.getName().getString());
		}

		// Phase 6 polish (spec 1.21.4 item 5): a running consumption no
		// LONGER freezes the companion. It keeps looking at the threat and
		// falls through to the movement modes below — KITE / STRAFE / FLEE
		// sprint-jump kite through the whole 32-tick consume; only the melee
		// swing, the bow draw and the potion lob wait for it.
		boolean consuming = this.companion.isConsuming();
		if (consuming) {
			this.companion.getLookControl().setLookAt(target, 30.0F, 30.0F);
		}

		// --- Projectile evasion runs in every mode. ---
		if (this.dodgeCooldown > 0) {
			this.dodgeCooldown--;
		}
		if (this.dodgeCooldown == 0 && this.tryDodgeArrow(tracker, tick)) {
			return;
		}
		// Phase 6 (spec 6 item 5): incoming fireballs get the same lateral
		// matrix treatment as arrows — strafe off the flight vector and let
		// the Blaze's projectile sail past.
		if (this.dodgeCooldown == 0 && this.tryDodgeFireball(tracker, tick)) {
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

		// Phase 6 polish (spec 1.21.4 item 5): self-care rolls on a
		// 60-tick cooldown instead of the old one-per-fight latches.
		if (this.healCooldownTicks > 0) {
			this.healCooldownTicks--;
		}
		if (this.selfCareCooldownTicks > 0) {
			this.selfCareCooldownTicks--;
		}
		if (this.gappleCooldownTicks > 0) {
			this.gappleCooldownTicks--;
		}
		if (this.buffCooldownTicks > 0) {
			this.buffCooldownTicks--;
		}
		if (this.fireResistanceCooldownTicks > 0) {
			this.fireResistanceCooldownTicks--;
		}

		// --- PvP healing retreat (spec 3B item 6): below 50% health,
		// sprint to cover 6.5 blocks away and heal from the inventory
		// (splash potion at the feet / golden apple / potion / food)
		// before re-engaging. Re-armed every 60 ticks (spec item 5). ---
		if (healthRatio < CombatTactics.HEAL_HEALTH_RATIO && this.healCooldownTicks <= 0) {
			this.healCooldownTicks = SELF_CARE_COOLDOWN_TICKS;
			this.selfCareCooldownTicks = SELF_CARE_COOLDOWN_TICKS;
			this.healingRetreat = true;
			if (this.fleeTicks <= 0) {
				this.fleeTicks = HEAL_RETREAT_TICKS;
				this.fleeRepathCooldown = 0;
			}
			tracker.record(tick, "heal", "health " + (int) Math.round(healthRatio * 100.0)
					+ "% — healing retreat (6.5 blocks)");
			this.tryHeal(tracker, tick);
		} else if (healthRatio < CombatTactics.HEAL_ACTION_RATIO
				&& this.selfCareCooldownTicks <= 0 && !this.companion.isConsuming()) {
			// Phase 6 polish (spec item 5): below 65% the companion ACTIVELY
			// splashes Healing/Regen at its feet (pitch 90), drinks it, or
			// eats a golden / enchanted golden apple — repeatedly.
			this.selfCareCooldownTicks = SELF_CARE_COOLDOWN_TICKS;
			this.tryHeal(tracker, tick);
		}
		if (this.healingRetreat && (healthRatio >= CombatTactics.HEAL_HEALTH_RATIO
				|| this.fleeTicks <= 0)) {
			// Healed (or the cover window expired): back to the fight.
			this.healingRetreat = false;
			this.fleeTicks = 0;
			tracker.record(tick, "heal", "healing done — re-engaging");
		}

		// Proactive golden apple (spec 5B item 9): below 75% health the
		// companion starts a genuine 32-tick consumption before the fight
		// gets worse — rolling every 60 ticks now (spec 1.21.4 item 5).
		if (this.gappleCooldownTicks <= 0 && !this.companion.isConsuming()
				&& healthRatio < 0.75D && this.tryConsumeGoldenApple(tick)) {
			this.gappleCooldownTicks = SELF_CARE_COOLDOWN_TICKS;
		}

		// Phase 6 (spec 6 item 4 + polish item 5): strategic self-buffs in
		// priority order (Strength > Speed > Jump Boost > Resistance >
		// Turtle Master > Fire Resistance), scanned every 10 ticks so the
		// 33-slot walk never runs hot, and refreshed on a rolling 60-tick
		// window once the effect is missing again.
		if ((this.buffCooldownTicks <= 0 || this.fireResistanceCooldownTicks <= 0)
				&& !this.companion.isConsuming() && this.potionScanCooldown-- <= 0) {
			this.potionScanCooldown = 10;
			if (this.buffCooldownTicks <= 0
					&& this.tryDrinkPotion(BUFF_POTION_PRIORITY, tracker, tick, "self-buff")) {
				this.buffCooldownTicks = SELF_CARE_COOLDOWN_TICKS;
			}
			// Fire resistance while burning or standing in the lava buffer.
			if (this.fireResistanceCooldownTicks <= 0
					&& (this.companion.isOnFire()
						|| HazardScanner.isWithinHazardBuffer(this.companion.level(),
							this.companion.blockPosition(), 1.5D))
					&& this.tryDrinkPotion(
						new String[] {"fire_resistance"}, tracker, tick, "lava cover")) {
				this.fireResistanceCooldownTicks = SELF_CARE_COOLDOWN_TICKS;
			}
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

		// --- Offensive potion mortar (Phase 6 spec 6 item 4): a precise
		// gravity-0.05 arc onto a distant target, never closer than
		// 6 blocks so the splash cannot catch the companion itself. ---
		if (this.potionThrowCooldown > 0) {
			this.potionThrowCooldown--;
		}
		if (this.fleeTicks <= 0 && !this.healingRetreat
				&& this.potionThrowCooldown <= 0
				&& distance >= OFFENSIVE_POTION_MIN_DISTANCE
				&& this.throwOffensivePotion(target, tracker, tick)) {
			this.companion.getLookControl().setLookAt(target, 30.0F, 30.0F);
			return;
		}

		// --- Threat priority (Phase 6 spec 6 item 5): a Creeper closing
		// inside 8 blocks outranks whatever sits behind it, so the classic
		// "kill the approaching Creeper before the Skeleton" ordering
		// happens even while another mob is already targeted. ---
		Creeper priorityCreeper = this.nearestCreeper(CREEPER_PRIORITY_RANGE);
		if (priorityCreeper != null && priorityCreeper != target) {
			tracker.record(tick, "threat",
					"creeper priority over " + target.getType().toShortString());
			this.companion.setTarget(priorityCreeper);
			target = priorityCreeper;
		}

		// --- Archers and cover (Phase 6 spec 6 item 5): while a ranged
		// attacker is firing, reposition so a melee mob ends up on the line
		// between us and the bow — the zombie eats the arrows instead. ---
		if (this.coverManoeuvre(tracker, tick)) {
			return;
		}

		// --- Aerial hostiles (Phase 6 spec 6 item 5): a Blaze, Ghast or
		// Phantom hovering above melee reach is answered with the bow, and
		// the mode machine below is forced onto the strafing ring. ---
		boolean aerialTarget = !target.onGround()
				&& target.getY() > this.companion.getY() + 3.0
				&& distance > 3.0;

		// --- Trident ranged finisher (Phase 6 spec 6 item 6): with Loyalty
		// on the trident it doubles as a long-range poke before the melee
		// closes — thrown only outside the melee band, never in the face of
		// the target. ---
		if (this.tridentThrowCooldown > 0) {
			this.tridentThrowCooldown--;
		}
		if (this.fleeTicks <= 0 && !this.healingRetreat
				&& !this.companion.isConsuming()
				&& this.tryTridentThrow(target, distance, tracker, tick)) {
			return;
		}

		// --- Ranged bow engagement (spec 5B item 7): bow + arrows equipped
		// and no hostile inside the 6.0-block melee breach → hold the
		// 10-16 block perimeter, draw for 20 ticks and fire a real arrow
		// with moving-target lead. ---
		if (this.fleeTicks <= 0 && !this.healingRetreat && !consuming
				&& this.tickRanged(target, distance, healthRatio, tracker, tick)) {
			if (this.attackCooldown > 0) {
				this.attackCooldown--;
			}
			// Round-2 spec item 5: human aim — the yaw may only swing
			// 18 degrees per tick while a bow/crossbow is up, so the
			// crosshair sweeps instead of snapping onto the target.
			this.companion.getLookControl().setLookAt(target, AIM_MAX_YAW_PER_TICK, 30.0F);
			return;
		}

		// Phase 6 polish (spec 1.21.4 item 5): through the whole 32-tick
		// consume the companion keeps sprint-jump kiting — FLEE, KITE and
		// STRAFE all stay alive; only the melee swing waits (re-checked
		// here because tryHeal() may have started a consume this tick).
		if (this.companion.isConsuming()) {
			CombatTactics.Mode kiting = this.fleeTicks > 0
					? CombatTactics.Mode.FLEE
					: (distance < this.kiteRingDistance()
							? CombatTactics.Mode.KITE
							: CombatTactics.Mode.STRAFE);
			tracker.setPhase("combat/" + kiting.name().toLowerCase(Locale.ROOT),
					target.getX(), target.getY(), target.getZ());
			switch (kiting) {
				case FLEE -> this.tickFlee(target, creeperThreat, tracker, tick);
				case KITE -> {
					tracker.setSpeedMode("sprint");
					CompanionSpeeds.setSprinting(this.companion, true);
					this.tickRing(target, distance, tracker, tick, true);
				}
				default -> {
					tracker.setSpeedMode("walk");
					CompanionSpeeds.setSprinting(this.companion, false);
					this.tickRing(target, distance, tracker, tick, false);
				}
			}
			if (this.attackCooldown > 0) {
				this.attackCooldown--;
			}
			this.companion.getLookControl().setLookAt(target, 30.0F, 30.0F);
			return;
		}

		double attackRange = CombatTactics.attackRangeFor(this.companion.getItemInHand(InteractionHand.MAIN_HAND));
		CombatTactics.Mode mode = this.fleeTicks > 0
				? CombatTactics.Mode.FLEE
				: CombatTactics.decide(healthRatio, distance, this.attackCooldown <= 0, attackRange);

		// Round-3 spec item 5: skeleton three-phase response keyed off the
		// archer's own draw clock. Phase 1 (useTicks < 10): the draw just
		// started — press the attack with the bhop charge and let the
		// cover scan duck behind a melee mob as meat-shield. Phase 2
		// (useTicks >= 10): the release is imminent — break into the
		// lateral ±35° circle-strafe instead of closing in a straight
		// line (spec 3B item 6 behaviour, now release-timed).
		LivingEntity drawingArcher = mode != CombatTactics.Mode.FLEE && mode != CombatTactics.Mode.ATTACK
				? this.nearestDrawingArcher(ARCHER_AWARENESS_RANGE) : null;
		if (drawingArcher != null) {
			int drawTicks = drawingArcher.getTicksUsingItem();
			if (drawTicks >= ARCHER_DRAW_RELEASE_TICKS) {
				mode = CombatTactics.Mode.STRAFE;
				recordModeThrottled(tracker, tick,
						"bow draw " + drawTicks + "t — circle-strafe ±35°");
			} else {
				mode = CombatTactics.Mode.APPROACH;
				recordModeThrottled(tracker, tick,
						"bow draw " + drawTicks + "t — bhop close, meat-shield");
			}
		}

		// Round-2 spec item 7: FIGHT UNARMED. A meleeRank of 0 no longer
		// converts ATTACK/APPROACH into a strict kite — the companion
		// closes and trades vanilla unarmed blows (ATTACK_DAMAGE), and
		// retreats only below 35% health, which CombatTactics.decide
		// (FLEE_HEALTH_RATIO) already turns into FLEE.
		boolean unarmed = meleeRank(this.companion.getMainHandItem()) == 0;
		if (unarmed && healthRatio <= CombatTactics.FLEE_HEALTH_RATIO
				&& mode != CombatTactics.Mode.FLEE) {
			mode = CombatTactics.Mode.FLEE;
			recordModeThrottled(tracker, tick, "unarmed — below 35% HP, retreating");
		}
		// --- Aerial hostiles strafe instead of charging (spec 6 item 5). ---
		if (aerialTarget && mode != CombatTactics.Mode.FLEE && !this.healingRetreat) {
			mode = CombatTactics.Mode.STRAFE;
			recordModeThrottled(tracker, tick, "aerial target — strafing");
		}

		tracker.setPhase("combat/" + mode.name().toLowerCase(Locale.ROOT),
				target.getX(), target.getY(), target.getZ());

		switch (mode) {
			case FLEE -> this.tickFlee(target, creeperThreat, tracker, tick);
			case ATTACK -> this.tickAttack(target, tracker, tick);
			case APPROACH -> {
				// Phase 6 polish (spec 1.21.4 item 3): < 3.5 walk, and
				// everything beyond 4.5 chains CONTINUOUS safe sprint + jump
				// hops — the old one-off 35% "charge hop" roll is gone.
				// Round-2 spec item 4: hop only with at least 5.5 blocks of
				// runway to the destination — inside that the companion
				// steers node-to-node instead of skidding through a turn.
				boolean bhopZone = distance > CombatTactics.BHOP_DISTANCE
						&& distance >= CompanionLocomotion.BHOP_MIN_DESTINATION_DISTANCE;
				if (distance < CombatTactics.WALK_BAND) {
					tracker.setSpeedMode("walk");
					CompanionSpeeds.setSprinting(this.companion, false);
					this.moveToTarget(target, RING_SPEED);
				} else {
					tracker.setSpeedMode(bhopZone ? "bhop" : "sprint");
					CompanionSpeeds.setSprinting(this.companion, true);
					this.moveToTarget(target, APPROACH_SPEED);
					if (bhopZone && CompanionLocomotion.tryBhop(this.companion, 0.42D)) {
						tracker.record(tick, "bhop",
								"approach chain hop (" + (Math.round(distance * 10.0) / 10.0) + " blocks)");
					}
				}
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
		// Phase 6 polish (spec 1.21.4 item 4): an armed Creeper inside
		// 5.5 blocks strictly forbids melee — no swing, no crit hop, no
		// shield drop. updateShield() already holds the shield up and
		// faces the fuse; the mode machine normally answers with FLEE.
		// Round-3 spec item 7: swell above 0.45 inside 5.5 blocks ends
		// melee — face the fuse and let updateShield() hold the guard.
		if (this.creeperFuseLive(CREEPER_DEFENCE_RANGE, CREEPER_MELEE_SWELL)) {
			recordModeThrottled(tracker, tick, "armed creeper within "
					+ CREEPER_DEFENCE_RANGE + " — melee forbidden");
			return;
		}
		tracker.setSpeedMode("walk");
		// Reset the sprint right before the strike (spec 3B item 4).
		CompanionSpeeds.setSprinting(this.companion, false);
		// Phase 6 (spec 6 item 5): aim at the CLOSEST reachable point of
		// the target's hitbox — the companion's own crosshair line clamped
		// into the AABB — never blindly at the head or the feet, so an
		// elevation difference cannot make the strike look past the mob.
		// (A low 0.98-block baby hitbox is still covered: the clamp lands
		// inside their box instead of over-shooting it.)
		Vec3 aimPoint = CombatTactics.closestPointOnBox(
				target.getBoundingBox(), this.companion.getEyePosition());
		this.companion.getLookControl().setLookAt(aimPoint.x, aimPoint.y, aimPoint.z, 30.0F, 30.0F);
		// Round-3 spec item 7: 1.9+ reach — eye-to-AABB distance held
		// inside the 2.75..2.96 melee band instead of feet-to-centre.
		double reach = Math.max(2.75D, Math.min(2.96D,
				Math.sqrt(target.getBoundingBox().distanceToSqr(this.companion.getEyePosition()))));
		double attackRange = CombatTactics.attackRangeFor(this.companion.getItemInHand(InteractionHand.MAIN_HAND));
		boolean spearReach = attackRange > CombatTactics.ATTACK_RANGE;
		// Phase 6 polish (spec 1.21.4 item 9a): with a MaceItem in hand a
		// fall is only "smash material" while airborne past the vanilla
		// 1.5-block threshold and diving at a target BELOW — that blow is
		// capped at 3.8 blocks so the smash bonus lands on a real strike
		// instead of a lunging reach.
		boolean maceInHand = this.companion.getMainHandItem().getItem() instanceof MaceItem;
		boolean maceDropStrike = maceInHand
				&& !this.companion.onGround()
				&& this.companion.fallDistance > 1.5F
				&& target.getY() < this.companion.getY() - 0.5D;
		// The smash window is always capped at 3.8 blocks (a mace's own
		// melee band is 2.9, so the cap only ever tightens a lunge).
		// Round-3 spec item 7: the smash band is the drop window itself —
		// a mace outside a real fall keeps its normal melee reach.
		double strikeRange = maceDropStrike ? MACE_DROP_SMASH_RANGE : attackRange;
		double healthRatio = this.companion.getHealth() / this.companion.getMaxHealth();
		if (reach <= strikeRange && this.companion.getSensing().hasLineOfSight(target)) {
			// Round-3 spec item 6: no flat-ground super-jump any more. The
			// drop smash rides a REAL fall — tryMaceSlam only books the
			// window (airborne, fall > 1.5, target 0.5 below, inside
			// MACE_DROP_SMASH_RANGE), the blow is held until canSmashAttack
			// above, and the fall distance resets right after the strike.
			this.tryMaceSlam(target, tracker, tick);
			if (this.companion.getMainHandItem().getItem() instanceof MaceItem
					&& this.companion.getDeltaMovement().y < -0.05D
					&& !MaceItem.canSmashAttack(this.companion)) {
				// Still above the smash threshold — wait for the fall to
				// accumulate before releasing the strike.
				return;
			}
			// Crit setup (spec 5B item 8): healthy + ready → hop 0.36 Y and
			// land the 1.5x blow while falling.
			if (healthRatio > 0.50D && this.companion.onGround()) {
				Vec3 hopMotion = this.companion.getDeltaMovement();
				this.companion.setDeltaMovement(hopMotion.x, 0.36D, hopMotion.z);
				this.companion.syncMotion();
				this.critHopPending = true;
				tracker.record(tick, "crit", "crit hop — striking on the fall");
				return;
			}
			if (healthRatio > 0.50D && this.companion.getDeltaMovement().y >= -0.05D) {
				// Rising from the hop: wait for the descent before striking.
				this.moveToTarget(target, APPROACH_SPEED);
				return;
			}
			// Lower the shield immediately to counter-attack (spec 3B item 6)
			// — but never while a Creeper fuse is live (spec 1.21.4 item 4).
			if (this.companion.isUsingItem()
					&& !this.creeperFuseLive(CREEPER_DEFENCE_RANGE, CREEPER_FUSE_HOT_SWELL)) {
				this.companion.stopUsingItem();
			}
			this.companion.swingForAttack(InteractionHand.MAIN_HAND);
			// Phase 6 (spec 6 item 5): the authentic vanilla critical rule —
		// airborne AND already accumulating fall distance. A blow thrown on
		// the way up, or flat on the ground, stays a normal hit.
		// Round-3 spec item 7: never crit a target standing 0.40+
		// blocks higher — the blow would sail over them. Fleeing,
		// wall-pinned and item-using windows keep their crit.
		boolean highTarget = target.getY() >= this.companion.getY() + 0.40D;
		boolean crit = healthRatio > 0.50D
				&& this.companion.getDeltaMovement().y < -0.05D
				&& !this.companion.onGround()
				&& (this.companion.fallDistance > 0.0F || this.critHopPending)
				&& (!highTarget || this.fleeTicks > 0
						|| this.companion.horizontalCollision
						|| this.companion.isUsingItem());
			if (crit) {
				this.doCritStrike(target, tracker, tick);
				// Phase 6 polish (spec 1.21.4 item 7a): hit-and-retreat.
				// The crit hop lands the companion on top of the target, so
				// the very next melee swing would trade blows — throw an
				// immediate backward/lateral spacing impulse instead.
				this.critSpacingImpulse(target, tracker, tick);
			} else {
				this.companion.doHurtTarget(getServerLevel(this.companion), target);
				tracker.record(tick, "attack",
						"struck " + target.getName().getString() + " — pulling back");
			}
			if (maceInHand) {
				// Phase 6 polish (spec 1.21.4 item 9a): spend the fall the
				// moment the blow lands — the smash bonus is a one-blow thing
				// and the next swing starts from a clean slate.
				this.companion.resetFallDistance();
			}
			this.critHopPending = false;
			// Round-3 spec item 7: dynamic cooldown — 88% of the
			// max(5, 20 / attack-speed) cycle: 11 sword, 16 trident,
			// 18-20 axe, ~30 mace, 5 bare-handed.
			this.attackCooldown = strikeDelayFor(this.companion.getMainHandItem());
			this.wTapTicks = W_TAP_TICKS;
			if (target instanceof Creeper) {
				// Round-3 spec item 7: strike at 2.90 then S-tap back.
				this.sTapTicks = CREEPER_S_TAP_TICKS;
				tracker.record(tick, "attack", "creeper struck — S-tap back "
						+ CREEPER_S_TAP_TICKS + " ticks");
			}
			this.beginAxeShieldStun(target, tracker, tick);
			// Hunger (spec item 9): landing a blow burns exhaustion.
			this.companion.getFoodData().addExhaustion(0.1F);
			this.sweepClusterKnockback(tracker, tick);
			// Spear thrust (spec 5B item 8): strike from 3.8 then sprint
			// pullback to 4.5; otherwise the regular post-strike kite.
			if (spearReach) {
				this.spearPullback(target, tracker, tick);
			} else {
				// Post-strike kite (spec item 6): pull away from the crowd
				// centroid instead of holding position.
				this.kiteAwayFromCrowd(target, tracker, tick);
			}
		} else {
			if (this.companion.onGround()) {
				// The hop never found its target — drop the latch so a
				// later ordinary swing cannot borrow the crit.
				this.critHopPending = false;
			}
			this.moveToTarget(target, APPROACH_SPEED);
		}
	}

	/**
	 * Round-3 spec item 6: mace drop smash. The flat-ground 0.62D
	 * super-jump is gone — a smash may only happen when the companion is
	 * genuinely airborne with more than 1.5 blocks of fall (the vanilla
	 * {@link MaceItem#canSmashAttack} threshold) and the target sits at
	 * least 0.5 blocks below, inside {@link #MACE_DROP_SMASH_RANGE}. This
	 * books the window; the strike itself is held until the fall is real
	 * and the post-strike path already spends the fall distance so the
	 * bonus cannot carry over to the next hit.
	 *
	 * @return {@code true} while a drop smash is live this tick
	 */
	private boolean tryMaceSlam(LivingEntity target, CompanionDebugTracker tracker, int tick) {
		if (this.maceSlamCooldown > 0) {
			this.maceSlamCooldown--;
			return false;
		}
		if (!(this.companion.getMainHandItem().getItem() instanceof MaceItem)) {
			return false;
		}
		// Phase 6 polish (spec 1.21.4 item 4): a slam is a committal
		// overhead swing — never while an armed Creeper holds the ground.
		if (this.creeperFuseLive(CREEPER_DEFENCE_RANGE, CREEPER_FUSE_HOT_SWELL)) {
			return false;
		}
		// Round-3 spec item 6: no launch — only a REAL fall smashes.
		if (this.companion.onGround() || this.companion.fallDistance <= 1.50F) {
			return false;
		}
		if (target.getY() >= this.companion.getY() - 0.5D) {
			return false;
		}
		double distance = this.companion.distanceTo(target);
		if (distance > MACE_DROP_SMASH_RANGE) {
			return false;
		}
		this.maceSlamCooldown = MACE_SLAM_COOLDOWN;
		tracker.record(tick, "mace",
				"drop smash window — fall " + (Math.round(this.companion.fallDistance * 10.0) / 10.0)
						+ " blocks at " + (Math.round(distance * 10.0) / 10.0) + " range");
		return true;
	}

	/**
	 * Phase 6 (spec 6 item 6): trident ranged finisher. A Loyalty trident
	 * is lobbed at a distant target on a ballistic arc; the projectile is a
	 * genuine {@link ThrownTrident} carrying the trident's own damage, and
	 * the companion keeps its weapon equipped because vanilla's loyalty
	 * return only ever targets a {@code Player} owner.
	 */
	private boolean tryTridentThrow(LivingEntity target, double distance,
			CompanionDebugTracker tracker, int tick) {
		if (this.tridentThrowCooldown > 0 || distance < TRIDENT_THROW_MIN
				|| distance > TRIDENT_THROW_MAX) {
			return false;
		}
		// Phase 6 polish (spec 1.21.4 items 4 + 9): never telegraph a
		// throw into a live fuse, and never throw while a second hostile
		// sits inside melee reach (the throw locks the main hand).
		if (this.creeperFuseLive(CREEPER_DEFENCE_RANGE, CREEPER_FUSE_HOT_SWELL)
				|| this.nearestHostileWithin(TRIDENT_SAFETY_RANGE) != null) {
			return false;
		}
		ItemStack held = this.companion.getMainHandItem();
		if (!held.is(Items.TRIDENT)) {
			return false;
		}
		// Phase 6 polish (spec 1.21.4 item 9): ANY trident may be thrown —
		// Loyalty brings it back, an unenchanted one is consumed and is
		// later swept up by pickupGroundItems().
		int loyalty = GearScoring.enchantLevel(held, "loyalty");
		if (!this.companion.getSensing().hasLineOfSight(target)) {
			return false;
		}
		Level level = this.companion.level();
		Vec3 eye = this.companion.getEyePosition();
		Vec3 targetPos = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);
		Vec3 leadPerTick = new Vec3(
				target.getX() - target.xo, target.getY() - target.yo, target.getZ() - target.zo);
		Vec3 aim = CombatTactics.predictAimPoint(eye, targetPos, leadPerTick, distance);
		Vec3 direction = aim.subtract(eye);
		if (direction.lengthSqr() < 1.0E-4D) {
			return false;
		}
		ThrownTrident trident = new ThrownTrident(level,
				eye.x, eye.y, eye.z, held.copyWithCount(1));
		trident.setPos(eye.x, eye.y, eye.z);
		trident.shoot(direction.x, direction.y, direction.z, 2.5F, 0.0F);
		// Loyalty returns it to the hand; without Loyalty the throw is a
		// real consumption — pickup stays ALLOWED so the landed trident can
		// be swept back into the inventory (spec 1.21.4 item 9).
		trident.pickup = loyalty > 0
				? AbstractArrow.Pickup.DISALLOWED
				: AbstractArrow.Pickup.ALLOWED;
		level.addFreshEntity(trident);
		// Round-3 spec item 6: a throw without Loyalty really consumes the
		// trident — shrink the held stack and flag the inventory dirty so
		// the hand empties instead of keeping a ghost weapon.
		if (loyalty == 0) {
			held.shrink(1);
			this.companion.getInventory().setChanged();
		}
		level.playSound(null, eye.x, eye.y, eye.z,
				SoundEvents.TRIDENT_THROW.value(), SoundSource.PLAYERS, 1.0F, 1.0F);
		this.tridentThrowCooldown = TRIDENT_THROW_COOLDOWN;
		tracker.record(tick, "trident",
				"ranged finisher at " + (Math.round(distance * 10.0) / 10.0)
						+ " blocks (" + (loyalty > 0 ? "Loyalty return" : "consumed — retrievable") + ")");
		return true;
	}

	/**
	 * Crit strike (spec 5B item 8): a transient +50% ATTACK_DAMAGE
	 * modifier rides the full vanilla {@code doHurtTarget} pipeline
	 * (enchantments, knockback, sounds) for the 1.5x blow, then CRIT
	 * particles spawn via {@code sendParticles} — {@code LevelEvent}
	 * has no PARTICLES_CRIT in 26.4.
	 */
	/**
	 * Phase 6 polish (spec 1.21.4 item 7a): immediate spacing after a
	 * falling-crit strike. Half the impulse pushes straight away from the
	 * target, half pushes laterally — a pure backpedal is trivial to
	 * chase, a side-step is not — so the opponent's next melee swing
	 * whiffs instead of trading blows.
	 */
	private void critSpacingImpulse(LivingEntity target, CompanionDebugTracker tracker, int tick) {
		Vec3 away = this.companion.position().subtract(target.position());
		away = new Vec3(away.x, 0.0D, away.z);
		if (away.lengthSqr() < 1.0E-4) {
			away = new Vec3(0.0D, 0.0D, 1.0D);
		} else {
			away = away.normalize();
		}
		double sideSign = this.companion.getRandom().nextBoolean() ? 1.0D : -1.0D;
		Vec3 lateral = new Vec3(-away.z * sideSign, 0.0D, away.x * sideSign);
		Vec3 impulse = away.scale(0.70D).add(lateral.scale(0.45D)).normalize().scale(0.30D);
		Vec3 motion = this.companion.getDeltaMovement();
		this.companion.setDeltaMovement(motion.x + impulse.x, motion.y, motion.z + impulse.z);
		this.companion.syncMotion();
		tracker.record(tick, "crit", "hit-and-retreat spacing impulse");
	}

	private void doCritStrike(LivingEntity target, CompanionDebugTracker tracker, int tick) {
		AttributeInstance attackAttribute = this.companion.getAttribute(Attributes.ATTACK_DAMAGE);
		Identifier critId = Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "companion_crit");
		if (attackAttribute != null) {
			attackAttribute.addTransientModifier(new AttributeModifier(
					critId, 0.5D, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
		}
		try {
			this.companion.doHurtTarget(getServerLevel(this.companion), target);
		} finally {
			if (attackAttribute != null) {
				attackAttribute.removeModifier(critId);
			}
		}
		var serverLevel = getServerLevel(this.companion);
		serverLevel.sendParticles(ParticleTypes.CRIT,
				target.getX(), target.getY(0.5D), target.getZ(), 12, 0.2D, 0.3D, 0.2D, 0.1D);
		tracker.record(tick, "crit",
				"critical hit (1.5x) on " + target.getName().getString());
	}

	/** Spear strike pullback (spec 5B item 8): 3.8 hit → sprint out to 4.5. */
	private void spearPullback(LivingEntity target, CompanionDebugTracker tracker, int tick) {
		Vec3 destination = CombatTactics.strikeKiteDestination(
				this.companion.position(), target.position(), CombatTactics.SPEAR_PULLBACK_DISTANCE);
		if (this.companion.getNavigation().moveTo(destination.x, destination.y, destination.z, FLEE_SPEED)) {
			CompanionSpeeds.setSprinting(this.companion, true);
			tracker.setSpeedMode("sprint");
			tracker.record(tick, "spear", "thrust from 3.8 — sprint pullback 4.5");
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
		// Phase 6 polish (spec 1.21.4 item 3): FLEE and the healing
		// retreat chain sprint-jumps continuously — including while a
		// creeper fuse is burning, since distance is exactly what defuses
		// the blast. HealingRetreat lands in here too (it is a FLEE).
		// Round-2 spec item 4: only with 5.5+ blocks of runway left.
		if (this.fleeDestinationDistance >= CompanionLocomotion.BHOP_MIN_DESTINATION_DISTANCE
				&& CompanionLocomotion.tryBhop(this.companion, 0.42D)) {
			tracker.record(tick, "bhop", "flee bhop — escape vector");
		}

		// A mid-hop body reports a blockPosition() a metre or two above
		// the floor; pathing "up there" fails, the whole ranges loop
		// falls through, and the retreat degenerates into the cornered
		// breakout shuffle instead of actually gaining distance. Build
		// every destination from the last block the body stood on.
		if (this.companion.onGround()) {
			this.fleeGroundY = this.companion.blockPosition().getY();
		}
		boolean needsPath = this.fleeRepathCooldown <= 0 || this.companion.getNavigation().isDone();
		if (needsPath) {
			this.fleeRepathCooldown = FLEE_REPATH_INTERVAL;
			Vec3 away = this.awayVector(target);
			BlockPos current = this.companion.blockPosition();
			BlockPos origin = this.fleeGroundY != Integer.MIN_VALUE
					? new BlockPos(current.getX(), this.fleeGroundY, current.getZ())
					: current;
			// Confined cave tunnel (spec item 10): retreat strictly straight
			// back along the tunnel axis - angled escape candidates slam walls.
			Vec3 escapeDir = HazardScanner.isConfinedTunnel(this.companion.level(), origin, away)
					? away
					: HazardScanner.safestEscapeDir(this.companion.level(), origin, away);
			// Creeper swell kiting (spec item 6) runs further out than a
			// health flee; the healing retreat (spec 3B item 6) backs off
			// exactly 6.5 blocks away from the hostiles.
			// Smaller reachable fallbacks: a full 6-block destination off
			// the platform edge fails to path, and a 14-block fallback
			// fails too — shorter hops keep the retreat actually moving
			// until the companion reaches the far corner of the floor.
			double[] ranges = creeperThreat
					? new double[] {CREEPER_FLEE_DISTANCE, 4.5, 3.0}
					: this.healingRetreat
							? new double[] {CombatTactics.HEAL_RETREAT_DISTANCE, 14.0}
							: new double[] {14.0, 7.0};

			boolean reached = false;
			for (double range : ranges) {
				BlockPos destination = origin.offset(
						(int) Math.round(escapeDir.x * range), 0, (int) Math.round(escapeDir.z * range));
				// Round-2 correction: the 6-block ring routinely runs OFF an
				// 8-wide platform, and a path into mid-air either fails or
				// ends somewhere unpredictable — which is how a "retreat"
				// could stall or even drift back at the threat. Walk the ray
				// back towards the origin until the column actually stands on
				// solid ground, and path there instead.
				BlockPos reachable = destination;
				for (int step = 0; step < 12; step++) {
					BlockPos floorBelow = reachable.below();
					if (!this.companion.level().getBlockState(floorBelow)
							.getCollisionShape(this.companion.level(), floorBelow).isEmpty()) {
						break;
					}
					int dx = Integer.signum(origin.getX() - reachable.getX());
					int dz = Integer.signum(origin.getZ() - reachable.getZ());
					if (dx == 0 && dz == 0) {
						break;
					}
					reachable = reachable.offset(dx, 0, dz);
				}
				if (reachable.equals(origin)) {
					continue;
				}
				if (this.companion.getNavigation().moveTo(reachable.getX(), reachable.getY(), reachable.getZ(), FLEE_SPEED)) {
					reached = true;
					// Gate on the INTENDED escape distance (ranges[0]): the
					// shorter fallbacks only exist because the far destination
					// would not path, and they must not silence the retreat hop.
					this.fleeDestinationDistance = ranges[0];
					if (tick - this.lastModeRecordTick >= MODE_RECORD_INTERVAL) {
						this.lastModeRecordTick = tick;
						tracker.record(tick, "flee", "escape vector -> " + reachable.toShortString());
					}
					break;
				}
			}
			if (!reached) {
				// Round-2 correction: on an 8-wide platform the 6-block ring
				// always lands OFF the floor, so every range in the loop above
				// targets mid-air and the 2-block breakout step can hang over
				// the edge too — leaving the retreat rooted (or stepping back
				// at the threat). Take ONE walkable block along the escape
				// vector first; only when even that has no floor fall back to
				// the 8-way sweep.
				BlockPos near = origin.offset(
						(int) Math.round(away.x), 0, (int) Math.round(away.z));
				boolean stepped = false;
				if (!near.equals(origin)) {
					BlockPos below = near.below();
					if (HazardScanner.isPassable(this.companion.level(), near)
							&& HazardScanner.isPassable(this.companion.level(), near.above())
							&& !this.companion.level().getBlockState(below)
									.getCollisionShape(this.companion.level(), below).isEmpty()) {
						stepped = this.companion.getNavigation().moveTo(
								near.getX(), near.getY(), near.getZ(), FLEE_SPEED);
						if (tick - this.lastModeRecordTick >= MODE_RECORD_INTERVAL) {
							this.lastModeRecordTick = tick;
							tracker.record(tick, "flee", "escape step -> " + near.toShortString());
						}
					}
				}
				if (stepped) {
					return;
				}
				// Phase 6 polish (spec 1.21.4 item 6): NEVER freeze when
				// cornered. Sweep all 8 compass directions (0..315 degrees),
				// keep the first 2-block step with a safe landing
				// (isSafeDodgeLanding), then chain a sprint-jump toward the
				// most open of them instead of standing still in the trap.
				Vec3 breakout = this.corneredBreakoutDirection(origin, away);
				if (breakout != null) {
					BlockPos step = origin.offset(
							(int) Math.round(breakout.x * 2.0D), 0,
							(int) Math.round(breakout.z * 2.0D));
					this.companion.getNavigation().moveTo(
							step.getX(), step.getY(), step.getZ(), FLEE_SPEED);
					// Round-2 spec item 4: the breakout step is 2 blocks —
					// inside the 5.5-block no-hop band, so the companion
					// steers node-to-node instead of launching a skid hop.
					CompanionSpeeds.setSprinting(this.companion, true);
					if (tick - this.lastModeRecordTick >= MODE_RECORD_INTERVAL) {
						this.lastModeRecordTick = tick;
						tracker.record(tick, "flee",
								"cornered — 8-way breakout -> " + step.toShortString());
					}
				} else if (tick - this.lastModeRecordTick >= MODE_RECORD_INTERVAL) {
					this.lastModeRecordTick = tick;
					tracker.record(tick, "flee",
							"cornered — no escape path (shielding, still fighting)");
				}
			}
		}
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 6): the most open of the 8 compass
	 * directions (0, 45, ... 315 degrees) that offers a 2-block step with
	 * a landing {@code isSafeDodgeLanding} accepts — or {@code null} when
	 * every direction is blocked. Never returns a direction that walks the
	 * companion into lava, off a cliff or into a wall.
	 *
	 * <p>Round-2 correction: a pure "widest open space" pick is arbitrary
	 * on an open floor and happily steps TOWARDS the thing being fled,
	 * which is how a 6.0-block retreat could end up closer to the threat
	 * than it started. Among the safe candidates, the directions that
	 * actually gain distance from {@code awayFrom} win first; the open
	 * score only breaks ties inside that set (and is the sole criterion
	 * when no safe direction points away at all).
	 */
	private @Nullable Vec3 corneredBreakoutDirection(BlockPos origin, Vec3 awayFrom) {
		Level level = this.companion.level();
		Vec3 bestAway = null;
		double bestAwayScore = Double.NEGATIVE_INFINITY;
		Vec3 bestAny = null;
		double bestAnyScore = Double.NEGATIVE_INFINITY;
		for (int degrees = 0; degrees < 360; degrees += 45) {
			double radians = Math.toRadians(degrees);
			Vec3 dir = new Vec3(Math.sin(radians), 0.0D, Math.cos(radians));
			if (!isSafeDodgeLanding(level, this.companion.position(), dir)) {
				continue;
			}
			BlockPos step = origin.offset(
					(int) Math.round(dir.x * 2.0D), 0, (int) Math.round(dir.z * 2.0D));
			if (!HazardScanner.isPassable(level, step)
					|| !HazardScanner.isPassable(level, step.above())) {
				continue;
			}
			// Widest open space wins; a small open-area score breaks ties.
			double score = HazardScanner.scoreArea(level, step, 1);
			if (score > bestAnyScore) {
				bestAnyScore = score;
				bestAny = dir;
			}
			double toward = dir.x * awayFrom.x + dir.z * awayFrom.z;
			if (toward > 0.0 && score > bestAwayScore) {
				bestAwayScore = score;
				bestAway = dir;
			}
		}
		return bestAway != null ? bestAway : bestAny;
	}

	/**
	 * Multi-projectile matrix dodge (combat spec item 8): evaluates EVERY
	 * arrow inside 10 blocks every DODGE_COOLDOWN_TICKS (3) ticks by
	 * projecting its velocity ray against the body box inflated by 0.6,
	 * then sidesteps +/-90 degrees relative to the nearest threat along the
	 * safest validated landing.
	 */
	/**
	 * Phase 6 (spec 6 item 5): reposition so a melee mob ends up on the
	 * line between the companion and an archer. The destination is the
	 * point just beyond the blocker along the archer→blocker ray, which is
	 * the only place where the blocker actually intercepts the arrows.
	 * Returns {@code true} when it issued a move (the mode machine is
	 * skipped for that tick), {@code false} once cover is achieved, no
	 * archer exists, or the attempt budget is spent.
	 */
	private boolean coverManoeuvre(CompanionDebugTracker tracker, int tick) {
		if (this.fleeTicks > 0 || this.healingRetreat
				|| this.companion.isConsuming()) {
			return false;
		}
		if (this.coverScanCooldown-- > 0) {
			return false;
		}
		this.coverScanCooldown = 10;
		LivingEntity archer = this.nearestRangedAttacker(COVER_SCAN_RANGE);
		if (archer == null || this.coverAttempts >= 6) {
			this.coverAttempts = 0;
			return false;
		}
		LivingEntity blocker = this.nearestMeleeBlocker(archer, COVER_BLOCKER_RANGE);
		if (blocker == null) {
			return false;
		}
		Vec3 archerPos = archer.position();
		Vec3 selfPos = this.companion.position();
		Vec3 blockerPos = blocker.position();
		Vec3 toSelf = selfPos.subtract(archerPos);
		double selfDist = toSelf.length();
		if (selfDist < 1.5) {
			return false; // too close to the archer to duck behind anything
		}
		Vec3 alongSelf = toSelf.scale(1.0 / selfDist);
		Vec3 toBlocker = blockerPos.subtract(archerPos);
		double projection = toBlocker.dot(alongSelf);
		double perp = archerPos.add(alongSelf.scale(projection)).distanceTo(blockerPos);
		if (projection > 0.5 && projection < selfDist && perp < 1.6) {
			return false; // the blocker is already standing in the line of fire
		}
		Vec3 ray = blockerPos.subtract(archerPos);
		double rayLength = ray.length();
		if (rayLength < 1.0E-3) {
			return false;
		}
		Vec3 destination = blockerPos.add(ray.scale(2.0 / rayLength));
		if (selfPos.distanceTo(destination) < 0.75) {
			return false;
		}
		this.coverAttempts++;
		this.companion.getNavigation().moveTo(destination.x, destination.y,
				destination.z, RING_SPEED);
		tracker.record(tick, "cover",
				"ducking behind " + blocker.getType().toShortString() + " from "
						+ archer.getType().toShortString());
		return true;
	}

	/** Nearest live archer-class mob (skeleton, stray, pillager, blaze, ...). */
	private LivingEntity nearestRangedAttacker(double range) {
		AABB scan = this.companion.getBoundingBox().inflate(range);
		LivingEntity best = null;
		double bestDist = range * range;
		for (Monster monster : this.companion.level().getEntitiesOfClass(
				Monster.class, scan,
				m -> m.isAlive() && (Object) m != (Object) this.companion
						&& !m.isPassenger())) {
			if (!isRangedAttackerId(monster)) {
				continue;
			}
			double dist = monster.distanceToSqr(this.companion);
			if (dist < bestDist) {
				bestDist = dist;
				best = monster;
			}
		}
		return best;
	}

	/** Nearest live melee mob that can stand in for cover against {@code archer}. */
	private LivingEntity nearestMeleeBlocker(LivingEntity archer, double range) {
		AABB scan = this.companion.getBoundingBox().inflate(range);
		LivingEntity best = null;
		double bestDist = range * range;
		for (Monster monster : this.companion.level().getEntitiesOfClass(
				Monster.class, scan,
				m -> m.isAlive() && (Object) m != (Object) this.companion
						&& (Object) m != (Object) archer && !m.isPassenger())) {
			if (!isMeleeBlockerId(monster)) {
				continue;
			}
			double dist = monster.distanceToSqr(this.companion);
			if (dist < bestDist) {
				bestDist = dist;
				best = monster;
			}
		}
		return best;
	}

	private static boolean isRangedAttackerId(LivingEntity entity) {
		String id = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath();
		return id.equals("skeleton") || id.equals("stray") || id.equals("bogged")
				|| id.equals("pillager") || id.equals("blaze") || id.equals("witch");
	}

	private static boolean isMeleeBlockerId(LivingEntity entity) {
		String id = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath();
		return id.equals("zombie") || id.equals("husk") || id.equals("drowned")
				|| id.equals("spider") || id.equals("cave_spider")
				|| id.equals("zombified_piglin") || id.equals("piglin")
				|| id.equals("vindicator") || id.equals("enderman");
	}

	/**
	 * Phase 6 (spec 6 item 5): strafe out of the flight path of an inbound
	 * fireball with the same lateral matrix treatment arrows get — pick the
	 * safe side perpendicular to the incoming vector and hop into it.
	 */
	private boolean tryDodgeFireball(CompanionDebugTracker tracker, int tick) {
		AABB scan = this.companion.getBoundingBox().inflate(FIREBALL_DODGE_RANGE);
		List<Fireball> incoming = this.companion.level().getEntitiesOfClass(
				Fireball.class, scan,
				ball -> ball.isAlive() && ball.getOwner() != this.companion);
		Fireball closest = null;
		double closestDist = Double.MAX_VALUE;
		for (Fireball ball : incoming) {
			Vec3 velocity = ball.getDeltaMovement();
			double horizontal = Math.hypot(velocity.x, velocity.z);
			if (horizontal < 1.0E-4) {
				continue;
			}
			Vec3 toCompanion = this.companion.position().subtract(ball.position());
			double approach = Math.hypot(toCompanion.x, toCompanion.z);
			if (approach < 1.0E-4) {
				continue;
			}
			double dot = (velocity.x * toCompanion.x + velocity.z * toCompanion.z)
					/ (horizontal * approach);
			if (dot < 0.7) {
				continue;
			}
			double dist = ball.distanceToSqr(this.companion);
			if (dist < closestDist) {
				closestDist = dist;
				closest = ball;
			}
		}
		if (closest == null) {
			return false;
		}
		Level level = this.companion.level();
		Vec3 velocity = closest.getDeltaMovement();
		double horizontal = Math.hypot(velocity.x, velocity.z);
		Vec3 forward = new Vec3(velocity.x / horizontal, 0.0, velocity.z / horizontal);
		Vec3 left = new Vec3(-forward.z, 0.0, forward.x).scale(CombatTactics.DODGE_SPEED);
		Vec3 right = new Vec3(forward.z, 0.0, -forward.x).scale(CombatTactics.DODGE_SPEED);
		Vec3 best = null;
		double bestScore = Double.MAX_VALUE;
		for (Vec3 dodge : new Vec3[] {left, right}) {
			if (!isSafeDodgeLanding(level, this.companion.position(), dodge)) {
				continue;
			}
			double score = HazardScanner.scoreArea(level,
					dodgeFeet(this.companion.position(), dodge), 1);
			if (score < bestScore) {
				bestScore = score;
				best = dodge;
			}
		}
		if (best == null) {
			return false;
		}
		double popUp = this.companion.onGround() ? 0.35 : Math.max(
				this.companion.getDeltaMovement().y, 0.0);
		this.companion.setDeltaMovement(best.x, popUp, best.z);
		this.companion.syncMotion();
		tracker.record(tick, "dodge",
				"fireball sidestep " + (best == left ? "left" : "right") + " of "
						+ Math.round(Math.sqrt(closestDist)) + "-block blast");
		return true;
	}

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
		// Round-3 spec item 5: project the arrow's velocity ray and reject
		// any perpendicular that shortens the distance to that trajectory
		// — a dodge may never step INTO the arrow's lead line of travel.
		Vec3 rayOrigin = nearest.position();
		Vec3 rayDirection = velocity.normalize();
		double rayBefore = distanceToArrowRay(this.companion.position(), rayOrigin, rayDirection);
		Vec3 best = null;
		double bestScore = Double.MAX_VALUE;
		for (Vec3 dodge : new Vec3[] {left, right}) {
			double rayAfter = distanceToArrowRay(
					this.companion.position().add(dodge.scale(6.0D)), rayOrigin, rayDirection);
			if (rayAfter < rayBefore - 1.0E-3D) {
				continue;
			}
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

	/**
	 * Round-3 spec item 5: distance from {@code point} to the arrow's
	 * forward velocity ray (the projected trajectory), clamped so the
	 * segment starts at the arrow itself.
	 */
	private static double distanceToArrowRay(Vec3 point, Vec3 origin, Vec3 direction) {
		double along = point.subtract(origin).dot(direction);
		if (along < 0.0D) {
			along = 0.0D;
		}
		return point.distanceTo(origin.add(direction.scale(along)));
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

	/**
	 * Phase 6 polish (spec 1.21.4 item 4): true while any live Creeper
	 * inside {@code radius} still burns a fuse at or above {@code minSwell}
	 * (or is already ignited). {@code minSwell == 0.0F} asks the stricter
	 * "every fuse fully out" question used to release the shield hold.
	 */
	private boolean creeperFuseLive(double radius, float minSwell) {
		AABB box = this.companion.getBoundingBox().inflate(radius);
		double maxDistSqr = radius * radius;
		for (Creeper creeper : this.companion.level().getEntitiesOfClass(Creeper.class, box,
				candidate -> candidate.isAlive()
						&& this.companion.distanceToSqr(candidate) <= maxDistSqr)) {
			if (creeper.isIgnited() || creeper.getSwelling(1.0F) > minSwell) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 4): face the armed Creeper — the
	 * averaged bisector yaw when several are inside the defence range,
	 * otherwise the hottest single fuse.
	 */
	private void faceArmedCreeper() {
		AABB box = this.companion.getBoundingBox().inflate(CREEPER_DEFENCE_RANGE);
		double maxDistSqr = CREEPER_DEFENCE_RANGE * CREEPER_DEFENCE_RANGE;
		List<Vec3> threats = new ArrayList<>();
		Creeper hottest = null;
		double hottestSwell = -1.0F;
		for (Creeper creeper : this.companion.level().getEntitiesOfClass(Creeper.class, box,
				candidate -> candidate.isAlive()
						&& this.companion.distanceToSqr(candidate) <= maxDistSqr
						&& (candidate.isIgnited()
								|| candidate.getSwelling(1.0F) > CREEPER_FUSE_HOT_SWELL))) {
			threats.add(creeper.position());
			float swell = creeper.getSwelling(1.0F);
			if (swell > hottestSwell) {
				hottestSwell = swell;
				hottest = creeper;
			}
		}
		if (threats.isEmpty()) {
			return;
		}
		double yaw = CombatTactics.bisectorYaw(
				this.companion.getX(), this.companion.getZ(), this.companion.getYRot(), threats);
		if (Double.isNaN(yaw) && hottest != null) {
			this.faceToward(hottest.getX(), hottest.getZ());
			return;
		}
		this.faceYaw((float) yaw);
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 4): the inbound arrow with the
	 * shortest impact time, as long as it lands within
	 * {@code maxImpactTicks}. Shares the ray-clip filter with
	 * {@link #nearestIncomingArrow()} so only shots actually aimed at the
	 * companion count.
	 */
	private @Nullable AbstractArrow nearestIncomingArrowWithin(double maxImpactTicks) {
		Level level = this.companion.level();
		AABB scan = this.companion.getBoundingBox().inflate(10.0);
		AABB dangerZone = this.companion.getBoundingBox().inflate(0.6);
		AbstractArrow best = null;
		double bestImpact = maxImpactTicks;
		for (AbstractArrow candidate : level.getEntitiesOfClass(AbstractArrow.class, scan,
				incoming -> incoming.isAlive() && incoming.getOwner() != this.companion)) {
			Vec3 velocity = candidate.getDeltaMovement();
			if (velocity.lengthSqr() < 1.0E-4) {
				continue;
			}
			Vec3 rayEnd = candidate.position().add(velocity.scale(40.0));
			if (dangerZone.clip(candidate.position(), rayEnd).isEmpty()) {
				continue;
			}
			double impact = this.arrowImpactTicks(candidate);
			if (impact <= bestImpact) {
				bestImpact = impact;
				best = candidate;
			}
		}
		return best;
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
		// Consumations and ranged draws own both hands (spec 5B items 7 + 9
		// + Phase 6 spec 6 item 3): never interrupt a 32-tick eat, a
		// 20-tick bow draw or a crossbow charge.
		if (this.companion.isConsuming()) {
			// Round-3 spec item 7: an armed creeper or an arrow 6 ticks
			// out outranks the snack — drop it and raise instead.
			AbstractArrow incoming = this.nearestIncomingArrow();
			boolean urgent = this.creeperFuseLive(CREEPER_DEFENCE_RANGE, CREEPER_FUSE_HOT_SWELL)
					|| (incoming != null && this.arrowImpactTicks(incoming) <= 6.0D);
			if (!urgent) {
				return;
			}
			this.companion.stopUsingItem();
		}
		// Round-3 spec item 7: an axe inside 3.6 blocks disables the
		// shield for 100 ticks on contact — never present it there.
		if (this.nearestAxeWielder(AXE_SHIELD_STUN_RANGE) != null) {
			if (this.companion.isUsingItem()) {
				this.companion.stopUsingItem();
			}
			return;
		}
		if (this.companion.isUsingItem() && this.isRangedWeapon(this.companion.getUseItem())) {
			return;
		}
		CompanionDebugTracker tracker = this.getTracker();
		int tick = this.companion.tickCount;

		// Phase 6 polish (spec 1.21.4 item 4): strict Creeper defence.
		// The latch closes on the first hot fuse (swell > 0.15 or ignited)
		// and only opens again once EVERY nearby fuse is back at swell == 0,
		// so the shield never blinks out during the last ticks of the fuse.
		boolean fuseHot = this.creeperFuseLive(CREEPER_DEFENCE_RANGE, CREEPER_FUSE_HOT_SWELL);
		if (fuseHot) {
			this.creeperDefenceHold = true;
		} else if (!this.creeperFuseLive(CREEPER_DEFENCE_RANGE, 0.0F)) {
			this.creeperDefenceHold = false;
		}
		boolean armedCreeper = this.creeperDefenceHold;
		if (armedCreeper) {
			// Face the single fuse — or the bisector yaw of several — so the
			// blocking hemisphere and the raised shield both point at it.
			this.faceArmedCreeper();
		}

		// Phase 6 polish (spec 1.21.4 item 4): any arrow landing within
		// 10 ticks cancels the shield cooldown outright, turns the
		// companion toward that shot and holds the shield while the volley
		// is still in the air.
		AbstractArrow urgent = this.nearestIncomingArrowWithin(URGENT_ARROW_IMPACT_TICKS);
		if (urgent != null) {
			this.shieldCooldownTicks = 0;
			this.arrowHoldUntil = Math.max(this.arrowHoldUntil, tick + ARROW_HOLD_TICKS);
			this.faceToward(urgent.getX(), urgent.getZ());
		}

		InteractionHand hand = this.shieldHand();
		if (hand == null) {
			if (this.companion.isUsingItem()) {
				this.companion.stopUsingItem();
			}
			return;
		}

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

		// Arrow pass/strike (spec 5A item 2): the OLD counter-window drop is
		// gone — once an arrow reaches the shield (impact <= 1) and then
		// passes or vanishes (impact > 1), the shield holds for 6 more
		// ticks so the next arrow of the volley is still covered.
		AbstractArrow arrow = this.nearestIncomingArrow();
		double impact = arrow == null ? Double.MAX_VALUE : this.arrowImpactTicks(arrow);
		if (this.lastArrowImpact <= 1.0 && impact > 1.0) {
			if (this.companion.isBlocking()) {
				// Round-3 spec item 5: the shield DEFLECTED the shot — drop
				// it immediately and rush the archer through the counter
				// window instead of hiding behind the shield.
				this.shieldCooldownTicks = SHIELD_COUNTER_WINDOW_TICKS;
				this.arrowHoldUntil = -1000;
				tracker.record(tick, "shield",
						"arrow deflected — shield down, rushing");
			} else {
				this.arrowHoldUntil = tick + ARROW_HOLD_TICKS;
				tracker.record(tick, "shield",
						"arrow passed — shield held (" + ARROW_HOLD_TICKS + " ticks)");
			}
		}
		this.lastArrowImpact = impact;

		// Phase 6 polish (spec 1.21.4 item 4): an armed Creeper inside
		// 5.5 blocks strictly forbids a shield drop — raise and hold until
		// every nearby fuse reaches swell == 0.
		if (armedCreeper) {
			this.raiseShield(hand, tracker, tick,
					"armed creeper within " + CREEPER_DEFENCE_RANGE + " — shield held");
			return;
		}

		// Multi-threat bisector (spec 5A item 2): 2+ primed creepers or
		// inbound arrows inside the forward 180° arc → face the averaged
		// bisector and raise.
		if (this.faceMultiThreat()) {
			this.raiseShield(hand, tracker, tick, "multi-threat — shield up (bisector)");
			return;
		}

		// Counter window: the shield stays DOWN so counter-strikes land —
		// except while the arrow hold from a passed arrow is open (spec 5A),
		// or while an armed Creeper holds the shield (spec 1.21.4 item 4:
		// a dropped shield inside 5.5 blocks lets the blast land).
		if (this.shieldCooldownTicks > 0 && tick > this.arrowHoldUntil && !armedCreeper) {
			if (this.companion.isUsingItem()) {
				this.companion.stopUsingItem();
			}
			return;
		}

		// Raise conditions (spec 3B item 6 + 5A item 2), synchronized with
		// the enemy's attack cycle (spec 4A item 5).
		// Round-3 spec item 5: a piercing arrow passes straight through
		// the shield — never raise for it, the matrix dodge handles it.
		if (arrow != null && impact <= SHIELD_IMPACT_LEAD_TICKS
				&& arrow.getPierceLevel() <= 0) {
			// Face the incoming arrow (atan2 yaw) so the vanilla 180°
			// blocking hemisphere covers the shot (spec 5A item 2).
			this.faceToward(arrow.getX(), arrow.getZ());
			this.raiseShield(hand, tracker, tick, "arrow inbound — shield up");
			return;
		}
		if (tick <= this.arrowHoldUntil) {
			this.raiseShield(hand, tracker, tick, "arrow passed — shield held");
			return;
		}
		if (blastWants) {
			// Face the primed creeper while the shield is up (spec 5A item 2).
			Creeper threatCreeper = this.nearestCreeper(BLAST_SHIELD_RANGE);
			if (threatCreeper != null) {
				this.faceToward(threatCreeper.getX(), threatCreeper.getZ());
			}
			this.raiseShield(hand, tracker, tick, "creeper blast — shield up");
			return;
		}
		// Round-2 spec item 6: an Enderman's lunge is faster than the
		// strike timer can catch, so block its melee directly inside 3.2
		// blocks instead of waiting for the rhythm gate.
		LivingEntity enderman = this.nearestEndermanWithin(ENDERMAN_SHIELD_RANGE);
		if (enderman != null) {
			this.faceToward(enderman.getX(), enderman.getZ());
			this.raiseShield(hand, tracker, tick, "enderman melee — shield up");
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

	/** Round-2 spec item 6: Enderman melee block range, in blocks. */
	private static final double ENDERMAN_SHIELD_RANGE = 3.2D;

	/**
	 * Round-2 spec item 6: nearest Enderman inside {@code radius}, whether
	 * it is currently hunting us or not — neutral endermen still swing.
	 */
	private @Nullable Enderman nearestEndermanWithin(double radius) {
		AABB box = this.companion.getBoundingBox().inflate(radius);
		Enderman nearest = null;
		double nearestDistance = radius * radius;
		for (Enderman enderman : this.companion.level().getEntitiesOfClass(Enderman.class, box,
				entity -> entity.isAlive())) {
			double distance = this.companion.distanceToSqr(enderman);
			if (distance <= nearestDistance) {
				nearestDistance = distance;
				nearest = enderman;
			}
		}
		return nearest;
	}

	/**
	 * The creeper-blast raise condition (spec 3B item 6 + 4A item 5): a
	 * hot fuse inside blast range that the companion cannot out-run.
	 */
	private boolean blastShieldWants() {
		Creeper creeper = this.nearestCreeper(BLAST_SHIELD_RANGE);
		if (creeper == null) {
			return false;
		}
		float swell = creeper.getSwelling(1.0F);
		if (swell <= BLAST_SHIELD_SWELL) {
			return false;
		}
		// Phase 6 (spec 6 item 5): sitting inside the creeper's real
		// explosion radius while the fuse burns means there is no distance
		// left to buy — raise immediately instead of waiting for the
		// escape calculation to rule the run out.
		if (this.companion.distanceTo(creeper) <= CombatTactics.CREEPER_BLAST_RADIUS) {
			return true;
		}
		return !CombatTactics.blastEscapeClears(this.companion.distanceTo(creeper), swell);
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
			// Spec 5B item 9: genuine 32-tick off-hand consumption — the
			// vanilla consumable applies regen / absorption on completion.
			if (this.companion.beginConsume(slot)) {
				tracker.record(tick, "heal", (enchanted ? "enchanted golden apple" : "golden apple")
						+ " — consuming (32 ticks)");
				return;
			}
		}
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (stack.is(Items.POTION) && isHealingPotion(stack)) {
				// Spec 5B item 9: potions drink genuinely over 32 ticks.
				if (this.companion.beginConsume(slot)) {
					tracker.record(tick, "heal", "healing potion — consuming (32 ticks)");
					return;
				}
			}
		}
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			ItemStack stack = inventory.getItem(slot);
			FoodProperties food = stack.get(DataComponents.FOOD);
			if (food == null) {
				continue;
			}
			// Spec 5B item 9: food is eaten genuinely, nutrition lands on
			// completion through CompanionEntity.completeUsingItem.
			if (this.companion.beginConsume(slot)) {
				tracker.record(tick, "heal", "eating food — cover before re-engaging");
				return;
			}
		}
		tracker.record(tick, "heal", "no healing items — retreating to cover");
	}

	/** Throws a copy of the splash potion straight down at the feet (pitch 90). */
	private void throwHealingSplash(ItemStack stack) {
		Level level = this.companion.level();
		ThrownSplashPotion potion = new ThrownSplashPotion(level, this.companion,
				stack.copyWithCount(1));
		// Round-3 spec item 7: straight down at rest, a flatter 68-degree
		// arc while sprinting so the splash lands ahead of the run line.
		float pitch = this.companion.isSprinting() ? 68.0F : 90.0F;
		potion.shootFromRotation(this.companion, pitch, this.companion.getYRot(), 0.0F, 0.6F, 1.0F);
		level.addFreshEntity(potion);
	}

	/** True when the stack carries a Potion of Healing contents. */
	private static boolean isHealingPotion(ItemStack stack) {
		// Phase 6 (spec 6 item 4): Healing AND Regeneration, including the
		// long / strong variants that a plain Holder comparison misses.
		String id = potionId(stack);
		return id.contains("healing") || id.contains("regeneration");
	}

	/**
	 * Registry id path of the potion inside the stack (e.g.
	 * {@code strong_harming}), or {@code ""} when it holds no potion.
	 * Using the id path keeps every long/strong variant classified with
	 * the base effect (spec 6 item 4).
	 */
	private static String potionId(ItemStack stack) {
		PotionContents contents = stack.getOrDefault(
				DataComponents.POTION_CONTENTS, PotionContents.EMPTY);
		return contents.potion()
				.map(holder -> holder.unwrapKey()
						.map(key -> key.identifier().getPath())
						.orElse(""))
				.orElse("");
	}

	/** True for Harming / Poison / Slowness / Weakness splash or lingering potions. */
	public static boolean isOffensivePotion(ItemStack stack) {
		String id = potionId(stack);
		return id.contains("harming") || id.contains("poison")
				|| id.contains("slowness") || id.contains("weakness");
	}

	/**
	 * Exact ballistic launch vector for the potion mortar (spec 6 item 4).
	 *
	 * <p>The thrown potion carries the vanilla {@code 0.05 blocks/tick^2}
	 * gravity, so for a horizontal distance {@code d}, height difference
	 * {@code h} and a chosen flight time {@code t = d / speed}:
	 * {@code vy = (h + 0.5 * g * t^2) / t}. Returns {@code null} when the
	 * target sits directly underneath (no horizontal direction to build).
	 */
	public static Vec3 ballisticVelocity(Vec3 from, Vec3 to, double horizontalSpeed) {
		double dx = to.x - from.x;
		double dz = to.z - from.z;
		double horizontal = Math.sqrt(dx * dx + dz * dz);
		if (horizontal < 1.0E-3D || horizontalSpeed <= 0.0D) {
			return null;
		}
		double flightTicks = horizontal / horizontalSpeed;
		double dy = to.y - from.y;
		double vy = (dy + 0.5D * POTION_GRAVITY * flightTicks * flightTicks) / flightTicks;
		return new Vec3(dx / flightTicks, vy, dz / flightTicks);
	}

	/**
	 * Offensive mortar throw (spec 6 item 4): finds a Harming / Poison /
	 * Slowness / Weakness splash or lingering potion, solves the arc and
	 * lobs it at the target's feet. The throw only happens from
	 * {@value #OFFENSIVE_POTION_MIN_DISTANCE} blocks or more, so the
	 * 4-block splash can never catch the companion itself.
	 */
	private boolean throwOffensivePotion(LivingEntity target,
			CompanionDebugTracker tracker, int tick) {
		double distance = this.companion.distanceTo(target);
		if (distance < OFFENSIVE_POTION_MIN_DISTANCE) {
			return false;
		}
		SimpleContainer inventory = this.companion.getInventory();
		int slot = -1;
		boolean lingering = false;
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			if (stack.isEmpty() || !isOffensivePotion(stack)) {
				continue;
			}
			if (stack.is(Items.SPLASH_POTION)) {
				slot = i;
				lingering = false;
				break;
			}
			if (stack.is(Items.LINGERING_POTION)) {
				slot = i;
				lingering = true;
				break;
			}
		}
		if (slot < 0) {
			return false;
		}
		ItemStack stack = inventory.getItem(slot);
		Vec3 from = this.companion.getEyePosition();
		// Aim at the feet: the splash centred on the target's ground point.
		Vec3 to = new Vec3(target.getX(), target.getY() + 0.1D, target.getZ());
		Vec3 velocity = ballisticVelocity(from, to, POTION_THROW_SPEED);
		if (velocity == null) {
			return false;
		}
		Level level = this.companion.level();
		String id = potionId(stack);
		AbstractThrownPotion thrown = lingering
				? new ThrownLingeringPotion(level, this.companion, stack.copyWithCount(1))
				: new ThrownSplashPotion(level, this.companion, stack.copyWithCount(1));
		thrown.setPos(from.x, from.y, from.z);
		// Precision arc (spec 6 item 4): zero inaccuracy, exact solve.
		thrown.shoot(velocity.x, velocity.y, velocity.z, (float) velocity.length(), 0.0F);
		level.addFreshEntity(thrown);
		level.playSound(null, from.x, from.y, from.z,
				SoundEvents.SPLASH_POTION_THROW, SoundSource.PLAYERS, 1.0F, 1.0F);
		stack.shrink(1);
		this.potionThrowCooldown = OFFENSIVE_POTION_COOLDOWN;
		tracker.record(tick, "potion",
				"mortar " + (lingering ? "lingering " : "splash ") + id
						+ " at " + (Math.round(distance * 10.0) / 10.0) + " blocks (g=0.05)");
		return true;
	}

	/**
	 * Drinks the first available potion of {@code potionIds} (checked in
	 * priority order) through the genuine 32-tick consumable pipeline
	 * (spec 6 item 4).
	 */
	private boolean tryDrinkPotion(String[] potionIds, CompanionDebugTracker tracker,
			int tick, String reason) {
		SimpleContainer inventory = this.companion.getInventory();
		for (String want : potionIds) {
			for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
				ItemStack stack = inventory.getItem(slot);
				if (stack.isEmpty() || !stack.is(Items.POTION)) {
					continue;
				}
				String id = potionId(stack);
				if (!id.contains(want)) {
					continue;
				}
				if (this.companion.beginConsume(slot)) {
					tracker.record(tick, "potion", reason + " — drinking " + id);
					return true;
				}
			}
		}
		return false;
	}

	// ------------------------------------------------------------------
	// Phase 5 (spec 5A item 2 + 5B items 7/9): facing + ranged + heals
	// ------------------------------------------------------------------

	/** Faces the companion (yaw + body yaw) toward a world point. */
	private void faceToward(double x, double z) {
		double dx = x - this.companion.getX();
		double dz = z - this.companion.getZ();
		this.faceYaw((float) Math.toDegrees(Math.atan2(-dx, dz)));
	}

	/**
	 * Round-3 spec item 7: dynamic 1.9+ cooldown — the full cycle is
	 * {@code max(5, (int)(20 / ATTACK_SPEED))} ticks and the blow leaves
	 * at {@code ceil(88% of it)}: 11 sword, 16 trident, 18-20 axe,
	 * ~30 mace, 5 bare-handed (attack speed 4.0).
	 */
	public static int strikeDelayFor(ItemStack stack) {
		int cycle = Math.max(5, (int) Math.floor(20.0 / attackSpeedFor(stack)));
		// Round:11 sword, 16 trident, 18-20 axe, 29 mace — and never
		// below the 5-tick unarmed floor.
		return Math.max(5, (int) Math.round(cycle * 0.88D));
	}

	/** Vanilla player attack speed for the held weapon (spec item 7). */
	private static double attackSpeedFor(ItemStack stack) {
		String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
		if (id.equals("mace")) {
			return 0.6;
		}
		if (id.equals("trident")) {
			return 1.1;
		}
		if (id.endsWith("_axe")) {
			return 1.0;
		}
		if (id.endsWith("_sword")) {
			return 1.6;
		}
		if (id.endsWith("_pickaxe")) {
			return 1.2;
		}
		if (id.endsWith("_shovel") || id.endsWith("_hoe")) {
			return 1.0;
		}
		return 4.0;
	}

	/** Round-3 spec item 7: nearest live axe-wielder inside {@code range}. */
	private @Nullable LivingEntity nearestAxeWielder(double range) {
		AABB box = this.companion.getBoundingBox().inflate(range);
		for (Monster monster : this.companion.level().getEntitiesOfClass(
				Monster.class, box,
				m -> m.isAlive() && (Object) m != (Object) this.companion && !m.isPassenger())) {
			String id = BuiltInRegistries.ITEM.getKey(monster.getMainHandItem().getItem()).getPath();
			if (id.endsWith("_axe")) {
				return monster;
			}
		}
		return null;
	}

	/**
	 * Round-3 spec item 7: 1-tick shield-stun swap. When the enemy is
	 * behind a shield, a backpack axe takes the main hand for exactly one
	 * strike — the blow strips the shield (vanilla's 100-tick stun) — and
	 * the original weapon returns on the very next tick.
	 */
	private void beginAxeShieldStun(LivingEntity target, CompanionDebugTracker tracker, int tick) {
		if (this.axeStunSwap || !target.isBlocking()) {
			return;
		}
		int axeSlot = -1;
		for (int slot = 0; slot < CompanionEntity.INVENTORY_SIZE; slot++) {
			if (slot == CompanionEntity.SLOT_MAINHAND) {
				continue;
			}
			String id = BuiltInRegistries.ITEM.getKey(
					this.companion.getInventory().getItem(slot).getItem()).getPath();
			if (id.endsWith("_axe")) {
				axeSlot = slot;
				break;
			}
		}
		if (axeSlot < 0) {
			return;
		}
		this.axeStunSwapSlot = axeSlot;
		this.axeStunSwap = true;
		target.stopUsingItem();
		tracker.record(tick, "attack",
				"axe shield-stun swap — 1 tick (100-tick stun)");
	}

	/** Round-3 spec item 7: returns the displaced weapon after the stun tick. */
	private void finishAxeShieldStun() {
		if (!this.axeStunSwap) {
			return;
		}
		this.axeStunSwap = false;
		int slot = this.axeStunSwapSlot;
		this.axeStunSwapSlot = -1;
		if (slot < 0) {
			return;
		}
		var inventory = this.companion.getInventory();
		ItemStack axe = inventory.getItem(slot);
		ItemStack weapon = inventory.getItem(CompanionEntity.SLOT_MAINHAND);
		inventory.setItem(slot, weapon);
		inventory.setItem(CompanionEntity.SLOT_MAINHAND, axe);
		inventory.setChanged();
	}

	/** Round-3 spec item 7: an ally inside the sweep cluster blocks the sweep. */
	private boolean friendlyProtectedInCluster() {
		AABB box = this.companion.getBoundingBox().inflate(CLUSTER_RADIUS);
		for (LivingEntity entity : this.companion.level().getEntitiesOfClass(LivingEntity.class, box,
				candidate -> candidate.isAlive() && candidate != this.companion)) {
			if ((Object) entity == (Object) this.companion.getTarget()) {
				continue;
			}
			if (entity instanceof CompanionEntity || entity == this.companion.getOwner()) {
				return true;
			}
		}
		return false;
	}

	/** Sets yRot / yHeadRot / yBodyRot in one shot (spec 5A item 2). */
	private void faceYaw(float yaw) {
		this.companion.setYRot(yaw);
		this.companion.setYHeadRot(yaw);
		this.companion.yBodyRot = yaw;
	}

	/**
	 * Multi-threat bisector (spec 5A item 2): collects primed creepers
	 * (swell &gt; 0.65 inside 6.5) and inbound arrows (impact within the
	 * lead window); with 2+ inside the current forward 180&deg; arc the
	 * companion faces the averaged bisector and returns true.
	 */
	private boolean faceMultiThreat() {
		List<Vec3> threats = new ArrayList<>();
		AbstractArrow arrow = this.nearestIncomingArrow();
		if (arrow != null && this.arrowImpactTicks(arrow) <= SHIELD_IMPACT_LEAD_TICKS
				&& arrow.getPierceLevel() <= 0) {
			threats.add(arrow.position());
		}
		AABB blastBox = this.companion.getBoundingBox().inflate(BLAST_SHIELD_RANGE);
		for (Creeper creeper : this.companion.level().getEntitiesOfClass(Creeper.class, blastBox,
				candidate -> candidate.isAlive() && candidate.getSwelling(1.0F) > BLAST_SHIELD_SWELL)) {
			threats.add(creeper.position());
		}
		if (threats.size() < 2) {
			return false;
		}
		double yaw = CombatTactics.bisectorYaw(
				this.companion.getX(), this.companion.getZ(), this.companion.getYRot(), threats);
		if (Double.isNaN(yaw)) {
			return false;
		}
		this.faceYaw((float) yaw);
		return true;
	}

	/**
	 * Proactive golden apple (spec 5B item 9): starts a genuine off-hand
	 * consumption of the first golden / enchanted golden apple found.
	 */
	private boolean tryConsumeGoldenApple(int tick) {
		SimpleContainer inventory = this.companion.getInventory();
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			if (slot == CompanionEntity.SLOT_MAINHAND) {
				continue;
			}
			ItemStack stack = inventory.getItem(slot);
			if (stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE)) {
				if (this.companion.beginConsume(slot)) {
					this.getTracker().record(tick, "heal",
							"golden apple proactive (health < 75%) — consuming");
					return true;
				}
			}
		}
		return false;
	}

	// ------------------------------------------------------------------
	// Ranged bow engagement (spec 5B item 7)
	// ------------------------------------------------------------------

	/**
	 * Runs one ranged tick. Returns true when the ranged stance owns the
	 * tick: a bow or crossbow plus arrows is equipped, no hostile sits
	 * inside the 6.0-block breach and the target has at least one clear
	 * hitbox line — then the companion holds the 10-16 block perimeter
	 * while drawing (20-tick bow draw, vanilla crossbow charge) and fires.
	 *
	 * <p>Phase 6 (spec 6 item 3): before drawing or firing, three
	 * hitbox points of the target (eyes / chest / knees) are raycast
	 * against blocks. When every point is obstructed the companion
	 * slides sideways for a clear shot and finally swaps to melee
	 * instead of shooting into a wall.
	 */
	private boolean tickRanged(LivingEntity target, double distance, double healthRatio,
			CompanionDebugTracker tracker, int tick) {
		if (healthRatio <= CombatTactics.FLEE_HEALTH_RATIO) {
			return false;
		}
		// A hostile inside 6.0 blocks cancels the ranged stance: swap to
		// the best melee weapon and re-enter the normal mode machine.
		// Phase 6 (spec 6 item 5): an AERIAL hostile never cancels it — a
		// hovering Blaze / Ghast / Phantom has no reachable melee hitbox, so
		// the bow stays out even at close quarters.
		LivingEntity breacher = this.nearestHostileWithin(CombatTactics.BOW_MELEE_BREACH);
		boolean aerialBreacher = breacher != null && breacher != target
				&& !breacher.onGround()
				&& breacher.getY() > this.companion.getY() + 3.0;
		if (breacher != null && !aerialBreacher) {
			if (this.isRangedWeapon(this.companion.getMainHandItem())) {
				this.equipBestMelee(tracker, tick, "hostile breached 6.0 — best melee equipped");
			}
			return false;
		}
		if (!this.ensureRangedEquipped(tracker, tick)) {
			return false;
		}
		// Line-of-fire gate (spec 6 item 3): never draw into a wall.
		if (!this.hasLineOfFire(target)) {
			return this.tickRepositionForLineOfFire(target, tracker, tick);
		}
		this.lineOfFireBlockedTicks = 0;
		// Drop a raised shield so the weapon can be drawn. A running
		// crossbow charge or bow draw is left alone.
		if (this.companion.isUsingItem()
				&& this.companion.getUseItem().getItem() instanceof ShieldItem) {
			this.companion.stopUsingItem();
		}
		tracker.setPhase("combat/bow", target.getX(), target.getY(), target.getZ());
		// Perimeter movement: hold 10-16 blocks around the target.
		if (distance > CombatTactics.RANGED_MAX) {
			tracker.setSpeedMode("sprint");
			CompanionSpeeds.setSprinting(this.companion, true);
			this.moveToTarget(target, APPROACH_SPEED);
		} else if (distance < CombatTactics.RANGED_MIN) {
			tracker.setSpeedMode("sprint");
			CompanionSpeeds.setSprinting(this.companion, true);
			Vec3 away = this.awayVector(target);
			BlockPos origin = this.companion.blockPosition();
			BlockPos destination = origin.offset(
					(int) Math.round(away.x * CombatTactics.RANGED_MAX), 0,
					(int) Math.round(away.z * CombatTactics.RANGED_MAX));
			this.companion.getNavigation().moveTo(
					destination.getX(), destination.getY(), destination.getZ(), FLEE_SPEED);
		} else {
			tracker.setSpeedMode("walk");
			CompanionSpeeds.setSprinting(this.companion, false);
			this.companion.getNavigation().stop();
		}
		// Round-2 spec item 5: hold a draw only while the shot exists —
		// past 18 blocks, or after 40 consecutive ticks behind cover,
		// the draw is dropped instead of being carried forever.
		if (this.companion.isUsingItem() && this.isRangedWeapon(this.companion.getUseItem())) {
			if (distance > RANGED_DRAW_MAX_DISTANCE) {
				this.companion.stopUsingItem();
				this.bowDrawStartTick = -1;
				this.drawCoverTicks = 0;
				tracker.record(tick, "bow", "target beyond 18 blocks — draw cancelled");
			} else if (!this.hasLineOfFire(target)) {
				this.drawCoverTicks++;
				if (this.drawCoverTicks > RANGED_DRAW_COVER_TICKS) {
					this.companion.stopUsingItem();
					this.bowDrawStartTick = -1;
					this.drawCoverTicks = 0;
					tracker.record(tick, "bow", "target behind cover 40 ticks — draw cancelled");
				}
			} else {
				this.drawCoverTicks = 0;
			}
		}
		ItemStack held = this.companion.getMainHandItem();
		if (held.getItem() instanceof CrossbowItem crossbow) {
			this.tickCrossbow(crossbow, target, tracker, tick);
			return true;
		}
		// Bow: draw for the full 20 ticks, then fire the real arrow.
		if (!(held.getItem() instanceof BowItem)) {
			return true;
		}
		if (!this.companion.isUsingItem()) {
			this.companion.startUsingItem(InteractionHand.MAIN_HAND);
			this.bowDrawStartTick = tick;
			tracker.record(tick, "bow",
					"drawing bow at " + (Math.round(distance * 10.0) / 10.0) + " blocks");
		} else if (this.companion.getUseItem().getItem() instanceof BowItem
				&& tick - this.bowDrawStartTick >= BowItem.MAX_DRAW_DURATION) {
			// Re-check the line right before the release (spec 6 item 3):
			// the target may have stepped behind cover during the draw.
			if (!this.hasLineOfFire(target)) {
				this.companion.stopUsingItem();
				this.bowDrawStartTick = -1;
				tracker.record(tick, "bow", "target ducked behind cover — draw cancelled");
				return true;
			}
			this.fireArrowAt(target, tracker, tick);
			this.companion.stopUsingItem();
			this.bowDrawStartTick = -1;
		}
		return true;
	}

	/**
	 * Crossbow tick (spec 6 item 3): a genuine vanilla charge —
	 * {@code startUsingItem} drives the pull animation and the item's
	 * {@code onUseTick} loads the arrow into the item's
	 * {@code ChargedProjectiles} component at the charge duration
	 * (Quick Charge shortens it). Only a fully charged crossbow fires,
	 * through the vanilla {@code performShooting} pipeline.
	 */
	private void tickCrossbow(CrossbowItem crossbow, LivingEntity target,
			CompanionDebugTracker tracker, int tick) {
		ItemStack held = this.companion.getMainHandItem();
		if (CrossbowItem.isCharged(held)) {
			// Vanilla release: ARROW_POWER 3.15, uncertainty 1.0, with the
			// target as the aim override (CrossbowItem#releaseUsing).
			crossbow.performShooting(this.companion.level(), this.companion,
					InteractionHand.MAIN_HAND, held, CROSSBOW_ARROW_POWER, 1.0F, target);
			this.companion.stopUsingItem();
			this.bowDrawStartTick = -1;
			tracker.record(tick, "crossbow",
					"charged shot released at " + target.getName().getString());
			return;
		}
		if (!this.companion.isUsingItem()) {
			this.companion.startUsingItem(InteractionHand.MAIN_HAND);
			this.bowDrawStartTick = tick;
			this.drawCoverTicks = 0;
			tracker.record(tick, "crossbow",
					"charging (" + CrossbowItem.getChargeDuration(held, this.companion)
							+ " ticks with Quick Charge)");
			return;
		}
		// Round-2 spec item 5: vanilla CrossbowItem#onUseTick only fills
		// ChargedProjectiles for a PLAYER — a mob would charge forever and
		// never fire. Drive the charge here: once the Quick-Charge-aware
		// duration has elapsed, consume an arrow from the backpack, write
		// the component, then release through the vanilla pipeline.
		int chargeDuration = CrossbowItem.getChargeDuration(held, this.companion);
		if (tick - this.bowDrawStartTick < chargeDuration) {
			return;
		}
		ItemStack loaded = this.consumeCrossbowArrow();
		if (loaded.isEmpty()) {
			this.companion.stopUsingItem();
			this.bowDrawStartTick = -1;
			tracker.record(tick, "crossbow", "no arrow to load — draw dropped");
			return;
		}
		held.set(DataComponents.CHARGED_PROJECTILES,
				ChargedProjectiles.ofNonEmpty(List.of(loaded)));
		// Vanilla release: ARROW_POWER 3.15, uncertainty 1.0, with the
		// target as the aim override (CrossbowItem#releaseUsing).
		crossbow.performShooting(this.companion.level(), this.companion,
				InteractionHand.MAIN_HAND, held, CROSSBOW_ARROW_POWER, 1.0F, target);
		this.companion.stopUsingItem();
		this.bowDrawStartTick = -1;
		this.drawCoverTicks = 0;
		tracker.record(tick, "crossbow",
				"charged shot released at " + target.getName().getString());
	}

	/**
	 * Round-2 spec item 5: pulls a single arrow out of the companion's
	 * backpack for the crossbow charge (the equipment sync treats the
	 * inventory as the source of truth, so shrinking there is enough).
	 */
	private ItemStack consumeCrossbowArrow() {
		for (int slot = 0; slot < CompanionEntity.INVENTORY_SIZE; slot++) {
			ItemStack stack = this.companion.getInventory().getItem(slot);
			if (stack.getItem() instanceof ArrowItem) {
				ItemStack loaded = stack.copy();
				loaded.setCount(1);
				stack.shrink(1);
				return loaded;
			}
		}
		return ItemStack.EMPTY;
	}

	/** True for a bow or a crossbow (spec 6 item 3). */
	private boolean isRangedWeapon(ItemStack stack) {
		return stack.getItem() instanceof BowItem || stack.getItem() instanceof CrossbowItem;
	}

	/**
	 * Multi-point hitbox line of fire (spec 6 item 3): the eyes, chest
	 * and knees of the target are each raycast from the companion's eye.
	 * Returns true when at least one of those points is free of blocks —
	 * that is the shot worth taking.
	 */
	private boolean hasLineOfFire(LivingEntity target) {
		Vec3 eye = this.companion.getEyePosition();
		Level level = this.companion.level();
		for (Vec3 point : lineOfFirePoints(eye, target.getX(), target.getY(),
				target.getZ(), target.getBbHeight())) {
			ClipContext context = new ClipContext(eye, point,
					ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this.companion);
			if (level.clip(context).getType() == HitResult.Type.MISS) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 8b): the multi-point hitbox rays used
	 * for the line-of-fire test — three heights (eyes / chest / feet), each
	 * sampled at the centre plus a 0.45-block margin on BOTH sides
	 * perpendicular to the shot. A grass tuft, a slab lip or a terrain edge
	 * clipping ONE point can no longer report "all hitbox points obstructed".
	 * Returns 9 points (3 heights x 3 lateral offsets).
	 */
	public static List<Vec3> lineOfFirePoints(Vec3 eye, double targetX, double targetY,
			double targetZ, double targetHeight) {
		double[] heights = {0.9, 0.55, 0.2};
		double margin = 0.45;
		double dx = targetX - eye.x;
		double dz = targetZ - eye.z;
		double horizontal = Math.hypot(dx, dz);
		Vec3 side = horizontal < 1.0E-4
				? new Vec3(1.0D, 0.0D, 0.0D)
				: new Vec3(-dz / horizontal, 0.0D, dx / horizontal);
		List<Vec3> points = new ArrayList<>();
		for (double h : heights) {
			Vec3 centre = new Vec3(targetX, targetY + targetHeight * h, targetZ);
			for (double offset : new double[] {0.0D, margin, -margin}) {
				points.add(centre.add(side.x * offset, 0.0D, side.z * offset));
			}
		}
		return points;
	}


	/**
	 * Reposition pass while every hitbox point is obstructed (spec 6
	 * item 3): slide perpendicular to the target for a few seconds to
	 * find a gap, then give up and equip melee — never fire into the
	 * wall.
	 */
	private boolean tickRepositionForLineOfFire(LivingEntity target,
			CompanionDebugTracker tracker, int tick) {
		this.lineOfFireBlockedTicks++;
		tracker.setPhase("combat/reevaluate", target.getX(), target.getY(), target.getZ());
		tracker.setSpeedMode("walk");
		CompanionSpeeds.setSprinting(this.companion, false);
		Vec3 toTarget = target.position().subtract(this.companion.position())
				.multiply(1.0, 0.0, 1.0);
		if (toTarget.lengthSqr() < 1.0E-4) {
			toTarget = new Vec3(0.0, 0.0, 1.0);
		}
		Vec3 side = new Vec3(-toTarget.z, 0.0, toTarget.x).normalize()
				.scale(this.lineOfFireSide);
		if (tick % 40 == 0) {
			this.lineOfFireSide = -this.lineOfFireSide;
		}
		BlockPos destination = this.companion.blockPosition().offset(
				(int) Math.round(side.x * 4.0), 0, (int) Math.round(side.z * 4.0));
		this.companion.getNavigation().moveTo(destination.getX(), destination.getY(),
				destination.getZ(), RING_SPEED);
		this.companion.getLookControl().setLookAt(target.getX(),
				target.getY() + target.getBbHeight() * 0.55, target.getZ(),
				AIM_MAX_YAW_PER_TICK, 30.0F);
		if (this.lineOfFireBlockedTicks >= LINE_OF_FIRE_GIVE_UP_TICKS) {
			this.lineOfFireBlockedTicks = 0;
			this.equipBestMelee(tracker, tick, "line of fire blocked — melee equipped");
			return false;
		}
		if (this.lineOfFireBlockedTicks == 1 || this.lineOfFireBlockedTicks % 20 == 0) {
			tracker.record(tick, "bow",
					"all hitbox points obstructed — repositioning ("
							+ this.lineOfFireBlockedTicks + "/" + LINE_OF_FIRE_GIVE_UP_TICKS + ")");
		}
		return true;
	}

	/**
	 * Swaps a bow (preferred) or a crossbow from the inventory into the
	 * main hand when arrows are available; without arrows the ranged
	 * weapon is parked and melee takes over.
	 */
	private boolean ensureRangedEquipped(CompanionDebugTracker tracker, int tick) {
		ItemStack main = this.companion.getMainHandItem();
		if (this.isRangedWeapon(main)) {
			if (this.hasArrows()) {
				return true;
			}
			this.equipBestMelee(tracker, tick, "no arrows — melee equipped");
			return false;
		}
		SimpleContainer inventory = this.companion.getInventory();
		int rangedSlot = -1;
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			if (inventory.getItem(slot).getItem() instanceof BowItem) {
				rangedSlot = slot;
				break;
			}
		}
		if (rangedSlot < 0) {
			for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
				if (inventory.getItem(slot).getItem() instanceof CrossbowItem) {
					rangedSlot = slot;
					break;
				}
			}
		}
		if (rangedSlot < 0) {
			return false;
		}
		if (!this.hasArrows()) {
			return false;
		}
		ItemStack parked = inventory.getItem(rangedSlot);
		inventory.setItem(CompanionEntity.SLOT_MAINHAND, parked);
		inventory.setItem(rangedSlot, main);
		tracker.record(tick, "bow", parked.getItem() instanceof CrossbowItem
				? "crossbow equipped — ranged stance"
				: "bow equipped — ranged stance");
		return true;
	}

	/** True when any ArrowItem sits in the inventory (any slot). */
	private boolean hasArrows() {
		SimpleContainer inventory = this.companion.getInventory();
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			if (inventory.getItem(slot).getItem() instanceof ArrowItem) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Fires a real {@link AbstractArrow} at full 20-tick draw power
	 * (velocity 3.0) with moving-target lead and the vanilla gravity arc
	 * compensation ({@code +0.05 * t^2}).
	 */
	private void fireArrowAt(LivingEntity target, CompanionDebugTracker tracker, int tick) {
		SimpleContainer inventory = this.companion.getInventory();
		int arrowSlot = -1;
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			if (inventory.getItem(slot).getItem() instanceof ArrowItem) {
				arrowSlot = slot;
				break;
			}
		}
		if (arrowSlot < 0) {
			return;
		}
		ItemStack arrowStack = inventory.getItem(arrowSlot);
		ArrowItem arrowItem = (ArrowItem) arrowStack.getItem();
		Level level = this.companion.level();
		AbstractArrow arrow = arrowItem.createArrow(
				level, arrowStack, this.companion, this.companion.getMainHandItem());
		Vec3 eye = this.companion.getEyePosition();
		Vec3 targetPos = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);
		double distance = eye.distanceTo(targetPos);
		Vec3 leadPerTick = new Vec3(
				target.getX() - target.xo, target.getY() - target.yo, target.getZ() - target.zo);
		Vec3 aim = CombatTactics.predictAimPoint(eye, targetPos, leadPerTick, distance);
		Vec3 direction = aim.subtract(eye);
		if (direction.lengthSqr() < 1.0E-4D) {
			return;
		}
		arrow.setPos(eye.x, eye.y, eye.z);
		arrow.shoot(direction.x, direction.y, direction.z, CombatTactics.ARROW_BASE_SPEED, 0.0F);
		arrow.pickup = AbstractArrow.Pickup.DISALLOWED;
		level.addFreshEntity(arrow);
		level.playSound(null, this.companion.getX(), this.companion.getY(), this.companion.getZ(),
				SoundEvents.ARROW_SHOOT, SoundSource.PLAYERS, 1.0F,
				1.0F / (this.companion.getRandom().nextFloat() * 0.4F + 1.2F));
		arrowStack.shrink(1);
		tracker.record(tick, "bow",
				"fired at " + target.getName().getString()
						+ " (lead " + (Math.round(distance / CombatTactics.ARROW_BASE_SPEED * 10.0) / 10.0)
						+ " ticks)");
	}

	/**
	 * Best-melee swap (spec 5B item 7): Sword &gt; Axe &gt; Pickaxe &gt;
	 * Shovel &gt; Hoe. Parks a bow (or upgrades a weaker weapon) into the
	 * inventory.
	 */
	private void equipBestMelee(CompanionDebugTracker tracker, int tick, String reason) {
		SimpleContainer inventory = this.companion.getInventory();
		int best = -1;
		int bestRank = 0;
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			if (slot == CompanionEntity.SLOT_MAINHAND || slot == CompanionEntity.SLOT_OFFHAND) {
				continue;
			}
			int rank = meleeRank(inventory.getItem(slot));
			if (rank > bestRank) {
				bestRank = rank;
				best = slot;
			}
		}
		ItemStack main = inventory.getItem(CompanionEntity.SLOT_MAINHAND);
		boolean mainIsBow = main.getItem() instanceof BowItem;
		if (!mainIsBow && bestRank <= meleeRank(main)) {
			return;
		}
		int target = best;
		if (target < 0 && mainIsBow) {
			// No weapon found: park the bow in the first empty backpack slot.
			for (int slot = 0; slot < CompanionEntity.BACKPACK_SIZE; slot++) {
				if (inventory.getItem(slot).isEmpty()) {
					target = slot;
					break;
				}
			}
		}
		if (target < 0) {
			return;
		}
		ItemStack parked = inventory.getItem(target);
		inventory.setItem(CompanionEntity.SLOT_MAINHAND, parked);
		inventory.setItem(target, main);
		tracker.record(tick, "bow", reason);
	}

	/**
	 * Weapon tier for the melee swap: Sword 5, Axe 4, Pickaxe 3,
	 * Shovel 2, Hoe 1 (26.4 tools are plain Items — the registry id
	 * carries the tool class).
	 */
	/**
	 * Melee quality of a stack, delegated to the shared {@link GearScoring}
	 * tier table so the combat goal and the auto-equip sweep agree on one
	 * ranking — sword 5, axe 4, mace 3, trident 2, then the tool tier.
	 * Phase 6 (spec 6 items 5 and 6) needs the mace and the trident to
	 * count as real melee weapons, otherwise an armed companion would be
	 * mistaken for an unarmed one and forced into pure kiting.
	 */
	private static int meleeRank(ItemStack stack) {
		return GearScoring.weaponTier(stack);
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
		// Round-3 spec item 7: a sweep is a SWORD technique — never while
		// sprinting, and never through an ally the companion protects.
		if (GearScoring.weaponTier(this.companion.getMainHandItem()) != GearScoring.TIER_SWORD
				|| this.companion.isSprinting()
				|| this.friendlyProtectedInCluster()) {
			return;
		}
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
