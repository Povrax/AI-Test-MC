package com.povrax.aicompanion.ai;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import com.povrax.aicompanion.entity.CompanionEntity;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.monster.Monster;

/**
 * Phase 3A spec item 7: monsters hunt companions the way they hunt players.
 * A {@code ServerEntityEvents.ENTITY_LOAD} listener injects a
 * {@link NearestAttackableTargetGoal} for {@link CompanionEntity} into every
 * loaded monster's target selector (duplicate-safe per mob instance).
 */
public final class CompanionMonsterAggro {
	/** Monsters already given the companion target goal (weak, per instance). */
	private static final Set<Mob> AUGMENTED = Collections.newSetFromMap(new WeakHashMap<>());

	private CompanionMonsterAggro() {
	}

	/** Registers the ENTITY_LOAD listener; called from the main entry point. */
	public static void register() {
		ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
			if (!(entity instanceof Monster monster)) {
				return;
			}
			if (!AUGMENTED.add(monster)) {
				return;
			}
			monster.getTargetSelector().addGoal(5,
					new NearestAttackableTargetGoal<>(monster, CompanionEntity.class, true));
		});
	}
}
