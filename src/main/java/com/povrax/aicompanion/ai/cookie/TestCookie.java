package com.povrax.aicompanion.ai.cookie;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

/**
 * The parkour test cookie: an ordinary cookie carrying the
 * {@code enchantment_glint_override} component so it visibly shimmers. The
 * companion only chases cookies with that component, so normal cookie usage
 * (feeding, breeding, tempting) is never hijacked.
 */
public final class TestCookie {
	/** How far from the companion a dropped test cookie is noticed. */
	public static final double DETECTION_RADIUS = 32.0;

	private TestCookie() {
	}

	/** Builds the glinted test cookie stack. */
	public static ItemStack create() {
		ItemStack stack = new ItemStack(Items.COOKIE);
		stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		return stack;
	}

	/**
	 * True when the stack is a test cookie (cookie + glint override).
	 * Null-safe: dropped {@link ItemEntity}s can expose a null item stack
	 * (empty or partially-synced entity data), which must never throw while
	 * the fetch goal or the debug HUD inspects them.
	 */
	public static boolean isTestCookie(@Nullable ItemStack stack) {
		return stack != null
				&& stack.is(Items.COOKIE)
				&& Boolean.TRUE.equals(stack.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE));
	}

	/** Nearest live test-cookie item within {@link #DETECTION_RADIUS} of {@code origin}, or null. */
	public static ItemEntity findNearby(Level level, BlockPos origin, double radius) {
		ItemEntity nearest = null;
		double bestDistance = radius * radius;
		for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class,
				new net.minecraft.world.phys.AABB(origin).inflate(radius),
				candidate -> {
					if (!candidate.isAlive()) {
						return false;
					}
					ItemStack stack;
					try {
						stack = candidate.getItem();
					} catch (RuntimeException broken) {
						// Corrupt/unsynced entity data: treat as "no cookie".
						return false;
					}
					return isTestCookie(stack);
				})) {
			double distance = candidateDistanceSqr(origin, item);
			if (distance <= bestDistance) {
				bestDistance = distance;
				nearest = item;
			}
		}
		return nearest;
	}

	private static double candidateDistanceSqr(BlockPos origin, ItemEntity item) {
		double dx = item.getX() - (origin.getX() + 0.5);
		double dy = item.getY() - (origin.getY() + 0.5);
		double dz = item.getZ() - (origin.getZ() + 0.5);
		return dx * dx + dy * dy + dz * dz;
	}
}
