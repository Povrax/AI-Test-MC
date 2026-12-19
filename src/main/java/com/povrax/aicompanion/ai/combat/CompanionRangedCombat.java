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
 * Ranged combat and projectile evasion extracted from
 * {@link CompanionCombatGoal} (round-3 split, zero behaviour change):
 * bow/crossbow engagement, trident throws, line-of-fire repositioning
 * and the arrow / fireball matrix dodge.
 */
public class CompanionRangedCombat {
	/** Owning goal: supplies the companion, tracker and shared helpers. */
	private final CompanionCombatGoal host;

	CompanionRangedCombat(CompanionCombatGoal host) {
		this.host = host;
	}

	// --- state fields extracted from CompanionCombatGoal ---
	/** Round-2 spec item 5: consecutive ticks the current draw lost LOS. */
	private int drawCoverTicks = 0;

	private int dodgeCooldown = 0;

	/** Bow draw start tick, -1 when not drawing (spec 5B item 7). */
	private int bowDrawStartTick = -1;

	/** Ticks spent sliding for a clear line of fire (spec 6 item 3). */
	private int lineOfFireBlockedTicks = 0;

	/** Which side of the target the reposition slide hugs (spec 6 item 3). */
	private int lineOfFireSide = 1;

	/** Ticks until the next trident ranged finisher may be thrown. */
	private int tridentThrowCooldown = 0;

	// --- methods extracted from CompanionCombatGoal ---
	/**
	 * Phase 6 (spec 6 item 6): trident ranged finisher. A Loyalty trident
	 * is lobbed at a distant target on a ballistic arc; the projectile is a
	 * genuine {@link ThrownTrident} carrying the trident's own damage, and
	 * the companion keeps its weapon equipped because vanilla's loyalty
	 * return only ever targets a {@code Player} owner.
	 */
	private boolean tryTridentThrow(LivingEntity target, double distance,
			CompanionDebugTracker tracker, int tick) {
		if (this.tridentThrowCooldown > 0 || distance < CompanionCombatGoal.TRIDENT_THROW_MIN
				|| distance > CompanionCombatGoal.TRIDENT_THROW_MAX) {
			return false;
		}
		// Phase 6 polish (spec 1.21.4 items 4 + 9): never telegraph a
		// throw into a live fuse, and never throw while a second hostile
		// sits inside melee reach (the throw locks the main hand).
		if (host.shield.creeperFuseLive(CompanionCombatGoal.CREEPER_DEFENCE_RANGE, CompanionCombatGoal.CREEPER_FUSE_HOT_SWELL)
				|| host.nearestHostileWithin(CompanionCombatGoal.TRIDENT_SAFETY_RANGE) != null) {
			return false;
		}
		ItemStack held = host.companion.getMainHandItem();
		if (!held.is(Items.TRIDENT)) {
			return false;
		}
		// Phase 6 polish (spec 1.21.4 item 9): ANY trident may be thrown —
		// Loyalty brings it back, an unenchanted one is consumed and is
		// later swept up by pickupGroundItems().
		int loyalty = GearScoring.enchantLevel(held, "loyalty");
		if (!host.companion.getSensing().hasLineOfSight(target)) {
			return false;
		}
		Level level = host.companion.level();
		Vec3 eye = host.companion.getEyePosition();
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
			host.companion.getInventory().setChanged();
		}
		level.playSound(null, eye.x, eye.y, eye.z,
				SoundEvents.TRIDENT_THROW.value(), SoundSource.PLAYERS, 1.0F, 1.0F);
		this.tridentThrowCooldown = CompanionCombatGoal.TRIDENT_THROW_COOLDOWN;
		tracker.record(tick, "trident",
				"ranged finisher at " + (Math.round(distance * 10.0) / 10.0)
						+ " blocks (" + (loyalty > 0 ? "Loyalty return" : "consumed — retrievable") + ")");
		return true;
	}

	/**
	 * Phase 6 (spec 6 item 5): strafe out of the flight path of an inbound
	 * fireball with the same lateral matrix treatment arrows get — pick the
	 * safe side perpendicular to the incoming vector and hop into it.
	 */
	private boolean tryDodgeFireball(CompanionDebugTracker tracker, int tick) {
		AABB scan = host.companion.getBoundingBox().inflate(CompanionCombatGoal.FIREBALL_DODGE_RANGE);
		List<Fireball> incoming = host.companion.level().getEntitiesOfClass(
				Fireball.class, scan,
				ball -> ball.isAlive() && ball.getOwner() != host.companion);
		Fireball closest = null;
		double closestDist = Double.MAX_VALUE;
		for (Fireball ball : incoming) {
			Vec3 velocity = ball.getDeltaMovement();
			double horizontal = Math.hypot(velocity.x, velocity.z);
			if (horizontal < 1.0E-4) {
				continue;
			}
			Vec3 toCompanion = host.companion.position().subtract(ball.position());
			double approach = Math.hypot(toCompanion.x, toCompanion.z);
			if (approach < 1.0E-4) {
				continue;
			}
			double dot = (velocity.x * toCompanion.x + velocity.z * toCompanion.z)
					/ (horizontal * approach);
			if (dot < 0.7) {
				continue;
			}
			double dist = ball.distanceToSqr(host.companion);
			if (dist < closestDist) {
				closestDist = dist;
				closest = ball;
			}
		}
		if (closest == null) {
			return false;
		}
		Level level = host.companion.level();
		Vec3 velocity = closest.getDeltaMovement();
		double horizontal = Math.hypot(velocity.x, velocity.z);
		Vec3 forward = new Vec3(velocity.x / horizontal, 0.0, velocity.z / horizontal);
		Vec3 left = new Vec3(-forward.z, 0.0, forward.x).scale(CombatTactics.DODGE_SPEED);
		Vec3 right = new Vec3(forward.z, 0.0, -forward.x).scale(CombatTactics.DODGE_SPEED);
		Vec3 best = null;
		double bestScore = Double.MAX_VALUE;
		for (Vec3 dodge : new Vec3[] {left, right}) {
			if (!isSafeDodgeLanding(level, host.companion.position(), dodge)) {
				continue;
			}
			double score = HazardScanner.scoreArea(level,
					dodgeFeet(host.companion.position(), dodge), 1);
			if (score < bestScore) {
				bestScore = score;
				best = dodge;
			}
		}
		if (best == null) {
			return false;
		}
		double popUp = host.companion.onGround() ? 0.35 : Math.max(
				host.companion.getDeltaMovement().y, 0.0);
		host.companion.setDeltaMovement(best.x, popUp, best.z);
		host.companion.syncMotion();
		tracker.record(tick, "dodge",
				"fireball sidestep " + (best == left ? "left" : "right") + " of "
						+ Math.round(Math.sqrt(closestDist)) + "-block blast");
		return true;
	}

	private boolean tryDodgeArrow(CompanionDebugTracker tracker, int tick) {
		if (this.dodgeCooldown > 0) {
			return false;
		}
		this.dodgeCooldown = CompanionCombatGoal.DODGE_COOLDOWN_TICKS;
		AbstractArrow nearest = this.nearestIncomingArrow();
		if (nearest == null) {
			return false;
		}
		Level level = host.companion.level();
		double nearestDist = nearest.distanceToSqr(host.companion);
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
		double rayBefore = distanceToArrowRay(host.companion.position(), rayOrigin, rayDirection);
		Vec3 best = null;
		double bestScore = Double.MAX_VALUE;
		for (Vec3 dodge : new Vec3[] {left, right}) {
			double rayAfter = distanceToArrowRay(
					host.companion.position().add(dodge.scale(6.0D)), rayOrigin, rayDirection);
			if (rayAfter < rayBefore - 1.0E-3D) {
				continue;
			}
			if (!isSafeDodgeLanding(level, host.companion.position(), dodge)) {
				continue;
			}
			BlockPos feet = dodgeFeet(host.companion.position(), dodge);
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
		double popUp = host.companion.onGround() ? 0.35 : Math.max(host.companion.getDeltaMovement().y, 0.0);
		host.companion.setDeltaMovement(best.x, popUp, best.z);
		host.companion.syncMotion();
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
		Level level = host.companion.level();
		AABB scan = host.companion.getBoundingBox().inflate(10.0);
		AABB dangerZone = host.companion.getBoundingBox().inflate(0.6);
		AbstractArrow nearest = null;
		double nearestDist = Double.MAX_VALUE;
		for (AbstractArrow arrow : level.getEntitiesOfClass(AbstractArrow.class, scan,
				incoming -> incoming.isAlive() && incoming.getOwner() != host.companion)) {
			Vec3 velocity = arrow.getDeltaMovement();
			if (velocity.lengthSqr() < 1.0E-4) {
				continue;
			}
			Vec3 rayEnd = arrow.position().add(velocity.scale(40.0));
			if (dangerZone.clip(arrow.position(), rayEnd).isEmpty()) {
				continue;
			}
			double dist = arrow.distanceToSqr(host.companion);
			if (dist < nearestDist) {
				nearestDist = dist;
				nearest = arrow;
			}
		}
		return nearest;
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 4): the inbound arrow with the
	 * shortest impact time, as long as it lands within
	 * {@code maxImpactTicks}. Shares the ray-clip filter with
	 * {@link #nearestIncomingArrow()} so only shots actually aimed at the
	 * companion count.
	 */
	private @Nullable AbstractArrow nearestIncomingArrowWithin(double maxImpactTicks) {
		Level level = host.companion.level();
		AABB scan = host.companion.getBoundingBox().inflate(10.0);
		AABB dangerZone = host.companion.getBoundingBox().inflate(0.6);
		AbstractArrow best = null;
		double bestImpact = maxImpactTicks;
		for (AbstractArrow candidate : level.getEntitiesOfClass(AbstractArrow.class, scan,
				incoming -> incoming.isAlive() && incoming.getOwner() != host.companion)) {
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
		return arrow.position().distanceTo(host.companion.position()) / speed;
	}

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
		LivingEntity breacher = host.nearestHostileWithin(CombatTactics.BOW_MELEE_BREACH);
		boolean aerialBreacher = breacher != null && breacher != target
				&& !breacher.onGround()
				&& breacher.getY() > host.companion.getY() + 3.0;
		if (breacher != null && !aerialBreacher) {
			if (this.isRangedWeapon(host.companion.getMainHandItem())) {
				host.equipBestMelee(tracker, tick, "hostile breached 6.0 — best melee equipped");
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
		if (host.companion.isUsingItem()
				&& host.companion.getUseItem().getItem() instanceof ShieldItem) {
			host.companion.stopUsingItem();
		}
		tracker.setPhase("combat/bow", target.getX(), target.getY(), target.getZ());
		// Perimeter movement: hold 10-16 blocks around the target.
		if (distance > CombatTactics.RANGED_MAX) {
			tracker.setSpeedMode("sprint");
			CompanionSpeeds.setSprinting(host.companion, true);
			host.moveToTarget(target, CompanionCombatGoal.APPROACH_SPEED);
		} else if (distance < CombatTactics.RANGED_MIN) {
			tracker.setSpeedMode("sprint");
			CompanionSpeeds.setSprinting(host.companion, true);
			Vec3 away = host.awayVector(target);
			BlockPos origin = host.companion.blockPosition();
			BlockPos destination = origin.offset(
					(int) Math.round(away.x * CombatTactics.RANGED_MAX), 0,
					(int) Math.round(away.z * CombatTactics.RANGED_MAX));
			host.companion.getNavigation().moveTo(
					destination.getX(), destination.getY(), destination.getZ(), CompanionCombatGoal.FLEE_SPEED);
		} else {
			tracker.setSpeedMode("walk");
			CompanionSpeeds.setSprinting(host.companion, false);
			host.companion.getNavigation().stop();
		}
		// Round-2 spec item 5: hold a draw only while the shot exists —
		// past 18 blocks, or after 40 consecutive ticks behind cover,
		// the draw is dropped instead of being carried forever.
		if (host.companion.isUsingItem() && this.isRangedWeapon(host.companion.getUseItem())) {
			if (distance > CompanionCombatGoal.RANGED_DRAW_MAX_DISTANCE) {
				host.companion.stopUsingItem();
				this.bowDrawStartTick = -1;
				this.drawCoverTicks = 0;
				tracker.record(tick, "bow", "target beyond 18 blocks — draw cancelled");
			} else if (!this.hasLineOfFire(target)) {
				this.drawCoverTicks++;
				if (this.drawCoverTicks > CompanionCombatGoal.RANGED_DRAW_COVER_TICKS) {
					host.companion.stopUsingItem();
					this.bowDrawStartTick = -1;
					this.drawCoverTicks = 0;
					tracker.record(tick, "bow", "target behind cover 40 ticks — draw cancelled");
				}
			} else {
				this.drawCoverTicks = 0;
			}
		}
		ItemStack held = host.companion.getMainHandItem();
		if (held.getItem() instanceof CrossbowItem crossbow) {
			this.tickCrossbow(crossbow, target, tracker, tick);
			return true;
		}
		// Bow: draw for the full 20 ticks, then fire the real arrow.
		if (!(held.getItem() instanceof BowItem)) {
			return true;
		}
		if (!host.companion.isUsingItem()) {
			host.companion.startUsingItem(InteractionHand.MAIN_HAND);
			this.bowDrawStartTick = tick;
			tracker.record(tick, "bow",
					"drawing bow at " + (Math.round(distance * 10.0) / 10.0) + " blocks");
		} else if (host.companion.getUseItem().getItem() instanceof BowItem
				&& tick - this.bowDrawStartTick >= BowItem.MAX_DRAW_DURATION) {
			// Re-check the line right before the release (spec 6 item 3):
			// the target may have stepped behind cover during the draw.
			if (!this.hasLineOfFire(target)) {
				host.companion.stopUsingItem();
				this.bowDrawStartTick = -1;
				tracker.record(tick, "bow", "target ducked behind cover — draw cancelled");
				return true;
			}
			this.fireArrowAt(target, tracker, tick);
			host.companion.stopUsingItem();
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
		ItemStack held = host.companion.getMainHandItem();
		if (CrossbowItem.isCharged(held)) {
			// Vanilla release: ARROW_POWER 3.15, uncertainty 1.0, with the
			// target as the aim override (CrossbowItem#releaseUsing).
			crossbow.performShooting(host.companion.level(), host.companion,
					InteractionHand.MAIN_HAND, held, CompanionCombatGoal.CROSSBOW_ARROW_POWER, 1.0F, target);
			host.companion.stopUsingItem();
			this.bowDrawStartTick = -1;
			tracker.record(tick, "crossbow",
					"charged shot released at " + target.getName().getString());
			return;
		}
		if (!host.companion.isUsingItem()) {
			host.companion.startUsingItem(InteractionHand.MAIN_HAND);
			this.bowDrawStartTick = tick;
			this.drawCoverTicks = 0;
			tracker.record(tick, "crossbow",
					"charging (" + CrossbowItem.getChargeDuration(held, host.companion)
							+ " ticks with Quick Charge)");
			return;
		}
		// Round-2 spec item 5: vanilla CrossbowItem#onUseTick only fills
		// ChargedProjectiles for a PLAYER — a mob would charge forever and
		// never fire. Drive the charge here: once the Quick-Charge-aware
		// duration has elapsed, consume an arrow from the backpack, write
		// the component, then release through the vanilla pipeline.
		int chargeDuration = CrossbowItem.getChargeDuration(held, host.companion);
		if (tick - this.bowDrawStartTick < chargeDuration) {
			return;
		}
		ItemStack loaded = this.consumeCrossbowArrow();
		if (loaded.isEmpty()) {
			host.companion.stopUsingItem();
			this.bowDrawStartTick = -1;
			tracker.record(tick, "crossbow", "no arrow to load — draw dropped");
			return;
		}
		held.set(DataComponents.CHARGED_PROJECTILES,
				ChargedProjectiles.ofNonEmpty(List.of(loaded)));
		// Vanilla release: ARROW_POWER 3.15, uncertainty 1.0, with the
		// target as the aim override (CrossbowItem#releaseUsing).
		crossbow.performShooting(host.companion.level(), host.companion,
				InteractionHand.MAIN_HAND, held, CompanionCombatGoal.CROSSBOW_ARROW_POWER, 1.0F, target);
		host.companion.stopUsingItem();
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
			ItemStack stack = host.companion.getInventory().getItem(slot);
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
		Vec3 eye = host.companion.getEyePosition();
		Level level = host.companion.level();
		for (Vec3 point : lineOfFirePoints(eye, target.getX(), target.getY(),
				target.getZ(), target.getBbHeight())) {
			ClipContext context = new ClipContext(eye, point,
					ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, host.companion);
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
		CompanionSpeeds.setSprinting(host.companion, false);
		Vec3 toTarget = target.position().subtract(host.companion.position())
				.multiply(1.0, 0.0, 1.0);
		if (toTarget.lengthSqr() < 1.0E-4) {
			toTarget = new Vec3(0.0, 0.0, 1.0);
		}
		Vec3 side = new Vec3(-toTarget.z, 0.0, toTarget.x).normalize()
				.scale(this.lineOfFireSide);
		if (tick % 40 == 0) {
			this.lineOfFireSide = -this.lineOfFireSide;
		}
		BlockPos destination = host.companion.blockPosition().offset(
				(int) Math.round(side.x * 4.0), 0, (int) Math.round(side.z * 4.0));
		host.companion.getNavigation().moveTo(destination.getX(), destination.getY(),
				destination.getZ(), CompanionCombatGoal.RING_SPEED);
		host.companion.getLookControl().setLookAt(target.getX(),
				target.getY() + target.getBbHeight() * 0.55, target.getZ(),
				CompanionCombatGoal.AIM_MAX_YAW_PER_TICK, 30.0F);
		if (this.lineOfFireBlockedTicks >= CompanionCombatGoal.LINE_OF_FIRE_GIVE_UP_TICKS) {
			this.lineOfFireBlockedTicks = 0;
			host.equipBestMelee(tracker, tick, "line of fire blocked — melee equipped");
			return false;
		}
		if (this.lineOfFireBlockedTicks == 1 || this.lineOfFireBlockedTicks % 20 == 0) {
			tracker.record(tick, "bow",
					"all hitbox points obstructed — repositioning ("
							+ this.lineOfFireBlockedTicks + "/" + CompanionCombatGoal.LINE_OF_FIRE_GIVE_UP_TICKS + ")");
		}
		return true;
	}

	/**
	 * Swaps a bow (preferred) or a crossbow from the inventory into the
	 * main hand when arrows are available; without arrows the ranged
	 * weapon is parked and melee takes over.
	 */
	private boolean ensureRangedEquipped(CompanionDebugTracker tracker, int tick) {
		ItemStack main = host.companion.getMainHandItem();
		if (this.isRangedWeapon(main)) {
			if (this.hasArrows()) {
				return true;
			}
			host.equipBestMelee(tracker, tick, "no arrows — melee equipped");
			return false;
		}
		SimpleContainer inventory = host.companion.getInventory();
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
		SimpleContainer inventory = host.companion.getInventory();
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
		SimpleContainer inventory = host.companion.getInventory();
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
		Level level = host.companion.level();
		AbstractArrow arrow = arrowItem.createArrow(
				level, arrowStack, host.companion, host.companion.getMainHandItem());
		Vec3 eye = host.companion.getEyePosition();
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
		level.playSound(null, host.companion.getX(), host.companion.getY(), host.companion.getZ(),
				SoundEvents.ARROW_SHOOT, SoundSource.PLAYERS, 1.0F,
				1.0F / (host.companion.getRandom().nextFloat() * 0.4F + 1.2F));
		arrowStack.shrink(1);
		tracker.record(tick, "bow",
				"fired at " + target.getName().getString()
						+ " (lead " + (Math.round(distance / CombatTactics.ARROW_BASE_SPEED * 10.0) / 10.0)
						+ " ticks)");
	}

	/**
	 * Nearest archer actively drawing a bow/crossbow within
	 * {@value #ARCHER_AWARENESS_RANGE} blocks (spec 3B item 6): skeletons,
	 * strays, boggeds and pillagers mid-draw keep the companion strafing.
	 */
	private @Nullable LivingEntity nearestDrawingArcher(double radius) {
		AABB box = host.companion.getBoundingBox().inflate(radius);
		LivingEntity nearest = null;
		double nearestDistance = radius * radius;
		for (LivingEntity entity : host.companion.level().getEntitiesOfClass(LivingEntity.class, box,
				candidate -> candidate.isAlive() && candidate != host.companion
						&& candidate.isUsingItem()
						&& (candidate.getUseItem().getItem() instanceof BowItem
								|| candidate.getUseItem().getItem() instanceof CrossbowItem))) {
			double distance = host.companion.distanceToSqr(entity);
			if (distance <= nearestDistance) {
				nearestDistance = distance;
				nearest = entity;
			}
		}
		return nearest;
	}
}
