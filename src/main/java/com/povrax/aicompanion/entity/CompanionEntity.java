package com.povrax.aicompanion.entity;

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
 * The AI Companion: a friendly, tamable humanoid buddy that chats, emotes with
 * procedural body language and follows its owner around.
 */
public class CompanionEntity extends TamableAnimal implements ExtendedMenuProvider<CompanionMenu.Data> {
	/** Backpack rows: 27 main storage slots (spec item 8). */
	public static final int BACKPACK_SIZE = 27;
	/**
	 * Combat stance constants (spec 5A item 4 + Phase 6 spec 6 item 1).
	 * The value order is also the GUI cycle order:
	 * {@code PASSIVE -> NEUTRAL -> AGGRESSIVE -> PASSIVE}.
	 */
	public static final int COMBAT_MODE_AGGRESSIVE = 0;
	public static final int COMBAT_MODE_NEUTRAL = 1;
	public static final int COMBAT_MODE_PASSIVE = 2;
	/** Number of combat modes cycled by the GUI button (spec 6 item 1). */
	public static final int COMBAT_MODE_COUNT = 3;
	/** Movement stance: chase the owner (spec 6 item 1). */
	public static final int STANCE_FOLLOW = 0;
	/** Movement stance: hold position — no walking, no following (spec 6 item 1). */
	public static final int STANCE_STAY = 1;
	/**
	 * Round-2 spec item 1: movement stance for "sit". A right-click orders
	 * the companion down; the GUI button still reports it as "Stay", so the
	 * screen keeps a two-way STAY &harr; FOLLOW toggle while the entity
	 * itself now distinguishes an upright hold from a seated pose.
	 */
	public static final int STANCE_SIT = 2;
	/** GUI setting id: ground-item pickup toggle (spec 6 item 2). */
	public static final int SETTING_PICKUP = 0;
	/** GUI setting id: best-gear auto-equip toggle (spec 6 item 2). */
	public static final int SETTING_AUTO_EQUIP = 1;
	/** Inventory slot indices inside the 33-slot companion container (spec item 8). */
	public static final int SLOT_HEAD = 27;
	public static final int SLOT_CHEST = 28;
	public static final int SLOT_LEGS = 29;
	public static final int SLOT_FEET = 30;
	public static final int SLOT_MAINHAND = 31;
	public static final int SLOT_OFFHAND = 32;
	/** 27 backpack + 4 armor + main-hand + off-hand (spec item 8). */
	public static final int INVENTORY_SIZE = 33;

	private static final EntityDataAccessor<Integer> DATA_PERSONALITY = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.INT);
	private static final EntityDataAccessor<Integer> DATA_EMOTE = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.INT);
	private static final EntityDataAccessor<Integer> DATA_EMOTE_TICKS = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.INT);
	private static final EntityDataAccessor<Integer> DATA_EMOTE_SERIAL = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.INT);
	private static final EntityDataAccessor<Optional<Component>> DATA_LAST_REPLY = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.OPTIONAL_COMPONENT);
	private static final EntityDataAccessor<Integer> DATA_FOOD_LEVEL = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.INT);
	private static final EntityDataAccessor<Float> DATA_FOOD_SATURATION = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.FLOAT);
	private static final EntityDataAccessor<Float> DATA_FOOD_EXHAUSTION = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.FLOAT);
	/** Phase 5 (spec 5A item 4) + Phase 6 (spec 6 item 1): synced combat stance. */
	private static final EntityDataAccessor<Integer> DATA_COMBAT_MODE = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.INT);
	/** Phase 6 (spec 6 item 1): synced movement stance — follow / stay. */
	private static final EntityDataAccessor<Integer> DATA_MOVEMENT_STANCE = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.INT);
	/** Phase 6 (spec 6 item 2): synced ground-pickup toggle. */
	private static final EntityDataAccessor<Boolean> DATA_PICKUP_ENABLED = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.BOOLEAN);
	/** Phase 6 (spec 6 item 2): synced best-gear auto-equip toggle. */
	private static final EntityDataAccessor<Boolean> DATA_AUTO_EQUIP = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.BOOLEAN);

	/** Client-side animation state, restarted whenever {@link #getEmoteSerial()} changes. */
	public final AnimationState emoteAnimationState = new AnimationState();

	/** Last emote serial observed by the client-side animation state updater. */
	private int seenEmoteSerial = -1;

	/** Telemetry ring buffer feeding the F8 debug HUD and {@code /companion debug dump}. */
	private final CompanionDebugTracker debugTracker = new CompanionDebugTracker();

	/** Post-tick parkour layer: gap jumps, narrow-bridge balancing, hazard sampling. */
	private final CompanionLocomotion locomotion = new CompanionLocomotion();

	/** Active multi-hop parkour route driven by the follow/fetch goals, or null. */
	private ParkourRoute parkourRoute;

	/** Earliest tick a new parkour plan may be attempted after a failure. */
	private int parkourRetryUntil;

	/**
	 * Phase 6 (spec 6 item 1): tick of the last blow this companion took
	 * from a living attacker. NEUTRAL stance keeps fighting that attacker
	 * while it is alive and still hunting us.
	 */
	private int lastThreatHitTick = -1000;

	/** Phase 6 (spec 6 item 2): tick of the most recent auto-equip sweep. */
	private int lastAutoEquipTick;

	/**
	 * Persistent 33-slot companion inventory (spec item 8): 27 backpack,
	 * 4 armor, main-hand and off-hand. Every change re-mirrors the equipment
	 * into the native mob slots (for rendering) and refreshes the attribute
	 * bonuses.
	 */
	private final SimpleContainer inventory = new SimpleContainer(INVENTORY_SIZE) {
		@Override
		public void setChanged() {
			super.setChanged();
			syncEquipmentFromInventory();
		}
	};

	/** Hunger system (spec item 9): food level, saturation, exhaustion. */
	private final CompanionFoodData foodData = new CompanionFoodData();

	public CompanionEntity(EntityType<? extends CompanionEntity> type, Level level) {
		super(type, level);
		// Native PathType maluses (spec item 1): vanilla PathNavigation then
		// routes through 1-block corridors, checkerboards and U-turns
		// Villager-style instead of stalling like a zero-malus mob.
		// Spec names (older mapping) -> current enum: DANGER_FIRE ->
		// FIRE_IN_NEIGHBOR, DAMAGE_FIRE -> FIRE, DAMAGE_OTHER -> DAMAGING.
		setPathfindingMalus(PathType.LAVA, -1.0F);
		setPathfindingMalus(PathType.FIRE_IN_NEIGHBOR, 8.0F);
		setPathfindingMalus(PathType.FIRE, 16.0F);
		setPathfindingMalus(PathType.DAMAGING, -1.0F);
		setPathfindingMalus(PathType.POWDER_SNOW, -1.0F);
	}

	/** Active parkour route driven by the follow/fetch goals, or null. */
	public ParkourRoute getParkourRoute() {
		return this.parkourRoute;
	}

	/** Sets or clears the active parkour route. */
	public void setParkourRoute(ParkourRoute route) {
		this.parkourRoute = route;
	}

	// ------------------------------------------------------------------
	// Phase 5 (spec 5A items 3 + 4): combat latch + passive stance
	// ------------------------------------------------------------------

	/** Tick until which the combat goal counts as engaged (spec 5A item 3). */
	private int combatEngagedUntil = -1;

	/** Called by {@link CompanionCombatGoal} on start and every active tick. */
	public void markCombatEngaged() {
		this.combatEngagedUntil = this.tickCount + 3;
	}

	/** True while the combat goal is running (survives target flicker). */
	public boolean isCombatEngaged() {
		return this.tickCount <= this.combatEngagedUntil;
	}

	/**
	 * Synced combat stance (spec 5A item 4 + Phase 6 spec 6 item 1):
	 * true = PASSIVE, the companion never starts or continues a fight.
	 */
	public boolean isPassive() {
		return this.entityData.get(DATA_COMBAT_MODE) == COMBAT_MODE_PASSIVE;
	}

	/**
	 * Phase 6 (spec 6 item 1): true = NEUTRAL — the companion only ever
	 * fights back at whatever is currently attacking it or its owner.
	 */
	public boolean isNeutral() {
		return this.entityData.get(DATA_COMBAT_MODE) == COMBAT_MODE_NEUTRAL;
	}

	/** Phase 6 (spec 6 item 1): true = AGGRESSIVE — hunts monsters on sight. */
	public boolean isAggressive() {
		return this.entityData.get(DATA_COMBAT_MODE) == COMBAT_MODE_AGGRESSIVE;
	}

	public int getCombatMode() {
		return this.entityData.get(DATA_COMBAT_MODE);
	}

	/** Sets the synced stance; {@code mode} is a {@code COMBAT_MODE_*} constant. */
	public void setCombatMode(int mode) {
		if (mode < 0 || mode >= COMBAT_MODE_COUNT) {
			return;
		}
		this.entityData.set(DATA_COMBAT_MODE, mode);
		if (mode == COMBAT_MODE_PASSIVE) {
			// Standing down immediately drops the fight (spec 6 item 1).
			this.setTarget(null);
		}
	}

	/**
	 * Next stance in the GUI cycle: PASSIVE &rarr; NEUTRAL &rarr;
	 * AGGRESSIVE &rarr; PASSIVE (spec 6 item 1).
	 */
	public int nextCombatMode() {
		return (this.getCombatMode() + 1) % COMBAT_MODE_COUNT;
	}

	// ------------------------------------------------------------------
	// Movement stance (Phase 6 spec 6 item 1)
	// ------------------------------------------------------------------

	/**
	 * Round-3 spec item 1: next stance in the explicit 3-way GUI cycle
	 * {@code SIT -> FOLLOW -> STAY -> SIT}. Shared by the network handler
	 * and the client button so the optimistic label can never drift from
	 * what the server actually applies.
	 */
	public static int nextStance(int stance) {
		return stance == STANCE_SIT ? STANCE_FOLLOW
				: stance == STANCE_FOLLOW ? STANCE_STAY
				: STANCE_SIT;
	}

	/**
	 * Round-3 spec item 1: GUI caption for a stance — the three explicit
	 * words "Sit", "Follow" and "Stand" (STAY reads as the upright Stand).
	 */
	public static String stanceCaption(int stance) {
		return stance == STANCE_SIT ? "Sit"
				: stance == STANCE_STAY ? "Stand"
				: "Follow";
	}

	/** Synced movement stance: {@link #STANCE_FOLLOW} or {@link #STANCE_STAY}. */
	public int getStance() {
		return this.entityData.get(DATA_MOVEMENT_STANCE);
	}

	/** True while the companion was ordered to hold its position. */
	public boolean isStanceStay() {
		return this.getStance() == STANCE_STAY;
	}

	/**
	 * Sets the movement stance (round-2 spec item 1: FOLLOW / STAY / SIT).
	 * Moving into a holding stance cancels navigation and any in-flight
	 * parkour route so the companion stops where it stands.
	 */
	public void setStance(int stance) {
		int clamped = stance == STANCE_STAY ? STANCE_STAY
				: stance == STANCE_SIT ? STANCE_SIT
				: STANCE_FOLLOW;
		if (this.getStance() == clamped) {
			return;
		}
		this.entityData.set(DATA_MOVEMENT_STANCE, clamped);
		if (this.level().isClientSide()) {
			return;
		}
		if (clamped == STANCE_FOLLOW && this.isOrderedToSit()) {
			// Resuming FOLLOW from a seated hold stands the companion up
			// first — sitting and walking are mutually exclusive (spec 6 item 1).
			this.setOrderedToSit(false);
			return;
		}
		if (clamped == STANCE_STAY || clamped == STANCE_SIT) {
			this.getNavigation().stop();
			this.setParkourRoute(null);
			this.jumping = false;
		}
	}

	/**
	 * True when no walking goal may run: the companion is either seated
	 * ({@link #isOrderedToSit()}) or holding a STAY/SIT stance.
	 * Sit/stand still wins over stance so the two can never disagree.
	 * Round-2 spec items 1 + 2: a live hold release (combat stand-up,
	 * glinted TestCookie fetch) opens the gate WITHOUT changing stance.
	 */
	public boolean isMovementLocked() {
		if (this.holdReleased) {
			return false;
		}
		return this.isOrderedToSit() || this.isStanceStay();
	}

	/** True while a temporary stand-up has the sit order parked open. */
	public boolean isTemporaryStandUp() {
		return this.temporaryStandUp;
	}

	/**
	 * Round-2 spec items 1 + 2: release the sit/STAY hold without losing
	 * the stance. A seated companion stands (pose only — the stance stays
	 * SIT so it re-sits later) and navigation is allowed to run again.
	 */
	public void releaseSitHold() {
		this.releaseSitHold(true);
	}

	/** @param byCombat true when a live threat owns this release. */
	public void releaseSitHold(boolean byCombat) {
		if (this.isOrderedToSit()) {
			this.temporaryStandUp = true;
			this.setOrderedToSit(false);
		}
		this.holdReleased = true;
		this.holdReleasedByCombat = byCombat;
	}

	/**
	 * Restores the hold released by {@link #releaseSitHold()}: the
	 * companion re-sits when the SIT stance was only parked open.
	 */
	public void restoreSitHold() {
		this.holdReleased = false;
		this.holdReleasedByCombat = false;
		if (this.temporaryStandUp) {
			this.temporaryStandUp = false;
			if (this.getStance() == STANCE_SIT && !this.isOrderedToSit()) {
				this.setOrderedToSit(true);
			}
		}
	}

	// ------------------------------------------------------------------
	// GUI toggles (Phase 6 spec 6 item 2)
	// ------------------------------------------------------------------

	/** Ground-item pickup toggle (spec 6 item 2). */
	public boolean isPickupEnabled() {
		return this.entityData.get(DATA_PICKUP_ENABLED);
	}

	public void setPickupEnabled(boolean enabled) {
		this.entityData.set(DATA_PICKUP_ENABLED, enabled);
	}

	/** Best-gear auto-equip toggle (spec 6 item 2). */
	public boolean isAutoEquipEnabled() {
		return this.entityData.get(DATA_AUTO_EQUIP);
	}

	public void setAutoEquipEnabled(boolean enabled) {
		this.entityData.set(DATA_AUTO_EQUIP, enabled);
	}

	/**
	 * Flips a {@code SETTING_*} toggle from the GUI packet and reports the
	 * new state so the client can confirm it immediately (spec 6 item 2).
	 */
	public boolean toggleSetting(int setting) {
		if (setting == SETTING_PICKUP) {
			boolean next = !this.isPickupEnabled();
			this.setPickupEnabled(next);
			return next;
		}
		if (setting == SETTING_AUTO_EQUIP) {
			boolean next = !this.isAutoEquipEnabled();
			this.setAutoEquipEnabled(next);
			return next;
		}
		return false;
	}

	/**
	 * NEUTRAL-stance threat test (spec 6 item 1): the target must still be
	 * hunting this companion, hunting its owner, or have struck one of us
	 * recently. Once the threat is neutralised (dead or no longer
	 * interested) the target is dropped and the companion stands down.
	 */
	public boolean isNeutralThreat(LivingEntity target) {
		if (target == null || !target.isAlive()) {
			return false;
		}
		if (target == this) {
			return false;
		}
		LivingEntity owner = this.getOwner();
		LivingEntity hunted = target instanceof Mob mob ? mob.getTarget() : null;
		if (hunted == this || (owner != null && hunted == owner)) {
			return true;
		}
		if (target == this.getLastHurtByMob() && this.tickCount - this.lastThreatHitTick <= 100) {
			return true;
		}
		return owner != null && target == owner.getLastHurtByMob();
	}

	/**
	 * True while a threat must freeze parkour launches (spec item 7): a
	 * living combat target, or a moving arrow inside 8 blocks — jumping
	 * while engaged would kite the companion into the fight.
	 */
	public boolean isParkourThreatened() {
		// Phase 5 (spec 5A item 3): the combat latch keeps parkour frozen
		// for 3 ticks after the goal was active even if the target flickers.
		if (this.isCombatEngaged()) {
			return true;
		}
		LivingEntity target = this.getTarget();
		if (target != null && target.isAlive()) {
			return true;
		}
		AABB box = this.getBoundingBox().inflate(8.0);
		for (AbstractArrow arrow : this.level().getEntitiesOfClass(AbstractArrow.class, box)) {
			if (arrow.isAlive() && arrow.getDeltaMovement().lengthSqr() > 1.0E-4) {
				return true;
			}
		}
		return false;
	}

	public int getParkourRetryUntil() {
		return this.parkourRetryUntil;
	}

	public void setParkourRetryUntil(int tick) {
		this.parkourRetryUntil = tick;
	}

	/** True when a parkour hop can be launched right now (cooldowns clear). */
	public boolean canLaunchParkour() {
		return this.locomotion.canLaunch();
	}

	/** Phase 6 polish (spec 1.21.4 item 3): open the sprint-jump speed grace window. */
	public void noteBhopLaunch() {
		this.locomotion.noteBhopLaunch();
	}

	/** True while a deliberate sprint-jump must not be throttled. */
	public boolean isBhopGraceActive() {
		return this.locomotion.isBhopGraceActive();
	}

	/**
	 * Launches a momentum gap-jump along {@code heading} with the launch
	 * speed scaled to {@code gapLength} (boost + landing brake).
	 */
	public void launchParkourJump(Vec3 heading, int gapLength) {
		this.locomotion.launch(this, heading, gapLength);
	}

	/**
	 * Ascending variant (spec item 3): a jump that rises onto a platform
	 * launches with the stronger vertical impulse and the raised horizontal
	 * floor.
	 */
	public void launchParkourJump(Vec3 heading, int gapLength, boolean ascending) {
		this.locomotion.launch(this, heading, gapLength, ascending);
	}

	/**
	 * Launches a +1 step-up hop toward {@code heading}: no air boost and no
	 * landing brake, so the companion keeps its momentum onto the ledge.
	 */
	public void launchParkourStepUp(Vec3 heading) {
		this.locomotion.launchStepUp(this, heading);
	}

	public CompanionDebugTracker getDebugTracker() {
		return this.debugTracker;
	}

	/** Forces the server to sync this entity's velocity to clients (parkour impulses). */
	public void syncMotion() {
		this.markHurt();
	}

	/** Short slash-joined names of the currently running movement goals, for the debug HUD. */
	public String runningGoalSummary() {
		StringBuilder summary = new StringBuilder();
		for (WrappedGoal wrapped : this.goalSelector.getAvailableGoals()) {
			if (!wrapped.isRunning()) {
				continue;
			}
			String name = wrapped.getGoal().getClass().getSimpleName();
			if (name.endsWith("Goal")) {
				name = name.substring(0, name.length() - 4);
			}
			if (summary.length() > 0) {
				summary.append('+');
			}
			summary.append(name);
			if (summary.length() > 48) {
				break;
			}
		}
		return summary.length() == 0 ? "idle" : summary.toString();
	}

	public static AttributeSupplier.Builder createCompanionAttributes() {
		return Animal.createAnimalAttributes()
				.add(Attributes.MAX_HEALTH, 24.0)
				.add(Attributes.MOVEMENT_SPEED, 0.3)
				.add(Attributes.ATTACK_DAMAGE, 2.0)
				.add(Attributes.FOLLOW_RANGE, 24.0)
				.add(Attributes.STEP_HEIGHT, 0.6)
				// Equipment bonuses (spec item 8): base 0, gear adds on top.
				.add(Attributes.ARMOR, 0.0)
				.add(Attributes.ARMOR_TOUGHNESS, 0.0);
	}

	@Override
	protected void registerGoals() {
		this.goalSelector.addGoal(0, new FloatGoal(this));
		this.goalSelector.addGoal(1, new SitWhenOrderedToGoal(this));
		// Combat owns priority 2 (spec item 5): when a target exists the
		// fight pre-empts fetch/tempt (3) and follow (4).
		this.goalSelector.addGoal(2, new CompanionCombatGoal(this));
		this.goalSelector.addGoal(3, new CookieFetchGoal(this));
		this.goalSelector.addGoal(3, new CompanionTemptGoal(this));
		this.goalSelector.addGoal(4, new CompanionFollowGoal(this, 3.5F, 2.0F));
		// Phase 6 (spec 6 item 1): the stroll goal honours sitting + STAY.
		this.goalSelector.addGoal(6, new StanceStrollGoal(this, 1.0));
		this.goalSelector.addGoal(7, new LookAtPlayerGoal(this, Player.class, 8.0F));
		this.goalSelector.addGoal(8, new RandomLookAroundGoal(this));

		// Friendly-fire filters (spec 4A item 3): the retaliation goals
		// never lock onto the owner, a same-owner companion or any pet
		// owned by the same player — even when the owner accidentally
		// hits one companion.
		this.targetSelector.addGoal(1, new OwnerHurtByTargetGoal(this) {
			@Override
			public boolean canUse() {
				if (!super.canUse() || CompanionEntity.this.isPassive()) {
					return false;
				}
				LivingEntity owner = CompanionEntity.this.getOwner();
				return owner == null || !CompanionEntity.this.isFriendlyProtected(owner.getLastHurtByMob());
			}
		});
		this.targetSelector.addGoal(2, new OwnerHurtTargetGoal(this) {
			@Override
			public boolean canUse() {
				if (!super.canUse() || CompanionEntity.this.isPassive()) {
					return false;
				}
				LivingEntity owner = CompanionEntity.this.getOwner();
				return owner == null || !CompanionEntity.this.isFriendlyProtected(owner.getLastHurtMob());
			}
		});
		this.targetSelector.addGoal(3, new HurtByTargetGoal(this) {
			@Override
			public boolean canUse() {
				return super.canUse()
						&& !CompanionEntity.this.isPassive()
						&& !CompanionEntity.this.isFriendlyProtected(this.mob.getLastHurtByMob());
			}
		}.setAlertOthers());
		// Phase 5 (spec 5A item 4) + Phase 6 (spec 6 item 1): only the
		// AGGRESSIVE stance auto-targets monsters on sight — PASSIVE never
		// fights and NEUTRAL only ever retaliates through the goals above.
		this.targetSelector.addGoal(4, new NearestAttackableTargetGoal<>(this, Monster.class, false, true) {
			{
				// Phase 6 polish (spec 1.21.4 item 7b): mustSee is false AND
				// the vanilla TargetingConditions line-of-sight filter is
				// dropped, so a monster standing behind a trapdoor, slab,
				// fence or 1-block step is actually detected instead of
				// hiding from the scan. (getFollowDistance() re-applies the
				// FOLLOW_RANGE band on every query, so the range is unchanged.)
				this.targetConditions.ignoreLineOfSight();
			}

			@Override
			public boolean canUse() {
				return CompanionEntity.this.isAggressive() && super.canUse()
						&& CompanionEntity.this.isViableTarget(this.target);
			}

			@Override
			public boolean canContinueToUse() {
				// NEUTRAL drops an acquired monster the moment it is no
				// longer hunting us or our owner (spec 6 item 1).
				return super.canContinueToUse()
						&& CompanionEntity.this.isViableTarget(CompanionEntity.this.getTarget())
						&& (CompanionEntity.this.isAggressive()
							|| CompanionEntity.this.isNeutralThreat(CompanionEntity.this.getTarget()));
			}
		});
	}

	/**
	 * Round-2 spec item 3: a candidate is only viable when it sits within
	 * {@value #TARGET_Y_TOLERANCE} blocks vertically OR a direct raycast
	 * can see it. Without this the scan happily locks onto a monster
	 * through the floor or the ceiling.
	 */
	public boolean isViableTarget(@Nullable LivingEntity target) {
		if (target == null || !target.isAlive()) {
			return false;
		}
		if (Math.abs(target.getY() - this.getY()) <= TARGET_Y_TOLERANCE) {
			return true;
		}
		return this.getSensing().hasLineOfSight(target);
	}

	/**
	 * Round-2 spec item 3: a target the companion cannot path to for
	 * {@value #TARGET_PATH_FAIL_DROP_TICKS} consecutive ticks is dropped,
	 * so a walled-in monster can never pin the companion to a dead fight.
	 * Probed every {@value #TARGET_PATH_PROBE_INTERVAL} ticks to keep the
	 * pathfinder off the per-tick AI budget.
	 */
	private void tickTargetPathWatch() {
		LivingEntity target = this.getTarget();
		if (target == null || !target.isAlive()) {
			this.targetPathFailTicks = 0;
			this.targetPathProbeCooldown = 0;
			return;
		}
		if (this.targetPathProbeCooldown > 0) {
			this.targetPathProbeCooldown--;
			return;
		}
		this.targetPathProbeCooldown = TARGET_PATH_PROBE_INTERVAL - 1;
		boolean reachable = this.isViableTarget(target)
				|| this.getNavigation().createPath(target, 1) != null;
		if (reachable) {
			this.targetPathFailTicks = 0;
			return;
		}
		this.targetPathFailTicks += TARGET_PATH_PROBE_INTERVAL;
		if (this.targetPathFailTicks >= TARGET_PATH_FAIL_DROP_TICKS) {
			this.targetPathFailTicks = 0;
			this.debugTracker.record(this.tickCount, "target",
					"unreachable for " + TARGET_PATH_FAIL_DROP_TICKS
							+ " ticks — dropping " + target.getName().getString());
			this.setTarget(null);
		}
	}

	// ------------------------------------------------------------------
	// Friendly-fire immunity (spec 4A item 3) + hazard-edge anti-push
	// guard (spec 4A item 4)
	// ------------------------------------------------------------------

	/**
	 * A tamed companion never targets or damages its owner, another tamed
	 * companion sharing the same owner, or any tamed pet owned by the same
	 * player (spec 4A item 3). {@code Mob.setTarget} funnels through this
	 * check via {@code asValidTarget}, so protected entities can never
	 * become the target even if a retaliation goal tries.
	 */
	@Override
	public boolean canAttack(LivingEntity target) {
		return super.canAttack(target) && !this.isFriendlyProtected(target);
	}

	/** True when {@code target} falls under the friendly-fire shield (spec 4A item 3). */
	public boolean isFriendlyProtected(LivingEntity target) {
		if (target == null || target == this || !this.isTame()) {
			return false;
		}
		EntityReference<LivingEntity> owner = this.getOwnerReference();
		if (owner == null) {
			return false;
		}
		if (owner.getUUID().equals(target.getUUID())) {
			return true;
		}
		if (target instanceof TamableAnimal pet) {
			EntityReference<LivingEntity> petOwner = pet.getOwnerReference();
			return petOwner != null && owner.getUUID().equals(petOwner.getUUID());
		}
		return false;
	}

	/**
	 * Anti-push collision guard (spec 4A item 4): while standing within
	 * 1.5 blocks of lava/fire or at the lip of a &gt;3-block cliff, entity
	 * collision pushes are ignored so companions can never shove each
	 * other into the lava.
	 */
	@Override
	public void push(Entity other) {
		if (this.isHazardEdgeProtected()) {
			return;
		}
		super.push(other);
	}

	/** True within 1.5 blocks of a buffered hazard or a &gt;3-block drop (spec 4A item 4). */
	private boolean isHazardEdgeProtected() {
		Level level = this.level();
		BlockPos feet = this.blockPosition();
		if (HazardScanner.isWithinHazardBuffer(level, feet, 1.5)) {
			return true;
		}
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (HazardScanner.isVoidBelow(level, feet.offset(dx, 0, dz), 3)) {
					return true;
				}
			}
		}
		return false;
	}

	@Override
	protected void defineSynchedData(SynchedEntityData.Builder builder) {
		super.defineSynchedData(builder);
		builder.define(DATA_PERSONALITY, 0);
		builder.define(DATA_EMOTE, CompanionEmote.NONE.ordinal());
		builder.define(DATA_EMOTE_TICKS, 0);
		builder.define(DATA_EMOTE_SERIAL, 0);
		builder.define(DATA_COMBAT_MODE, COMBAT_MODE_AGGRESSIVE);
		builder.define(DATA_MOVEMENT_STANCE, STANCE_FOLLOW);
		builder.define(DATA_PICKUP_ENABLED, Boolean.TRUE);
		builder.define(DATA_AUTO_EQUIP, Boolean.TRUE);
		builder.define(DATA_LAST_REPLY, Optional.empty());
		builder.define(DATA_FOOD_LEVEL, 20);
		builder.define(DATA_FOOD_SATURATION, 5.0F);
		builder.define(DATA_FOOD_EXHAUSTION, 0.0F);
	}

	// ------------------------------------------------------------------
	// Personality
	// ------------------------------------------------------------------

	public CompanionPersonality getPersonality() {
		return CompanionPersonality.byOrdinal(this.entityData.get(DATA_PERSONALITY));
	}

	public void setPersonality(CompanionPersonality personality) {
		this.entityData.set(DATA_PERSONALITY, personality.ordinal());
	}

	// ------------------------------------------------------------------
	// Emotes
	// ------------------------------------------------------------------

	public CompanionEmote getEmote() {
		return CompanionEmote.byOrdinal(this.entityData.get(DATA_EMOTE));
	}

	/** Remaining emote time in ticks. */
	public int getEmoteTicks() {
		return this.entityData.get(DATA_EMOTE_TICKS);
	}

	public int getEmoteSerial() {
		return this.entityData.get(DATA_EMOTE_SERIAL);
	}

	/** True while an emote (other than NONE) is currently playing. */
	public boolean isEmoting() {
		return this.getEmote() != CompanionEmote.NONE && this.getEmoteTicks() > 0;
	}

	/** Starts an emote. Called on the server; clients receive it through synched entity data. */
	public void playEmote(CompanionEmote emote) {
		if (emote == CompanionEmote.NONE) {
			this.stopEmote();
			return;
		}
		this.entityData.set(DATA_EMOTE, emote.ordinal());
		this.entityData.set(DATA_EMOTE_TICKS, (int) Math.min(Integer.MAX_VALUE, emote.durationTicks));
		this.entityData.set(DATA_EMOTE_SERIAL, this.getEmoteSerial() + 1);
		this.applyEmotePose();
	}

	public void stopEmote() {
		this.entityData.set(DATA_EMOTE, CompanionEmote.NONE.ordinal());
		this.entityData.set(DATA_EMOTE_TICKS, 0);
		this.applyEmotePose();
	}

	/** True when the companion should render in its seated pose. */
	public boolean isSeated() {
		// Strict (spec item 2): only the sit ORDER counts. A lingering
		// Pose.SITTING from an interrupted emote must never read as seated.
		return this.isOrderedToSit();
	}

	/**
	 * Strict sit/stand synchronisation (spec item 1):
	 *
	 * <ul>
	 *   <li>{@code true} → stop navigation immediately; the pose/render
	 *       state follow {@link #isSeated()} which reads the order;</li>
	 *   <li>{@code false} → immediately {@link #stopEmote()} so no lingering
	 *       SIT_DOWN can hold the companion down, and the pose returns to
	 *       {@link Pose#STANDING}.</li>
	 * </ul>
	 */
	@Override
	public void setOrderedToSit(boolean orderedToSit) {
		super.setOrderedToSit(orderedToSit);
		if (this.isOrderedToSit()) {
			this.jumping = false;
			this.getNavigation().stop();
			// Round-2 spec item 1: sitting is the SIT stance. An explicit
			// sit order also cancels any parked-open temporary stand-up so
			// the hold can never disagree with the pose.
			this.temporaryStandUp = false;
			this.entityData.set(DATA_MOVEMENT_STANCE, STANCE_SIT);
		} else {
			// Standing up restores FOLLOW (spec 6 item 1) so the companion
			// resumes chasing the owner without a GUI round-trip — unless
			// the stand-up is temporary (combat / cookie fetch), which must
			// leave the SIT stance in place for the later re-sit.
			this.entityData.set(DATA_MOVEMENT_STANCE,
					this.temporaryStandUp ? STANCE_SIT : STANCE_FOLLOW);
			// Standing up always cancels the running emote (spec item 1):
			// a lingering SIT_DOWN would keep driving the seated pose.
			this.stopEmote();
			// Phase 5 (spec 5A item 4): standing must hard-clear the seated
			// render flag (isOrderedToSit is already false), any active
			// parkour route and the current path BEFORE the follow goal may
			// move the companion.
			this.setParkourRoute(null);
			this.getNavigation().stop();
			this.jumping = false;
		}
		this.applyEmotePose();
	}

	/** Makes the entity's pose and hitbox match its current emote / sitting order. */
	private void applyEmotePose() {
		Pose target = Pose.STANDING;
		if (this.isOrderedToSit()) {
			target = Pose.SITTING;
		} else if (this.isEmoting()) {
			Pose pose = this.getEmote().pose;
			target = pose == Pose.SLEEPING ? Pose.STANDING : pose;
		} else if (this.isShiftKeyDown()) {
			// Player-style auto-sneak: locomotion owns the shift key, this
			// method owns every pose transition (sit > emote > crouch).
			target = Pose.CROUCHING;
		}
		if (this.getPose() != target) {
			this.setPose(target);
			this.refreshDimensions();
		}
	}

	/**
	 * Advances the client-side emote animation state. Called every client tick
	 * from {@link #tick()}.
	 */
	public void updateEmoteAnimationState() {
		int serial = this.getEmoteSerial();
		if (serial != this.seenEmoteSerial) {
			this.seenEmoteSerial = serial;
			if (this.isEmoting()) {
				this.emoteAnimationState.start(this.tickCount);
			} else {
				this.emoteAnimationState.stop();
			}
		}
		if (!this.isEmoting() && this.emoteAnimationState.isStarted()) {
			this.emoteAnimationState.stop();
		}
	}

	// ------------------------------------------------------------------
	// Chat reply mirror (so the HUD can show what the companion said)
	// ------------------------------------------------------------------

	public Optional<Component> getLastReply() {
		return this.entityData.get(DATA_LAST_REPLY);
	}

	public void setLastReply(@Nullable Component reply) {
		this.entityData.set(DATA_LAST_REPLY, Optional.ofNullable(reply));
	}

	// ------------------------------------------------------------------
	// Inventory / hunger (spec items 8 & 9)
	// ------------------------------------------------------------------

/** Pickup radius for ground drops (spec 3B item 3), blocks. */
	private static final double PICKUP_RADIUS = 1.75;

	/** The persistent 33-slot companion inventory (spec item 8). */
	public SimpleContainer getInventory() {
		return this.inventory;
	}

	// ------------------------------------------------------------------
	// Phase 5 (spec 5B item 9): genuine 32-tick off-hand consumption
	// ------------------------------------------------------------------

	/** Inventory slot the parked off-hand item returns to, or -1 when idle. */
	private int consumptionReturnSlot = -1;
	/** True while {@link #completeUsingItem()} performs the restore swap. */
	private boolean finishingConsumption = false;

	/** True while a food/potion/golden-apple consumption is running. */
	public boolean isConsuming() {
		return this.consumptionReturnSlot >= 0 && this.isUsingItem();
	}

	/**
	 * Starts a vanilla {@code startUsingItem(OFF_HAND)} consumption of the
	 * CONSUMABLE stack in {@code slot}. Any shield/food parked in the off
	 * hand moves into {@code slot} and returns when the use finishes or is
	 * cancelled. Returns false when the item is not consumable or another
	 * use is already running.
	 */
	public boolean beginConsume(int slot) {
		if (this.isUsingItem() || this.consumptionReturnSlot >= 0) {
			return false;
		}
		if (slot < 0 || slot >= this.inventory.getContainerSize()) {
			return false;
		}
		if (slot == SLOT_MAINHAND) {
			// The main hand stays a weapon slot — never park gear there.
			return false;
		}
		ItemStack stack = this.inventory.getItem(slot);
		if (stack.isEmpty() || !stack.has(DataComponents.CONSUMABLE)) {
			return false;
		}
		if (slot != SLOT_OFFHAND) {
			ItemStack parked = this.inventory.getItem(SLOT_OFFHAND);
			this.inventory.setItem(slot, parked);
			this.inventory.setItem(SLOT_OFFHAND, stack);
		}
		this.consumptionReturnSlot = slot;
		// setChanged already synced the off-hand equipment; capture the stack.
		this.startUsingItem(InteractionHand.OFF_HAND);
		return this.isUsingItem();
	}

	@Override
	public void stopUsingItem() {
		boolean cancelling = this.consumptionReturnSlot >= 0 && !this.finishingConsumption;
		super.stopUsingItem();
		if (cancelling) {
			int slot = this.consumptionReturnSlot;
			this.consumptionReturnSlot = -1;
			if (slot != SLOT_OFFHAND) {
				// Interrupted before completion: parked shield back to the
				// off hand, untouched food back into its backpack slot.
				ItemStack parked = this.inventory.getItem(slot);
				ItemStack food = this.inventory.getItem(SLOT_OFFHAND);
				this.inventory.setItem(SLOT_OFFHAND, parked);
				this.inventory.setItem(slot, food);
			}
		}
	}

	@Override
	public void completeUsingItem() {
		boolean consuming = this.consumptionReturnSlot >= 0;
		ItemStack offBefore = consuming ? this.getItemInHand(InteractionHand.OFF_HAND).copy() : ItemStack.EMPTY;
		FoodProperties food = offBefore.get(DataComponents.FOOD);
		this.finishingConsumption = consuming;
		try {
			super.completeUsingItem();
		} finally {
			this.finishingConsumption = false;
		}
		if (!consuming) {
			return;
		}
		int slot = this.consumptionReturnSlot;
		this.consumptionReturnSlot = -1;
		// A completed consumable always eats exactly one item (the
		// equipment copy may have been re-synced mid-use, so the
		// inventory copy is what carries the count).
		ItemStack invOff = this.inventory.getItem(SLOT_OFFHAND);
		invOff.shrink(1);
		if (slot != SLOT_OFFHAND) {
			ItemStack parked = this.inventory.getItem(slot);
			this.inventory.setItem(SLOT_OFFHAND, parked);
			this.inventory.setItem(slot, invOff);
		} else {
			this.inventory.setItem(SLOT_OFFHAND, invOff);
		}
		// Round-2 spec item 8: drinking a potion hands the empty bottle
		// back (stored in the backpack, dropped when it is full).
		if (offBefore.getItem() == Items.POTION) {
			this.storeOrDropEmptyBottle();
		}
		// Vanilla only applies food nutrition to players (spec 5B item 9).
		if (food != null) {
			this.foodData.applyConsumedFood(food);
		}
	}

	/**
	 * Round-2 spec item 8: returns the {@link Items#GLASS_BOTTLE} left
	 * over after a drink — first free backpack slot, else stacking onto
	 * bottles already there, else dropped beside the companion.
	 */
	private void storeOrDropEmptyBottle() {
		ItemStack bottle = new ItemStack(Items.GLASS_BOTTLE);
		for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
			ItemStack stack = this.inventory.getItem(slot);
			if (stack.isEmpty()) {
				this.inventory.setItem(slot, bottle);
				return;
			}
			if (stack.getItem() == Items.GLASS_BOTTLE
					&& stack.getCount() < stack.getMaxStackSize()) {
				stack.grow(1);
				return;
			}
		}
		ItemEntity dropped = new ItemEntity(this.level(),
				this.getX(), this.getY(0.5D), this.getZ(), bottle);
		this.level().addFreshEntity(dropped);
	}

	/** Periodic GENERIC_EAT / GENERIC_DRINK + crumb particles (spec 5B item 9). */
	private void playConsumeTickEffects() {
		ItemStack stack = this.getUseItem();
		Consumable consumable = stack.get(DataComponents.CONSUMABLE);
		if (consumable == null) {
			return;
		}
		consumable.sound().ifPresent(sound ->
				this.playSound(sound.value(), 0.8F, (float) (0.8 + this.random.nextDouble() * 0.4)));
		if (consumable.hasConsumeParticles() && this.level() instanceof ServerLevel serverLevel) {
			serverLevel.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, stack.getItem()),
					this.getX(), this.getY(0.6D), this.getZ(), 3, 0.15D, 0.2D, 0.15D, 0.02D);
		}
	}

	/** Server-side hunger state (spec item 9). */
	public CompanionFoodData getFoodData() {
		return this.foodData;
	}

	/** Synced food level for the HUD / inventory screen (0..20). */
	public int getFoodLevel() {
		return this.entityData.get(DATA_FOOD_LEVEL);
	}

	/** Synced saturation for the HUD / inventory screen. */
	public float getFoodSaturation() {
		return this.entityData.get(DATA_FOOD_SATURATION);
	}

	/** Synced exhaustion for the HUD / inventory screen. */
	public float getFoodExhaustion() {
		return this.entityData.get(DATA_FOOD_EXHAUSTION);
	}

	/** Current armor points contributed by equipped gear (spec item 8). */
	public int getArmorValue() {
		return (int) Math.round(this.getAttributeValue(Attributes.ARMOR));
	}

	// ------------------------------------------------------------------
	// Dimensions / poses
	// ------------------------------------------------------------------

	@Override
	protected EntityDimensions getDefaultDimensions(Pose pose) {
		EntityDimensions base = this.getType().getDimensions().scale(this.getAgeScale());
		if (pose == Pose.CROUCHING) {
			return base.scale(1.0F, 0.72F).withEyeHeight(1.18F);
		}
		if (pose == Pose.SITTING) {
			return base.scale(1.0F, 0.80F).withEyeHeight(1.30F);
		}
		return base;
	}

	@Override
	public void tick() {
		try {
			super.tick();

			if (this.level().isClientSide()) {
				this.updateEmoteAnimationState();
				this.applyEmotePose();
			} else {
				// Round-3 spec item 7: state heartbeat — the companion
				// panel refreshes every 20 ticks instead of only after a
				// chat exchange, so health/stance/gear never go stale.
				if (this.tickCount % 20 == 0) {
					for (Player player : this.level().players()) {
						if (player instanceof ServerPlayer serverPlayer
								&& this.distanceTo(player) <= 64.0F) {
							CompanionNetwork.sendCompanionState(serverPlayer, this);
						}
					}
				}
				int remaining = this.getEmoteTicks();
				if (remaining > 0) {
					this.entityData.set(DATA_EMOTE_TICKS, remaining - 1);
					if (remaining - 1 == 0) {
						this.stopEmote();
					}
				}
				if (!this.isOrderedToSit() && this.getEmote() == CompanionEmote.SIT_DOWN) {
					// Safety net (spec item 2): SIT_DOWN never outlives the order.
					this.stopEmote();
				}
				this.applyEmotePose();
				this.foodData.tick(this);
				if (this.foodData.autoEat(this)) {
					this.debugTracker.record(this.tickCount, "hunger",
							"auto-ate (food " + this.foodData.getFoodLevel() + ")");
				}
				// Mirror the hunger values into synched data for the client.
				this.entityData.set(DATA_FOOD_LEVEL, this.foodData.getFoodLevel());
				this.entityData.set(DATA_FOOD_SATURATION, this.foodData.getSaturation());
				this.entityData.set(DATA_FOOD_EXHAUSTION, this.foodData.getExhaustion());
				// Round-2 spec item 8: the crumb / sound cadence drops from
				// every 4 ticks to every 10 so eating is not a machine gun.
				if (this.isConsuming() && this.tickCount % 10 == 0) {
					this.playConsumeTickEffects();
				}
				// Phase 6 polish (spec 1.21.4 item 1, CRITICAL): a dying
				// companion must never run its own loot pipeline. During the
				// 20-tick death animation the entity is still "alive" to the
				// engine but isDeadOrDying() is already true — without this
				// guard the pickup sweep sucks the dropped sword / shield /
				// armor straight back out of the ItemEntity it just spawned.
				if (this.isAlive() && !this.isDeadOrDying() && this.getHealth() > 0.0F) {
					this.tickStanceAndMode();
					this.pickupGroundItems();
					this.tickAutoEquip();
					this.tickElytraFollow();
					this.locomotion.tick(this);
				}
				this.debugTracker.finalizeTick(this);
			}
		} catch (Exception error) {
			// Capture the failure for the debug dump instead of crashing the tick loop.
			this.debugTracker.recordError(this.tickCount, error);
			AICompanion.LOGGER.error("Companion tick failed", error);
		}
	}

	/**
	 * Round-2 spec item 1: a companion that is sitting (SIT) or holding
	 * (STAY) stands up the moment a fight starts while its combat mode is
	 * NEUTRAL or AGGRESSIVE, and re-sits once the threats have been gone
	 * for {@value #SIT_RESIT_DELAY_TICKS} ticks. PASSIVE never breaks the
	 * hold. The release only parks the hold open — the stance itself is
	 * untouched, so the GUI and the pose both come back on their own.
	 */
	private void tickCombatStandUp() {
		boolean holding = this.isOrderedToSit() || this.isTemporaryStandUp()
				|| this.holdReleased || this.isStanceStay();
		if (!holding) {
			this.sitThreatClearTicks = 0;
			return;
		}
		LivingEntity target = this.getTarget();
		boolean threat = this.getCombatMode() != COMBAT_MODE_PASSIVE
				&& target != null && target.isAlive();
		if (threat) {
			this.sitThreatClearTicks = 0;
			this.releaseSitHold();
			return;
		}
		if (!this.holdReleasedByCombat) {
			// A fetch (or any non-combat release) owns the hold — the
			// companion re-sits when that goal stops, not on a timer.
			this.sitThreatClearTicks = 0;
			return;
		}
		if (++this.sitThreatClearTicks >= SIT_RESIT_DELAY_TICKS) {
			this.sitThreatClearTicks = 0;
			this.restoreSitHold();
		}
	}

	/**
	 * Phase 6 (spec 6 item 1): central stance / mode enforcement, run once
	 * per server tick.
	 *
	 * <ul>
	 *   <li><b>NEUTRAL</b> drops a target the moment it stops being a live
	 *       threat (dead, or no longer hunting this companion / its owner).</li>
	 *   <li><b>STAY</b> (or a seated companion) cancels navigation so the
	 *       hold order can never be undone by an already-running goal.</li>
	 * </ul>
	 */
	private void tickStanceAndMode() {
		if (this.isNeutral()) {
			LivingEntity target = this.getTarget();
			if (target != null && !this.isNeutralThreat(target)) {
				this.setTarget(null);
			}
		}
		this.tickCombatStandUp();
		this.tickTargetPathWatch();
		if (!this.isMovementLocked()) {
			return;
		}
		// Phase 6 polish (spec 1.21.4 item 2): sitting AND the STAY stance
		// both hard-stop movement — stop the pathfinder, drop any parkour
		// route, and zero the horizontal deltaMovement so a leftover
		// velocity (knockback, a jump that was in flight when the order
		// landed, a pathfinder nudge) can never slide a "stationary"
		// companion across the floor.
		this.getNavigation().stop();
		this.setParkourRoute(null);
		if (this.isSeated() || this.isStanceStay()) {
			Vec3 motion = this.getDeltaMovement();
			if (motion.x != 0.0D || motion.z != 0.0D) {
				this.setDeltaMovement(0.0D, motion.y, 0.0D);
				this.syncMotion();
			}
		}
	}

	/**
	 * Phase 6 (spec 6 item 2): the AUTO-EQUIP sweep. While enabled and not
	 * locked in a fight the companion continuously re-evaluates the whole
	 * inventory and wears the objectively best gear it owns (vanilla
	 * attribute stats + enchantment scoring). Skipped while combat is
	 * running so it can never fight the combat goal over the main hand.
	 */
	/** Ticks left until the next firework boost while gliding (spec 6 item 7c). */
	private int elytraRocketCooldown = 0;
	/**
	 * Round-2 spec items 1 + 2: true while a live hold release (combat
	 * stand-up, glinted TestCookie fetch) lets a STAY/SIT companion walk.
	 */
	private boolean holdReleased = false;
	/** True while a SIT order is parked open for a temporary stand-up. */
	private boolean temporaryStandUp = false;
	/**
	 * True when the current hold release belongs to combat — only then may
	 * the 40-tick stand-down re-sit the companion. A glinted-TestCookie
	 * fetch owns its release separately and restores it in the goal's stop().
	 */
	private boolean holdReleasedByCombat = false;
	/** Ticks the sit/STAY hold has been free of threats (re-sit timer). */
	private int sitThreatClearTicks = 0;
	/**
	 * Round-2 spec item 3: a scan target more than this many blocks above
	 * or below the companion is only kept while a raycast can see it —
	 * no more X-ray targeting through floors and ceilings.
	 */
	private static final double TARGET_Y_TOLERANCE = 3.5D;
	/** Round-2 spec item 3: consecutive unreachable ticks before a drop. */
	private static final int TARGET_PATH_FAIL_DROP_TICKS = 40;
	/** Round-2 spec item 3: path-probe cadence for the drop timer. */
	private static final int TARGET_PATH_PROBE_INTERVAL = 10;
	/** Round-2 spec item 3: ticks the current target has failed to path. */
	private int targetPathFailTicks = 0;
	/** Round-2 spec item 3: ticks until the next reachability probe. */
	private int targetPathProbeCooldown = 0;
	/** Ticks a parked sit order must stay clear before the companion re-sits. */
	private static final int SIT_RESIT_DELAY_TICKS = 40;
	/** Phase 6 polish (spec 1.21.4 item 10b): owner airborne breadcrumb trail. */
	private final ArrayDeque<Vec3> elytraTrail = new ArrayDeque<>();
	/** Tick counter that spaces the breadcrumb samples every 5 ticks. */
	private int elytraTrailTick = 0;
	/** Breadcrumb recording interval while the owner glides. */
	private static final int ELYTRA_TRAIL_INTERVAL_TICKS = 5;
	/** Kept breadcrumbs — 48 samples x 5 ticks covers a long glide. */
	private static final int ELYTRA_TRAIL_MAX_POINTS = 48;
	/**
	 * Breadcrumb steering awareness (spec item 10b): was 96 blocks, raised
	 * to 160 by round-3 spec item 2 so the companion never loses track of
	 * a flying owner who has pulled far ahead.
	 */
	public static final double ELYTRA_TRAIL_RANGE = 160.0D;
	/** Round-3 spec item 2: closing distance (blocks) that triggers the S-turn weave. */
	public static final double ELYTRA_WEAVE_DISTANCE = 10.0D;
	/** Round-3 spec item 2: sinusoidal yaw weave amplitude (±22°). */
	public static final float ELYTRA_WEAVE_AMPLITUDE = 22.0F;
	/** Round-3 spec item 2: nose-up air-brake pitch held during the weave. */
	public static final float ELYTRA_WEAVE_BRAKE_PITCH = -10.0F;
	/** Forward lookahead that triggers the pre-touchdown flare. */
	public static final double ELYTRA_LOOKAHEAD_BLOCKS = 8.0D;
	/** Round-2 spec item 10: breadcrumbs closer than this are dead weight. */
	public static final double ELYTRA_PRUNE_DISTANCE = 6.0D;
	/** Round-2 spec item 10: hard per-tick yaw ceiling while gliding. */
	public static final float ELYTRA_MAX_YAW_PER_TICK = 10.0F;
	/** Round-2 spec item 10: pitch band toward the owner while gliding. */
	public static final float ELYTRA_MAX_PITCH = 15.0F;
	/** Round-2 spec item 10: nose-up pitch used when the ground is close. */
	public static final float ELYTRA_FLARE_PITCH = -25.0F;

	/**
	 * Phase 6 (spec 6 item 7c): air travel with the owner. While the owner
	 * {@code isFallFlying()} and the companion wears a usable Elytra in the
	 * chest slot, it deploys its own glider, burns a Firework Rocket from
	 * the backpack every couple of seconds to keep up, and drops back to
	 * normal physics the moment the owner touches down.
	 */
	private void tickElytraFollow() {
		LivingEntity owner = this.getOwner();
		boolean ownerGliding = owner != null && owner.isFallFlying();
		if (!ownerGliding) {
			this.elytraTrail.clear();
			if (this.isFallFlying()) {
				this.stopFallFlying();
				this.elytraRocketCooldown = 0;
				this.debugTracker.record(this.tickCount, "elytra",
						"owner landed — glider stowed");
			}
			return;
		}
		// A seated or STAY-ordered companion never takes to the air.
		if (this.isOrderedToSit() || this.isMovementLocked()) {
			return;
		}
		ItemStack chest = this.getItemBySlot(EquipmentSlot.CHEST);
		if (!LivingEntity.canGlideUsing(chest, EquipmentSlot.CHEST)) {
			return;
		}
		if (!this.isFallFlying()) {
			// Launch only once airborne: deploying from the floor would
			// just trip the glider straight back down.
			if (this.onGround()) {
				return;
			}
			this.elytraTrail.clear();
			this.setSharedFlag(7, true); // Entity.FLAG_FALL_FLYING
			this.elytraRocketCooldown = 20;
			this.debugTracker.record(this.tickCount, "elytra",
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
		if (this.elytraTrailTick++ % ELYTRA_TRAIL_INTERVAL_TICKS != 0) {
			this.pruneElytraTrail(owner);
			return;
		}
		this.elytraTrail.addLast(owner.position());
		while (this.elytraTrail.size() > ELYTRA_TRAIL_MAX_POINTS) {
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
		double ownerToCompanionX = this.getX() - ownerPos.x;
		double ownerToCompanionZ = this.getZ() - ownerPos.z;
		var iterator = this.elytraTrail.iterator();
		while (iterator.hasNext()) {
			Vec3 point = iterator.next();
			double dx = point.x - this.getX();
			double dy = point.y - this.getY();
			double dz = point.z - this.getZ();
			boolean nearBody = dx * dx + dy * dy + dz * dz
					< ELYTRA_PRUNE_DISTANCE * ELYTRA_PRUNE_DISTANCE;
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
		double best = ELYTRA_TRAIL_RANGE * ELYTRA_TRAIL_RANGE;
		for (Vec3 point : this.elytraTrail) {
			double dx = point.x - this.getX();
			double dy = point.y - this.getY();
			double dz = point.z - this.getZ();
			double distSqr = dx * dx + dy * dy + dz * dz;
			if (distSqr <= best) {
				best = distSqr;
				waypoint = point;
			}
		}
		if (waypoint == null) {
			waypoint = owner.position();
		}
		double dx = waypoint.x - this.getX();
		double dy = waypoint.y - this.getY();
		double dz = waypoint.z - this.getZ();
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
		double speed = Math.hypot(this.getDeltaMovement().x, this.getDeltaMovement().z);
		double ownerSpeed = Math.hypot(owner.getDeltaMovement().x, owner.getDeltaMovement().z);
		if (this.distanceTo(owner) < ELYTRA_WEAVE_DISTANCE && speed > ownerSpeed) {
			targetYaw += ELYTRA_WEAVE_AMPLITUDE * (float) Math.sin(this.tickCount * 0.3D);
			targetPitch = ELYTRA_WEAVE_BRAKE_PITCH;
		}
		// Round-2 spec item 10: pitch toward the owner inside ±15° and
		// never swing the body more than 10° in a single tick — the old
		// 25% lerp could snap 90°+ and spin the glide in place.
		targetPitch = Math.max(-ELYTRA_MAX_PITCH, Math.min(ELYTRA_MAX_PITCH, targetPitch));
		float yaw = lerpAngleClamped(0.25F, this.getYRot(), targetYaw,
				ELYTRA_MAX_YAW_PER_TICK);
		float pitch = this.getXRot() + (targetPitch - this.getXRot()) * 0.25F;
		pitch = Math.max(-ELYTRA_MAX_PITCH, Math.min(ELYTRA_MAX_PITCH, pitch));
		this.setRot(yaw, pitch);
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
		Vec3 from = this.getEyePosition();
		Vec3 look = this.getLookAngle();
		if (look.lengthSqr() < 1.0E-4) {
			return;
		}
		// Round-2 spec item 10: ground OR water within 8 blocks of the
		// nose (or straight down) means touchdown is imminent — hold the
		// flare pitch of -25° and burn a rocket to shed the impact.
		Vec3 to = from.add(look.scale(ELYTRA_LOOKAHEAD_BLOCKS));
		ClipContext forward = new ClipContext(from, to,
				ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, this);
		ClipContext downward = new ClipContext(from,
				from.subtract(0.0D, ELYTRA_LOOKAHEAD_BLOCKS, 0.0D),
				ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, this);
		boolean groundAhead = this.level().clip(forward).getType() != HitResult.Type.MISS;
		boolean groundBelow = this.level().clip(downward).getType() != HitResult.Type.MISS;
		if (!groundAhead && !groundBelow) {
			return;
		}
		this.setRot(this.getYRot(), ELYTRA_FLARE_PITCH);
		this.boostWithFirework("flare before touchdown");
	}

	/** Burns one backpack Firework Rocket to keep the glide going. */
	private boolean boostWithFirework(String reason) {
		if (this.elytraRocketCooldown > 0) {
			return false;
		}
		SimpleContainer inventory = this.getInventory();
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
				this.level(), rocketStack.copyWithCount(1), this);
		rocket.setPos(this.getX(), this.getY(), this.getZ());
		this.level().addFreshEntity(rocket);
		rocketStack.shrink(1);
		// Two seconds between boosts keeps the pace with a sprinting owner
		// instead of rocket-boosting every tick.
		this.elytraRocketCooldown = 40;
		this.debugTracker.record(this.tickCount, "elytra", reason);
		return true;
	}

	private void tickAutoEquip() {
		if (!this.isAutoEquipEnabled()) {
			return;
		}
		if (this.tickCount - this.lastAutoEquipTick < 10) {
			return;
		}
		this.lastAutoEquipTick = this.tickCount;
		if (this.isCombatEngaged()) {
			// Round-3 spec item 7: gear shuffling waits for the fight to
			// end, but the totem must jump to the off-hand the moment
			// health hits 8 — mid-fight is exactly when it counts.
			this.autoEquipTotem();
			this.syncSlot(EquipmentSlot.OFFHAND, SLOT_OFFHAND);
			return;
		}
		this.autoEquipBestGear();
	}

	/**
	 * Ground pickup (spec 3B item 3): collects nearby {@link ItemEntity}
	 * drops into the 33-slot inventory once their pickup delay has expired
	 * ({@code !itemEntity.hasPickUpDelay()}). TestCookie drops stay on the
	 * ground — they belong to the fetch goal.
	 */
	private void pickupGroundItems() {
		// Phase 6 (spec 6 item 2): PICKUP OFF leaves every drop untouched.
		if (!this.isPickupEnabled()) {
			return;
		}
		AABB box = this.getBoundingBox().inflate(PICKUP_RADIUS);
		for (ItemEntity item : this.level().getEntitiesOfClass(ItemEntity.class, box)) {
			if (!item.isAlive() || item.hasPickUpDelay()) {
				continue;
			}
			ItemStack stack = item.getItem();
			if (stack.isEmpty() || TestCookie.isTestCookie(stack)) {
				continue;
			}
			String label = stack.getHoverName().getString();
			int before = stack.getCount();
			ItemStack leftover = this.inventory.addItem(stack);
			int added = before - leftover.getCount();
			if (added <= 0) {
				continue;
			}
			stack.shrink(added);
			// Spec 6 item 2: audible pickup + the vanilla client-side
			// item-fly packet (ClientboundTakeItemEntityPacket) so the
			// drop visibly sails into the companion instead of vanishing.
			this.playSound(SoundEvents.ITEM_PICKUP, 0.2F, 1.0F);
			this.take(item, added);
			if (stack.isEmpty()) {
				item.discard();
			}
			this.debugTracker.record(this.tickCount, "pickup",
					"picked up " + added + "x " + label);
		}
		this.pickupThrownTridents();
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 9): sweep up the tridents this
	 * companion threw. A landed unenchanted trident (pickup = ALLOWED)
	 * waits until the fight is over before it is claimed; a Loyalty
	 * trident on its way home is grabbed before vanilla discards it for a
	 * non-Player owner.
	 */
	private void pickupThrownTridents() {
		// Wide enough to catch a returning Loyalty trident before
		// ThrownTrident#tick discards it at the owner's hitbox.
		AABB box = this.getBoundingBox().inflate(Math.max(PICKUP_RADIUS, 3.0D));
		for (ThrownTrident trident : this.level().getEntitiesOfClass(ThrownTrident.class, box,
				candidate -> candidate.isAlive() && candidate.getOwner() == this)) {
			boolean returning = trident.isNoPhysics();
			// AbstractArrow#isInGround is protected (the decompiler lifts it
			// to public, the real jar does not) — a settled trident is one
			// that has stopped moving: in the ground, on the floor, or
			// embedded in a wall.
			boolean landed = trident.getDeltaMovement().lengthSqr() < 1.0E-4D;
			if (!returning && !(landed && !this.isCombatEngaged())) {
				continue;
			}
			// AbstractArrow#getPickupItem is protected — read the origin
			// stack (public) and copy it, exactly as vanilla's pickup path
			// would hand the item over.
			ItemStack stack = trident.getPickupItemStackOrigin().copy();
			if (stack.isEmpty()) {
				continue;
			}
			int before = stack.getCount();
			ItemStack leftover = this.inventory.addItem(stack);
			int added = before - leftover.getCount();
			if (added <= 0) {
				continue;
			}
			stack.shrink(added);
			this.playSound(SoundEvents.ITEM_PICKUP, 0.2F, 1.0F);
			trident.discard();
			this.debugTracker.record(this.tickCount, "pickup", "retrieved thrown trident");
		}
	}

	// ------------------------------------------------------------------
	// Taming / interaction
	// ------------------------------------------------------------------

	@Override
	public boolean isFood(ItemStack stack) {
		return stack.is(Items.GOLDEN_APPLE) || stack.is(Items.COOKIE);
	}

	/**
	 * Phase 6 (spec 6 item 7a): vanilla {@code Mob#interact} runs
	 * {@code checkAndHandleImportantInteractions} <b>before</b>
	 * {@code mobInteract}, and that path spawns a glitched miniature
	 * offspring when a spawn egg meets an existing mob of the same type.
	 * Intercepting the egg in {@code mobInteract} is therefore too late —
	 * the egg is consumed here, ahead of the parent implementation, so no
	 * baby companion is ever cloned.
	 */
	@Override
	public InteractionResult interact(Player player, InteractionHand hand, Vec3 location) {
		if (player.getItemInHand(hand).getItem() instanceof SpawnEggItem) {
			return this.level().isClientSide()
					? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER;
		}
		return super.interact(player, hand, location);
	}

	@Override
	public InteractionResult mobInteract(Player player, InteractionHand hand) {
		ItemStack itemStack = player.getItemInHand(hand);
		if (itemStack.getItem() instanceof SpawnEggItem) {
			// Phase 6 (spec 6 item 7a): vanilla
			// Mob#checkAndHandleImportantInteractions spawns a glitched
			// miniature offspring when a spawn egg is used on an existing
			// mob of the same type. Consume the interaction here instead —
			// the egg never creates a baby companion.
			return this.level().isClientSide()
					? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER;
		}
		if (this.isTame()) {
			if (this.isFood(itemStack) && this.getHealth() < this.getMaxHealth()) {
				this.feed(player, hand, itemStack, 2.0F, 2.0F);
				return InteractionResult.SUCCESS;
			}

			if (this.isFood(itemStack)) {
				// Let Animal handle breeding/love behaviour for a healthy, tamed companion.
				InteractionResult fedResult = super.mobInteract(player, hand);
				if (fedResult.consumesAction()) {
					return fedResult;
				}
			}

			if (this.isOwnedBy(player) && player.isShiftKeyDown()) {
				// Spec item 8: shift+right-click by the owner opens the
				// companion inventory screen (3D preview + equipment GUI).
				if (!this.level().isClientSide()) {
					player.openMenu(this);
				}
				return InteractionResult.SUCCESS.withoutItem();
			}

			if (this.isOwnedBy(player)) {
				// Round-3 spec item 1: plain right-click NO LONGER toggles
				// sit/stand — it only waves. Shift + right-click opens the
				// inventory screen, and the GUI button owns the 3-way
				// Sit -> Follow -> Stand stance cycle.
				if (!this.level().isClientSide()) {
					this.playEmote(CompanionEmote.WAVE);
				}
				return InteractionResult.SUCCESS.withoutItem();
			}

			if (!this.level().isClientSide()) {
				this.playEmote(CompanionEmote.WAVE);
			}
			return InteractionResult.SUCCESS.withoutItem();
		} else if (!this.level().isClientSide() && itemStack.is(Items.COOKIE)) {
			itemStack.consume(1, player);
			this.tryToTame(player);
			return InteractionResult.SUCCESS_SERVER;
		}

		return super.mobInteract(player, hand);
	}

	private void tryToTame(Player player) {
		if (this.random.nextInt(3) == 0) {
			this.tame(player);
			this.getNavigation().stop();
			this.setTarget(null);
			this.setOrderedToSit(true);
			this.level().broadcastEntityEvent(this, (byte) 7);
			this.playEmote(CompanionEmote.HAPPY);
		} else {
			this.level().broadcastEntityEvent(this, (byte) 6);
		}
	}

	@Override
	public boolean hurtServer(ServerLevel level, DamageSource source, float damage) {
		boolean result = super.hurtServer(level, source, damage);
		if (result) {
			// Hunger (spec item 9): trading blows burns exhaustion.
				this.foodData.addExhaustion(0.1F);
				// Phase 6 (spec 6 item 1): remember who is hurting us so
				// NEUTRAL stance keeps the fight alive until it is over.
				if (source.getEntity() instanceof LivingEntity livingAttacker) {
					this.lastThreatHitTick = this.tickCount;
					// Round-2 spec item 1: NEUTRAL retaliation fires in
					// FOLLOW, STAY and SIT alike — the hold is released so
					// the combat goal can actually path to the attacker.
					boolean retaliate = this.getCombatMode() == COMBAT_MODE_NEUTRAL
							&& (this.isNeutralThreat(livingAttacker)
									|| livingAttacker == this.getOwner());
					if ((this.isNeutral() || retaliate) && this.getTarget() == null) {
						this.setTarget(livingAttacker);
					}
					if (this.getCombatMode() != COMBAT_MODE_PASSIVE) {
						// Standing up is unconditional here: AGGRESSIVE may
						// not have acquired the attacker yet, and a passive
						// companion must still keep its hold.
						this.releaseSitHold();
					}
				}
				String attacker = source.getEntity() != null
					? source.getEntity().getName().getString()
					: (source.getDirectEntity() != null
							? source.getDirectEntity().getClass().getSimpleName()
							: "environment");
			this.debugTracker.record(this.tickCount, "hurt",
					"took " + Math.round(damage * 10.0) / 10.0 + " from " + attacker);
			if (this.random.nextInt(4) == 0) {
				this.playEmote(CompanionEmote.ANNOYED);
			}
		}
		return result;
	}

	// ------------------------------------------------------------------
	// Sounds
	// ------------------------------------------------------------------

	@Override
	protected @Nullable SoundEvent getAmbientSound() {
		return SoundEvents.VILLAGER_AMBIENT;
	}

	@Override
	protected SoundEvent getHurtSound(DamageSource source) {
		return SoundEvents.VILLAGER_HURT;
	}

	@Override
	protected SoundEvent getDeathSound() {
		return SoundEvents.VILLAGER_DEATH;
	}

	@Override
	protected float getSoundVolume() {
		return 0.8F;
	}

	// ------------------------------------------------------------------
	// Spawning / breeding
	// ------------------------------------------------------------------

	@Override
	public @Nullable SpawnGroupData finalizeSpawn(ServerLevelAccessor level, DifficultyInstance difficulty, EntitySpawnReason spawnReason, @Nullable SpawnGroupData spawnGroupData) {
		// Unified companion identity (spec 3B item 1): no random personality
		// variants — every spawn is the single CHEERFUL companion.
		this.setPersonality(CompanionPersonality.CHEERFUL);
		if (this.random.nextBoolean()) {
			this.playEmote(CompanionPersonality.CHEERFUL.favouriteEmote);
		} else if (this.random.nextInt(3) == 0) {
			this.playEmote(CompanionEmote.DANCE);
		}
		return super.finalizeSpawn(level, difficulty, spawnReason, spawnGroupData);
	}

	@Override
	public @Nullable AgeableMob getBreedOffspring(ServerLevel level, AgeableMob partner) {
		CompanionEntity child = ModEntities.COMPANION.create(level, EntitySpawnReason.BREEDING);
		if (child != null) {
			// Unified companion identity (spec 3B item 1): offspring inherit
			// the single CHEERFUL identity like every other companion.
			child.setPersonality(CompanionPersonality.CHEERFUL);
		}
		return child;
	}

	// ------------------------------------------------------------------
	// Persistence
	// ------------------------------------------------------------------

	@Override
	protected void addAdditionalSaveData(ValueOutput output) {
		super.addAdditionalSaveData(output);
		output.putString("Personality", this.getPersonality().key);
		output.putString("Emote", this.getEmote().name());
		output.putInt("EmoteTicks", this.getEmoteTicks());
		output.putInt("EmoteSerial", this.getEmoteSerial());
		// Spec item 8: full 33-slot inventory (slot indices preserved).
		ContainerHelper.saveAllItems(output, this.inventory.getItems());
		// Spec item 9: hunger state.
		this.foodData.addAdditionalSaveData(output);
		// Round-3 spec item 1: stance / combat mode / settings must survive
		// a world reload — a relog can never reset Sit/Stand/Passive.
		output.putInt("MovementStance", this.getStance());
		output.putInt("CombatMode", this.getCombatMode());
		output.putBoolean("PickupEnabled", this.isPickupEnabled());
		output.putBoolean("AutoEquip", this.isAutoEquipEnabled());
	}

	@Override
	protected void readAdditionalSaveData(ValueInput input) {
		super.readAdditionalSaveData(input);
		CompanionPersonality personality = CompanionPersonality.byName(input.getStringOr("Personality", "cheerful"));
		this.setPersonality(personality == null ? CompanionPersonality.CHEERFUL : personality);
		String emoteName = input.getStringOr("Emote", CompanionEmote.NONE.name());
		CompanionEmote emote = CompanionEmote.NONE;
		for (CompanionEmote candidate : CompanionEmote.values()) {
			if (candidate.name().equals(emoteName)) {
				emote = candidate;
				break;
			}
		}
		this.entityData.set(DATA_EMOTE, emote.ordinal());
		this.entityData.set(DATA_EMOTE_TICKS, input.getIntOr("EmoteTicks", 0));
		this.entityData.set(DATA_EMOTE_SERIAL, input.getIntOr("EmoteSerial", 0));
		// Spec item 8: restore the inventory, then re-apply equipment bonuses.
		this.inventory.clearContent();
		ContainerHelper.loadAllItems(input, this.inventory.getItems());
		syncEquipmentFromInventory();
		// Spec item 9: restore hunger.
		this.foodData.readAdditionalSaveData(input);
		this.entityData.set(DATA_FOOD_LEVEL, this.foodData.getFoodLevel());
		this.entityData.set(DATA_FOOD_SATURATION, this.foodData.getSaturation());
		this.entityData.set(DATA_FOOD_EXHAUSTION, this.foodData.getExhaustion());
		// Round-3 spec item 1: restore stance / combat mode / settings.
		this.setStance(input.getIntOr("MovementStance", STANCE_FOLLOW));
		this.setCombatMode(input.getIntOr("CombatMode", COMBAT_MODE_AGGRESSIVE));
		this.setPickupEnabled(input.getBooleanOr("PickupEnabled", true));
		this.setAutoEquipEnabled(input.getBooleanOr("AutoEquip", true));
		this.applyEmotePose();
	}

	// ------------------------------------------------------------------
	// Equipment application (spec item 8)
	// ------------------------------------------------------------------

	/**
	 * Mirrors the inventory's armor/hand slots into the native mob equipment
	 * slots (so the renderer sees them) and refreshes the armor / attack
	 * attribute bonuses contributed by the gear.
	 */
	private void syncEquipmentFromInventory() {
		if (this.level() == null || this.level().isClientSide()) {
			return;
		}
		// Round-3 spec item 7: only touch a slot whose equipment actually
		// differs — six unconditional setItemSlot calls re-synced identical
		// stacks every tick. Auto-totem and the elytra/chestplate trade run
		// first so their result is what gets equipped.
		this.autoEquipTotem();
		this.swapElytraForChestplate();
		this.syncSlot(EquipmentSlot.HEAD, SLOT_HEAD);
		this.syncSlot(EquipmentSlot.CHEST, SLOT_CHEST);
		this.syncSlot(EquipmentSlot.LEGS, SLOT_LEGS);
		this.syncSlot(EquipmentSlot.FEET, SLOT_FEET);
		this.syncSlot(EquipmentSlot.MAINHAND, SLOT_MAINHAND);
		this.syncSlot(EquipmentSlot.OFFHAND, SLOT_OFFHAND);
		updateEquipmentAttributes();
	}

	/** Round-3 spec item 7: equips the backpack stack only when it differs. */
	private void syncSlot(EquipmentSlot slot, int inventorySlot) {
		ItemStack stack = this.inventory.getItem(inventorySlot);
		if (!ItemStack.matches(this.getItemBySlot(slot), stack)) {
			this.setItemSlot(slot, stack.copy());
		}
	}

	/**
	 * Round-3 spec item 7: auto-totem — a totem jumps from the backpack
	 * into {@link #SLOT_OFFHAND} at 8 health or below, or while a primed
	 * Creeper stands within 5.5 blocks.
	 */
	private void autoEquipTotem() {
		boolean danger = this.getHealth() <= 8.0F;
		if (!danger) {
			danger = !this.level().getEntitiesOfClass(Creeper.class,
					this.getBoundingBox().inflate(5.5D),
					creeper -> creeper.isAlive() && creeper.getSwelling(1.0F) > 0.1F).isEmpty();
		}
		if (!danger) {
			return;
		}
		ItemStack off = this.inventory.getItem(SLOT_OFFHAND);
		if (off.is(Items.TOTEM_OF_UNDYING)) {
			return;
		}
		for (int slot = 0; slot < SLOT_HEAD; slot++) {
			ItemStack stack = this.inventory.getItem(slot);
			if (stack.is(Items.TOTEM_OF_UNDYING)) {
				ItemStack totem = stack.copyWithCount(1);
				stack.shrink(1);
				this.inventory.setItem(SLOT_OFFHAND, totem);
				this.inventory.setChanged();
				this.debugTracker.record(this.tickCount, "gear",
						"auto-totem raised to the off-hand");
				return;
			}
		}
	}

	/**
	 * Round-3 spec item 7: the Elytra and the best chestplate trade places
	 * on takeoff and landing — gliding wears the wings, the ground wears
	 * the armour.
	 */
	private void swapElytraForChestplate() {
		boolean gliding = this.isFallFlying();
		ItemStack chest = this.inventory.getItem(SLOT_CHEST);
		boolean wearingWings = LivingEntity.canGlideUsing(chest, EquipmentSlot.CHEST);
		if (gliding == wearingWings) {
			return;
		}
		if (gliding) {
			for (int slot = 0; slot < SLOT_HEAD; slot++) {
				ItemStack stack = this.inventory.getItem(slot);
				if (LivingEntity.canGlideUsing(stack, EquipmentSlot.CHEST)) {
					this.inventory.setItem(slot, chest);
					this.inventory.setItem(SLOT_CHEST, stack);
					this.inventory.setChanged();
					this.debugTracker.record(this.tickCount, "gear",
							"elytra swapped in for takeoff");
					return;
				}
			}
			return;
		}
		ItemStack best = ItemStack.EMPTY;
		int bestSlot = -1;
		for (int slot = 0; slot < SLOT_HEAD; slot++) {
			ItemStack stack = this.inventory.getItem(slot);
			if (GearScoring.fitsSlot(stack, EquipmentSlot.CHEST)
					&& !LivingEntity.canGlideUsing(stack, EquipmentSlot.CHEST)
					&& (best.isEmpty()
							|| GearScoring.armorScore(stack, EquipmentSlot.CHEST)
									> GearScoring.armorScore(best, EquipmentSlot.CHEST))) {
				best = stack;
				bestSlot = slot;
			}
		}
		if (bestSlot >= 0) {
			this.inventory.setItem(bestSlot, chest);
			this.inventory.setItem(SLOT_CHEST, best);
			this.inventory.setChanged();
			this.debugTracker.record(this.tickCount, "gear",
					"chestplate restored on landing");
		}
	}

	/**
	 * Applies armor, armor toughness and held attack-damage bonuses from the
	 * equipped stacks as transient attribute modifiers (spec item 8).
	 */
	private void updateEquipmentAttributes() {
		double armor = 0.0;
		double toughness = 0.0;
		double attackDamage = 0.0;
		ItemStack[] stacks = {
				this.inventory.getItem(SLOT_HEAD),
				this.inventory.getItem(SLOT_CHEST),
				this.inventory.getItem(SLOT_LEGS),
				this.inventory.getItem(SLOT_FEET),
				this.inventory.getItem(SLOT_MAINHAND),
				this.inventory.getItem(SLOT_OFFHAND),
		};
		EquipmentSlot[] slots = {
				EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
				EquipmentSlot.FEET, EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND,
		};
		final double[] sums = new double[3];
		for (int i = 0; i < stacks.length; i++) {
			ItemStack stack = stacks[i];
			EquipmentSlot slot = slots[i];
			stack.forEachModifier(slot, (attribute, modifier) -> {
				if (attribute.equals(Attributes.ARMOR)) {
					sums[0] += modifier.amount();
				} else if (attribute.equals(Attributes.ARMOR_TOUGHNESS)) {
					sums[1] += modifier.amount();
				} else if (attribute.equals(Attributes.ATTACK_DAMAGE)) {
					sums[2] += modifier.amount();
				}
			});
		}
		armor = sums[0];
		toughness = sums[1];
		attackDamage = sums[2];
		applyEquipmentModifier(Attributes.ARMOR, "companion_armor", armor);
		applyEquipmentModifier(Attributes.ARMOR_TOUGHNESS, "companion_armor_toughness", toughness);
		applyEquipmentModifier(Attributes.ATTACK_DAMAGE, "companion_weapon_damage", attackDamage);
	}

	private void applyEquipmentModifier(net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute> attribute,
			String key, double amount) {
		AttributeInstance instance = this.getAttribute(attribute);
		if (instance == null) {
			return;
		}
		Identifier id = Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, key);
		instance.removeModifier(id);
		if (amount != 0.0) {
			instance.addTransientModifier(new AttributeModifier(id, amount, AttributeModifier.Operation.ADD_VALUE));
		}
	}

	/**
	 * Phase 6 (spec 6 item 2): the AUTO-EQUIP sweep. Walks every armor
	 * slot and the main hand, scores all 33 inventory stacks with
	 * {@link com.povrax.aicompanion.ai.equipment.GearScoring} (vanilla
	 * attribute stats + enchantment weights + the Sword &gt; Axe &gt; Mace
	 * &gt; Trident &gt; Pickaxe class order) and swaps in anything
	 * objectively better. The equipped elytra is never swapped out of the
	 * chest slot — that slot is the owner's glide choice (spec 6 item 7c).
	 */
	private void autoEquipBestGear() {
		SimpleContainer inv = this.inventory;
		EquipmentSlot[] armorSlots = {
				EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
		};
		int[] armorSlotIds = { SLOT_HEAD, SLOT_CHEST, SLOT_LEGS, SLOT_FEET };
		for (int index = 0; index < armorSlots.length; index++) {
			int target = armorSlotIds[index];
			ItemStack current = inv.getItem(target);
			if (armorSlots[index] == EquipmentSlot.CHEST && current.has(DataComponents.GLIDER)) {
				// Elytra stays put (spec 6 item 7c).
				continue;
			}
			double currentScore = GearScoring.armorScore(current, armorSlots[index]);
			int best = -1;
			double bestScore = currentScore;
			for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
				if (slot == target || (slot >= SLOT_HEAD && slot <= SLOT_FEET)) {
					continue;
				}
				double score = GearScoring.armorScore(inv.getItem(slot), armorSlots[index]);
				if (score > bestScore) {
					bestScore = score;
					best = slot;
				}
			}
			if (best >= 0) {
				ItemStack displaced = inv.getItem(target);
				inv.setItem(target, inv.getItem(best));
				inv.setItem(best, displaced);
				this.debugTracker.record(this.tickCount, "equip",
						"auto-equipped " + inv.getItem(target).getHoverName().getString()
								+ " (" + Math.round(bestScore * 10.0) / 10.0 + ")");
			}
		}
		// Main hand: highest-tier melee weapon, then damage, then enchants.
		double currentMelee = GearScoring.meleeScore(inv.getItem(SLOT_MAINHAND));
		int bestHand = -1;
		double bestHandScore = currentMelee;
		for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
			if (slot == SLOT_MAINHAND || (slot >= SLOT_HEAD && slot <= SLOT_FEET)) {
				continue;
			}
			double score = GearScoring.meleeScore(inv.getItem(slot));
			if (score > bestHandScore) {
				bestHandScore = score;
				bestHand = slot;
			}
		}
		if (bestHand >= 0) {
			ItemStack displaced = inv.getItem(SLOT_MAINHAND);
			inv.setItem(SLOT_MAINHAND, inv.getItem(bestHand));
			inv.setItem(bestHand, displaced);
			this.debugTracker.record(this.tickCount, "equip",
					"auto-equipped weapon " + inv.getItem(SLOT_MAINHAND).getHoverName().getString()
							+ " (" + Math.round(bestHandScore * 10.0) / 10.0 + ")");
		}
		// Belt and braces: make sure the native equipment slots mirror the
		// container even if a SimpleContainer path skipped setChanged().
		this.syncEquipmentFromInventory();
	}

	// ------------------------------------------------------------------
	// Death drops (spec item 8) + menu provider (spec item 8)
	// ------------------------------------------------------------------

	@Override
	protected void dropCustomDeathLoot(ServerLevel level, DamageSource source, boolean killedByPlayer) {
		// The companion inventory drops through dropEquipment below; skip the
		// vanilla native-equipment roll so mirrored gear never drops twice.
	}

	@Override
	protected void dropEquipment(ServerLevel level) {
		for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
			ItemStack stack = this.inventory.getItem(slot);
			if (!stack.isEmpty()) {
				spawnAtLocation(level, stack);
			}
		}
		this.inventory.clearContent();
	}

	@Override
	public CompanionMenu.Data getScreenOpeningData(ServerPlayer player) {
		return new CompanionMenu.Data(this.getId());
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory playerInventory, Player player) {
		return new CompanionMenu(containerId, playerInventory, this);
	}
}
