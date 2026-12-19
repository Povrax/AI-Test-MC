package com.povrax.aicompanion.ai;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.monster.Enderman;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.zombie.ZombifiedPiglin;

/**
 * Phase 3A spec item 7: monsters hunt companions the way they hunt players.
 * A {@code ServerEntityEvents.ENTITY_LOAD} listener injects a
 * {@link NearestAttackableTargetGoal} for {@link CompanionEntity} into every
 * loaded monster's target selector (duplicate-safe per mob instance).
 *
 * <p>{@code Mob.targetSelector} has no public accessor in this version, so
 * the listener reaches it through reflection on the mojmap field (the field
 * name is part of the runtime mappings Fabric ships).
 */
public final class CompanionMonsterAggro {
	/** Monsters already given the companion target goal (weak, per instance). */
	private static final Set<Mob> AUGMENTED = Collections.newSetFromMap(new WeakHashMap<>());

	/** Cached reflective handle onto {@link Mob}'s protected target selector. */
	private static final Field TARGET_SELECTOR_FIELD;

	static {
		try {
			TARGET_SELECTOR_FIELD = Mob.class.getDeclaredField("targetSelector");
			TARGET_SELECTOR_FIELD.setAccessible(true);
		} catch (ReflectiveOperationException error) {
			throw new ExceptionInInitializerError(error);
		}
	}

	private CompanionMonsterAggro() {
	}

	/** Registers the ENTITY_LOAD listener; called from the main entry point. */
	public static void register() {
		ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
			if (!(entity instanceof Monster monster)) {
				return;
			}
			// Round-3 spec item 3: never provoke neutral mobs by mere
			// proximity — Enderman, ZombifiedPiglin and Piglin only turn
			// on the companion when genuinely provoked, so they are
			// excluded from the injected companion target goal.
			if (monster instanceof Enderman || monster instanceof ZombifiedPiglin
					|| monster instanceof Piglin) {
				return;
			}
			if (!AUGMENTED.add(monster)) {
				return;
			}
			try {
				GoalSelector selector = (GoalSelector) TARGET_SELECTOR_FIELD.get(monster);
				selector.addGoal(5,
						new NearestAttackableTargetGoal<>(monster, CompanionEntity.class, true));
			} catch (ReflectiveOperationException error) {
				AICompanion.LOGGER.error("Failed to give a monster a companion target goal", error);
			}
		});
	}
}
