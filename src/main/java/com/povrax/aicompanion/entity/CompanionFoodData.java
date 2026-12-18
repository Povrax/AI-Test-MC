package com.povrax.aicompanion.entity;

import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.food.FoodProperties;

/**
 * Companion hunger (spec item 9): a {@code 0..20} food level with saturation
 * and exhaustion, persisted and mirrored to the client for the HUD and the
 * inventory screen.
 *
 * <ul>
 *   <li>exhaustion builds from sprinting, jumping and combat and drains
 *       saturation first, then the food level (vanilla rules);</li>
 *   <li>natural regeneration while {@code foodLevel >= 18};</li>
 *   <li>starvation damage at {@code 0} that never drops below {@code 1.0F}
 *       health;</li>
 *   <li>automatic eating from the backpack / off-hand at {@code <= 14}.</li>
 * </ul>
 */
public final class CompanionFoodData {
	/** Food level at or below which the companion auto-eats (spec item 9). */
	public static final int AUTO_EAT_THRESHOLD = 14;
	/** Natural regeneration kicks in at this food level or higher (spec item 9). */
	public static final int REGEN_THRESHOLD = 18;
	/** Ticks between starvation hits. */
	private static final int STARVE_INTERVAL = 80;
	/** Ticks between natural regeneration heals. */
	private static final int REGEN_INTERVAL = 80;
	/** Ticks the companion waits between automatic meals. */
	private static final int EAT_COOLDOWN = 32;
	/** Exhaustion is capped like vanilla's. */
	private static final float MAX_EXHAUSTION = 40.0F;

	private int foodLevel = 20;
	private float saturation = 5.0F;
	private float exhaustion;
	private int tickTimer;
	private int eatCooldown;

	// ------------------------------------------------------------------
	// Values
	// ------------------------------------------------------------------

	public int getFoodLevel() {
		return this.foodLevel;
	}

	public void setFoodLevel(int foodLevel) {
		this.foodLevel = Math.clamp(foodLevel, 0, 20);
	}

	public float getSaturation() {
		return this.saturation;
	}

	public void setSaturation(float saturation) {
		this.saturation = Math.max(0.0F, Math.min(saturation, (float) this.foodLevel));
	}

	public float getExhaustion() {
		return this.exhaustion;
	}

	/** Adds exhaustion (capped), draining saturation then the food level. */
	public void addExhaustion(float amount) {
		if (amount <= 0.0F) {
			return;
		}
		this.exhaustion = Math.min(this.exhaustion + amount, MAX_EXHAUSTION);
	}

	/** Pure drain step, exposed so game tests can pin the exhaustion rules. */
	public void drainExhaustion(Difficulty difficulty) {
		if (this.exhaustion <= 4.0F) {
			return;
		}
		this.exhaustion -= 4.0F;
		if (this.saturation > 0.0F) {
			this.saturation = Math.max(this.saturation - 1.0F, 0.0F);
		} else if (difficulty != Difficulty.PEACEFUL) {
			this.foodLevel = Math.max(this.foodLevel - 1, 0);
		}
	}

	// ------------------------------------------------------------------
	// Per-tick behaviour
	// ------------------------------------------------------------------

	/**
	 * Advances hunger one server tick: exhaustion drain, regeneration at
	 * {@value #REGEN_THRESHOLD}+ food, starvation damage at 0 (floor 1.0F
	 * health) and the auto-eat cooldown.
	 */
	public void tick(CompanionEntity companion) {
		if (this.eatCooldown > 0) {
			this.eatCooldown--;
		}
		Difficulty difficulty = companion.level().getDifficulty();
		drainExhaustion(difficulty);

		if (companion.level() instanceof ServerLevel serverLevel) {
			if (this.foodLevel >= REGEN_THRESHOLD && companion.getHealth() < companion.getMaxHealth()) {
				this.tickTimer++;
				if (this.tickTimer >= REGEN_INTERVAL) {
					companion.heal(1.0F);
					this.tickTimer = 0;
				}
			} else if (this.foodLevel <= 0) {
				this.tickTimer++;
				if (this.tickTimer >= STARVE_INTERVAL) {
					// Starve, but never below 1.0F health (spec item 9).
					float health = companion.getHealth();
					if (health > 1.0F) {
						companion.hurtServer(serverLevel, companion.damageSources().starve(),
								Math.min(1.0F, health - 1.0F));
					}
					this.tickTimer = 0;
				}
			} else {
				this.tickTimer = 0;
			}
		}
	}

	/**
	 * Eats the best food in the off-hand / backpack when hungry
	 * ({@code foodLevel <= 14}), returning true when a meal was consumed.
	 */
	public boolean autoEat(CompanionEntity companion) {
		if (this.foodLevel > AUTO_EAT_THRESHOLD || this.eatCooldown > 0) {
			return false;
		}
		ItemStack offHand = companion.getInventory().getItem(CompanionEntity.SLOT_OFFHAND);
		if (isAutoFood(offHand) && companion.beginConsume(CompanionEntity.SLOT_OFFHAND)) {
			this.eatCooldown = EAT_COOLDOWN;
			return true;
		}
		for (int slot = 0; slot < CompanionEntity.BACKPACK_SIZE; slot++) {
			if (isAutoFood(companion.getInventory().getItem(slot)) && companion.beginConsume(slot)) {
				this.eatCooldown = EAT_COOLDOWN;
				return true;
			}
		}
		return false;
	}

	/** Phase 5 (spec 5B item 9): auto-eat targets FOOD CONSUMABLE stacks. */
	private static boolean isAutoFood(ItemStack stack) {
		return !stack.isEmpty() && stack.has(DataComponents.FOOD) && stack.has(DataComponents.CONSUMABLE);
	}

	/**
	 * Phase 5 (spec 5B item 9): nutrition from a completed off-hand
	 * consumption. The vanilla {@code FoodProperties} listener only feeds
	 * players, so the companion applies its own food here.
	 */
	public void applyConsumedFood(FoodProperties food) {
		this.foodLevel = Math.clamp(this.foodLevel + food.nutrition(), 0, 20);
		this.saturation = Math.max(0.0F, Math.min(this.saturation + food.saturation(), (float) this.foodLevel));
	}

	// ------------------------------------------------------------------
	// Persistence
	// ------------------------------------------------------------------

	public void addAdditionalSaveData(ValueOutput output) {
		output.putInt("FoodLevel", this.foodLevel);
		output.putFloat("FoodSaturation", this.saturation);
		output.putFloat("FoodExhaustion", this.exhaustion);
		output.putInt("FoodTickTimer", this.tickTimer);
	}

	public void readAdditionalSaveData(ValueInput input) {
		this.foodLevel = Math.clamp(input.getIntOr("FoodLevel", 20), 0, 20);
		this.saturation = input.getFloatOr("FoodSaturation", 5.0F);
		this.exhaustion = input.getFloatOr("FoodExhaustion", 0.0F);
		this.tickTimer = input.getIntOr("FoodTickTimer", 0);
	}
}
