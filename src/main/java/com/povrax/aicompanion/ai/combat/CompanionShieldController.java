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
 * Shield, blast and axe defense extracted from
 * {@link CompanionCombatGoal} (round-3 split, zero behaviour change):
 * creeper fuse shielding, blast/arrow shield raises, enderman blocks and
 * the 1-tick backpack-axe shield-stun swap.
 */
public class CompanionShieldController {
	/** Owning goal: supplies the companion, tracker and shared helpers. */
	private final CompanionCombatGoal host;

	CompanionShieldController(CompanionCombatGoal host) {
		this.host = host;
	}

	// --- state fields extracted from CompanionCombatGoal ---
	/** Latched while a creeper fuse inside the defence range is still live. */
	private boolean creeperDefenceHold = false;

	/** Round-3 spec item 7: a backpack axe swapped into the main hand for one shield-stun tick. */
	private boolean axeStunSwap = false;

	private int axeStunSwapSlot = -1;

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

	/** Tick until which the shield holds after an arrow passes (spec 5A item 2). */
	private int arrowHoldUntil = -1000;

	// --- methods extracted from CompanionCombatGoal ---
	/**
	 * Phase 6 polish (spec 1.21.4 item 4): true while any live Creeper
	 * inside {@code radius} still burns a fuse at or above {@code minSwell}
	 * (or is already ignited). {@code minSwell == 0.0F} asks the stricter
	 * "every fuse fully out" question used to release the shield hold.
	 */
	private boolean creeperFuseLive(double radius, float minSwell) {
		AABB box = host.companion.getBoundingBox().inflate(radius);
		double maxDistSqr = radius * radius;
		for (Creeper creeper : host.companion.level().getEntitiesOfClass(Creeper.class, box,
				candidate -> candidate.isAlive()
						&& host.companion.distanceToSqr(candidate) <= maxDistSqr)) {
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
		AABB box = host.companion.getBoundingBox().inflate(CompanionCombatGoal.CREEPER_DEFENCE_RANGE);
		double maxDistSqr = CompanionCombatGoal.CREEPER_DEFENCE_RANGE * CompanionCombatGoal.CREEPER_DEFENCE_RANGE;
		List<Vec3> threats = new ArrayList<>();
		Creeper hottest = null;
		double hottestSwell = -1.0F;
		for (Creeper creeper : host.companion.level().getEntitiesOfClass(Creeper.class, box,
				candidate -> candidate.isAlive()
						&& host.companion.distanceToSqr(candidate) <= maxDistSqr
						&& (candidate.isIgnited()
								|| candidate.getSwelling(1.0F) > CompanionCombatGoal.CREEPER_FUSE_HOT_SWELL))) {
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
				host.companion.getX(), host.companion.getZ(), host.companion.getYRot(), threats);
		if (Double.isNaN(yaw) && hottest != null) {
			host.faceToward(hottest.getX(), hottest.getZ());
			return;
		}
		host.faceYaw((float) yaw);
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
		if (host.companion.isConsuming()) {
			// Round-3 spec item 7: an armed creeper or an arrow 6 ticks
			// out outranks the snack — drop it and raise instead.
			AbstractArrow incoming = host.ranged.nearestIncomingArrow();
			boolean urgent = this.creeperFuseLive(CompanionCombatGoal.CREEPER_DEFENCE_RANGE, CompanionCombatGoal.CREEPER_FUSE_HOT_SWELL)
					|| (incoming != null && host.ranged.arrowImpactTicks(incoming) <= 6.0D);
			if (!urgent) {
				return;
			}
			host.companion.stopUsingItem();
		}
		// Round-3 spec item 7: an axe inside 3.6 blocks disables the
		// shield for 100 ticks on contact — never present it there.
		if (this.nearestAxeWielder(CompanionCombatGoal.AXE_SHIELD_STUN_RANGE) != null) {
			if (host.companion.isUsingItem()) {
				host.companion.stopUsingItem();
			}
			return;
		}
		if (host.companion.isUsingItem() && host.ranged.isRangedWeapon(host.companion.getUseItem())) {
			return;
		}
		CompanionDebugTracker tracker = host.getTracker();
		int tick = host.companion.tickCount;

		// Phase 6 polish (spec 1.21.4 item 4): strict Creeper defence.
		// The latch closes on the first hot fuse (swell > 0.15 or ignited)
		// and only opens again once EVERY nearby fuse is back at swell == 0,
		// so the shield never blinks out during the last ticks of the fuse.
		boolean fuseHot = this.creeperFuseLive(CompanionCombatGoal.CREEPER_DEFENCE_RANGE, CompanionCombatGoal.CREEPER_FUSE_HOT_SWELL);
		if (fuseHot) {
			this.creeperDefenceHold = true;
		} else if (!this.creeperFuseLive(CompanionCombatGoal.CREEPER_DEFENCE_RANGE, 0.0F)) {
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
		AbstractArrow urgent = host.ranged.nearestIncomingArrowWithin(CompanionCombatGoal.URGENT_ARROW_IMPACT_TICKS);
		if (urgent != null) {
			this.shieldCooldownTicks = 0;
			this.arrowHoldUntil = Math.max(this.arrowHoldUntil, tick + CompanionCombatGoal.ARROW_HOLD_TICKS);
			host.faceToward(urgent.getX(), urgent.getZ());
		}

		InteractionHand hand = this.shieldHand();
		if (hand == null) {
			if (host.companion.isUsingItem()) {
				host.companion.stopUsingItem();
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
		int hurt = host.companion.hurtTime;
		if (hurt > 0 && this.lastHurtTime == 0) {
			this.enemyStrikeTimer = CompanionCombatGoal.ENEMY_STRIKE_INTERVAL_TICKS;
			if (host.companion.isBlocking()) {
				this.shieldCooldownTicks = CompanionCombatGoal.SHIELD_COUNTER_WINDOW_TICKS;
				tracker.record(tick, "shield",
						"blocked a blow — counter window (" + CompanionCombatGoal.SHIELD_COUNTER_WINDOW_TICKS + " ticks)");
			}
		}
		this.lastHurtTime = hurt;

		// Creeper blast just cleared (fled / expired / died): deflected —
		// take the counter window before re-raising.
		boolean blastWants = this.blastShieldWants();
		if (!blastWants && this.lastBlastShielding) {
			this.shieldCooldownTicks = CompanionCombatGoal.SHIELD_COUNTER_WINDOW_TICKS;
			tracker.record(tick, "shield",
					"blast deflected — counter window (" + CompanionCombatGoal.SHIELD_COUNTER_WINDOW_TICKS + " ticks)");
		}
		this.lastBlastShielding = blastWants;

		// Arrow pass/strike (spec 5A item 2): the OLD counter-window drop is
		// gone — once an arrow reaches the shield (impact <= 1) and then
		// passes or vanishes (impact > 1), the shield holds for 6 more
		// ticks so the next arrow of the volley is still covered.
		AbstractArrow arrow = host.ranged.nearestIncomingArrow();
		double impact = arrow == null ? Double.MAX_VALUE : host.ranged.arrowImpactTicks(arrow);
		if (this.lastArrowImpact <= 1.0 && impact > 1.0) {
			if (host.companion.isBlocking()) {
				// Round-3 spec item 5: the shield DEFLECTED the shot — drop
				// it immediately and rush the archer through the counter
				// window instead of hiding behind the shield.
				this.shieldCooldownTicks = CompanionCombatGoal.SHIELD_COUNTER_WINDOW_TICKS;
				this.arrowHoldUntil = -1000;
				tracker.record(tick, "shield",
						"arrow deflected — shield down, rushing");
			} else {
				this.arrowHoldUntil = tick + CompanionCombatGoal.ARROW_HOLD_TICKS;
				tracker.record(tick, "shield",
						"arrow passed — shield held (" + CompanionCombatGoal.ARROW_HOLD_TICKS + " ticks)");
			}
		}
		this.lastArrowImpact = impact;

		// Phase 6 polish (spec 1.21.4 item 4): an armed Creeper inside
		// 5.5 blocks strictly forbids a shield drop — raise and hold until
		// every nearby fuse reaches swell == 0.
		if (armedCreeper) {
			this.raiseShield(hand, tracker, tick,
					"armed creeper within " + CompanionCombatGoal.CREEPER_DEFENCE_RANGE + " — shield held");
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
			if (host.companion.isUsingItem()) {
				host.companion.stopUsingItem();
			}
			return;
		}

		// Raise conditions (spec 3B item 6 + 5A item 2), synchronized with
		// the enemy's attack cycle (spec 4A item 5).
		// Round-3 spec item 5: a piercing arrow passes straight through
		// the shield — never raise for it, the matrix dodge handles it.
		if (arrow != null && impact <= CompanionCombatGoal.SHIELD_IMPACT_LEAD_TICKS
				&& arrow.getPierceLevel() <= 0) {
			// Face the incoming arrow (atan2 yaw) so the vanilla 180°
			// blocking hemisphere covers the shot (spec 5A item 2).
			host.faceToward(arrow.getX(), arrow.getZ());
			this.raiseShield(hand, tracker, tick, "arrow inbound — shield up");
			return;
		}
		if (tick <= this.arrowHoldUntil) {
			this.raiseShield(hand, tracker, tick, "arrow passed — shield held");
			return;
		}
		if (blastWants) {
			// Face the primed creeper while the shield is up (spec 5A item 2).
			Creeper threatCreeper = host.nearestCreeper(CompanionCombatGoal.BLAST_SHIELD_RANGE);
			if (threatCreeper != null) {
				host.faceToward(threatCreeper.getX(), threatCreeper.getZ());
			}
			this.raiseShield(hand, tracker, tick, "creeper blast — shield up");
			return;
		}
		// Round-2 spec item 6: an Enderman's lunge is faster than the
		// strike timer can catch, so block its melee directly inside 3.2
		// blocks instead of waiting for the rhythm gate.
		LivingEntity enderman = this.nearestEndermanWithin(CompanionCombatGoal.ENDERMAN_SHIELD_RANGE);
		if (enderman != null) {
			host.faceToward(enderman.getX(), enderman.getZ());
			this.raiseShield(hand, tracker, tick, "enderman melee — shield up");
			return;
		}
		LivingEntity melee = host.nearestHostileWithin(CompanionCombatGoal.MELEE_SHIELD_RANGE);
		if (melee != null && shieldRaiseReady(this.enemyStrikeTimer, this.shieldCooldownTicks)) {
			this.raiseShield(hand, tracker, tick, "enemy strike imminent — shield up");
			return;
		}
		if (host.companion.isUsingItem()) {
			host.companion.stopUsingItem();
			tracker.record(tick, "shield", "threat cleared — shield down");
		}
	}

	/**
	 * Round-2 spec item 6: nearest Enderman inside {@code radius}, whether
	 * it is currently hunting us or not — neutral endermen still swing.
	 */
	private @Nullable Enderman nearestEndermanWithin(double radius) {
		AABB box = host.companion.getBoundingBox().inflate(radius);
		Enderman nearest = null;
		double nearestDistance = radius * radius;
		for (Enderman enderman : host.companion.level().getEntitiesOfClass(Enderman.class, box,
				entity -> entity.isAlive())) {
			double distance = host.companion.distanceToSqr(enderman);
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
		Creeper creeper = host.nearestCreeper(CompanionCombatGoal.BLAST_SHIELD_RANGE);
		if (creeper == null) {
			return false;
		}
		float swell = creeper.getSwelling(1.0F);
		if (swell <= CompanionCombatGoal.BLAST_SHIELD_SWELL) {
			return false;
		}
		// Phase 6 (spec 6 item 5): sitting inside the creeper's real
		// explosion radius while the fuse burns means there is no distance
		// left to buy — raise immediately instead of waiting for the
		// escape calculation to rule the run out.
		if (host.companion.distanceTo(creeper) <= CombatTactics.CREEPER_BLAST_RADIUS) {
			return true;
		}
		return !CombatTactics.blastEscapeClears(host.companion.distanceTo(creeper), swell);
	}

	/**
	 * Rhythm gate (spec 4A item 5): the shield may rise only outside the
	 * post-block counter window and when the melee enemy's next strike
	 * lands within {@value #ENEMY_STRIKE_LEAD_TICKS} ticks.
	 */
	public static boolean shieldRaiseReady(int enemyStrikeIn, int counterWindowLeft) {
		return counterWindowLeft <= 0 && enemyStrikeIn <= CompanionCombatGoal.ENEMY_STRIKE_LEAD_TICKS;
	}

	/** Hand holding a usable shield, or null (spec 3B item 6: OFFHAND or MAINHAND). */
	private @Nullable InteractionHand shieldHand() {
		if (host.companion.getItemInHand(InteractionHand.OFF_HAND).getItem() instanceof ShieldItem) {
			return InteractionHand.OFF_HAND;
		}
		if (host.companion.getItemInHand(InteractionHand.MAIN_HAND).getItem() instanceof ShieldItem) {
			return InteractionHand.MAIN_HAND;
		}
		return null;
	}

	private void raiseShield(InteractionHand hand, CompanionDebugTracker tracker, int tick, String reason) {
		if (!host.companion.isUsingItem()) {
			host.companion.startUsingItem(hand);
			tracker.record(tick, "shield", reason);
		}
	}

	/** Round-3 spec item 7: nearest live axe-wielder inside {@code range}. */
	private @Nullable LivingEntity nearestAxeWielder(double range) {
		AABB box = host.companion.getBoundingBox().inflate(range);
		for (Monster monster : host.companion.level().getEntitiesOfClass(
				Monster.class, box,
				m -> m.isAlive() && (Object) m != (Object) host.companion && !m.isPassenger())) {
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
					host.companion.getInventory().getItem(slot).getItem()).getPath();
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
		var inventory = host.companion.getInventory();
		ItemStack axe = inventory.getItem(slot);
		ItemStack weapon = inventory.getItem(CompanionEntity.SLOT_MAINHAND);
		inventory.setItem(slot, weapon);
		inventory.setItem(CompanionEntity.SLOT_MAINHAND, axe);
		inventory.setChanged();
	}

	/**
	 * Multi-threat bisector (spec 5A item 2): collects primed creepers
	 * (swell &gt; 0.65 inside 6.5) and inbound arrows (impact within the
	 * lead window); with 2+ inside the current forward 180&deg; arc the
	 * companion faces the averaged bisector and returns true.
	 */
	private boolean faceMultiThreat() {
		List<Vec3> threats = new ArrayList<>();
		AbstractArrow arrow = host.ranged.nearestIncomingArrow();
		if (arrow != null && host.ranged.arrowImpactTicks(arrow) <= CompanionCombatGoal.SHIELD_IMPACT_LEAD_TICKS
				&& arrow.getPierceLevel() <= 0) {
			threats.add(arrow.position());
		}
		AABB blastBox = host.companion.getBoundingBox().inflate(CompanionCombatGoal.BLAST_SHIELD_RANGE);
		for (Creeper creeper : host.companion.level().getEntitiesOfClass(Creeper.class, blastBox,
				candidate -> candidate.isAlive() && candidate.getSwelling(1.0F) > CompanionCombatGoal.BLAST_SHIELD_SWELL)) {
			threats.add(creeper.position());
		}
		if (threats.size() < 2) {
			return false;
		}
		double yaw = CombatTactics.bisectorYaw(
				host.companion.getX(), host.companion.getZ(), host.companion.getYRot(), threats);
		if (Double.isNaN(yaw)) {
			return false;
		}
		host.faceYaw((float) yaw);
		return true;
	}
}
