package com.povrax.aicompanion.ai.equipment;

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
 * Equipment sync, auto-totem and best-gear sweep extracted from
 * {@link CompanionEntity} (round-3 split, zero behaviour change):
 * the 10-tick auto-equip cadence, inventory slot mirroring, the
 * mid-fight totem hand-off and the attribute recompute.
 */
public class CompanionEquipmentManager {
	/** Owning entity: the shared CompanionEntity state lives there. */
	private final CompanionEntity host;

	public CompanionEquipmentManager(CompanionEntity host) {
		this.host = host;
	}

	// --- state fields extracted from CompanionEntity ---
	/** Phase 6 (spec 6 item 2): tick of the most recent auto-equip sweep. */
	private int lastAutoEquipTick;

	// --- methods extracted from CompanionEntity ---
	public void tickAutoEquip() {
		if (!host.isAutoEquipEnabled()) {
			return;
		}
		if (host.tickCount - this.lastAutoEquipTick < 10) {
			return;
		}
		this.lastAutoEquipTick = host.tickCount;
		if (host.isCombatEngaged()) {
			// Round-3 spec item 7: gear shuffling waits for the fight to
			// end, but the totem must jump to the off-hand the moment
			// health hits 8 — mid-fight is exactly when it counts.
			this.autoEquipTotem();
			this.syncSlot(EquipmentSlot.OFFHAND, CompanionEntity.SLOT_OFFHAND);
			return;
		}
		this.autoEquipBestGear();
	}

	/**
	 * Mirrors the inventory's armor/hand slots into the native mob equipment
	 * slots (so the renderer sees them) and refreshes the armor / attack
	 * attribute bonuses contributed by the gear.
	 */
	public void syncEquipmentFromInventory() {
		if (host.level() == null || host.level().isClientSide()) {
			return;
		}
		// Round-3 spec item 7: only touch a slot whose equipment actually
		// differs — six unconditional setItemSlot calls re-synced identical
		// stacks every tick. Auto-totem and the elytra/chestplate trade run
		// first so their result is what gets equipped.
		this.autoEquipTotem();
		this.swapElytraForChestplate();
		this.syncSlot(EquipmentSlot.HEAD, CompanionEntity.SLOT_HEAD);
		this.syncSlot(EquipmentSlot.CHEST, CompanionEntity.SLOT_CHEST);
		this.syncSlot(EquipmentSlot.LEGS, CompanionEntity.SLOT_LEGS);
		this.syncSlot(EquipmentSlot.FEET, CompanionEntity.SLOT_FEET);
		this.syncSlot(EquipmentSlot.MAINHAND, CompanionEntity.SLOT_MAINHAND);
		this.syncSlot(EquipmentSlot.OFFHAND, CompanionEntity.SLOT_OFFHAND);
		updateEquipmentAttributes();
	}

	/** Round-3 spec item 7: equips the backpack stack only when it differs. */
	private void syncSlot(EquipmentSlot slot, int inventorySlot) {
		ItemStack stack = host.inventory.getItem(inventorySlot);
		if (!ItemStack.matches(host.getItemBySlot(slot), stack)) {
			host.setItemSlot(slot, stack.copy());
		}
	}

	/**
	 * Round-3 spec item 7: auto-totem — a totem jumps from the backpack
	 * into {@link #SLOT_OFFHAND} at 8 health or below, or while a primed
	 * Creeper stands within 5.5 blocks.
	 */
	private void autoEquipTotem() {
		boolean danger = host.getHealth() <= 8.0F;
		if (!danger) {
			danger = !host.level().getEntitiesOfClass(Creeper.class,
					host.getBoundingBox().inflate(5.5D),
					creeper -> creeper.isAlive() && creeper.getSwelling(1.0F) > 0.1F).isEmpty();
		}
		if (!danger) {
			return;
		}
		ItemStack off = host.inventory.getItem(CompanionEntity.SLOT_OFFHAND);
		if (off.is(Items.TOTEM_OF_UNDYING)) {
			return;
		}
		for (int slot = 0; slot < CompanionEntity.SLOT_HEAD; slot++) {
			ItemStack stack = host.inventory.getItem(slot);
			if (stack.is(Items.TOTEM_OF_UNDYING)) {
				ItemStack totem = stack.copyWithCount(1);
				stack.shrink(1);
				host.inventory.setItem(CompanionEntity.SLOT_OFFHAND, totem);
				host.inventory.setChanged();
				host.debugTracker.record(host.tickCount, "gear",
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
		boolean gliding = host.isFallFlying();
		ItemStack chest = host.inventory.getItem(CompanionEntity.SLOT_CHEST);
		boolean wearingWings = LivingEntity.canGlideUsing(chest, EquipmentSlot.CHEST);
		if (gliding == wearingWings) {
			return;
		}
		if (gliding) {
			for (int slot = 0; slot < CompanionEntity.SLOT_HEAD; slot++) {
				ItemStack stack = host.inventory.getItem(slot);
				if (LivingEntity.canGlideUsing(stack, EquipmentSlot.CHEST)) {
					host.inventory.setItem(slot, chest);
					host.inventory.setItem(CompanionEntity.SLOT_CHEST, stack);
					host.inventory.setChanged();
					host.debugTracker.record(host.tickCount, "gear",
							"elytra swapped in for takeoff");
					return;
				}
			}
			return;
		}
		ItemStack best = ItemStack.EMPTY;
		int bestSlot = -1;
		for (int slot = 0; slot < CompanionEntity.SLOT_HEAD; slot++) {
			ItemStack stack = host.inventory.getItem(slot);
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
			host.inventory.setItem(bestSlot, chest);
			host.inventory.setItem(CompanionEntity.SLOT_CHEST, best);
			host.inventory.setChanged();
			host.debugTracker.record(host.tickCount, "gear",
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
				host.inventory.getItem(CompanionEntity.SLOT_HEAD),
				host.inventory.getItem(CompanionEntity.SLOT_CHEST),
				host.inventory.getItem(CompanionEntity.SLOT_LEGS),
				host.inventory.getItem(CompanionEntity.SLOT_FEET),
				host.inventory.getItem(CompanionEntity.SLOT_MAINHAND),
				host.inventory.getItem(CompanionEntity.SLOT_OFFHAND),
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
		AttributeInstance instance = host.getAttribute(attribute);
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
		SimpleContainer inv = host.inventory;
		EquipmentSlot[] armorSlots = {
				EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
		};
		int[] armorSlotIds = { CompanionEntity.SLOT_HEAD, CompanionEntity.SLOT_CHEST, CompanionEntity.SLOT_LEGS, CompanionEntity.SLOT_FEET };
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
			for (int slot = 0; slot < CompanionEntity.INVENTORY_SIZE; slot++) {
				if (slot == target || (slot >= CompanionEntity.SLOT_HEAD && slot <= CompanionEntity.SLOT_FEET)) {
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
				host.debugTracker.record(host.tickCount, "equip",
						"auto-equipped " + inv.getItem(target).getHoverName().getString()
								+ " (" + Math.round(bestScore * 10.0) / 10.0 + ")");
			}
		}
		// Main hand: highest-tier melee weapon, then damage, then enchants.
		double currentMelee = GearScoring.meleeScore(inv.getItem(CompanionEntity.SLOT_MAINHAND));
		int bestHand = -1;
		double bestHandScore = currentMelee;
		for (int slot = 0; slot < CompanionEntity.INVENTORY_SIZE; slot++) {
			if (slot == CompanionEntity.SLOT_MAINHAND || (slot >= CompanionEntity.SLOT_HEAD && slot <= CompanionEntity.SLOT_FEET)) {
				continue;
			}
			double score = GearScoring.meleeScore(inv.getItem(slot));
			if (score > bestHandScore) {
				bestHandScore = score;
				bestHand = slot;
			}
		}
		if (bestHand >= 0) {
			ItemStack displaced = inv.getItem(CompanionEntity.SLOT_MAINHAND);
			inv.setItem(CompanionEntity.SLOT_MAINHAND, inv.getItem(bestHand));
			inv.setItem(bestHand, displaced);
			host.debugTracker.record(host.tickCount, "equip",
					"auto-equipped weapon " + inv.getItem(CompanionEntity.SLOT_MAINHAND).getHoverName().getString()
							+ " (" + Math.round(bestHandScore * 10.0) / 10.0 + ")");
		}
		// Belt and braces: make sure the native equipment slots mirror the
		// container even if a SimpleContainer path skipped setChanged().
		this.syncEquipmentFromInventory();
	}
}
