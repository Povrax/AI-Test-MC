package com.povrax.aicompanion.registry;

import com.povrax.aicompanion.AICompanion;

import net.minecraft.core.Registry;
import net.minecraft.core.dispenser.DispenseBehaviorIds;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.SpawnEggItem;

public final class ModItems {
	private ModItems() {
	}

	public static final ResourceKey<Item> COMPANION_SPAWN_EGG_KEY = ResourceKey.create(
			Registries.ITEM,
			Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "companion_spawn_egg"));

	public static final Item COMPANION_SPAWN_EGG = Registry.register(
			BuiltInRegistries.ITEM,
			COMPANION_SPAWN_EGG_KEY,
			new SpawnEggItem(new Item.Properties()
					.spawns(ModEntities.COMPANION)
					.dispensed(DispenseBehaviorIds.SPAWN_EGG)
					.stacksTo(64)
					.setId(COMPANION_SPAWN_EGG_KEY)));

	/**
	 * Forces class initialization of this holder and of the entity registry.
	 * Called from the main initializer.
	 */
	public static void register() {
		ModEntities.register();
	}
}
