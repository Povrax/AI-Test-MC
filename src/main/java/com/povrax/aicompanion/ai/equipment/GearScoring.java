package com.povrax.aicompanion.ai.equipment;

import java.util.HashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.equipment.Equippable;

/**
 * Pure "which piece of gear is objectively better" math for the Phase 6
 * AUTO-EQUIP sweep (spec 6 item 2). No world access — every rule is a
 * deterministic score that GameTests can assert directly.
 *
 * <p>Scoring layers, in order of weight:
 *
 * <ol>
 *   <li><b>Vanilla item stats</b> — armor points and toughness read straight
 *       off the stack's own attribute modifiers, weapon base damage read off
 *       the same component. Nothing is hard-coded per material, so modded
 *       or data-driven gear is scored correctly too.</li>
 *   <li><b>Weapon class tier</b> — Sword &gt; Axe &gt; Mace &gt; Trident &gt;
 *       Pickaxe (spec 6 item 2) so a wooden sword still beats a netherite
 *       pickaxe, exactly like the spec asks.</li>
 *   <li><b>Enchantment weights</b> — Sharpness, Smite, Protection,
 *       Unbreaking, Power, Quick Charge ... each level adds a fixed amount
 *       on top of the raw stats.</li>
 * </ol>
 */
public final class GearScoring {
	/** Class tier for the main-hand weapon order (spec 6 item 2). */
	public static final int TIER_SWORD = 5;
	public static final int TIER_AXE = 4;
	public static final int TIER_MACE = 3;
	public static final int TIER_TRIDENT = 2;
	public static final int TIER_PICKAXE = 1;

	/** Multiplier turning a weapon class tier into the score's dominant term. */
	private static final double TIER_WEIGHT = 100.0;
	/** Multiplier turning armor toughness into score. */
	private static final double TOUGHNESS_WEIGHT = 0.5;

	/** Per-level enchantment weights, keyed by the registry id path. */
	private static final Map<String, Double> ENCHANT_WEIGHTS = new HashMap<>();

	static {
		// Defense.
		put("protection", 2.5);
		put("fire_protection", 1.5);
		put("blast_protection", 1.5);
		put("projectile_protection", 1.5);
		put("thorns", 1.0);
		put("unbreaking", 1.5);
		put("mending", 1.0);
		// Melee offence.
		put("sharpness", 3.0);
		put("smite", 2.0);
		put("bane_of_arthropods", 2.0);
		put("knockback", 1.0);
		put("fire_aspect", 1.0);
		put("looting", 1.5);
		put("sweeping_edge", 1.0);
		// Ranged offence.
		put("power", 3.0);
		put("quick_charge", 2.0);
		put("punch", 1.0);
		put("flame", 1.0);
		put("infinity", 2.0);
		// Spear / trident finisher.
		put("loyalty", 1.5);
		put("riptide", 1.0);
		put("channeling", 1.0);
	}

	private GearScoring() {
	}

	private static void put(String enchantId, double weight) {
		ENCHANT_WEIGHTS.put(enchantId, weight);
	}

	// ------------------------------------------------------------------
	// Weapon classification
	// ------------------------------------------------------------------

	/**
	 * Weapon class tier for the melee order Sword &gt; Axe &gt; Mace &gt;
	 * Trident &gt; Pickaxe (spec 6 item 2). Returns 0 for anything that is
	 * not a melee weapon (shovels, hoes, food, blocks ...).
	 */
	public static int weaponTier(ItemStack stack) {
		if (stack.isEmpty()) {
			return 0;
		}
		// Registry id path carries the tool class in 26.4 — tool items are
		// plain Items registered as e.g. "iron_sword", "mace", "trident".
		String id = net.minecraft.core.registries.BuiltInRegistries.ITEM
				.getKey(stack.getItem()).getPath();
		if (id.contains("sword")) {
			return TIER_SWORD;
		}
		if (id.contains("mace")) {
			return TIER_MACE;
		}
		if (id.contains("trident")) {
			return TIER_TRIDENT;
		}
		// "pickaxe" contains "axe" — test it first.
		if (id.contains("pickaxe")) {
			return TIER_PICKAXE;
		}
		if (id.contains("axe")) {
			return TIER_AXE;
		}
		return 0;
	}

	/** True for a bow or a crossbow — the ranged half of spec 6 item 2. */
	public static boolean isRangedWeapon(ItemStack stack) {
		return stack.getItem() instanceof BowItem || stack.getItem() instanceof CrossbowItem;
	}

	/** True when the stack can occupy the given armor slot (incl. elytra). */
	public static boolean fitsSlot(ItemStack stack, EquipmentSlot slot) {
		if (stack.isEmpty() || !slot.isArmor()) {
			return false;
		}
		Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
		return equippable != null && equippable.slot() == slot;
	}

	// ------------------------------------------------------------------
	// Scores
	// ------------------------------------------------------------------

	/**
	 * Best-gear score for an armor piece in {@code slot}: vanilla armor
	 * points + toughness, then every defensive enchantment.
	 */
	public static double armorScore(ItemStack stack, EquipmentSlot slot) {
		if (!fitsSlot(stack, slot)) {
			return Double.NEGATIVE_INFINITY;
		}
		double[] sums = new double[2];
		stack.forEachModifier(slot, (attribute, modifier) -> {
			if (attribute.equals(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR)) {
				sums[0] += modifier.amount();
			} else if (attribute.equals(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS)) {
				sums[1] += modifier.amount();
			}
		});
		return sums[0] + sums[1] * TOUGHNESS_WEIGHT + enchantScore(stack);
	}

	/**
	 * Best-gear score for the main hand: weapon class tier first (so the
	 * spec's Sword &gt; Axe &gt; Mace &gt; Trident &gt; Pickaxe order always
	 * wins), then vanilla attack damage, then offensive enchantments.
	 * Non-weapons score {@link Double#NEGATIVE_INFINITY} and are never
	 * equipped.
	 */
	public static double meleeScore(ItemStack stack) {
		int tier = weaponTier(stack);
		if (tier == 0) {
			return Double.NEGATIVE_INFINITY;
		}
		double[] damage = new double[1];
		stack.forEachModifier(EquipmentSlot.MAINHAND, (attribute, modifier) -> {
			if (attribute.equals(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE)) {
				damage[0] += modifier.amount();
			}
		});
		return tier * TIER_WEIGHT + damage[0] + enchantScore(stack);
	}

	/** Best-gear score for a ranged weapon (bow / crossbow) + its enchantments. */
	public static double rangedScore(ItemStack stack) {
		if (!isRangedWeapon(stack)) {
			return Double.NEGATIVE_INFINITY;
		}
		return TIER_WEIGHT + enchantScore(stack);
	}

	/**
	 * Sum of every weighted enchantment level on the stack. Unknown
	 * enchantments are ignored rather than penalised.
	 */
	public static double enchantScore(ItemStack stack) {
		ItemEnchantments enchantments = stack.getOrDefault(
				DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
		if (enchantments.isEmpty()) {
			return 0.0;
		}
		double score = 0.0;
		for (var holder : enchantments.keySet()) {
			String id = holder.unwrapKey()
					.map(key -> key.identifier().getPath())
					.orElse("");
			Double weight = ENCHANT_WEIGHTS.get(id);
			if (weight != null) {
				score += weight * enchantments.getLevel(holder);
			}
		}
		return score;
	}

	/** Convenience: the level of a single enchantment, or 0. */
	public static int enchantLevel(ItemStack stack, String enchantId) {
		ItemEnchantments enchantments = stack.getOrDefault(
				DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
		for (var holder : enchantments.keySet()) {
			String id = holder.unwrapKey()
					.map(key -> key.identifier().getPath())
					.orElse("");
			if (id.equals(enchantId)) {
				return enchantments.getLevel(holder);
			}
		}
		return 0;
	}

	/**
	 * Index of the highest-scoring candidate slot, or {@code -1} when no
	 * candidate reaches {@code minimum} (used to leave "nothing good
	 * enough" alone instead of equipping garbage).
	 *
	 * @param scores one score per candidate slot, {@code Double.NEGATIVE_INFINITY}
	 *               for slots that do not qualify
	 */
	public static int bestSlot(double[] scores, double minimum) {
		int best = -1;
		double bestScore = minimum;
		for (int i = 0; i < scores.length; i++) {
			if (scores[i] > bestScore) {
				bestScore = scores[i];
				best = i;
			}
		}
		return best;
	}

	/** Null-safe score helper kept next to {@link #bestSlot}. */
	public static double scoreOr(@Nullable Double score) {
		return score == null ? Double.NEGATIVE_INFINITY : score;
	}
}
