package com.povrax.aicompanion.registry;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;

public final class ModEntities {
	private ModEntities() {
	}

	public static final Identifier COMPANION_ID = Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "companion");

	public static final ResourceKey<EntityType<?>> COMPANION_KEY = ResourceKey.create(Registries.ENTITY_TYPE, COMPANION_ID);

	public static final EntityType<CompanionEntity> COMPANION = Registry.register(
			BuiltInRegistries.ENTITY_TYPE,
			COMPANION_KEY,
			EntityType.Builder.of(CompanionEntity::new, MobCategory.CREATURE)
					.sized(0.6F, 1.8F)
					.eyeHeight(1.62F)
					.clientTrackingRange(10)
					.updateInterval(2)
					.build(COMPANION_KEY));

	/** Registers entity attributes and any other entity-dependent hooks. */
	public static void register() {
		FabricDefaultAttributeRegistry.register(COMPANION, CompanionEntity.createCompanionAttributes());
	}
}
