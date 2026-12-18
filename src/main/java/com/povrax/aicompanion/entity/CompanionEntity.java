package com.povrax.aicompanion.entity;

import java.util.Optional;

import org.jspecify.annotations.Nullable;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.ai.combat.CompanionCombatGoal;
import com.povrax.aicompanion.ai.cookie.CookieFetchGoal;
import com.povrax.aicompanion.ai.cookie.TestCookie;
import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.ai.follow.CompanionFollowGoal;
import com.povrax.aicompanion.ai.follow.CompanionTemptGoal;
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
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.entity.LivingEntity;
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
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.target.OwnerHurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.OwnerHurtTargetGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.SitWhenOrderedToGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The AI Companion: a friendly, tamable humanoid buddy that chats, emotes with
 * procedural body language and follows its owner around.
 */
public class CompanionEntity extends TamableAnimal implements ExtendedMenuProvider<CompanionMenu.Data> {
	/** Backpack rows: 27 main storage slots (spec item 8). */
	public static final int BACKPACK_SIZE = 27;
	/** Combat stance constants (spec 5A item 4). */
	public static final int COMBAT_MODE_AGGRESSIVE = 0;
	public static final int COMBAT_MODE_PASSIVE = 1;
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
	/** Phase 5 (spec 5A item 4): synced combat stance — 0 aggressive, 1 passive. */
	private static final EntityDataAccessor<Integer> DATA_COMBAT_MODE = SynchedEntityData.defineId(
			CompanionEntity.class, EntityDataSerializers.INT);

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

	/** Synced combat stance (spec 5A item 4): true = passive, no auto-targeting. */
	public boolean isPassive() {
		return this.entityData.get(DATA_COMBAT_MODE) == COMBAT_MODE_PASSIVE;
	}

	public int getCombatMode() {
		return this.entityData.get(DATA_COMBAT_MODE);
	}

	/** Sets the synced stance; {@code mode} is a {@code COMBAT_MODE_*} constant. */
	public void setCombatMode(int mode) {
		this.entityData.set(DATA_COMBAT_MODE, mode);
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
		this.goalSelector.addGoal(6, new WaterAvoidingRandomStrollGoal(this, 1.0));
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
		// Phase 5 (spec 5A item 4): passive mode stands every selector down.
		this.targetSelector.addGoal(4, new NearestAttackableTargetGoal<>(this, Monster.class, true, true) {
			@Override
			public boolean canUse() {
				return !CompanionEntity.this.isPassive() && super.canUse();
			}
		});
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
		} else {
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
		// Vanilla only applies food nutrition to players (spec 5B item 9).
		if (food != null) {
			this.foodData.applyConsumedFood(food);
		}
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
				if (this.isConsuming() && this.tickCount % 4 == 0) {
					this.playConsumeTickEffects();
				}
				this.pickupGroundItems();
				this.locomotion.tick(this);
				this.debugTracker.finalizeTick(this);
			}
		} catch (Exception error) {
			// Capture the failure for the debug dump instead of crashing the tick loop.
			this.debugTracker.recordError(this.tickCount, error);
			AICompanion.LOGGER.error("Companion tick failed", error);
		}
	}

	/**
	 * Ground pickup (spec 3B item 3): collects nearby {@link ItemEntity}
	 * drops into the 33-slot inventory once their pickup delay has expired
	 * ({@code !itemEntity.hasPickUpDelay()}). TestCookie drops stay on the
	 * ground — they belong to the fetch goal.
	 */
	private void pickupGroundItems() {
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
			if (stack.isEmpty()) {
				item.discard();
			}
			this.debugTracker.record(this.tickCount, "pickup",
					"picked up " + added + "x " + label);
		}
	}

	// ------------------------------------------------------------------
	// Taming / interaction
	// ------------------------------------------------------------------

	@Override
	public boolean isFood(ItemStack stack) {
		return stack.is(Items.GOLDEN_APPLE) || stack.is(Items.COOKIE);
	}

	@Override
	public InteractionResult mobInteract(Player player, InteractionHand hand) {
		ItemStack itemStack = player.getItemInHand(hand);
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
				// Plain right-click keeps the sit/stand toggle (spec item 8).
				this.setOrderedToSit(!this.isOrderedToSit());
				this.jumping = false;
				this.getNavigation().stop();
				this.setTarget(null);
				if (this.isOrderedToSit()) {
					this.playEmote(CompanionEmote.SIT_DOWN);
				} else {
					this.stopEmote();
				}
				this.applyEmotePose();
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
		this.setItemSlot(EquipmentSlot.HEAD, this.inventory.getItem(SLOT_HEAD).copy());
		this.setItemSlot(EquipmentSlot.CHEST, this.inventory.getItem(SLOT_CHEST).copy());
		this.setItemSlot(EquipmentSlot.LEGS, this.inventory.getItem(SLOT_LEGS).copy());
		this.setItemSlot(EquipmentSlot.FEET, this.inventory.getItem(SLOT_FEET).copy());
		this.setItemSlot(EquipmentSlot.MAINHAND, this.inventory.getItem(SLOT_MAINHAND).copy());
		this.setItemSlot(EquipmentSlot.OFFHAND, this.inventory.getItem(SLOT_OFFHAND).copy());
		updateEquipmentAttributes();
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
