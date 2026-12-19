package com.povrax.aicompanion.ai.locomotion;

import java.util.ArrayDeque;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.ai.combat.CompanionCombatGoal;
import com.povrax.aicompanion.ai.cookie.CookieFetchGoal;
import com.povrax.aicompanion.ai.cookie.TestCookie;
import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.ai.equipment.GearScoring;
import com.povrax.aicompanion.ai.follow.CompanionFollowGoal;
import com.povrax.aicompanion.ai.follow.CompanionTemptGoal;
import com.povrax.aicompanion.ai.follow.StanceStrollGoal;
import com.povrax.aicompanion.ai.locomotion.CompanionLocomotion;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.ai.locomotion.ParkourRoute;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.inventory.CompanionMenu;
import com.povrax.aicompanion.registry.ModEntities;

import net.fabricmc.fabric.api.menu.v1.ExtendedMenuProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.AnimationState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import com.povrax.aicompanion.network.CompanionNetwork;

import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.target.OwnerHurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.OwnerHurtTargetGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.SitWhenOrderedToGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Elytra flight and breadcrumb trail extracted from
 * {@link CompanionEntity} (round-3 split, zero behaviour change):
 * glide steering, touchdown flares, firework boosts and the prune
 * logic the GameTest drives reflectively.
 */
public class CompanionElytraController {
	/** Owning entity: the shared CompanionEntity state lives there. */
	private final CompanionEntity host;

	public CompanionElytraController(CompanionEntity host) {
		this.host = host;
	}

	// --- state fields extracted from CompanionEntity ---
	/**
	 * Phase 6 (spec 6 item 2): the AUTO-EQUIP sweep. While enabled and not
	 * locked in a fight the companion continuously re-evaluates the whole
	 * inventory and wears the objectively best gear it owns (vanilla
	 * attribute stats + enchantment scoring). Skipped while combat is
	 * running so it can never fight the combat goal over the main hand.
	 */
	/** Ticks left until the next firework boost while gliding (spec 6 item 7c). */
	private int elytraRocketCooldown = 0;

	/** Phase 6 polish (spec 1.21.4 item 10b): owner airborne breadcrumb trail. */
	private final ArrayDeque<Vec3> elytraTrail = new ArrayDeque<>();

	/** Tick counter that spaces the breadcrumb samples every 5 ticks. */
	private int elytraTrailTick = 0;

	// --- methods extracted from CompanionEntity ---
	/**
	 * Phase 6 (spec 6 item 7c): air travel with the owner. While the owner
	 * {@code isFallFlying()} and the companion wears a usable Elytra in the
	 * chest slot, it deploys its own glider, burns a Firework Rocket from
	 * the backpack every couple of seconds to keep up, and drops back to
	 * normal physics the moment the owner touches down.
	 */
	public void tickElytraFollow() {
		LivingEntity owner = host.getOwner();
		boolean ownerGliding = owner != null && owner.isFallFlying();
		if (!ownerGliding) {
			this.elytraTrail.clear();
			if (host.isFallFlying()) {
				host.stopFallFlying();
				this.elytraRocketCooldown = 0;
				host.debugTracker.record(host.tickCount, "elytra",
						"owner landed — glider stowed");
			}
			return;
		}
		// A seated or STAY-ordered companion never takes to the air.
		if (host.isOrderedToSit() || host.isMovementLocked()) {
			return;
		}
		ItemStack chest = host.getItemBySlot(EquipmentSlot.CHEST);
		if (!LivingEntity.canGlideUsing(chest, EquipmentSlot.CHEST)) {
			return;
		}
		if (!host.isFallFlying()) {
			// Launch only once airborne: deploying from the floor would
			// just trip the glider straight back down.
			if (host.onGround()) {
				return;
			}
			this.elytraTrail.clear();
			host.applySharedFlag(7, true); // Entity.FLAG_FALL_FLYING
			this.elytraRocketCooldown = 20;
			host.debugTracker.record(host.tickCount, "elytra",
					"elytra deployed — following the owner in the air");
			return;
		}
		// Phase 6 polish (spec 1.21.4 item 10b): safe elytra trail — drop an
		// owner breadcrumb every 5 ticks, steer toward the trail inside a
		// 96-block awareness window, and flare before touchdown whenever a
		// 6-block forward raycast finds terrain so the glide never converts
		// its kinetic energy into a wall crash.
		this.recordElytraBreadcrumb(owner);
		this.steerElytraTrail(owner);
		this.flareBeforeTouchdown();
		if (this.elytraRocketCooldown > 0) {
			this.elytraRocketCooldown--;
			return;
		}
		this.boostWithFirework("firework boost");
	}

	/** Records the owner's airborne position every 5 ticks (spec item 10b). */
	private void recordElytraBreadcrumb(LivingEntity owner) {
		if (this.elytraTrailTick++ % CompanionEntity.ELYTRA_TRAIL_INTERVAL_TICKS != 0) {
			this.pruneElytraTrail(owner);
			return;
		}
		this.elytraTrail.addLast(owner.position());
		while (this.elytraTrail.size() > CompanionEntity.ELYTRA_TRAIL_MAX_POINTS) {
			this.elytraTrail.removeFirst();
		}
		this.pruneElytraTrail(owner);
	}

	/**
	 * Round-2 spec item 10: breadcrumbs within {@value #ELYTRA_PRUNE_DISTANCE}
	 * blocks of the body, and any point sitting behind the owner as seen
	 * from here, are dropped. Stale waypoints are exactly what fed the old
	 * Mevlana spin — the glide may only ever steer at live trail.
	 */
	private void pruneElytraTrail(LivingEntity owner) {
		if (this.elytraTrail.isEmpty()) {
			return;
		}
		Vec3 ownerPos = owner.position();
		double ownerToCompanionX = host.getX() - ownerPos.x;
		double ownerToCompanionZ = host.getZ() - ownerPos.z;
		var iterator = this.elytraTrail.iterator();
		while (iterator.hasNext()) {
			Vec3 point = iterator.next();
			double dx = point.x - host.getX();
			double dy = point.y - host.getY();
			double dz = point.z - host.getZ();
			boolean nearBody = dx * dx + dy * dy + dz * dz
					< CompanionEntity.ELYTRA_PRUNE_DISTANCE * CompanionEntity.ELYTRA_PRUNE_DISTANCE;
			boolean behindOwner = (point.x - ownerPos.x) * ownerToCompanionX
					+ (point.z - ownerPos.z) * ownerToCompanionZ < 0.0D;
			if (nearBody || behindOwner) {
				iterator.remove();
			}
		}
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 10b): steer the glide toward the
	 * nearest breadcrumb of the owner's path (96-block awareness). Elytra
	 * physics reads {@code getLookAngle()} / {@code getXRot()} every tick,
	 * so turning the body IS the steering.
	 */
	private void steerElytraTrail(LivingEntity owner) {
		Vec3 waypoint = null;
		double best = CompanionEntity.ELYTRA_TRAIL_RANGE * CompanionEntity.ELYTRA_TRAIL_RANGE;
		for (Vec3 point : this.elytraTrail) {
			double dx = point.x - host.getX();
			double dy = point.y - host.getY();
			double dz = point.z - host.getZ();
			double distSqr = dx * dx + dy * dy + dz * dz;
			if (distSqr <= best) {
				best = distSqr;
				waypoint = point;
			}
		}
		if (waypoint == null) {
			waypoint = owner.position();
		}
		double dx = waypoint.x - host.getX();
		double dy = waypoint.y - host.getY();
		double dz = waypoint.z - host.getZ();
		double horizontal = Math.hypot(dx, dz);
		float targetYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
		float targetPitch = horizontal < 1.0E-3 ? 0.0F
				: (float) -Math.toDegrees(Math.atan2(dy, horizontal));
		// Round-3 spec item 2: inside 10 blocks of the owner and moving
		// faster than them, steering straight at the waypoint converts the
		// glide into a tight circling orbit. Weave instead: a sinusoidal
		// ±22° yaw S-turn plus a -10° nose-up air-brake that bleeds the
		// surplus speed off while the companion settles onto the owner's
		// line.
		double speed = Math.hypot(host.getDeltaMovement().x, host.getDeltaMovement().z);
		double ownerSpeed = Math.hypot(owner.getDeltaMovement().x, owner.getDeltaMovement().z);
		if (host.distanceTo(owner) < CompanionEntity.ELYTRA_WEAVE_DISTANCE && speed > ownerSpeed) {
			targetYaw += CompanionEntity.ELYTRA_WEAVE_AMPLITUDE * (float) Math.sin(host.tickCount * 0.3D);
			targetPitch = CompanionEntity.ELYTRA_WEAVE_BRAKE_PITCH;
		}
		// Round-2 spec item 10: pitch toward the owner inside ±15° and
		// never swing the body more than 10° in a single tick — the old
		// 25% lerp could snap 90°+ and spin the glide in place.
		targetPitch = Math.max(-CompanionEntity.ELYTRA_MAX_PITCH, Math.min(CompanionEntity.ELYTRA_MAX_PITCH, targetPitch));
		float yaw = lerpAngleClamped(0.25F, host.getYRot(), targetYaw,
				CompanionEntity.ELYTRA_MAX_YAW_PER_TICK);
		float pitch = host.getXRot() + (targetPitch - host.getXRot()) * 0.25F;
		pitch = Math.max(-CompanionEntity.ELYTRA_MAX_PITCH, Math.min(CompanionEntity.ELYTRA_MAX_PITCH, pitch));
		host.applyRot(yaw, pitch);
	}

	/** Shortest-path interpolation hard-capped at {@code maxStep} degrees. */
	private static float lerpAngleClamped(float delta, float current,
			float target, float maxStep) {
		float diff = ((target - current) % 360.0F + 540.0F) % 360.0F - 180.0F;
		float step = diff * delta;
		if (step > maxStep) {
			step = maxStep;
		} else if (step < -maxStep) {
			step = -maxStep;
		}
		return current + step;
	}

	/** Shortest-path angle interpolation in degrees. */
	private static float lerpAngle(float delta, float current, float target) {
		float diff = ((target - current) % 360.0F + 540.0F) % 360.0F - 180.0F;
		return current + diff * delta;
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 10b): a 6-block forward raycast
	 * that finds terrain means touchdown is imminent — pitch up, keep the
	 * waypoint steer, and flare with a firework so the landing sheds speed
	 * instead of paying it as wall damage.
	 */
	private void flareBeforeTouchdown() {
		Vec3 from = host.getEyePosition();
		Vec3 look = host.getLookAngle();
		if (look.lengthSqr() < 1.0E-4) {
			return;
		}
		// Round-2 spec item 10: ground OR water within 8 blocks of the
		// nose (or straight down) means touchdown is imminent — hold the
		// flare pitch of -25° and burn a rocket to shed the impact.
		Vec3 to = from.add(look.scale(CompanionEntity.ELYTRA_LOOKAHEAD_BLOCKS));
		ClipContext forward = new ClipContext(from, to,
				ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, host);
		ClipContext downward = new ClipContext(from,
				from.subtract(0.0D, CompanionEntity.ELYTRA_LOOKAHEAD_BLOCKS, 0.0D),
				ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, host);
		boolean groundAhead = host.level().clip(forward).getType() != HitResult.Type.MISS;
		boolean groundBelow = host.level().clip(downward).getType() != HitResult.Type.MISS;
		if (!groundAhead && !groundBelow) {
			return;
		}
		host.applyRot(host.getYRot(), CompanionEntity.ELYTRA_FLARE_PITCH);
		this.boostWithFirework("flare before touchdown");
	}

	/** Burns one backpack Firework Rocket to keep the glide going. */
	private boolean boostWithFirework(String reason) {
		if (this.elytraRocketCooldown > 0) {
			return false;
		}
		SimpleContainer inventory = host.getInventory();
		int rocketSlot = -1;
		for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
			if (inventory.getItem(slot).is(Items.FIREWORK_ROCKET)) {
				rocketSlot = slot;
				break;
			}
		}
		if (rocketSlot < 0) {
			this.elytraRocketCooldown = 20;
			return false;
		}
		ItemStack rocketStack = inventory.getItem(rocketSlot);
		FireworkRocketEntity rocket = new FireworkRocketEntity(
				host.level(), rocketStack.copyWithCount(1), host);
		rocket.setPos(host.getX(), host.getY(), host.getZ());
		host.level().addFreshEntity(rocket);
		rocketStack.shrink(1);
		// Two seconds between boosts keeps the pace with a sprinting owner
		// instead of rocket-boosting every tick.
		this.elytraRocketCooldown = 40;
		host.debugTracker.record(host.tickCount, "elytra", reason);
		return true;
	}
}
